package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** Dubletten-Erkennung in der Bibliothek — baut auf der Kern-Regel `Dedup` auf. */
class DuplicateScanTest {

    private fun entry(
        name: String,
        title: String,
        artist: String? = "Miles Davis",
        station: String? = "Radio Beispiel",
        sizeBytes: Long = 5_000_000,
        bitrateKbps: Int = 128,
        recordedAt: Instant = Instant.ofEpochSecond(1_800_000_000),
    ) = LibraryViewModel.Entry(
        file = File("/tmp/RadioGrab/2026-12-26/$name"),
        name = name,
        sizeBytes = sizeBytes,
        recordedAt = recordedAt,
        title = title,
        artist = artist,
        station = station,
        relativePath = "2026-12-26/$name",
        bitrateKbps = bitrateKbps,
        durationMs = if (bitrateKbps > 0) sizeBytes * 8 / bitrateKbps else 0,
    )

    @Test
    fun `gleicher Titel bei hoeherer Bitrate gewinnt die bessere Kopie`() {
        val lower = entry("a.mp3", "So What", bitrateKbps = 128)
        val higher = entry("b.mp3", "So What", bitrateKbps = 192, sizeBytes = 7_500_000)
        val result = DuplicateScan.scan(listOf(lower, higher))
        assertEquals(1, result.groupCount)
        assertEquals(DuplicateScan.Status.DUPLICATE, result.statusOf(lower.relativePath))
        assertEquals(DuplicateScan.Status.KEEPER, result.statusOf(higher.relativePath))
    }

    @Test
    fun `Versionszusatz zaehlt nicht als anderer Titel`() {
        val a = entry("a.mp3", "So What", bitrateKbps = 128)
        val b = entry("b.mp3", "So What (Remastered)", bitrateKbps = 160, sizeBytes = 6_250_000)
        val result = DuplicateScan.scan(listOf(a, b))
        assertEquals(1, result.groupCount)
        assertEquals(1, result.duplicateCount)
    }

    @Test
    fun `abgebrochene Kopie verliert immer`() {
        val broken = entry("a.mp3", "So What", bitrateKbps = 320, sizeBytes = 8_000)
        val complete = entry("b.mp3", "So What", bitrateKbps = 128, sizeBytes = 5_000_000)
        val result = DuplicateScan.scan(listOf(broken, complete))
        assertEquals(DuplicateScan.Status.DUPLICATE, result.statusOf(broken.relativePath))
        assertEquals(DuplicateScan.Status.KEEPER, result.statusOf(complete.relativePath))
    }

    @Test
    fun `unterschiedliche Titel sind keine Dubletten`() {
        val result = DuplicateScan.scan(
            listOf(entry("a.mp3", "So What"), entry("b.mp3", "Blue in Green")),
        )
        assertEquals(0, result.groupCount)
        assertNull(result.statusOf("2026-12-26/a.mp3"))
    }

    @Test
    fun `Titel gleich Sendername wird nicht gruppiert`() {
        val a = entry("a.mp3", "Radio Beispiel")
        val b = entry("b.mp3", "Radio Beispiel")
        val result = DuplicateScan.scan(listOf(a, b))
        assertTrue("kein Schlüssel", result.statuses.isEmpty())
    }

    @Test
    fun `gleicher Titel mehrerer Tage bleibt Dublette`() {
        val day1 = entry("a.mp3", "So What", bitrateKbps = 128)
        val day2 = entry(
            "b.mp3",
            "So What",
            bitrateKbps = 128,
            recordedAt = Instant.ofEpochSecond(1_800_100_000),
        )
        val result = DuplicateScan.scan(listOf(day1, day2))
        assertEquals(1, result.groupCount)
        // Bei Gleichstand gewinnt die ältere Aufnahme (Regel aus `Dedup`).
        assertEquals(DuplicateScan.Status.KEEPER, result.statusOf(day1.relativePath))
    }
}
