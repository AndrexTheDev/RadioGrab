package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Range-Auswertung und Pfad-Auflösung des LAN-Servers — reine Logik, kein Socket nötig. */
class LanServerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun server() = LanServer(temp.root)

    @Test
    fun `einfacher Range wird übernommen`() {
        assertEquals(0L to 99L, server().parseRange("bytes=0-99", 1_000))
        assertEquals(500L to 999L, server().parseRange("bytes=500-", 1_000))
    }

    @Test
    fun `Suffix-Range liefert die letzten Bytes`() {
        assertEquals(900L to 999L, server().parseRange("bytes=-100", 1_000))
    }

    @Test
    fun `Ende hinter der Datei wird gekappt`() {
        assertEquals(0L to 49L, server().parseRange("bytes=0-9999", 50))
    }

    @Test
    fun `unsinnige Ranges fallen auf die ganze Datei zurück`() {
        assertNull(server().parseRange(null, 1_000))
        assertNull(server().parseRange("bytes=abc-def", 1_000))
        assertNull(server().parseRange("bytes=1000-", 1_000))
        assertNull(server().parseRange("bytes=50-10", 1_000))
        assertNull(server().parseRange("bytes=0-10", 0))
    }

    @Test
    fun `Pfade bleiben im Aufnahmeordner`() {
        val root = temp.newFolder("RadioGrab")
        val server = LanServer(root)
        val inside = server.resolve("/2026-12-26/13-45 Sender - Titel.mp3")
        assertTrue("innerhalb", inside != null && inside.path.startsWith(root.path))
        assertNull("Ausbruch mit ..", server.resolve("/../../etc/passwd"))
        assertNull("Ausbruch mit .. in der Mitte", server.resolve("/2026-12-26/../../../etc/passwd"))
        // Innerhalb des Ordners wird normalisiert, nicht abgewiesen.
        val normalized = server.resolve("/2026-12-26/../13-45 Sender - Titel.mp3")
        assertTrue("bleibt im Ordner", normalized != null && normalized.parentFile == root)
    }
}
