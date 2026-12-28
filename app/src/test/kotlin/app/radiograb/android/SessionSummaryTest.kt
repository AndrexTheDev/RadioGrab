package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Der Verlaufstext: Zeitplan-Hinweis, Dateien, Größe, Grund — reine Logik. */
class SessionSummaryTest {

    @Test
    fun `von Hand gestartet beginnt mit der Dateizahl`() {
        val text = SessionSummary.detail(files = 3, bytes = 0, endReason = "Nutzer hat gestoppt", scheduleLabel = null)
        assertTrue("kein Zeitplan-Hinweis: $text", !text.startsWith("Zeitplan"))
        assertTrue(text.startsWith("3 Dateien"))
        assertTrue("Grund angehängt: $text", text.endsWith(" · Nutzer hat gestoppt"))
        assertFalse("keine Größe ohne Bytes: $text", text.contains("MB"))
    }

    @Test
    fun `Zeitplan steht vorn und nennt den Plan`() {
        val text = SessionSummary.detail(files = 2, bytes = 3 * 1024 * 1024, endReason = null, scheduleLabel = "Mo–Fr 07:30, 90 min")
        assertTrue("Zeitplan-Hinweis: $text", text.startsWith("Zeitplan: Mo–Fr 07:30, 90 min · 2 Dateien"))
        assertTrue("Größe: $text", text.contains("MB"))
        assertFalse("kein Grund, wenn keiner da ist: $text", text.endsWith("· "))
    }

    @Test
    fun `leere Angaben fallen weg statt Striche zu hinterlassen`() {
        assertEquals("0 Dateien", SessionSummary.detail(0, 0, null, null))
        assertEquals("1 Dateien", SessionSummary.detail(1, 0, "  ", "   "))
        assertTrue(
            "ein Byte ist keine Null-Größe, steht aber als 0,0 MB da: " +
                SessionSummary.detail(1, 1, null, null),
            SessionSummary.detail(1, 1, null, null).endsWith("MB"),
        )
    }
}
