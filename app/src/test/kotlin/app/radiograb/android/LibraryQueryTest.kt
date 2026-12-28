package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** Suche und Sortierung der Bibliothek — reine Logik, ohne Dateisystem. */
class LibraryQueryTest {

    private fun entry(
        name: String,
        title: String,
        artist: String? = null,
        station: String? = null,
        showTitle: String? = null,
        sizeBytes: Long = 1_000,
        played: Int = 0,
        secondsAgo: Long = 0,
        genre: String? = null,
        album: String? = null,
    ) = LibraryViewModel.Entry(
        file = File("/tmp/RadioGrab/2026-12-26/$name"),
        name = name,
        sizeBytes = sizeBytes,
        recordedAt = Instant.ofEpochSecond(1_800_000_000 - secondsAgo),
        title = title,
        artist = artist,
        station = station,
        relativePath = "2026-12-26/$name",
        showTitle = showTitle,
        playCount = played,
        album = album,
        tags = if (genre == null) null else TrackTags.Tags(genre = genre),
    )

    private val jazz = entry("a.mp3", "So What", artist = "Miles Davis", secondsAgo = 300)
    private val show = entry(
        "b.mp3",
        "Late Night Mix",
        station = "Radio Beispiel",
        showTitle = "Late Night",
        sizeBytes = 50_000,
        played = 7,
        secondsAgo = 100,
    )
    private val quiet = entry("c.mp3", "Nachtstunde", station = "DLF Kultur", secondsAgo = 0)
    private val all = listOf(jazz, show, quiet)

    @Test
    fun `leere Suche zeigt alles`() {
        assertEquals(all, LibraryQuery.filter(all, "   "))
    }

    @Test
    fun `Suchbegriff findet Titel und Kuenstler`() {
        assertEquals(listOf(jazz), LibraryQuery.filter(all, "miles"))
        assertEquals(listOf(quiet), LibraryQuery.filter(all, "nachtstunde"))
    }

    @Test
    fun `mehrere Woerter muessen alle passen`() {
        assertEquals(listOf(show), LibraryQuery.filter(all, "radio late"))
        assertEquals(emptyList<LibraryViewModel.Entry>(), LibraryQuery.filter(all, "radio miles"))
    }

    @Test
    fun `Dateiname und Sendungstitel zaehlen mit`() {
        assertEquals(listOf(jazz), LibraryQuery.filter(all, "a.mp3"))
        assertEquals(listOf(show), LibraryQuery.filter(all, "late night mix"))
    }

    @Test
    fun `Sortierung neueste und aelteste`() {
        assertEquals(listOf(quiet, show, jazz), LibraryQuery.apply(all, "", LibrarySort.NEWEST))
        assertEquals(listOf(jazz, show, quiet), LibraryQuery.apply(all, "", LibrarySort.OLDEST))
    }

    @Test
    fun `Sortierung nach Wiedergaben und Groesse`() {
        assertEquals(show, LibraryQuery.apply(all, "", LibrarySort.PLAYED).first())
        assertEquals(show, LibraryQuery.apply(all, "", LibrarySort.SIZE).first())
    }

    @Test
    fun `Filter prüfen und Dubletten`() {
        val needsReview = quiet.copy(needsReview = true)
        val duplicate = show.copy(copyStatus = DuplicateScan.Status.DUPLICATE)
        val list = listOf(jazz, duplicate, needsReview)
        assertEquals(
            listOf(needsReview),
            LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.REVIEW),
        )
        assertEquals(
            listOf(duplicate),
            LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.DUPLICATES),
        )
        assertEquals(3, LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.ALL).size)
    }

    @Test
    fun `Gruppen nach Kuenstler, Album und Sender`() {
        val art = entry("a.mp3", "So What", artist = "Miles Davis")
        val art2 = entry("b.mp3", "Blue in Green", artist = "Miles Davis")
        val noArtist = entry("c.mp3", "Nachtstunde", artist = null, station = "DLF Kultur")
        val list = listOf(art, art2, noArtist)

        val byArtist = LibraryQuery.groups(list, LibraryGroup.ARTIST)
        assertEquals(LibraryGroupRow("Miles Davis", 2), byArtist.first())
        assertEquals(2, byArtist.size)

        val byAlbum = LibraryQuery.groups(list, LibraryGroup.ALBUM)
        assertEquals(listOf(LibraryGroupRow("Ohne Album", 3)), byAlbum)

        val byStation = LibraryQuery.groups(list, LibraryGroup.STATION)
        assertEquals(3, byStation.sumOf { it.count })
        assertTrue(LibraryQuery.groups(list, LibraryGroup.NONE).isEmpty())
    }

    @Test
    fun `Tagesansicht gruppiert chronologisch`() {
        val day1 = entry("a.mp3", "So What", secondsAgo = 90_000)
        val day2 = entry("b.mp3", "Blue in Green", secondsAgo = 0)
        val rows = LibraryQuery.groups(listOf(day1, day2), LibraryGroup.DAY)
        assertEquals(2, rows.size)
        // Neuester Tag zuerst.
        assertNotEquals(rows[0].label, rows[1].label)
        assertTrue(
            "Tagesformat",
            Regex("""\d{2}\.\d{2}\.\d{4}""").matches(rows[0].label),
        )

        // Der Tag ist auch ein Suchbegriff — sonst würde „12 anzeigen“ nichts finden.
        assertEquals(1, LibraryQuery.filter(listOf(day1, day2), rows[0].label).size)
    }

    @Test
    fun `Genre-Achse kommt aus dem Tag und ist selbst Suchbegriff`() {
        val jazz = entry("a.mp3", "So What", artist = "Miles Davis", genre = "Jazz")
        val mix = entry("b.mp3", "Late Night Mix", station = "Radio Beispiel", genre = "DJ Mix")
        val bare = entry("c.mp3", "Nachtstunde", station = "DLF Kultur")
        val list = listOf(jazz, mix, bare)

        val rows = LibraryQuery.groups(list, LibraryGroup.GENRE)
        assertTrue(rows.contains(LibraryGroupRow("Jazz", 1)))
        assertTrue(rows.contains(LibraryGroupRow("DJ Mix", 1)))
        assertEquals(LibraryGroupRow("Ohne Genre", 1), rows.last())

        // Antippen setzt die Beschriftung als Suche — jede Gruppe muss ihre Aufnahmen finden,
        // auch „Ohne Genre“ (sonst führt die Ansicht in eine leere Liste).
        for (row in rows) {
            assertEquals(
                "Gruppe ${row.label} findet nicht ${row.count} Aufnahme(n)",
                row.count,
                LibraryQuery.filter(list, row.label).size,
            )
        }
    }

    @Test
    fun `Quarantaene ist ein eigenes Fach und nicht im Bestand`() {
        val normal = entry("a.mp3", "So What", artist = "Miles Davis")
        val broken = entry("b.mp3", "Kaputt", station = "DLF").copy(quarantined = true)
        val list = listOf(normal, broken)

        assertEquals(1, LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.ALL).size)
        assertEquals(listOf("b.mp3"), LibraryQuery
            .apply(list, "", LibrarySort.NEWEST, LibraryFilter.QUARANTINE)
            .map { it.name })
        // Auch in den anderen Fächern taucht eine Quarantäne-Datei nicht auf.
        assertEquals(0, LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.REVIEW).size)
        assertEquals(0, LibraryQuery.apply(list, "", LibrarySort.NEWEST, LibraryFilter.DUPLICATES).size)
    }

    @Test
    fun `Gruppe als Suche findet alle Aufnahmen der Gruppe`() {
        val art = entry("a.mp3", "So What", artist = "Miles Davis")
        val art2 = entry("b.mp3", "Blue in Green", artist = "Miles Davis")
        val other = entry("c.mp3", "Nachtstunde", station = "DLF Kultur")
        val hits = LibraryQuery.filter(listOf(art, art2, other), "Miles Davis")
        assertEquals(2, hits.size)
    }

    @Test
    fun `Sortierung bleibt innerhalb der Suche`() {
        val hits = LibraryQuery.apply(all, "radio", LibrarySort.NEWEST)
        assertEquals(listOf(show), hits)
    }
}
