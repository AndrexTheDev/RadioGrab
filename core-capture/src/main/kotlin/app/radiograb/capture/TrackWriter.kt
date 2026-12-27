package app.radiograb.capture

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Senke für einen Track. Der Name der Datei entsteht erst beim [finish], weil der endgültige
 * Titel (und damit der Dateiname) zum Zeitpunkt des Öffnens oft noch nicht bekannt ist.
 */
interface TrackWriter {

    /** Endgültiger Dateiname (relativ), gesetzt nach [finish]. */
    val fileName: String?
        get() = null

    /** Zusätzliche Dateien dieses Titels (z. B. der abgetrennte Nachlauf einer Sendung). */
    val extraFiles: List<String>
        get() = emptyList()

    /**
     * Tatsächliche Dauer der geschriebenen Datei, wenn sie von [finish] korrigiert wurde
     * (Nachlauf-Trennung, siehe [MixTailSplitter]); `null` = wie übergeben.
     */
    val effectiveDurationMs: Long?
        get() = null

    /** Schreibt einen kompletten MP3-Frame. @return Anzahl Bytes. */
    fun write(frame: ByteArray): Long

    /**
     * Schließt die Datei endgültig (Tag schreiben, umbenennen).
     *
     * @param tracklist Titelliste, wenn die Datei eine Sendung ist (sonst leer) — sie wird von der
     *   Datei-Senke als Cue-Sheet und JSON neben die Aufnahme gelegt.
     * @return geschriebene Audio-Bytes.
     */
    fun finish(info: TrackInfo, durationMs: Long, tracklist: List<TracklistEntry> = emptyList()): Long

    /** Verwirft die Datei (z. B. wenn kein einziger Frame angekommen ist). */
    fun abort()
}

interface TrackWriterFactory {
    fun open(info: TrackInfo): TrackWriter
}

/** Für Tests und für „Dry run“-Modi: sammelt Frames im Speicher. */
class InMemoryTrackWriterFactory : TrackWriterFactory {

    private val mutableTracks = mutableListOf<InMemoryTrackWriter>()

    val tracks: List<InMemoryTrackWriter> get() = mutableTracks

    override fun open(info: TrackInfo): TrackWriter =
        InMemoryTrackWriter().also { mutableTracks += it }
}

class InMemoryTrackWriter : TrackWriter {

    val frames = mutableListOf<ByteArray>()
    var finalInfo: TrackInfo? = null
        private set
    var durationMs: Long = 0
        private set
    var aborted: Boolean = false
        private set

    /** Titelliste, wie sie die Engine übergeben hat (für Tests). */
    var tracklist: List<TracklistEntry> = emptyList()
        private set

    override var fileName: String? = null
        private set

    override fun write(frame: ByteArray): Long {
        frames += frame.copyOf()
        return frame.size.toLong()
    }

    override fun finish(info: TrackInfo, durationMs: Long, tracklist: List<TracklistEntry>): Long {
        finalInfo = info
        this.durationMs = durationMs
        this.tracklist = tracklist
        fileName = "memory-${info.index}.mp3"
        return frames.sumOf { it.size.toLong() }
    }

    override fun abort() {
        aborted = true
    }
}

/**
 * Datei-Senke: schreibt in eine `.part`-Datei, reserviert Platz für den ID3-Tag und benennt am
 * Ende atomar um. Damit ist eine halb geschriebene Datei nie als fertiger Track sichtbar.
 */
class FileTrackWriter(
    private val directory: File,
    private val naming: TrackNaming,
    private val allocator: FileNameAllocator,
    private val extension: String = "mp3",
    private val reservedTagBytes: Int = Id3v23Writer.DEFAULT_RESERVE_BYTES,
    private val coverProvider: ((TrackInfo) -> ByteArray?)? = null,
    private val tagMapper: TagMapper = TagMapper(),
    private val writeTracklistExport: Boolean = true,
    /** Nachlauf einer Sendung nach der Titelliste abtrennen (siehe [MixTailSplitter]). */
    private val splitShowTail: Boolean = true,
    private val showTailMinMs: Long = MixTailSplitter.MIN_TAIL_MS,
    /**
     * Stations-API-Abfrage (Stufe 2, `docs/05` § 3): liefert sie Artist/Titel/Album, gewinnt sie
     * gegen den ICY-Titel; sonst bleibt es beim `StreamTitle`. Läuft beim Schließen der Datei,
     * damit die Werte aus derselben Minute stammen wie der Titel.
     */
    private val nowPlaying: ((TrackInfo) -> app.radiograb.metadata.NowPlaying?)? = null,
) : TrackWriter {

    private val part: File
    private val stream: BufferedOutputStream
    private var written: Long = 0
    private var closed = false

    override var fileName: String? = null
        private set

    private var extras: List<String> = emptyList()
    override val extraFiles: List<String> get() = extras

    private var effectiveMs: Long? = null
    override val effectiveDurationMs: Long? get() = effectiveMs

    init {
        directory.mkdirs()
        part = File(directory, "tmp-${System.nanoTime()}-${(Math.random() * 1e6).toInt()}.part")
        stream = BufferedOutputStream(FileOutputStream(part), 32 * 1024)
        // Platz für den Tag reservieren (wird am Ende von vorn beschrieben).
        stream.write(ByteArray(reservedTagBytes))
    }

    override fun write(frame: ByteArray): Long {
        check(!closed) { "writer already closed" }
        stream.write(frame)
        written += frame.size
        return frame.size.toLong()
    }

    override fun finish(info: TrackInfo, durationMs: Long, tracklist: List<TracklistEntry>): Long {
        if (closed) return written
        closed = true
        runCatching { stream.flush() }
        stream.close()

        // Nachlauf einer Sendung abtrennen, bevor Tag und Exporte entstehen: die Datei wird dabei
        // gekürzt, der Rest wird ein eigener Titel — Dauer und Kapitelzahl ändern sich dadurch.
        var finalDurationMs = durationMs
        var finalTracklist = tracklist
        var tail: MixTailSplitter.Split? = null
        if (splitShowTail && tracklist.isNotEmpty()) {
            tail = MixTailSplitter.split(
                file = part,
                info = info,
                durationMs = durationMs,
                tracklist = tracklist,
                extension = extension,
                reservedTagBytes = reservedTagBytes,
                tagMapper = tagMapper,
                allocator = allocator,
                naming = naming,
                minTailMs = showTailMinMs,
            )
            if (tail != null) {
                finalDurationMs = tail.mixDurationMs
                finalTracklist = tracklist.filter { it.offsetMs < tail.tailStartMs }
                extras = listOf(tail.tailFileName)
                effectiveMs = tail.mixDurationMs
            }
        }
        // Stufe 2 (Stations-API): nur Einzeltitel, und nur wenn sie etwas Besseres weiß.
        val query = nowPlaying
        val apiMeta = if (query != null && info.kind == ShowKind.SONGS) {
            runCatching { query(info) }.getOrNull()
        } else {
            null
        }
        val meta = tagMapper.from(
            info, finalDurationMs,
            tracklistCount = CueSheetWriter.visibleEntries(info, finalTracklist).size,
            apiAlbum = apiMeta?.album,
            apiArtist = apiMeta?.artist,
            apiTitle = apiMeta?.title,
        )
        val cover = coverProvider?.invoke(info)
        var tag = Id3v23Writer.buildTag(meta, cover, reservedTagBytes)
        if (tag.size > reservedTagBytes) {
            // Ein zu großes Cover darf niemals eine Aufnahme kosten: Der Tag wird dann ohne Bild
            // gebaut. (Der Platz ist beim Anlegen der Datei reserviert — nachträglich wachsen kann
            // er nicht, ohne die gesamte Datei zu verschieben.)
            tag = Id3v23Writer.buildTag(meta, null, reservedTagBytes)
        }
        require(tag.size <= reservedTagBytes) {
            "ID3 tag (${tag.size} B) exceeds reserved space ($reservedTagBytes B)"
        }
        RandomAccessFile(part, "rw").use { raf ->
            raf.seek(0)
            raf.write(tag)
            raf.fd.sync()
        }

        val name = allocator.allocate(naming.fileNameFor(info, extension)) { rel ->
            File(directory, rel).exists()
        }
        val target = File(directory, name)
        target.parentFile?.mkdirs()
        check(part.renameTo(target)) { "could not rename $part to $target" }
        fileName = name

        // Sendung: Titelliste als Cue-Sheet + JSON daneben legen (Player-Kapitel, App-Ansicht).
        if (writeTracklistExport && finalTracklist.isNotEmpty()) {
            CueSheetWriter.write(target, info, finalTracklist, naming.zone)
            TracklistJson.write(target, info, finalDurationMs, finalTracklist, naming.zone)
        }
        return written
    }

    override fun abort() {
        if (closed) return
        closed = true
        runCatching { stream.close() }
        runCatching { part.delete() }
    }
}

class FileTrackWriterFactory(
    private val directory: File,
    private val naming: TrackNaming = TrackNaming(),
    private val allocator: FileNameAllocator = FileNameAllocator(),
    private val extension: String = "mp3",
    private val coverProvider: ((TrackInfo) -> ByteArray?)? = null,
    private val tagMapper: TagMapper = TagMapper(naming.zone),
    /** Cue-Sheet + `…​.tracklist.json` für Sendungen schreiben. */
    private val writeTracklistExport: Boolean = true,
    /** Nachlauf einer Sendung nach der Titelliste abtrennen. */
    private val splitShowTail: Boolean = true,
    private val showTailMinMs: Long = MixTailSplitter.MIN_TAIL_MS,
    /** Stations-API-Abfrage (Stufe 2) — siehe [FileTrackWriter]. */
    private val nowPlaying: ((TrackInfo) -> app.radiograb.metadata.NowPlaying?)? = null,
) : TrackWriterFactory {

    override fun open(info: TrackInfo): TrackWriter = FileTrackWriter(
        directory = directory,
        naming = naming,
        allocator = allocator,
        extension = extension,
        reservedTagBytes = Id3v23Writer.DEFAULT_RESERVE_BYTES,
        coverProvider = coverProvider,
        tagMapper = tagMapper,
        writeTracklistExport = writeTracklistExport,
        splitShowTail = splitShowTail,
        showTailMinMs = showTailMinMs,
        nowPlaying = nowPlaying,
    )
}

/** Baut [TagMetadata] aus [TrackInfo] — die einzige Stelle, an der Tag-Inhalte definiert sind. */
class TagMapper(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun from(
        info: TrackInfo,
        durationMs: Long,
        genre: String? = null,
        /** Kapitel der Sendung (nur gesetzt, wenn eine Titelliste mitgeschrieben wurde). */
        tracklistCount: Int = 0,
        /**
         * Zusatzwissen aus der Stations-API (Stufe 2, `docs/05` § 3). Gilt nur für Einzeltitel —
         * eine Sendung hat keinen „Artist“ und kein „Album“.
         */
        apiAlbum: String? = null,
        apiArtist: String? = null,
        apiTitle: String? = null,
    ): TagMetadata {
        val parsed = info.parsed
        val start = Instant.ofEpochMilli(info.startEpochMs).atZone(zone)
        val date = start.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT))
        val duration = formatDuration(durationMs)
        val station = info.station.name
        val isShow = info.kind != ShowKind.SONGS

        // Sendung: der ICY-Titel ist der **Name der Sendung** („Essential Mix - Pete Tong“), nicht
        // ein Songtitel. Deshalb keine künstliche Aufteilung in Interpret/Titel, keine Track-Nummer
        // (die Datei ist eine Sendung, die Titelliste steckt in `TrackResult.tracklist`/Cue-Sheet).
        val title = if (isShow) {
            info.rawTitle ?: parsed?.title ?: TrackNaming.UNKNOWN
        } else {
            apiTitle?.takeIf { it.isNotBlank() }
                ?: parsed?.title
                ?: info.rawTitle
                ?: TrackNaming.UNKNOWN
        }
        val artist = if (isShow) null else apiArtist?.takeIf { it.isNotBlank() } ?: parsed?.artist

        return TagMetadata(
            title = title,
            artist = artist,
            // Album: erst die Stations-API, sonst der Sender (gruppiert sinnvoll, docs/05 § 7.4).
            album = if (isShow) station else apiAlbum?.takeIf { it.isNotBlank() } ?: station,
            albumArtist = if (isShow) null else (artist ?: "Various Artists"),
            year = null,
            trackNumber = if (isShow) null else info.index + 1,
            // Einzeltitel: Genre des Senders (`icy-genre`), falls der Aufrufer keins mitgibt.
            genre = if (isShow) showGenre(info.kind) else genre ?: info.stationGenre,
            stationName = station,
            streamUrl = info.station.streamUrl,
            rawTitle = info.rawTitle,
            comment = if (isShow) {
                "Recorded show from $station on $date ($duration)"
            } else {
                "Recorded from $station on $date ($duration)"
            },
            contentKind = when (info.kind) {
                ShowKind.MIX -> "mix"
                ShowKind.SHOW -> "show"
                ShowKind.SONGS -> null
            },
            // Nur zählen, was auch im Cue-Sheet steht (der Selbsteintrag der Sendung zählt nicht).
            tracklistCount = if (isShow) tracklistCount else 0,
        )
    }

    private fun showGenre(kind: ShowKind): String = when (kind) {
        ShowKind.MIX -> "DJ Mix"
        ShowKind.SHOW -> "Spoken Word"
        ShowKind.SONGS -> ""
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}
