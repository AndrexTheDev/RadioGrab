package app.radiograb.capture

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Trennt den **Nachlauf** einer Sendung ab („split tail by tracklist“, docs/05 § 12.2 Punkt 4).
 *
 * Problem: Eine Sendung endet nicht in dem Moment, in dem sie endet — der Austritt aus dem
 * Sendungsmodus braucht ein *positives* Gegensignal (Stille zwischen Titeln, schnelle Wechsel) und
 * eine Mindestdauer. Bis dahin kann der erste Titel **nach** dem Set schon in der Mix-Datei landen.
 * Das ist bewusst so (lieber ein Titel zu viel im Set als ein zerhacktes Set), aber es ist falsch
 * für die Datei: ein 2-h-Mix mit 4 Minuten Fremdmusik am Ende.
 *
 * Lösung: Beim Schließen der Datei wird der Nachlauf anhand der Titelliste abgetrennt. Kriterium
 * ist **kein** Raten, sondern das Signal, das die Engine ohnehin misst: eine Ansage, vor der eine
 * **Stille** lag ([TracklistEntry.silentBefore]) — das ist ein Titeltrenner, kein DJ-Übergang.
 * Getrennt wird nur der **letzte** solche Eintrag, und nur wenn er mindestens
 * [MIN_TAIL_MS] lang ist; alles andere bleibt ein Set.
 *
 * Beide Teile bleiben byte-identisch zum Original (es wird nur an einer Frame-Grenze geteilt, nichts
 * neu encodiert); die Mix-Datei bekommt einen neuen Tag (kürzere Dauer, neue Kapitelzahl), die
 * Exporte werden vom Aufrufer neu geschrieben.
 */
object MixTailSplitter {

    /** Kürzere Nachläufe bleiben, wo sie sind — sonst würde jeder Auslauf zum Schnipsel. */
    const val MIN_TAIL_MS = 20_000L

    /** Was getrennt würde — die Entscheidung, ohne Datei-I/O (unit-testbar). */
    data class Plan(
        val entry: TracklistEntry,
        val tailStartMs: Long,
        val tailDurationMs: Long,
        /** Kapitel, die in der Mix-Datei übrig bleiben (ohne Selbsteintrag, ohne Nachlauf). */
        val remainingEntries: List<TracklistEntry>,
    )

    /** Ergebnis der tatsächlichen Trennung. */
    data class Split(
        /** Dateiname des abgetrennten Titels (relativ zum Ausgabeordner). */
        val tailFileName: String,
        val tailStartMs: Long,
        val tailBytes: Long,
        /** Neue Dauer der Mix-Datei (Frame-genau, nicht die Wunschzeit). */
        val mixDurationMs: Long,
        val remainingEntries: List<TracklistEntry>,
    )

    /**
     * Entscheidet, ob und wo getrennt wird. [tracklist] ist die Liste, wie sie in der Datei steht
     * (Einträge hinter dem Dateiende dürfen noch enthalten sein, sie fallen hier weg).
     */
    fun plan(
        info: TrackInfo,
        durationMs: Long,
        tracklist: List<TracklistEntry>,
        minTailMs: Long = MIN_TAIL_MS,
    ): Plan? {
        if (durationMs <= 0) return null
        val visible = CueSheetWriter.visibleEntries(info, tracklist)
            .filter { it.offsetMs in 1 until durationMs }
        if (visible.size < 2) return null // ein einzelnes Kapitel ist kein Set mit Nachlauf
        val last = visible.last()
        if (!last.silentBefore) return null
        val tailMs = durationMs - last.offsetMs
        if (tailMs < minTailMs) return null
        return Plan(
            entry = last,
            tailStartMs = last.offsetMs,
            tailDurationMs = tailMs,
            remainingEntries = visible.dropLast(1),
        )
    }

    /**
     * Führt die Trennung aus: die Datei [file] wird an der Frame-Grenze zum Nachlauf gekürzt, der
     * Rest landet als eigener Titel daneben. Gibt `null` zurück, wenn nichts zu trennen ist oder
     * etwas schiefgeht — dann bleibt die Datei unverändert (die Trennung ist eine Verbesserung,
     * kein Muss).
     */
    // Bewusst `Exception` (detekt: `TooGenericExceptionCaught`): Ein gescheiterter Schnitt darf
    // höchstens den Mix-Teil kosten — die Aufnahme läuft weiter, und beide Arbeitsdateien werden
    // aufgeräumt.
    @Suppress("TooGenericExceptionCaught")
    fun split(
        file: File,
        info: TrackInfo,
        durationMs: Long,
        tracklist: List<TracklistEntry>,
        extension: String = "mp3",
        reservedTagBytes: Int = Id3v23Writer.DEFAULT_RESERVE_BYTES,
        tagMapper: TagMapper = TagMapper(),
        allocator: FileNameAllocator = FileNameAllocator(),
        naming: TrackNaming = TrackNaming(),
        minTailMs: Long = MIN_TAIL_MS,
    ): Split? {
        val plan = plan(info, durationMs, tracklist, minTailMs) ?: return null
        if (!file.isFile) return null

        val head = tempFile(file, "head")
        val tail = tempFile(file, "tail")
        var headFrames = 0L
        var tailFrames = 0L
        var headDurationUs = 0L
        var tailDurationUs = 0L
        var switched = false

        try {
            BufferedOutputStream(FileOutputStream(head), 32 * 1024).use { headOut ->
                BufferedOutputStream(FileOutputStream(tail), 32 * 1024).use { tailOut ->
                    // Platz für den ID3-Tag reservieren — wie in der Datei-Senke.
                    headOut.write(ByteArray(reservedTagBytes))
                    tailOut.write(ByteArray(reservedTagBytes))
                    var elapsedUs = 0L
                    val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
                        override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                            if (!switched && elapsedUs >= plan.tailStartMs * 1000) switched = true
                            if (switched) {
                                tailOut.write(frame)
                                tailDurationUs += header.durationUs
                                tailFrames++
                            } else {
                                headOut.write(frame)
                                headDurationUs += header.durationUs
                                headFrames++
                            }
                            elapsedUs += header.durationUs
                        }
                    })
                    FileInputStream(file).use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            assembler.feed(buffer, 0, read)
                        }
                    }
                    assembler.finish()
                }
            }
            if (!switched || headFrames == 0L || tailFrames == 0L) {
                return null // Grenze nicht in der Datei: nichts anfassen
            }

            val mixDurationMs = headDurationUs / 1000
            val tailDurationMs = tailDurationUs / 1000

            // 1) Mix-Datei: neuer Tag (kürzere Dauer, neue Kapitelzahl), Inhalt unverändert.
            val mixMeta = tagMapper.from(
                info, mixDurationMs,
                tracklistCount = plan.remainingEntries.size,
            )
            writeReservedTag(head, mixMeta, null, reservedTagBytes)
            Files.move(
                head.toPath(), file.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )

            // 2) Nachlauf: normaler Einzeltitel (kein SHOW-Flag, kein Cue-Sheet).
            val tailInfo = info.copy(
                rawTitle = plan.entry.rawTitle ?: info.rawTitle,
                parsed = plan.entry.parsed ?: info.parsed,
                kind = ShowKind.SONGS,
            )
            val tailMeta = tagMapper.from(tailInfo, tailDurationMs).copy(trackNumber = null)
            writeReservedTag(tail, tailMeta, null, reservedTagBytes)
            val name = allocator.allocate(naming.fileNameFor(tailInfo, extension)) { rel ->
                File(file.parentFile, rel).exists()
            }
            val tailTarget = File(file.parentFile, name)
            tailTarget.parentFile?.mkdirs()
            Files.move(
                tail.toPath(), tailTarget.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )

            return Split(
                tailFileName = name,
                tailStartMs = plan.tailStartMs,
                tailBytes = tailTarget.length(),
                mixDurationMs = mixDurationMs,
                remainingEntries = plan.remainingEntries,
            )
        } catch (ignored: Exception) {
            head.delete()
            tail.delete()
            return null
        } finally {
            head.delete()
            tail.delete()
        }
    }

    private fun tempFile(near: File, suffix: String): File =
        File(near.parentFile, "tmp-${System.nanoTime()}-$suffix.part")

    private fun writeReservedTag(file: File, meta: TagMetadata, cover: ByteArray?, reserved: Int) {
        val tag = Id3v23Writer.buildTag(meta, cover, reserved)
        require(tag.size <= reserved) { "ID3 tag (${tag.size} B) exceeds reserved space ($reserved B)" }
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(tag)
            raf.fd.sync()
        }
    }
}
