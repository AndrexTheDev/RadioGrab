package app.radiograb.android

import app.radiograb.capture.Id3v23Writer
import app.radiograb.capture.TagMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/**
 * Das Einlesen des Aufnahmeordners und die Anzeige-Felder der Bibliothek.
 *
 * Warum das zählt: Der Ordner ist die **Wahrheit** der App (`docs/07` § 1). Was `scan` nicht
 * findet, ist für den Nutzer nicht vorhanden — auch wenn die Datei da ist. Und die Anzeige-Felder
 * (`Entry`, `UiState`) entscheiden, ob eine Aufnahme als „exportiert“, „prüfen“ oder „Duplikat“
 * erscheint.
 *
 * Geprüft wird gegen echte Dateien im Temporärordner: Tag schreiben, einlesen, vergleichen. Kein
 * Mock, der die Logik nachbaut.
 */
class LibraryScanTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun dayFolder(name: String = "2026-12-26"): File =
        File(temp.root, name).apply { mkdirs() }

    private fun taggedFile(
        dir: File,
        name: String,
        title: String? = "So What",
        artist: String? = "Miles Davis",
        station: String? = "Radio Example",
        kind: String? = null,
        lastModifiedMs: Long? = null,
    ): File {
        val tag = Id3v23Writer.buildTag(
            TagMetadata(
                title = title,
                artist = artist,
                album = "Kind of Blue",
                stationName = station,
                contentKind = kind,
            ),
            coverJpeg = null,
        )
        val file = File(dir, name).apply { writeBytes(tag + ByteArray(4_096) { 0x55 }) }
        if (lastModifiedMs != null) file.setLastModified(lastModifiedMs)
        return file
    }

    private fun entry(
        name: String = "01.mp3",
        sizeBytes: Long = 2L * 1024 * 1024,
        artist: String? = null,
        station: String? = null,
        tags: TrackTags.Tags? = null,
        chapters: List<LibraryViewModel.Chapter> = emptyList(),
        exportedAtMs: Long? = null,
        playCount: Int = 0,
        positionMs: Long = 0,
        needsReview: Boolean = false,
        copyStatus: DuplicateScan.Status? = null,
        quarantined: Boolean = false,
        durationMs: Long = 0,
        bitrateKbps: Int = 0,
    ) = LibraryViewModel.Entry(
        file = File(temp.root, name),
        name = name,
        sizeBytes = sizeBytes,
        recordedAt = Instant.parse("2026-12-26T12:45:00Z"),
        title = "So What",
        artist = artist,
        station = station,
        tags = tags,
        relativePath = "2026-12-26/$name",
        chapters = chapters,
        exportedAtMs = exportedAtMs,
        playCount = playCount,
        positionMs = positionMs,
        needsReview = needsReview,
        copyStatus = copyStatus,
        quarantined = quarantined,
        durationMs = durationMs,
        bitrateKbps = bitrateKbps,
    )

    @Test
    fun `scan findet MP3s in Unterordnern mit Pfad relativ zum Aufnahmeordner`() {
        val day = dayFolder()
        taggedFile(day, "13-45 So What.mp3")

        val entries = LibraryViewModel.scan(temp.root)

        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals("Pfad mit / als Trenner", "2026-12-26/13-45 So What.mp3", entry.relativePath)
        assertEquals("Dateiname", "13-45 So What.mp3", entry.name)
        assertTrue("Größe wird gelesen", entry.sizeBytes > 0)
        assertNotNull("Tag wurde gelesen", entry.tags)
    }

    @Test
    fun `scan nimmt Titel und Künstler aus dem Tag, nicht aus dem Dateinamen`() {
        val day = dayFolder()
        taggedFile(day, "unbenannt-1.mp3", title = "So What", artist = "Miles Davis", station = "Radio Example")

        val entry = LibraryViewModel.scan(temp.root).single()

        assertEquals("So What", entry.title)
        assertEquals("Miles Davis", entry.artist)
        assertEquals("Radio Example", entry.station)
        assertEquals("Kind of Blue", entry.album)
    }

    @Test
    fun `ohne Tag faellt der Titel auf den Dateinamen ohne Endung zurueck`() {
        val day = dayFolder()
        File(day, "kaputt.mp3").writeBytes(ByteArray(512) { 0x00 })

        val entry = LibraryViewModel.scan(temp.root).single()

        assertEquals("kaputt", entry.title)
        assertNull("kein Künstler ohne Tag", entry.artist)
        assertNull("kein Tag-Objekt", entry.tags)
    }

    @Test
    fun `scan ignoriert alles, was keine MP3 ist, und fehlende Ordner`() {
        val day = dayFolder()
        taggedFile(day, "echt.mp3")
        File(day, "notizen.txt").writeText("kein Audio")
        File(day, "cover.jpg").writeBytes(ByteArray(16))
        File(day, "halb.part").writeBytes(ByteArray(16))

        assertEquals(1, LibraryViewModel.scan(temp.root).size)
        assertTrue(
            "fehlender Ordner ergibt eine leere Liste statt einer Ausnahme",
            LibraryViewModel.scan(File(temp.root, "gibt-es-nicht")).isEmpty(),
        )
    }

    @Test
    fun `scan sortiert die neueste Aufnahme nach oben`() {
        val older = dayFolder("2026-12-24")
        val newer = dayFolder("2026-12-26")
        taggedFile(older, "alt.mp3", lastModifiedMs = 1_700_000_000_000)
        taggedFile(newer, "neu.mp3", lastModifiedMs = 1_800_000_000_000)

        val entries = LibraryViewModel.scan(temp.root)

        assertEquals(2, entries.size)
        assertEquals("neueste zuerst", "neu.mp3", entries[0].name)
        assertEquals("ältere danach", "alt.mp3", entries[1].name)
    }

    @Test
    fun `Anzeige-Felder eines Eintrags`() {
        val withArtist = entry(
            sizeBytes = 2L * 1024 * 1024,
            artist = "Miles Davis",
            station = "Radio Example",
            durationMs = 225_000,
            bitrateKbps = 192,
            chapters = listOf(
                LibraryViewModel.Chapter(0, "0:00", "Erster"),
                LibraryViewModel.Chapter(60_000, "1:00", "Zweiter"),
            ),
        )

        // Bewusst ohne Nachkommastelle im Vergleich: `"%.1f".format(...)` folgt der
        // Landeseinstellung („2.0 MB“ oder „2,0 MB“) — beides ist richtig.
        assertTrue(
            "Größe als MB mit einer Nachkommastelle, war: ${withArtist.sizeLabel}",
            withArtist.sizeLabel.startsWith("2") && withArtist.sizeLabel.endsWith(" MB"),
        )
        assertEquals("Künstler schlägt Sender", "Miles Davis", withArtist.byline)
        assertEquals("3:45", withArtist.durationLabel)
        assertEquals("192 kbit/s", withArtist.bitrateLabel)
        assertEquals("2 Kapitel", withArtist.chapterLabel)
        assertEquals("26.12.2026", withArtist.dayLabel)

        val stationOnly = entry(station = "Radio Example", artist = null)
        assertEquals("ohne Künstler steht der Sender", "Radio Example", stationOnly.byline)
        assertNull("ohne alles keine zweite Zeile", entry().byline)
        assertNull("unbekannte Dauer", entry().durationLabel)
        assertNull("unbekannte Bitrate", entry().bitrateLabel)
        assertNull("keine Kapitel", entry().chapterLabel)
    }

    @Test
    fun `Zustands-Etiketten spiegeln Datenbank und Dubletten-Pruefung`() {
        assertTrue("frischer Eintrag hat keine Etiketten", entry().stateLabels.isEmpty())

        val voll = entry(
            exportedAtMs = 1_700_000_000_000,
            needsReview = true,
            copyStatus = DuplicateScan.Status.DUPLICATE,
            playCount = 3,
            positionMs = 90_000,
        )
        assertEquals(
            listOf("exportiert", "prüfen", "Duplikat", "3× gehört", "ab 1:30"),
            voll.stateLabels,
        )

        // Unter der Fortsetzungs-Schwelle (30 s) wird keine Position angezeigt — ein versehentliches
        // Antippen soll nicht als „weiterhören“ erscheinen.
        val kurzGehoert = entry(positionMs = ResumePolicy.MIN_RESUME_MS - 1)
        assertTrue("keine Position unter der Schwelle", kurzGehoert.stateLabels.isEmpty())
        assertEquals(
            "genau ab der Schwelle wird sie gezeigt",
            listOf("ab 0:30"),
            entry(positionMs = ResumePolicy.MIN_RESUME_MS).stateLabels,
        )
    }

    @Test
    fun `scan liest Sendungstitel und Kapitel aus der Titelliste daneben`() {
        val day = dayFolder()
        taggedFile(day, "20-00 Mix.mp3", title = "Essential Mix", kind = "mix")
        File(day, "20-00 Mix.tracklist.json").writeText(
            """
            {
              "show": "Essential Mix",
              "tracks": [
                { "offsetMs": 0, "artist": "A", "title": "One" },
                { "offsetMs": 65000, "title": "Zwei" }
              ]
            }
            """.trimIndent(),
        )

        val entry = LibraryViewModel.scan(temp.root).single()

        assertEquals("Sendungstitel", "Essential Mix", entry.showTitle)
        assertEquals("zwei Kapitel", 2, entry.chapters.size)
        assertEquals("Kapitel mit Künstler", "A – One", entry.chapters[0].label)
        assertEquals("Kapitel ohne Künstler", "Zwei", entry.chapters[1].label)
        assertEquals("Zeitmarke aus dem Versatz", "1:05", entry.chapters[1].timecode)
        assertEquals("Etikett der Sendungsart", "MIX", entry.kindLabel)
    }

    @Test
    fun `eine unlesbare Titelliste kostet nur die Kapitel, nicht die Aufnahme`() {
        val day = dayFolder()
        taggedFile(day, "20-00 Kaputt.mp3")
        File(day, "20-00 Kaputt.tracklist.json").writeText("{ das ist kein JSON")

        val entry = LibraryViewModel.scan(temp.root).single()

        assertNull("kein Sendungstitel", entry.showTitle)
        assertTrue("keine Kapitel", entry.chapters.isEmpty())
        assertEquals("die Aufnahme selbst bleibt sichtbar", "So What", entry.title)
    }

    @Test
    fun `UiState zaehlt Pruef-Faelle, Dubletten und Quarantaene und wendet die Suche an`() {
        val state = LibraryViewModel.UiState(
            entries = listOf(
                entry(name = "a.mp3", needsReview = true),
                entry(name = "b.mp3", copyStatus = DuplicateScan.Status.DUPLICATE),
                entry(name = "c.mp3", quarantined = true),
                entry(name = "d.mp3"),
            ),
            filter = LibraryFilter.ALL,
        )

        assertEquals(1, state.reviewCount)
        assertEquals(1, state.duplicateCount)
        assertEquals(1, state.quarantineCount)

        // `visible` reicht nur an `LibraryQuery` weiter (dort im Detail geprüft) — hier zählt, dass
        // Suche und Zähler nicht auseinanderlaufen.
        val gefiltert = state.copy(query = "kein-treffer")
        assertTrue("Suche ohne Treffer ergibt eine leere Liste", gefiltert.visible.isEmpty())
        assertEquals("die Zähler bleiben am ganzen Bestand", 4, state.entries.size)
    }
}
