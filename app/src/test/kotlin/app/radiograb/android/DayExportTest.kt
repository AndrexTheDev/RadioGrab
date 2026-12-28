package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Tagesauswahl, M3U und Manifest im LAN-Server — reine Datei-Logik, kein Socket nötig. */
class DayExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun root(): File {
        val root = temp.newFolder("RadioGrab")
        val today = File(root, "2026-12-26").apply { mkdirs() }
        File(today, "20-00 Sender - Show.mp3").writeBytes(ByteArray(8))
        File(today, "21-00 Sender - Titel mit Umlaut ä.mp3").writeBytes(ByteArray(4))
        File(today, "20-00 Sender - Show.cue").writeText("TITLE \"x\"")
        File(today, "20-00 Sender - Show.tracklist.json").writeText("{}")
        File(today, "notizen.txt").writeText("kein Audio")
        val yesterday = File(root, "2026-12-25").apply { mkdirs() }
        File(yesterday, "22-00 Sender - Alt.mp3").writeBytes(ByteArray(2))
        // Kein Tag: kein Datum im Namen bzw. unmögliches Datum.
        File(root, "kaputt").apply { mkdirs() }.resolve("x.mp3").writeBytes(ByteArray(1))
        File(root, "2026-13-45").apply { mkdirs() }.resolve("y.mp3").writeBytes(ByteArray(1))
        // Leerer Tagesordner taucht nicht auf.
        File(root, "2026-12-24").mkdirs()
        // Datei direkt im Wurzelordner gehört zu keinem Tag.
        File(root, "lose.mp3").writeBytes(ByteArray(3))
        return root
    }

    @Test
    fun `Tage sind echte Kalendertage, neueste zuerst`() {
        val root = root()
        assertTrue(DayExport.isDay("2026-12-26"))
        assertFalse("unmögliches Datum", DayExport.isDay("2026-13-45"))
        assertFalse("kein Datum", DayExport.isDay("kaputt"))
        assertFalse("einstellig", DayExport.isDay("2026-2-3"))

        val days = DayExport.days(root)
        assertEquals(listOf("2026-12-26", "2026-12-25"), days.map { it.date })
        // Nur MP3/Cue/JSON, keine Notizen; Wurzeldateien zählen zu keinem Tag.
        assertEquals(4, days[0].files.size)
        assertEquals(2, days[0].mp3Count)
        assertEquals("Summe der ausgelieferten Bytes", days[0].files.sumOf { it.length() }, days[0].bytes)
        assertEquals(8L + 4L, days[0].files.filter { it.extension == "mp3" }.sumOf { it.length() })
    }

    @Test
    fun `unbekannter Tag ergibt null statt eines leeren Archivs`() {
        val root = root()
        assertEquals("2026-12-25", DayExport.day(root, "2026-12-25")?.date)
        assertNull(DayExport.day(root, "2026-01-01"))
        assertNull("kein Tag", DayExport.day(root, "kaputt"))
    }

    @Test
    fun `M3U enthaelt nur MP3s, absolute Adressen und den Code`() {
        val root = root()
        val day = DayExport.day(root, "2026-12-26")!!
        val plain = DayExport.m3u(root, day, baseUrl = "http://192.168.0.42:8080/")
        val lines = plain.trim().lines()
        assertEquals("#EXTM3U", lines.first())
        assertEquals("zwei MP3s plus Kopfzeilen", 1 + 2 * 2, lines.size)
        assertTrue("Adresse absolut: $plain", plain.contains("http://192.168.0.42:8080/2026-12-26/"))
        assertTrue("Leerzeichen kodiert", plain.contains("%20"))
        assertTrue("Umlaut kodiert", plain.contains("%C3%A4"))
        assertFalse("Cue ist kein Audio", plain.contains(".cue"))
        assertTrue("Beschriftung aus dem Dateinamen", plain.contains("#EXTINF:-1,20-00 Sender - Show"))

        val guarded = DayExport.m3u(root, day, baseUrl = "http://192.168.0.42:8080", token = "geheim")
        assertTrue("Code an jeder Adresse", guarded.lines().filter { it.startsWith("http://") }.all { it.endsWith("?t=geheim") })
    }

    @Test
    fun `Manifest zaehlt Tage, Dateien und Bytes`() {
        val root = root()
        val json = DayExport.manifest(root)
        assertTrue("Tag enthalten: $json", json.contains("\"date\":\"2026-12-26\""))
        assertTrue("Dateien je Tag", json.contains("\"files\":4"))
        assertTrue("Summe der Tage", json.contains("\"days\":2"))
        assertTrue("Gesamtdateien", json.contains("\"total\":{\"days\":2,\"files\":5"))
        // Kein Tag ohne Dateien, keine Wurzeldatei.
        assertFalse(json.contains("2026-12-24"))
        assertFalse(json.contains("lose.mp3"))
    }

    @Test
    fun `Link kodiert Segmente und kuerzt den Schraegstrich der Basis`() {
        val root = root()
        val file = File(root, "2026-12-26/21-00 Sender - Titel mit Umlaut ä.mp3")
        assertEquals(
            "http://1.2.3.4:8080/2026-12-26/21-00%20Sender%20-%20Titel%20mit%20Umlaut%20%C3%A4.mp3",
            DayExport.link(root, file, "http://1.2.3.4:8080/"),
        )
        assertTrue(DayExport.link(root, file, "http://1.2.3.4:8080", "abc").endsWith("?t=abc"))
    }
}
