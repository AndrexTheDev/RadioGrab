package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Reine Logik von Export-Zielen und Tagesordnern (ohne ContentResolver). */
class RecordingExportTest {

    @Test
    fun `Summary baeschreibt nur, was passiert ist`() {
        assertNull(RecordingExport.Summary().message())
        assertEquals(
            "3 exportiert, 1 schon vorhanden",
            RecordingExport.Summary(copied = 3, skipped = 1).message(),
        )
        assertEquals(
            "2 exportiert (eigener Ordner)",
            RecordingExport.Summary(copied = 2).message("eigener Ordner"),
        )
        assertEquals(
            "1 fehlgeschlagen",
            RecordingExport.Summary(failed = 1).message(),
        )
    }

    @Test
    fun `Targets sind nur aktiv, wenn eingeschaltet`() {
        assertEquals(false, RecordingExport.Targets.NONE.any)
        assertTrue(RecordingExport.Targets(mediaStore = true, saf = false).any)
        assertTrue(RecordingExport.Targets(mediaStore = false, saf = true).any)
    }

    @Test
    fun `Tagesordner kommt aus dem Dateidatum, nicht aus jetzt`() {
        val file = File.createTempFile("radiograb-export", ".mp3")
        try {
            val instant = Instant.parse("2026-12-26T23:30:00Z")
            file.setLastModified(instant.toEpochMilli())
            val expected = DateTimeFormatter.ofPattern("yyyy-MM-dd")
                .withZone(ZoneId.systemDefault())
                .format(instant)
            assertEquals(expected, MediaStoreExport.dayFolder(file))
        } finally {
            file.delete()
        }
    }
}
