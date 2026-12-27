package app.radiograb.capture

import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Tests für die Unterscheidung „Einzeltitel vs. durchgehende Sendung“ (DJ-Set, Mix-Show, Podcast).
 *
 * Zwei Ebenen werden geprüft:
 *  1. [MixDetector] als reine Logik — Signale, Gewichte, Schwellen, Gegenproben.
 *  2. Die Engine — eine erkannte Sendung darf **nicht** zerhackt werden, muss aber eine Datei mit
 *     Titelliste ergeben, und ein normaler Musiksender muss weiter jeden Titel einzeln schneiden.
 */
object MixTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")
    private val SESSION_START: Long =
        ZonedDateTime.of(2026, 12, 26, 20, 0, 0, 0, BERLIN).toInstant().toEpochMilli()

    private fun policy(
        mode: SplitMode = SplitMode.METADATA_AND_SILENCE,
        minTrackMs: Long = 0,
        maxTrackMs: Long = 6 * 60_000,
        showMinDurationMs: Long = 0,
        showMaxTrackMs: Long = 3 * 60 * 60_000,
        detectShows: Boolean = true,
    ) = SplitPolicy(
        mode = mode,
        minTrackMs = minTrackMs,
        maxTrackMs = maxTrackMs,
        showMinDurationMs = showMinDurationMs,
        showMaxTrackMs = showMaxTrackMs,
        detectShows = detectShows,
        splitAtDayBoundary = false,
        zone = BERLIN,
    )

    private class Run(
        val summary: SessionSummary,
        val factory: InMemoryTrackWriterFactory,
        val events: List<CaptureEvent>,
    ) {
        val showDetected: CaptureEvent.ShowDetected? get() = events.filterIsInstance<CaptureEvent.ShowDetected>().firstOrNull()
    }

    private fun record(
        built: Fixtures.BuiltStream,
        policy: SplitPolicy,
        metaInt: Int = 2000,
    ): Run {
        val (head, stream) = Fixtures.openIcy(built.bytes, metaInt)
        val factory = InMemoryTrackWriterFactory()
        val events = mutableListOf<CaptureEvent>()
        val engine = CaptureEngine(
            audio = stream,
            head = head,
            station = Fixtures.station(),
            writerFactory = factory,
            policy = policy,
            sessionStartEpochMs = SESSION_START,
            pcmDecoder = if (policy.mode == SplitMode.METADATA_AND_SILENCE) PayloadPcmDecoder() else null,
            events = { events += it },
        )
        return Run(engine.run(), factory, events)
    }

    private fun verdictOf(
        titles: List<Pair<String, Long>>,
        nowMs: Long,
        transitions: List<Triple<Long, Boolean, Long>> = emptyList(),
    ): ShowVerdict {
        val detector = MixDetector()
        titles.forEach { (raw, at) -> detector.onTitle(raw, StreamTitleParser.parse(raw), at) }
        transitions.forEach { (at, silence, _) -> detector.onTransition(silence, at) }
        return detector.verdict(nowMs)
    }

    fun register() {
        // ------------------------------------------------------------ Detektor

        T.test("mix: Sendungsname allein genügt für MIX") {
            val verdict = verdictOf(listOf("Essential Mix - Pete Tong" to 0L), nowMs = 1_000)
            T.eq(verdict.kind, ShowKind.MIX, "Art")
            T.check(verdict.confidence >= 0.6, "Konfidenz ${verdict.confidence}")
            T.check(verdict.signals.any { it.startsWith("show-keyword") }, "Signal: ${verdict.signals}")
        }

        T.test("mix: Podcast wird als SHOW erkannt, nicht als Mix") {
            val verdict = verdictOf(listOf("The Jazz Podcast - Episode 42" to 0L), nowMs = 1_000)
            T.eq(verdict.kind, ShowKind.SHOW, "Art")
        }

        T.test("mix: Track-Version ist kein Set ('Extended Mix')") {
            val verdict = verdictOf(listOf("Deadmau5 - Strobe (Extended Mix)" to 0L), nowMs = 1_000)
            T.eq(verdict.kind, ShowKind.SONGS, "Art")
            T.check(verdict.signals.any { it.startsWith("track-version") }, "Signal: ${verdict.signals}")
        }

        T.test("mix: 'Live at …' allein reicht nicht (Songtitel möglich)") {
            val verdict = verdictOf(listOf("The Who - Live at Leeds" to 0L), nowMs = 1_000)
            T.eq(verdict.kind, ShowKind.SONGS, "Art")
            T.check(verdict.confidence >= 0.5, "Konfidenz ${verdict.confidence}")
        }

        T.test("mix: Crossfades plus lange Titel ergeben MIX ohne Schlüsselwort") {
            val detector = MixDetector()
            detector.onTitle("Artist A - Track A", null, 0)
            detector.onTitle("Artist B - Track B", null, 8 * 60_000)
            detector.onTitle("Artist C - Track C", null, 16 * 60_000)
            detector.onTransition(silenceFound = false, atMs = 8 * 60_000)
            detector.onTransition(silenceFound = false, atMs = 16 * 60_000)
            val verdict = detector.verdict(17 * 60_000)
            T.eq(verdict.kind, ShowKind.MIX, "Art (${verdict.signals})")
            T.check(verdict.signals.contains("crossfades"), "Signal crossfades")
            T.check(verdict.signals.contains("long-tracks"), "Signal long-tracks")
        }

        T.test("mix: normaler Musiksender bleibt SONGS") {
            val detector = MixDetector()
            var t = 0L
            repeat(8) { index ->
                detector.onTitle("Artist $index - Song $index", null, t)
                if (index > 0) detector.onTransition(silenceFound = true, atMs = t)
                t += 3 * 60_000
            }
            val verdict = detector.verdict(t)
            T.eq(verdict.kind, ShowKind.SONGS, "Art")
            T.check(verdict.confidence >= 0.6, "Konfidenz ${verdict.confidence}")
            T.check(verdict.signals.any { it.startsWith("fast-title-changes") }, "Signal: ${verdict.signals}")
            T.check(verdict.signals.contains("silence-between-tracks"), "Signal: ${verdict.signals}")
        }

        T.test("mix: 20 Minuten unveränderter Titel ohne Übergänge ist eine Sendung") {
            val verdict = verdictOf(listOf("Nonstop Music" to 0L), nowMs = 21 * 60_000)
            T.eq(verdict.kind, ShowKind.MIX, "Art (${verdict.signals})")
            T.check(verdict.signals.contains("no-title-changes"), "Signal: ${verdict.signals}")
        }

        T.test("mix: Titellisten-Format wird erkannt (Zeitmarke, [03], 03.)") {
            for (raw in listOf("00:12:34 Artist - Track", "[03] Artist - Track", "03. Artist - Track", "3) Artist - Track")) {
                val verdict = verdictOf(listOf(raw to 0L), nowMs = 1_000)
                T.check(verdict.signals.contains("tracklist-format"), "'$raw': ${verdict.signals}")
            }
            // Gegenprobe: normale Titel tragen keine laufende Nummer.
            for (raw in listOf("Artist - Track", "Artist - 2001 A Space Odyssey", "Artist - Track (Live)")) {
                val verdict = verdictOf(listOf(raw to 0L), nowMs = 1_000)
                T.check(!verdict.signals.contains("tracklist-format"), "'$raw': ${verdict.signals}")
            }
        }

        T.test("mix: alte Beobachtungen fallen aus dem Fenster") {
            val detector = MixDetector()
            detector.onTitle("Essential Mix - Pete Tong", StreamTitleParser.parse("Essential Mix - Pete Tong"), 0)
            T.eq(detector.verdict(1_000).kind, ShowKind.MIX, "direkt danach")
            // 45 Minuten später, ein normaler Titel: das alte Signal zählt nicht mehr.
            detector.onTitle("Artist X - Song X", StreamTitleParser.parse("Artist X - Song X"), 45 * 60_000)
            val verdict = detector.verdict(45 * 60_000 + 1_000)
            T.eq(verdict.kind, ShowKind.SONGS, "nach Fensterwechsel (${verdict.signals})")
        }

        // ------------------------------------------------------------ Engine

        T.test("mix: DJ-Set bleibt eine Datei mit Titelliste, danach wird wieder geschnitten") {
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("Essential Mix - Pete Tong", 120),
                    Fixtures.TrackSpec("01 Artist A - Track A", 120),
                    Fixtures.TrackSpec("02 Artist B - Track B", 120),
                    Fixtures.TrackSpec("Artist C - Song C", 30, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist D - Song D", 30, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist E - Song E", 30, trailingSilentFrames = 12),
                    Fixtures.TrackSpec("Artist F - Song F", 30, trailingSilentFrames = 12),
                ),
            )
            val run = record(built, policy())

            T.check(run.showDetected != null, "ShowDetected-Ereignis vorhanden")
            T.eq(run.showDetected!!.kind, ShowKind.MIX, "Art")

            val show = run.summary.tracks.first()
            T.check(TrackFlags.has(show.flags, TrackFlags.SHOW), "Flag SHOW (${TrackFlags.describe(show.flags)})")
            T.check(show.tracklist.size >= 3, "Titelliste gefüllt (${show.tracklist.size} Einträge)")
            T.eq(show.tracklist.first().offsetMs, 0L, "erster Eintrag bei 0 ms")
            T.eq(show.tracklist[1].parsed?.artist, "01 Artist A", "zweiter Eintrag ist der nächste Titel")
            T.check(
                (show.tracklist[2].offsetMs - show.tracklist[1].offsetMs) in 3_000..4_000,
                "Zeitmarken liegen ~3,1 s auseinander (${show.tracklist.map { it.offsetMs }})",
            )
            T.check(show.durationMs >= 9_000, "Sendung enthält alle drei Mix-Titel (${show.durationMs} ms)")
            T.check(
                show.info.rawTitle!!.contains("Essential Mix"),
                "gespeicherter Titel ist der Sendungsname (${show.info.rawTitle})",
            )
            T.eq(show.info.kind, ShowKind.MIX, "TrackInfo.kind")

            // Nach dem Set: normale Titel wieder einzeln (kein SHOW-Flag).
            val after = run.summary.tracks.drop(1)
            T.check(after.isNotEmpty(), "nach der Sendung folgen Einzeltitel (${run.summary.trackCount} Dateien)")
            T.check(after.all { !TrackFlags.has(it.flags, TrackFlags.SHOW) }, "keine weiteren Sendungen")
        }

        T.test("mix: ohne Sendungserkennung wird dasselbe Material zerhackt (Gegenprobe)") {
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("Essential Mix - Pete Tong", 120),
                    Fixtures.TrackSpec("01 Artist A - Track A", 120),
                    Fixtures.TrackSpec("02 Artist B - Track B", 120),
                ),
            )
            val withDetection = record(built, policy())
            val without = record(built, policy(detectShows = false))

            T.eq(withDetection.summary.trackCount, 1, "mit Erkennung: eine Datei")
            T.check(without.summary.trackCount >= 2, "ohne Erkennung: mehrere Dateien (${without.summary.trackCount})")
            T.eq(
                without.summary.tracks.sumOf { it.frameCount },
                withDetection.summary.tracks.sumOf { it.frameCount },
                "in beiden Fällen gehen keine Frames verloren",
            )
        }

        T.test("mix: Sicherheitsgrenze showMaxTrackMs beendet auch ein Set") {
            val built = Fixtures.icyMp3Stream(
                listOf(Fixtures.TrackSpec("Essential Mix - Pete Tong", 300)),
            )
            val run = record(
                built,
                policy(showMaxTrackMs = 2_000, showMinDurationMs = 0),
            )
            T.check(run.summary.trackCount >= 2, "mehrere Dateien trotz Sendung (${run.summary.trackCount})")
            run.summary.tracks.dropLast(1).forEach { track ->
                T.check(
                    TrackFlags.has(track.flags, TrackFlags.SHOW),
                    "Teil-Datei bleibt als Sendung geflaggt (${TrackFlags.describe(track.flags)})",
                )
                T.nearLong(track.durationMs, 2_000, 120, "Sendungsgrenze")
            }
        }

        T.test("mix: Sender-Tag einer Sendung (Titel = Sendungsname, Genre DJ Mix, Art in TXXX)") {
            val info = TrackInfo(
                index = 0,
                startElapsedMs = 0,
                startEpochMs = SESSION_START,
                station = Fixtures.station(),
                rawTitle = "Essential Mix - Pete Tong",
                parsed = StreamTitleParser.parse("Essential Mix - Pete Tong"),
                openedBy = CutReason.TITLE_CHANGE,
                kind = ShowKind.MIX,
            )
            val meta = TagMapper(BERLIN).from(info, durationMs = 3_600_000)
            T.eq(meta.title, "Essential Mix - Pete Tong", "TIT2 = Sendungsname")
            T.eq(meta.artist, null, "kein erfundener Interpret")
            T.eq(meta.trackNumber, null, "keine Track-Nummer")
            T.eq(meta.genre, "DJ Mix", "Genre")
            T.eq(meta.contentKind, "mix", "TXXX:RADIOGRAB_KIND")
            T.check(meta.comment!!.contains("Recorded show"), "Kommentar nennt die Sendung (${meta.comment})")

            val tag = Id3v23Reader.read(Id3v23Writer.buildTag(meta))
            T.eq(tag!!.frames["TIT2"], "Essential Mix - Pete Tong", "TIT2 im Tag")
            T.eq(tag.frames["TCON"], "DJ Mix", "TCON im Tag")
            T.eq(tag.userText["RADIOGRAB_KIND"], "mix", "TXXX im Tag")
            T.eq(tag.frames["TPE1"], null, "kein TPE1")
        }

        T.test("mix: Podcast wird als SHOW getaggt") {
            val info = TrackInfo(
                index = 3,
                startElapsedMs = 0,
                startEpochMs = SESSION_START,
                station = Fixtures.station(),
                rawTitle = "The Jazz Podcast - Episode 42",
                parsed = StreamTitleParser.parse("The Jazz Podcast - Episode 42"),
                openedBy = CutReason.TITLE_CHANGE,
                kind = ShowKind.SHOW,
            )
            val meta = TagMapper(BERLIN).from(info, durationMs = 2_700_000)
            T.eq(meta.genre, "Spoken Word", "Genre")
            T.eq(meta.contentKind, "show", "Art")
        }
    }
}
