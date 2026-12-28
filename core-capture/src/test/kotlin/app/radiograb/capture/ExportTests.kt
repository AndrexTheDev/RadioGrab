package app.radiograb.capture

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

/** Tests für Cue-Sheet und Tracklist-JSON einer Sendung. */
object ExportTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")
    private val SESSION_START: Long =
        ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, BERLIN).toInstant().toEpochMilli()

    private fun showInfo(
        raw: String = "Essential Mix - Pete Tong",
        index: Int = 0,
        kind: ShowKind = ShowKind.MIX,
    ) = TrackInfo(
        index = index,
        startElapsedMs = 0,
        startEpochMs = SESSION_START,
        station = Fixtures.station("Radio Example"),
        rawTitle = raw,
        parsed = StreamTitleParser.parse(raw),
        openedBy = CutReason.SESSION_START,
        kind = kind,
    )

    private fun entries() = listOf(
        TracklistEntry(0, "Intro - Start", StreamTitleParser.parse("Intro - Start")),
        TracklistEntry(10_501, "Four Tet - Baby", StreamTitleParser.parse("Four Tet - Baby")),
        TracklistEntry(182_850, "\"Weird\" Artist - Track", StreamTitleParser.parse("\"Weird\" Artist - Track")),
    )

    fun register() {
        T.test("export: Cue-Zeitmarken sind MM:SS:FF (75 Frames/s)") {
            T.eq(CueSheetWriter.timecode(0), "00:00:00", "Null")
            T.eq(CueSheetWriter.timecode(999), "00:00:74", "knapp eine Sekunde")
            T.eq(CueSheetWriter.timecode(10_501), "00:10:37", "10,501 s")
            T.eq(CueSheetWriter.timecode(182_850), "03:02:63", "3:02,85 min")
            T.eq(CueSheetWriter.timecode(3_600_000), "60:00:00", "eine Stunde")
            T.eq(CueSheetWriter.timecode(-5), "00:00:00", "negativ wird geklemmt")
        }

        T.test("export: Cue-Sheet enthält Kopf, Titel und alle Indizes") {
            val cue = CueSheetWriter.build(showInfo(), entries(), "20-00 Radio Example - Essential Mix.mp3", BERLIN)

            T.check(cue.contains("REM GENRE \"DJ Mix\""), "Genre")
            T.check(cue.contains("REM DATE 2026-12-26"), "Datum in lokaler Zeit")
            T.check(cue.contains("REM COMMENT \"Recorded from Radio Example with RadioGrab\""), "Kommentar")
            T.check(cue.contains("PERFORMER \"Pete Tong\""), "DJ als PERFORMER")
            T.check(cue.contains("TITLE \"Essential Mix - Pete Tong\""), "Sendungsname als TITLE")
            T.check(cue.contains("FILE \"20-00 Radio Example - Essential Mix.mp3\" MP3"), "FILE-Zeile")

            T.check(cue.contains("  TRACK 01 AUDIO"), "erster Track")
            T.check(cue.contains("  TRACK 03 AUDIO"), "dritter Track")
            T.check(cue.contains("    INDEX 01 00:00:00"), "Index 1")
            T.check(cue.contains("    INDEX 01 00:10:37"), "Index 2")
            T.check(cue.contains("    INDEX 01 03:02:63"), "Index 3")
            T.check(cue.contains("    TITLE \"Baby\""), "Titel des zweiten Eintrags")
            T.check(cue.contains("    PERFORMER \"Four Tet\""), "Interpret des zweiten Eintrags")
        }

        T.test("export: Cue-Sheet entschärft Anführungszeichen") {
            val cue = CueSheetWriter.build(showInfo(), entries(), "x.mp3", BERLIN)
            T.check(
                cue.contains("PERFORMER \"'Weird' Artist\""),
                "Anführungszeichen ersetzt: ${cue.lines().firstOrNull { it.contains("Weird") }}",
            )
            T.check(!cue.contains("\"\""), "kein doppeltes Quote im Sheet")
            T.check(cue.lines().none { it.startsWith("\"") }, "keine Zeile beginnt mit Quote")
        }

        T.test("export: Cue-Sheet für Wortsendung nutzt Spoken Word und den Sender als PERFORMER") {
            val info = showInfo(raw = "The Jazz Podcast", kind = ShowKind.SHOW)
            val cue = CueSheetWriter.build(info, listOf(TracklistEntry(0, "The Jazz Podcast", StreamTitleParser.parse("The Jazz Podcast"))), "p.mp3", BERLIN)
            T.check(cue.contains("REM GENRE \"Spoken Word\""), "Genre")
            T.check(cue.contains("PERFORMER \"Radio Example\""), "Sender als PERFORMER (kein erfundener DJ)")
        }

        T.test("export: Tracklist-JSON ist vollständig und korrekt escapt") {
            val json = TracklistJson.build(showInfo(), durationMs = 182_850, tracklist = entries(), zone = BERLIN)
            T.check(json.startsWith("{"), "JSON-Objekt")
            T.check(json.contains("\"station\": \"Radio Example\""), "Sender")
            T.check(json.contains("\"kind\": \"mix\""), "Art")
            T.check(json.contains("\"show\": \"Essential Mix - Pete Tong\""), "Sendungsname")
            T.check(json.contains("\"startedAt\": \"2026-12-26T20:00:00+01:00\""), "Startzeit mit Offset")
            T.check(json.contains("\"durationMs\": 182850"), "Dauer")
            T.eq(Regex("\"offsetMs\"").findAll(json).count(), 3, "drei Einträge")
            T.check(json.contains("\"timecode\": \"00:10:37\""), "Zeitmarke")
            T.check(json.contains("\\\"Weird\\\" Artist"), "Anführungszeichen escapt: $json")
        }

        T.test("export: Dateinamen werden korrekt abgeleitet") {
            val audio = File("/tmp/2026-12-26/20-00 Radio Example - Essential Mix - Pete Tong.mp3")
            T.eq(CueSheetWriter.cueFileFor(audio).name, "20-00 Radio Example - Essential Mix - Pete Tong.cue", "Cue-Name")
        }

        T.test("export: Engine schreibt Cue-Sheet und JSON neben die Mix-Datei") {
            val dir = Files.createTempDirectory("radiograb-export").toFile()
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("Essential Mix - Pete Tong", 120),
                    Fixtures.TrackSpec("01 Four Tet - Baby", 120),
                    Fixtures.TrackSpec("02 Floating Points - Kuiper", 120),
                    Fixtures.TrackSpec("Artist C - Song C", 40, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist D - Song D", 40, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist E - Song E", 40, trailingSilentFrames = 12),
                ),
            )
            val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
            val naming = TrackNaming(zone = BERLIN)
            val summary = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station("Radio Example"),
                writerFactory = FileTrackWriterFactory(dir, naming),
                policy = SplitPolicy(
                    mode = SplitMode.METADATA_AND_SILENCE,
                    minTrackMs = 0,
                    showMinDurationMs = 0,
                    splitAtDayBoundary = false,
                    zone = BERLIN,
                ),
                sessionStartEpochMs = SESSION_START,
                pcmDecoder = PayloadPcmDecoder(),
            ).run()

            val show = summary.tracks.first()
            T.check(TrackFlags.has(show.flags, TrackFlags.SHOW), "Sendung erkannt")
            val audio = File(dir, requireNotNull(show.fileName))
            T.check(audio.exists(), "Mix-Datei existiert")

            val cue = CueSheetWriter.cueFileFor(audio)
            T.check(cue.exists(), "Cue-Sheet existiert (${cue.name})")
            val cueText = cue.readText(Charsets.ISO_8859_1)
            T.check(cueText.contains("TITLE \"Essential Mix - Pete Tong\""), "Sendungsname im Cue")
            val indexes = cueText.lines().count { it.trim().startsWith("INDEX 01") }
            // Der erste Eintrag ist die Sendung selbst (steht schon als TITLE) → kein Kapitel.
            T.eq(indexes, show.tracklist.size - 1, "ein INDEX je Zeitmarke (ohne Sendungs-Selbsteintrag)")
            T.check(indexes >= 3, "mindestens drei Kapitel ($indexes)")
            T.check(!cueText.contains("TITLE \"Pete Tong\"\r\n    PERFORMER \"Essential Mix\""), "Sendung nicht als Kapitel 1")

            val json = File(cue.parentFile, cue.name.removeSuffix(".cue") + ".tracklist.json")
            T.check(json.exists(), "JSON existiert (${json.name})")
            val jsonText = json.readText()
            T.check(jsonText.contains("\"kind\": \"mix\""), "JSON nennt die Art")
            T.eq(
                Regex("\"offsetMs\"").findAll(jsonText).count(),
                show.tracklist.size - 1,
                "JSON-Einträge = Zeitmarken (ohne Selbsteintrag)",
            )

            // Einzeldateien bekommen keine Titelliste.
            val single = summary.tracks.drop(1).first()
            val singleAudio = File(dir, requireNotNull(single.fileName))
            T.check(!CueSheetWriter.cueFileFor(singleAudio).exists(), "kein Cue-Sheet für Einzeltitel")
        }

        T.test("export: Titelliste endet an der Dateigrenze (kein Eintrag hinter dem Ende)") {
            val dir = Files.createTempDirectory("radiograb-export2").toFile()
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("Essential Mix - Pete Tong", 120),
                    Fixtures.TrackSpec("01 Artist A - Track A", 120),
                    Fixtures.TrackSpec("Artist B - Song B", 40, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist C - Song C", 40, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist D - Song D", 40, trailingSilentFrames = 12),
                ),
            )
            val (head, stream) = Fixtures.openIcy(built.bytes, 2_000)
            val summary = CaptureEngine(
                audio = stream,
                head = head,
                station = Fixtures.station(),
                writerFactory = FileTrackWriterFactory(dir, TrackNaming(zone = BERLIN)),
                policy = SplitPolicy(
                    mode = SplitMode.METADATA_AND_SILENCE,
                    minTrackMs = 0,
                    showMinDurationMs = 0,
                    splitAtDayBoundary = false,
                    zone = BERLIN,
                ),
                sessionStartEpochMs = SESSION_START,
                pcmDecoder = PayloadPcmDecoder(),
            ).run()

            val show = summary.tracks.first()
            T.check(TrackFlags.has(show.flags, TrackFlags.SHOW), "Sendung erkannt")
            show.tracklist.forEach { entry ->
                T.check(
                    entry.offsetMs < show.durationMs,
                    "Zeitmarke ${entry.offsetMs} ms liegt in der Datei (${show.durationMs} ms)",
                )
            }
        }
        T.test("export: der Sendungs-Selbsteintrag wird nicht zum Kapitel") {
            val info = showInfo()
            val withSelf = listOf(
                TracklistEntry(0, "Essential Mix - Pete Tong", StreamTitleParser.parse("Essential Mix - Pete Tong")),
                TracklistEntry(30_000, "Four Tet - Baby", StreamTitleParser.parse("Four Tet - Baby")),
            )
            val cue = CueSheetWriter.build(info, withSelf, "x.mp3", BERLIN)
            T.eq(cue.lines().count { it.trim().startsWith("INDEX 01") }, 1, "nur ein Kapitel")
            T.check(cue.contains("    TITLE \"Baby\""), "zweiter Eintrag ist Kapitel 1")
            T.check(!cue.contains("PERFORMER \"Essential Mix\""), "Sendung nicht als Interpret")

            val json = TracklistJson.build(info, 60_000, withSelf, BERLIN)
            T.eq(Regex("\"offsetMs\"").findAll(json).count(), 1, "JSON ebenfalls gefiltert")
        }
        T.test("export: icy-genre landet als TCON im Einzeltitel, nicht in der Sendung") {
            val single = showInfo(kind = ShowKind.SONGS).copy(stationGenre = "Jazz")
            val singleMeta = TagMapper(BERLIN).from(single, 200_000)
            T.eq(singleMeta.genre, "Jazz", "Einzeltitel erbt das Sender-Genre")
            val tag = Id3v23Writer.buildTag(singleMeta, null, 4_096)
            T.eq(Id3v23Reader.read(tag)!!.frames["TCON"], "Jazz", "TCON im Tag")

            // Sendung: „Spoken Word“/„DJ Mix“ beschreibt die Art der Datei, nicht den Sender.
            val show = showInfo(kind = ShowKind.MIX).copy(stationGenre = "Jazz")
            T.eq(TagMapper(BERLIN).from(show, 3_600_000).genre, "DJ Mix", "Sendung behaelt ihren Namen")

            // Ohne icy-genre bleibt TCON leer — kein erfundenes Genre.
            val bare = showInfo(kind = ShowKind.SONGS)
            T.eq(TagMapper(BERLIN).from(bare, 200_000).genre, null, "ohne Header kein Genre")

            // Ein ausdruecklich uebergebenes Genre schlaegt den Header (Stations-API, Tests).
            T.eq(
                TagMapper(BERLIN).from(bare.copy(stationGenre = "Jazz"), 200_000, genre = "House").genre,
                "House",
                "Aufrufer gewinnt",
            )
        }
        T.test("export: TXXX:TRACKLIST_COUNT zaehlt die Kapitel") {
            val info = showInfo()
            val meta = TagMapper(BERLIN).from(info, 120_000, tracklistCount = 2)
            T.eq(meta.tracklistCount, 2, "Kapitelzahl fuer den Writer")
            val tag = Id3v23Writer.buildTag(meta, null, 4_096)
            val parsed = Id3v23Reader.read(tag)!!
            T.eq(parsed.userText["RADIOGRAB_TRACKLIST_COUNT"], "2", "TXXX im Tag")
            T.eq(parsed.userText["RADIOGRAB_KIND"], "mix", "Art weiterhin gesetzt")

            // Einzeltitel: kein Zaehler, auch wenn einer uebergeben wird.
            val single = info.copy(kind = ShowKind.SONGS)
            val singleMeta = TagMapper(BERLIN).from(single, 200_000, tracklistCount = 2)
            T.eq(singleMeta.tracklistCount, 0, "Einzeltitel bekommt keinen Zaehler")
        }
    }
}
