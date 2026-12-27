package app.radiograb.recovery

import app.radiograb.capture.Fixtures
import app.radiograb.capture.Id3v23Reader
import app.radiograb.capture.T
import app.radiograb.capture.TrackNaming
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tests für die `.part`-Reparatur nach einem Prozess-Kill (M1, `docs/06`). */
object RecoveryTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")

    private fun recovery(dir: File) = PartRecovery(
        naming = TrackNaming(zone = BERLIN),
        tagMapper = app.radiograb.capture.TagMapper(BERLIN),
    )

    /** So sieht eine abgestürzte Senke aus: Reservierung (Nullen) + Frames, letzter Frame halb. */
    private fun partFile(dir: File, frames: Int, cutLast: Boolean = true): File {
        val file = File(dir, "tmp-${System.nanoTime()}.part")
        val out = java.io.ByteArrayOutputStream()
        out.write(ByteArray(64 * 1024)) // reservierter Tag-Bereich, nie beschrieben
        repeat(frames) { out.write(Fixtures.mp3Frame()) }
        val bytes = out.toByteArray()
        val payload = if (cutLast) bytes.copyOfRange(0, bytes.size - 200) else bytes
        file.writeBytes(payload)
        return file
    }

    fun register() {
        T.test("recovery: abgestürzte .part wird ein abspielbarer Track") {
            val dir = Files.createTempDirectory("radiograb-recover").toFile()
            val part = partFile(dir, frames = 400)
            val partSize = part.length()

            val salvage = recovery(dir).salvage(part)
            T.check(salvage != null, "Reparatur erwartet")
            T.eq(salvage!!.discarded, false, "nicht verworfen")
            T.check(part.exists().not(), ".part ist aufgeräumt")
            val file = salvage.file!!
            T.check(file.isFile, "Datei existiert (${file.name})")
            T.eq(file.name.contains("Recovered"), true, "Name weist auf die Rettung hin: ${file.name}")

            // 399 Frames: der angeschnittene letzte Frame fällt weg.
            T.eq(salvage.frames, 399L, "nur vollständige Frames")
            T.check(salvage.durationMs in 10_000..11_000, "Dauer ~10,4 s (${salvage.durationMs} ms)")
            T.check(salvage.discardedBytes > 64 * 1024, "Reservierung + Rest gezählt")

            val tag = Id3v23Reader.read(file.readBytes())!!
            T.eq(tag.frames["TIT2"], "unknown", "Titel unbekannt")
            T.eq(tag.frames["TALB"], "Recovered", "Album kennzeichnet die Rettung")
            T.check(tag.frames["COMM"]!!.contains("Recovered"), "Kommentar: ${tag.frames["COMM"]}")
            T.check(file.length() > partSize / 2, "Audio ist da")
            dir.deleteRecursively()
        }

        T.test("recovery: zu kurze Reste werden weggeräumt, nicht als Track angelegt") {
            val dir = Files.createTempDirectory("radiograb-recover-short").toFile()
            val part = partFile(dir, frames = 5, cutLast = false)
            val salvage = recovery(dir).salvage(part)
            T.check(salvage != null, "Meldung erwartet")
            T.eq(salvage!!.discarded, true, "verworfen")
            T.eq(salvage.file, null, "keine Datei")
            T.eq(part.exists(), false, "Rest gelöscht")
            T.eq(dir.walkTopDown().count { it.name.endsWith(".mp3") }, 0, "kein Track")
            dir.deleteRecursively()
        }

        T.test("recovery: .part ohne einen einzigen Frame verschwindet") {
            val dir = Files.createTempDirectory("radiograb-recover-empty").toFile()
            val part = File(dir, "tmp-leer.part")
            part.writeBytes(ByteArray(64 * 1024))
            val salvage = recovery(dir).salvage(part)
            T.eq(salvage?.frames, 0L, "keine Frames")
            T.eq(part.exists(), false, "aufgeräumt")
            dir.deleteRecursively()
        }

        T.test("recovery: Scan repariert mehrere Dateien und überschreibt nichts") {
            val dir = Files.createTempDirectory("radiograb-recover-scan").toFile()
            val a = partFile(dir, frames = 200)
            val b = partFile(dir, frames = 300)
            // Zwei Reste mit demselben Zeitstempel ⇒ gleicher Wunschname ⇒ Kollisionszähler.
            val sameTime = ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, BERLIN).toInstant().toEpochMilli()
            a.setLastModified(sameTime)
            b.setLastModified(sameTime)
            val existingDir = File(dir, "_recovered/2026-12-26").apply { mkdirs() }
            val existing = File(existingDir, "20-00 Recovered - unknown - unknown.mp3")
            existing.writeBytes(ByteArray(10))

            val results = recovery(dir).scan(dir)
            T.eq(results.size, 2, "beide repariert")
            T.eq(results.count { it.file != null }, 2, "beide haben eine Datei")
            val names = results.mapNotNull { it.file?.name }
            T.eq(names.distinct().size, 2, "verschiedene Namen: $names")
            T.check(existing.exists(), "vorhandene Datei bleibt unangetastet")
            T.eq(dir.walkTopDown().count { it.name.endsWith(".part") }, 0, "keine .part mehr")
            dir.deleteRecursively()
        }

        T.test("recovery: leeres Verzeichnis und fehlende Datei sind kein Fehler") {
            val dir = Files.createTempDirectory("radiograb-recover-none").toFile()
            T.eq(recovery(dir).scan(dir), emptyList<PartRecovery.Salvage>(), "nichts zu tun")
            T.eq(recovery(dir).salvage(File(dir, "gibtsnicht.part")), null, "fehlende Datei")
            T.eq(recovery(dir).scan(File(dir, "gibtsnicht")), emptyList<PartRecovery.Salvage>(), "kein Ordner")
            dir.deleteRecursively()
        }

        T.test("recovery: Zeitstempel der .part bestimmt Datum und Uhrzeit des Namens") {
            val dir = Files.createTempDirectory("radiograb-recover-time").toFile()
            val part = partFile(dir, frames = 100, cutLast = false)
            val twentyHundred = ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, BERLIN).toInstant().toEpochMilli()
            part.setLastModified(twentyHundred) // 2026-12-26 20:00 in Berlin
            val salvage = recovery(dir).salvage(part)!!
            T.eq(salvage.file!!.name.startsWith("20-00 "), true, "Uhrzeit aus der Datei: ${salvage.file!!.name}")
            T.check(salvage.file!!.absolutePath.contains("2026-12-26"), "Tagesordner: ${salvage.file!!.path}")
            dir.deleteRecursively()
        }
    }
}
