package app.radiograb.recovery

import app.radiograb.capture.T
import java.io.File
import java.nio.file.Files

/** Quarantäne statt Löschen (`docs/10`): verschieben, zurückholen, nichts überschreiben. */
object QuarantineTests {

    private fun root(): File = Files.createTempDirectory("radiograb-quarantine").toFile()

    private fun rootWithFile(relative: String, content: String = "x"): Pair<File, File> {
        val root = root()
        val file = File(root, relative)
        file.parentFile.mkdirs()
        file.writeText(content)
        return root to file
    }

    fun register() {
        T.test("quarantaene: Datei wandert mit Ordnerstruktur nach _quarantine") {
            val (root, file) = rootWithFile("2026-12-26/13-45 Sender - Titel.mp3", "audio")
            val outcome = Quarantine.quarantine(root, file)
            T.check(outcome is Quarantine.Outcome.Moved, "verschoben, war $outcome")
            val moved = (outcome as Quarantine.Outcome.Moved).to
            T.eq(moved.relativeTo(root).path.replace(File.separatorChar, '/'),
                "_quarantine/2026-12-26/13-45 Sender - Titel.mp3", "Struktur erhalten")
            T.check(!file.exists(), "Original weg")
            T.eq(moved.readText(), "audio", "Inhalt unveraendert")
            T.check(Quarantine.isQuarantined(root, moved), "als Quarantaene erkannt")
            T.check(!Quarantine.isQuarantined(root, file), "Original nicht als Quarantaene")
        }

        T.test("quarantaene: belegter Platz wird durchnummeriert, nichts ueberschrieben") {
            val (root, file) = rootWithFile("12-00 A.mp3", "aufnahme")
            // Rest einer früheren Quarantäne am selben Platz: darf nicht überschrieben werden.
            val occupied = File(root, "${Quarantine.FOLDER}/12-00 A.mp3")
            occupied.parentFile.mkdirs()
            occupied.writeText("belegt")
            val to = (Quarantine.quarantine(root, file) as Quarantine.Outcome.Moved).to
            T.eq(to.name, "12-00 A (2).mp3", "durchnummeriert")
            T.eq(to.readText(), "aufnahme", "eigener Inhalt")
            T.eq(occupied.readText(), "belegt", "belegte Datei unangetastet")
        }

        T.test("quarantaene: zurueckholen legt die Datei an ihren Platz") {
            val (root, file) = rootWithFile("2026-12-26/14-00 B.mp3", "audio")
            val moved = (Quarantine.quarantine(root, file) as Quarantine.Outcome.Moved).to
            val back = Quarantine.restore(root, moved)
            T.check(back is Quarantine.Outcome.Moved, "zurueckgeholt, war $back")
            val restored = (back as Quarantine.Outcome.Moved).to
            T.eq(restored.relativeTo(root).path.replace(File.separatorChar, '/'),
                "2026-12-26/14-00 B.mp3", "alter Platz")
            T.check(restored.isFile, "Datei da")
            T.check(!Quarantine.isQuarantined(root, restored), "nicht mehr in Quarantaene")
        }

        T.test("quarantaene: zurueckholen ueberschreibt eine neuere Datei nicht") {
            val (root, file) = rootWithFile("15-00 C.mp3", "alt")
            val moved = (Quarantine.quarantine(root, file) as Quarantine.Outcome.Moved).to
            File(root, "15-00 C.mp3").writeText("neu")
            val restored = (Quarantine.restore(root, moved) as Quarantine.Outcome.Moved).to
            T.eq(restored.name, "15-00 C (2).mp3", "neue Datei bleibt")
            T.eq(File(root, "15-00 C.mp3").readText(), "neu", "Original unangetastet")
        }

        T.test("quarantaene: ausserhalb des Ordners wird abgewiesen") {
            val root = root()
            val outside = Files.createTempFile("radiograb-fremd", ".mp3").toFile()
            val outcome = Quarantine.quarantine(root, outside)
            T.check(outcome is Quarantine.Outcome.Refused, "abgewiesen, war $outcome")
            T.check(outside.isFile, "Fremddatei bleibt")
        }

        T.test("quarantaene: doppelte Quarantaene und fehlende Datei werden abgewiesen") {
            val (root, file) = rootWithFile("16-00 D.mp3")
            val moved = (Quarantine.quarantine(root, file) as Quarantine.Outcome.Moved).to
            T.check(Quarantine.quarantine(root, moved) is Quarantine.Outcome.Refused, "schon in Quarantaene")
            T.check(Quarantine.restore(root, file) is Quarantine.Outcome.Refused, "nicht in Quarantaene")
            val ghost = File(root, "18-00 E.mp3")
            T.check(Quarantine.quarantine(root, ghost) is Quarantine.Outcome.Refused, "fehlende Datei")
        }
    }
}
