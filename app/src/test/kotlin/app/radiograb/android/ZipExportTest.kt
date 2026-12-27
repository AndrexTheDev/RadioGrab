package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/** ZIP-Bau für den LAN-Server — reine JVM-Logik (java.util.zip), ohne Android. */
class ZipExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `Archiv enthaelt Tagesordner-Struktur und Inhalte`() {
        val root = temp.newFolder("RadioGrab")
        val day = File(root, "2026-12-26").apply { mkdirs() }
        File(day, "13-45 Sender - Titel.mp3").writeBytes(ByteArray(1_000) { 0x22 })
        File(day, "13-45 Sender - Titel.cue").writeText("TITLE \"x\"")
        val dest = File(temp.root, "out.zip")

        val size = ZipExport.build(ZipExport.candidates(root), root, dest)
        assertEquals(dest.length(), size)
        ZipFile(dest).use { zip ->
            val names = zip.entries().toList().map { it.name }.sorted()
            assertEquals(
                listOf(
                    "2026-12-26/13-45 Sender - Titel.cue",
                    "2026-12-26/13-45 Sender - Titel.mp3",
                ),
                names,
            )
            val mp3 = zip.getEntry("2026-12-26/13-45 Sender - Titel.mp3")
            assertEquals(1_000L, mp3.size)
        }
    }

    @Test
    fun `Kandidaten filtern auf Audio und Beidateien`() {
        val root = temp.newFolder("RadioGrab2")
        File(root, "a.mp3").writeBytes(ByteArray(4))
        File(root, "a.cue").writeText("x")
        File(root, "a.tracklist.json").writeText("{}")
        File(root, "notizen.txt").writeText("nein")
        val names = ZipExport.candidates(root).map { it.name }.sorted()
        assertEquals(listOf("a.cue", "a.mp3", "a.tracklist.json"), names)
    }

    @Test
    fun `leerer Ordner ergibt leeres Archiv`() {
        val root = temp.newFolder("RadioGrab3")
        val dest = File(temp.root, "empty.zip")
        ZipExport.build(ZipExport.candidates(root), root, dest)
        assertTrue("Archiv existiert", dest.length() > 0)
    }
}
