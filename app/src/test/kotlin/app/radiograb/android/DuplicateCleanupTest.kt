package app.radiograb.android

import app.radiograb.metadata.Dedup
import app.radiograb.recovery.Quarantine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * „Dubletten aufräumen“ als Regel **plus** Umzug — die Politik des Aufräum-Knopfs.
 *
 * Warum das hier steht und nicht nur in der Oberfläche: Der Knopf entscheidet über Dateien
 * (Bitrate, Dauer, Alter). Beim Löschen wäre ein Fehlgriff endgültig; deshalb wandern die
 * Verlierer in die Quarantäne. Genau diese Zusammensetzung — `Dedup` sagt *wer*, `Quarantine` sagt
 * *wohin* — ist ohne Android prüfbar und wird hier festgenagelt.
 */
class DuplicateCleanupTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun setup(): Triple<File, List<File>, List<Dedup.Copy>> {
        val root = temp.newFolder("RadioGrab")
        val day = File(root, "2026-12-26").apply { mkdirs() }
        val best = File(day, "20-00 Sender - Show - Titel.mp3").apply { writeBytes(ByteArray(64) { 1 }) }
        val vbr = File(day, "21-00 Sender - Show - Titel.mp3").apply { writeBytes(ByteArray(32) { 2 }) }
        val aborted = File(day, "22-00 Sender - Show - Titel.mp3").apply { writeBytes(ByteArray(8) { 3 }) }
        val copies = listOf(
            Dedup.Copy(id = best.name, incomplete = false, bitrateKbps = 192, durationMs = 200_000, recordedAtEpochMs = 1_000),
            Dedup.Copy(id = vbr.name, incomplete = false, bitrateKbps = 128, durationMs = 200_000, recordedAtEpochMs = 2_000),
            Dedup.Copy(id = aborted.name, incomplete = true, bitrateKbps = 320, durationMs = 9_000, recordedAtEpochMs = 3_000),
        )
        return Triple(root, listOf(best, vbr, aborted), copies)
    }

    @Test
    fun `nur die beste Kopie bleibt im Tagesordner, der Rest ist rueckholbar`() {
        val (root, files, copies) = setup()
        val losers = Dedup.duplicatesOf(copies).toSet()
        // 192 kbit/s und vollständig gewinnt gegen 128 kbit/s und gegen die abgebrochene Kopie,
        // obwohl die die höchste Bitrate hat.
        assertEquals(setOf(files[1].name, files[2].name), losers)

        val moved = files.filter { it.name in losers }.map { file ->
            val outcome = Quarantine.quarantine(root, file)
            assertTrue("sollte verschoben werden: $file", outcome is Quarantine.Outcome.Moved)
            (outcome as Quarantine.Outcome.Moved).to
        }

        assertTrue("Gewinner bleibt liegen", files[0].isFile)
        assertFalse("Verlierer sind weg aus dem Tagesordner", files[1].exists())
        assertTrue("nichts gelöscht", moved.all { it.isFile })
        assertTrue(
            "unter _quarantine mit Tagesstruktur: ${moved.map { it.path }}",
            moved.all { it.path.contains("_quarantine") && it.parentFile.name == "2026-12-26" },
        )

        // „Zurückholen“ ist der Gegenweg — der Grund, warum hier nicht gelöscht wird.
        val back = Quarantine.restore(root, moved.first())
        assertTrue("zurückgeholt: $back", back is Quarantine.Outcome.Moved)
        assertTrue((back as Quarantine.Outcome.Moved).to.isFile)
        assertTrue(back.to.path.startsWith(root.path))
    }

    @Test
    fun `einzelne Kopie ist keine Dublette`() {
        val (_, _, copies) = setup()
        assertEquals(emptyList<String>(), Dedup.duplicatesOf(copies.take(1)))
    }
}
