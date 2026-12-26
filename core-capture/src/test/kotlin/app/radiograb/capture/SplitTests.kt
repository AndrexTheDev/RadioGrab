package app.radiograb.capture

import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * End-to-End-Tests der Capture-Engine gegen deterministische ICY-Fixtures.
 * Das ist der eigentliche M0-Nachweis: aus einem Bytestrom entstehen korrekte Dateien.
 */
object SplitTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")

    /** 2026-12-26 13:45 Ortszeit Berlin — feste Zeitbasis für reproduzierbare Namen. */
    private val SESSION_START: Long =
        ZonedDateTime.of(2026, 12, 26, 13, 45, 0, 0, BERLIN).toInstant().toEpochMilli()

    private const val FRAME_MS = 26.122448

    class Run(
        val summary: SessionSummary,
        val factory: InMemoryTrackWriterFactory,
        val built: Fixtures.BuiltStream,
    )

    private fun run(
        built: Fixtures.BuiltStream,
        policy: SplitPolicy,
        decoder: PcmDecoder? = null,
        metaInt: Int = 2000,
        sessionStart: Long = SESSION_START,
        streamWrapper: ((java.io.InputStream) -> java.io.InputStream)? = null,
    ): Run {
        val (head, stream) = Fixtures.openIcy(built.bytes, metaInt)
        val factory = InMemoryTrackWriterFactory()
        val input = streamWrapper?.invoke(stream) ?: stream
        val engine = CaptureEngine(
            audio = input,
            head = head,
            station = Fixtures.station(),
            writerFactory = factory,
            policy = policy,
            sessionStartEpochMs = sessionStart,
            pcmDecoder = decoder,
        )
        return Run(engine.run(), factory, built)
    }

    private fun basePolicy(
        mode: SplitMode,
        maxTrackMs: Long = 6 * 60_000,
        fixedIntervalMs: Long = 15 * 60_000,
        splitAtDayBoundary: Boolean = true,
        minTrackMs: Long = 45_000,
    ) = SplitPolicy(
        mode = mode,
        minTrackMs = minTrackMs,
        maxTrackMs = maxTrackMs,
        fixedIntervalMs = fixedIntervalMs,
        splitAtDayBoundary = splitAtDayBoundary,
        zone = BERLIN,
    )

    private fun titles(run: Run) = run.summary.tracks.map { it.info.parsed?.title ?: it.info.rawTitle }

    private fun allFrames(run: Run): ByteArray =
        Fixtures.concatenate(run.factory.tracks.flatMap { it.frames })

    fun register() {
        T.test("split: drei Titel aus einem Strom, Frames gehen nicht verloren") {
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("A - One", 25),
                    Fixtures.TrackSpec("B - Two", 25),
                    Fixtures.TrackSpec("C - Three", 25),
                ),
            )
            val result = run(built, basePolicy(SplitMode.METADATA))

            T.eq(result.summary.trackCount, 3, "Anzahl Tracks")
            T.eq(titles(result), listOf("One", "Two", "Three"), "Titel in Reihenfolge")
            T.eq(result.summary.tracks.sumOf { it.frameCount }, built.frameCount, "Frame-Summe")
            T.bytesEq(allFrames(result), built.audioBytes, "alle Audio-Bytes in richtiger Reihenfolge")
            T.check(result.factory.tracks.none { it.aborted }, "keine verworfene Datei")
        }

        T.test("split: jeder Track beginnt mit einem vollständigen Frame") {
            val built = Fixtures.icyMp3Stream(
                listOf(Fixtures.TrackSpec("A - One", 20), Fixtures.TrackSpec("B - Two", 20)),
            )
            val result = run(built, basePolicy(SplitMode.METADATA))
            result.factory.tracks.forEachIndexed { index, track ->
                val first = track.frames.first()
                T.check(
                    Mp3FrameHeader.parse(first) != null,
                    "Track $index beginnt mit gültigem MP3-Header",
                )
                T.eq(first.size, 417, "Track $index: vollständige Frame-Länge")
            }
        }

        T.test("split: Stille-Verfeinerung schneidet in die Stille statt danach") {
            val built = Fixtures.icyMp3Stream(
                listOf(
                    Fixtures.TrackSpec("A - One", 25, trailingSilentFrames = 8),
                    Fixtures.TrackSpec("B - Two", 120),
                ),
            )
            val silentFirstFrame = 25
            val silentLastFrame = 32 // inklusive

            val refined = run(
                built,
                basePolicy(SplitMode.METADATA_AND_SILENCE),
                decoder = PayloadPcmDecoder(),
            )
            val refinedCut = refined.factory.tracks[0].frames.size
            T.check(
                refinedCut in silentFirstFrame..(silentLastFrame + 1),
                "verfeinerter Schnitt liegt in der Stille (Frame $refinedCut, Stille 25..32)",
            )
            T.check(
                TrackFlags.has(refined.summary.tracks[0].flags, TrackFlags.SILENCE_REFINED),
                "Flag SILENCE_REFINED gesetzt (${TrackFlags.describe(refined.summary.tracks[0].flags)})",
            )

            val plain = run(built, basePolicy(SplitMode.METADATA))
            val plainCut = plain.factory.tracks[0].frames.size
            T.check(
                plainCut >= silentLastFrame,
                "ohne Verfeinerung liegt der Schnitt nach der Stille (Frame $plainCut)",
            )
            T.check(
                !TrackFlags.has(plain.summary.tracks[0].flags, TrackFlags.SILENCE_REFINED),
                "kein SILENCE_REFINED-Flag ohne Verfeinerung",
            )
        }

        T.test("split: feste Intervalle für Sender ohne Metadaten") {
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec(null, 120)))
            val result = run(
                built,
                basePolicy(
                    SplitMode.FIXED_INTERVAL,
                    fixedIntervalMs = 1_000,
                    maxTrackMs = 0,
                    splitAtDayBoundary = false,
                ),
            )
            T.check(result.summary.trackCount >= 3, "mindestens 3 Dateien (${result.summary.trackCount})")
            result.summary.tracks.dropLast(1).forEach { track ->
                T.nearLong(track.durationMs, 1_000, 60, "Intervalllänge")
                T.check(
                    TrackFlags.has(track.flags, TrackFlags.FIXED_INTERVAL),
                    "Flag FIXED_INTERVAL (${TrackFlags.describe(track.flags)})",
                )
            }
            T.eq(result.summary.tracks.sumOf { it.frameCount }, built.frameCount, "Frame-Summe")
        }

        T.test("split: Sicherheitsgrenze maxTrackMs greift bei hängendem Titel") {
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("A - One", 120)))
            val result = run(
                built,
                basePolicy(SplitMode.METADATA, maxTrackMs = 1_000, splitAtDayBoundary = false),
            )
            T.check(result.summary.trackCount >= 3, "mehrere Dateien (${result.summary.trackCount})")
            result.summary.tracks.dropLast(1).forEach { track ->
                T.nearLong(track.durationMs, 1_000, 60, "maxTrackMs")
                T.check(
                    TrackFlags.has(track.flags, TrackFlags.MAX_DURATION),
                    "Flag MAX_DURATION (${TrackFlags.describe(track.flags)})",
                )
            }
        }

        T.test("split: kein Track über Mitternacht") {
            val startBeforeMidnight =
                ZonedDateTime.of(2026, 12, 26, 23, 59, 50, 0, BERLIN).toInstant().toEpochMilli()
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec(null, 1_200)))
            val result = run(
                built,
                basePolicy(SplitMode.METADATA, maxTrackMs = 0),
                sessionStart = startBeforeMidnight,
            )
            T.eq(result.summary.trackCount, 2, "zwei Dateien (vor/nach Mitternacht)")
            T.nearLong(result.summary.tracks[0].durationMs, 10_000, 80, "erste Datei endet um Mitternacht")
            T.check(
                TrackFlags.has(result.summary.tracks[0].flags, TrackFlags.DAY_BOUNDARY),
                "Flag DAY_BOUNDARY (${TrackFlags.describe(result.summary.tracks[0].flags)})",
            )
            val secondDay = java.time.Instant.ofEpochMilli(result.summary.tracks[1].info.startEpochMs)
                .atZone(BERLIN).toLocalDate()
            T.eq(secondDay.toString(), "2026-12-27", "zweite Datei gehört zum Folgetag")
        }

        T.test("split: Sender ohne Metadaten wird als solcher geflaggt") {
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec(null, 30)))
            val result = run(
                built,
                basePolicy(SplitMode.METADATA_AND_SILENCE, maxTrackMs = 0, splitAtDayBoundary = false),
                decoder = PayloadPcmDecoder(),
            )
            T.eq(result.summary.trackCount, 1, "eine Datei")
            T.check(
                TrackFlags.has(result.summary.tracks[0].flags, TrackFlags.NO_METADATA),
                "Flag NO_METADATA",
            )
        }

        T.test("split: Jingles werden geflaggt, aber behalten") {
            val built = Fixtures.icyMp3Stream(
                listOf(Fixtures.TrackSpec("A - One", 20), Fixtures.TrackSpec("B - Two", 20)),
            )
            val result = run(built, basePolicy(SplitMode.METADATA))
            T.eq(result.summary.trackCount, 2, "zwei Dateien")
            result.summary.tracks.forEach { track ->
                T.check(TrackFlags.has(track.flags, TrackFlags.JINGLE), "JINGLE-Flag (${track.durationMs} ms)")
                T.check(track.bytes > 0, "Datei behalten, nicht gelöscht")
            }
        }

        T.test("split: Xing-Kopfsatz am Streamanfang landet nicht in der Datei") {
            val xing = Fixtures.mp3Frame().copyOf()
                .also { "Xing".toByteArray(Charsets.ISO_8859_1).copyInto(it, 36) }
            val audio = xing + Fixtures.concatenate(List(30) { Fixtures.mp3Frame() })
            val stream = Fixtures.interleaveMetadata(audio, 2_000, listOf(0 to "A - One"))

            val (head, input) = Fixtures.openIcy(stream, 2_000)
            val factory = InMemoryTrackWriterFactory()
            val summary = CaptureEngine(
                audio = input,
                head = head,
                station = Fixtures.station(),
                writerFactory = factory,
                policy = basePolicy(SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false),
                sessionStartEpochMs = SESSION_START,
            ).run()

            T.eq(summary.skippedVbrFrames, 1, "genau ein Kopfsatz verworfen")
            T.eq(summary.trackCount, 1, "eine Datei")
            T.eq(summary.tracks[0].frameCount, 30, "30 echte Frames")
            T.check(
                !Mp3FrameHeader.isVbrInfoFrame(factory.tracks[0].frames.first()),
                "Datei beginnt mit einem echten Frame",
            )
            val expectedMs = 30L * 1_152 * 1_000 / 44_100
            T.nearLong(summary.durationMs, expectedMs, 2, "Dauer zählt nur echte Frames")
        }

        T.test("split: Netzabbruch liefert gültige Teil-Datei und Fehlerstatus") {
            val built = Fixtures.icyMp3Stream(listOf(Fixtures.TrackSpec("A - One", 60)))
            val result = run(
                built,
                basePolicy(SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false),
                streamWrapper = { FailingInputStream(it, failAfter = 6_000) },
            )
            T.check(result.summary.error != null, "Fehler gemeldet (${result.summary.error})")
            T.check(result.summary.trackCount >= 1, "mindestens eine Datei")
            T.check(
                TrackFlags.has(result.summary.tracks.last().flags, TrackFlags.TRUNCATED),
                "Flag TRUNCATED",
            )
            T.check(result.factory.tracks.last().frames.isNotEmpty(), "Datei enthält Frames")
        }

        T.test("split: Trickle-Stream (1 Byte pro Read) liefert dasselbe Ergebnis") {
            val built = Fixtures.icyMp3Stream(
                listOf(Fixtures.TrackSpec("A - One", 15), Fixtures.TrackSpec("B - Two", 15)),
            )
            val result = run(
                built,
                basePolicy(SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false),
                streamWrapper = { TrickleInputStream(it, chunk = 1) },
            )
            T.eq(result.summary.trackCount, 2, "zwei Tracks trotz 1-Byte-Reads")
            T.bytesEq(allFrames(result), built.audioBytes, "Bytes identisch")
        }
    }
}
