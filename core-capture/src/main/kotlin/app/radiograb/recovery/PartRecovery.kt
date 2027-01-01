package app.radiograb.recovery

import app.radiograb.capture.CutReason
import app.radiograb.capture.FileNameAllocator
import app.radiograb.capture.Id3v23Writer
import app.radiograb.capture.Mp3FrameAssembler
import app.radiograb.capture.Mp3FrameHeader
import app.radiograb.capture.StationRef
import app.radiograb.capture.TagMapper
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackNaming
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId

/**
 * Rettet, was nach einem Prozess-Kill noch da ist (`docs/06`, M1 „`.part`-Reparatur“).
 *
 * Die Datei-Senke schreibt in `tmp-….part` und benennt erst am Ende um — ein abgestürzter Prozess
 * hinterlässt also eine Datei, die **nicht** als Track sichtbar ist, aber schon fast alles enthält.
 * Bisher war das ein Datenverlust-Fall; hier wird daraus ein abspielbarer Track:
 *
 *  1. `.part` einsammeln (rekursiv, auch im Tagesordner),
 *  2. Frame-Strom tolerant neu parsen (`Mp3FrameAssembler` — derselbe Resync wie bei der Aufnahme),
 *  3. Frames in eine neue Datei schreiben, Tag mit dem Zeitstempel der Datei erzeugen,
 *  4. als `…​ Recovered - unknown - unknown.mp3` **neben** den Rest legen (kein Überschreiben),
 *  5. erst wenn das geklappt hat, die `.part` löschen.
 *
 * Was hier **nicht** passiert: Raten. Ohne Frame gibt es keine Datei, und ein Rest unter
 * [minFrames] (~1 s) ist Müll einer abgebrochenen Verbindung — der wird nur aufgeräumt, nicht
 * gerettet. Und: schlägt irgendetwas fehl, bleibt die `.part` liegen (Daten schlagen Ordnung).
 */
class PartRecovery(
    private val naming: TrackNaming = TrackNaming(),
    private val allocator: FileNameAllocator = FileNameAllocator(),
    private val tagMapper: TagMapper = TagMapper(naming.zone),
    private val reservedTagBytes: Int = Id3v23Writer.DEFAULT_RESERVE_BYTES,
    /** Kürzere Reste gelten als abgebrochene Verbindung und werden nur entfernt. */
    private val minFrames: Int = 40,
    private val extension: String = "mp3",
    /**
     * Gerettete Dateien landen in diesem Unterordner (`docs/06`: `_recovered`), damit sie nicht
     * ungefragt in der Tagesansicht stehen. `null` = neben die `.part` legen.
     */
    private val recoveredFolder: String? = "_recovered",
) {

    /** Ergebnis für eine `.part`-Datei. */
    data class Salvage(
        val part: File,
        val file: File?,
        val frames: Long,
        val durationMs: Long,
        /** Bytes, die beim Reparieren als Junk/Reserve verworfen wurden. */
        val discardedBytes: Long,
        /** `true`, wenn der Rest zu kurz war und nur gelöscht wurde. */
        val discarded: Boolean = false,
    )

    /** Alle `*.part` unterhalb von [root] reparieren. Fehler einer Datei stoppen die anderen nicht. */
    fun scan(root: File): List<Salvage> {
        if (!root.isDirectory) return emptyList()
        val parts = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".part") }
            .sortedBy { it.lastModified() }
            .toList()
        return parts.mapNotNull { part -> runCatching { salvage(part) }.getOrNull() }
    }

    // Bewusst `Exception` (detekt: `TooGenericExceptionCaught`): Beim Reparieren soll **jeder**
    // Fehler dazu führen, dass die `.part` liegen bleibt — eine gerettete Aufnahme ist besser als
    // eine Ausnahme, die den ganzen Lauf abbricht.
    @Suppress("TooGenericExceptionCaught")
    fun salvage(part: File): Salvage? {
        if (!part.isFile) return null
        val directory = part.parentFile ?: return null
        val temp = File(directory, "tmp-${System.nanoTime()}-recovered.part")
        var frames = 0L
        var durationUs = 0L
        var bytes = 0L

        try {
            BufferedOutputStream(FileOutputStream(temp), 32 * 1024).use { out ->
                out.write(ByteArray(reservedTagBytes)) // Platz für den Tag, wie in der Senke
                val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                    override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                        out.write(frame)
                        frames++
                        durationUs += header.durationUs
                        bytes += frame.size
                    }
                })
                part.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        assembler.feed(buffer, 0, read)
                    }
                }
                assembler.finish()
            }

            if (frames < minFrames) {
                temp.delete()
                // Kein Frame-Rest, der sich lohnt: aufräumen und melden.
                if (frames == 0L) {
                    part.delete()
                    return Salvage(part, null, 0, 0, part.length(), discarded = true)
                }
                part.delete()
                return Salvage(part, null, frames, durationUs / 1000, part.length(), discarded = true)
            }

            val info = infoFor(part)
            val meta = tagMapper.from(info, durationUs / 1000)
            val tag = Id3v23Writer.buildTag(meta, null, reservedTagBytes)
            require(tag.size <= reservedTagBytes) { "tag exceeds reserved space" }
            RandomAccessFile(temp, "rw").use { raf ->
                raf.seek(0)
                raf.write(tag)
                raf.fd.sync()
            }

            val outputDir = recoveredFolder?.let { File(directory, it) } ?: directory
            val name = allocator.allocate(naming.fileNameFor(info, extension)) { rel ->
                File(outputDir, rel).exists()
            }
            val target = File(outputDir, name)
            target.parentFile?.mkdirs()
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            val discardedBytes = part.length() - bytes
            part.delete()
            return Salvage(part, target, frames, durationUs / 1000, discardedBytes)
        } catch (ignored: Exception) {
            temp.delete()
            return null // .part bleibt liegen — nie Daten wegwerfen
        }
    }

    /**
     * Synthetische Metadaten für einen geretteten Rest: Der echte `TrackInfo` ist mit dem Prozess
     * verschwunden. Was bleibt, ist der Zeitstempel der Datei — daraus werden Datum und Uhrzeit.
     */
    fun infoFor(part: File, zone: ZoneId = naming.zone): TrackInfo {
        val epochMs = part.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis()
        return TrackInfo(
            index = 0,
            startElapsedMs = 0,
            startEpochMs = epochMs,
            station = StationRef(uuid = "recovered", name = RECOVERED, streamUrl = ""),
            rawTitle = RECOVERED_TITLE,
            parsed = null,
            openedBy = CutReason.SESSION_START,
        )
    }

    companion object {
        const val RECOVERED = "Recovered"
        const val RECOVERED_TITLE = "unknown"

        /** Zeitpunkt der letzten Änderung als lesbarer Hinweis (Log/UI). */
        fun timestampOf(part: File): Instant = Instant.ofEpochMilli(part.lastModified())
    }
}
