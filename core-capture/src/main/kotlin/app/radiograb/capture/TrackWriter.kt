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
) : TrackWriter {

    private val part: File
    private val stream: BufferedOutputStream
    private var written: Long = 0
    private var closed = false

    override var fileName: String? = null
        private set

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

        // Kapitelzahl wie im Cue-Sheet: der Selbsteintrag der Sendung zählt nicht mit.
        val meta = tagMapper.from(
            info, durationMs,
            tracklistCount = CueSheetWriter.visibleEntries(info, tracklist).size,
        )
        val tag = Id3v23Writer.buildTag(meta, coverProvider?.invoke(info), reservedTagBytes)
        require(tag.size <= reservedTagBytes) {
            "ID3 tag (${tag.size} B) exceeds reserved space ($reservedTagBytes B) — Cover zu groß?"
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
        if (writeTracklistExport && tracklist.isNotEmpty()) {
            CueSheetWriter.write(target, info, tracklist, naming.zone)
            TracklistJson.write(target, info, durationMs, tracklist, naming.zone)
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
            parsed?.title ?: info.rawTitle ?: TrackNaming.UNKNOWN
        }

        return TagMetadata(
            title = title,
            artist = if (isShow) null else parsed?.artist,
            album = station, // Fallback: Sender als Album, bis ein echter Lookup greift
            albumArtist = if (isShow) null else (parsed?.artist ?: "Various Artists"),
            year = null,
            trackNumber = if (isShow) null else info.index + 1,
            genre = if (isShow) showGenre(info.kind) else genre,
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
