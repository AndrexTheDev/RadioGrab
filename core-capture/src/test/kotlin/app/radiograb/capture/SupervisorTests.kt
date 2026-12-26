package app.radiograb.capture

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Tests für Reconnect-Verhalten, Stopp und fortlaufende Nummerierung über Abschnitte hinweg. */
object SupervisorTests {

    private val BERLIN = ZoneId.of("Europe/Berlin")

    private fun icy(metaInt: Int = 2000) = listOf(
        "icy-name" to "Radio Example",
        "content-type" to "audio/mpeg",
        "icy-metaint" to metaInt.toString(),
    )

    private fun icyBody(titles: List<Pair<String, Int>>, metaInt: Int = 2000): ByteArray {
        val audio = ByteArrayOutputStreamHolder()
        val marks = mutableListOf<Pair<Int, String>>()
        titles.forEach { (title, frames) ->
            marks += audio.size to title
            repeat(frames) { audio.write(Fixtures.mp3Frame()) }
        }
        return Fixtures.interleaveMetadata(audio.toByteArray(), metaInt, marks)
    }

    private class ByteArrayOutputStreamHolder {
        private val out = java.io.ByteArrayOutputStream()
        val size: Int get() = out.size()
        fun write(bytes: ByteArray) = out.write(bytes)
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun supervisor(
        server: FakeHttpServer,
        writerFactory: TrackWriterFactory,
        reconnect: ReconnectPolicy = ReconnectPolicy(initialDelayMs = 0, maxDelayMs = 0, maxReconnects = 1),
        events: (CaptureEvent) -> Unit = {},
    ) = CaptureSupervisor(
        opener = StreamOpener(IcyHttpClient(readTimeoutMs = 3_000)),
        writerFactory = writerFactory,
        policy = SplitPolicy(mode = SplitMode.METADATA, maxTrackMs = 0, splitAtDayBoundary = false, minTrackMs = 0, zone = BERLIN),
        reconnect = reconnect,
        clock = { NOW },
        sleeper = { }, // Tests dürfen nicht warten
        events = events,
    )

    private const val NOW = 1_797_000_000_000L // 2026-12-14 22:40 UTC, feste Zeitbasis

    fun register() {
        T.test("supervisor: Verbindungsende mitten im Track → Reconnect, Nummern laufen weiter") {
            val bodyA = icyBody(listOf("Artist A - Song A" to 15))
            val bodyB = icyBody(listOf("Artist B - Song B" to 15))
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), bodyA),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), bodyB),
                ),
            ).use { server ->
                val factory = InMemoryTrackWriterFactory()
                val outcome = supervisor(server, factory).run(server.baseUrl + "/stream", Fixtures.station())

                T.eq(outcome.segments.size, 2, "zwei Abschnitte")
                T.eq(outcome.reconnects, 1, "ein Reconnect")
                T.eq(outcome.trackCount, 2, "zwei Titel")
                T.eq(outcome.attempts, 2, "zwei Versuche")
                T.eq(outcome.tracks.map { it.info.index }, listOf(0, 1), "fortlaufende Indizes")
                T.eq(outcome.tracks.map { it.info.parsed?.title }, listOf("Song A", "Song B"), "Titel beider Abschnitte")
                T.check(outcome.error == null, "kein Fehler (${outcome.error})")
                T.check(!outcome.stoppedByUser, "nicht gestoppt")
            }
        }

        T.test("supervisor: 404 wird nicht wiederholt") {
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("HTTP/1.1 404 Not Found"))).use { server ->
                val outcome = supervisor(server, InMemoryTrackWriterFactory())
                    .run(server.baseUrl + "/weg", Fixtures.station())
                T.eq(outcome.attempts, 1, "nur ein Versuch")
                T.eq(outcome.segments.size, 0, "kein Abschnitt")
                T.check(outcome.error!!.contains("404"), "Fehler nennt den Code (${outcome.error})")
                T.eq(server.requests().size, 1, "Server wurde nur einmal gefragt")
            }
        }

        T.test("supervisor: HLS wird nicht wiederholt") {
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "application/vnd.apple.mpegurl"),
                        "#EXTM3U\r\n#EXT-X-VERSION:3\r\nseg.m4s\r\n".toByteArray(),
                    ),
                ),
            ).use { server ->
                val outcome = supervisor(server, InMemoryTrackWriterFactory())
                    .run(server.baseUrl + "/hls.m3u8", Fixtures.station())
                T.eq(outcome.attempts, 1, "nur ein Versuch")
                T.check(outcome.error!!.contains("HLS"), "Fehler nennt HLS (${outcome.error})")
            }
        }

        T.test("supervisor: Fehlversuche werden begrenzt und der letzte Fehler gemeldet") {
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("HTTP/1.1 503 Busy"))).use { server ->
                val outcome = supervisor(
                    server,
                    InMemoryTrackWriterFactory(),
                    reconnect = ReconnectPolicy(initialDelayMs = 0, maxDelayMs = 0, maxAttempts = 3),
                ).run(server.baseUrl + "/stream", Fixtures.station())

                T.eq(outcome.attempts, 3, "drei Versuche")
                T.check(outcome.error!!.contains("503"), "Fehler nennt 503 (${outcome.error})")
                T.eq(server.requests().size, 3, "drei Anfragen")
            }
        }

        T.test("supervisor: 5xx wird wiederholt, bis es klappt") {
            val body = icyBody(listOf("Artist A - Song A" to 10))
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("HTTP/1.1 500 Kaputt"),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), body),
                ),
            ).use { server ->
                val outcome = supervisor(server, InMemoryTrackWriterFactory())
                    .run(server.baseUrl + "/stream", Fixtures.station())
                T.eq(outcome.segments.size, 1, "ein Abschnitt nach dem Fehlversuch")
                T.eq(outcome.attempts, 2, "zwei Versuche")
                T.eq(outcome.segments[0].waitedMs, 0L, "erster Versuch ohne Wartezeit")
                T.eq(outcome.trackCount, 1, "ein Titel")
            }
        }

        T.test("supervisor: Dateien aus zwei Abschnitten kollidieren nicht, TRCK bleibt fortlaufend") {
            val dir = Files.createTempDirectory("radiograb-supervisor").toFile()
            val body = icyBody(listOf("Artist A - Derselbe Song" to 10))
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), body),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), body),
                ),
            ).use { server ->
                val naming = TrackNaming(zone = BERLIN)
                val outcome = supervisor(server, FileTrackWriterFactory(dir, naming))
                    .run(server.baseUrl + "/stream", Fixtures.station())

                T.eq(outcome.trackCount, 2, "zwei Titel")
                val names = outcome.tracks.map { it.fileName }
                T.check(names[0] != names[1], "zwei verschiedene Dateien ($names)")
                T.check(names[1]!!.contains(" (2)"), "Zähler im zweiten Namen (${names[1]})")
                names.forEach { name -> T.check(File(dir, name!!).exists(), "$name existiert") }

                val tracks = names.map { Id3v23Reader.read(File(dir, it!!).readBytes())!!.frames["TRCK"] }
                T.eq(tracks, listOf("1", "2"), "TRCK fortlaufend")
            }
        }

        T.test("supervisor: stop() beendet die Sitzung ohne Reconnect") {
            val body = icyBody(listOf("Artist A - Song A" to 200))
            val firstStart = CountDownLatch(1)
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), body, holdOpenMs = 4_000),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), body),
                ),
            ).use { server ->
                val result = AtomicReference<CaptureSupervisor.Outcome>()
                val failure = AtomicReference<Throwable>()
                lateinit var sup: CaptureSupervisor
                sup = supervisor(
                    server,
                    InMemoryTrackWriterFactory(),
                    events = { event ->
                        // Titelwechsel heißt: der Sender hat Metadaten geliefert, es liegen Frames vor.
                        if (event is CaptureEvent.TitleChanged) firstStart.countDown()
                    },
                )

                val thread = Thread {
                    try {
                        result.set(sup.run(server.baseUrl + "/stream", Fixtures.station()))
                    } catch (t: Throwable) {
                        failure.set(t)
                    }
                }
                thread.isDaemon = true
                thread.start()

                T.check(firstStart.await(5, TimeUnit.SECONDS), "Aufnahme hat begonnen")
                sup.stop()
                thread.join(5_000)

                T.check(!thread.isAlive, "Sitzung ist beendet")
                failure.get()?.let { throw AssertionError("Ausnahme: $it") }
                val outcome = requireNotNull(result.get())
                T.check(outcome.stoppedByUser, "Stopp erkannt")
                T.eq(outcome.segments.size, 1, "kein Reconnect nach Stopp")
                T.eq(server.requests().size, 1, "nur eine Anfrage")
                val last = outcome.tracks.lastOrNull()
                T.check(last != null, "Teil-Track wurde abgeschlossen")
                T.check(
                    TrackFlags.has(last!!.flags, TrackFlags.STOPPED_BY_USER),
                    "Flag STOPPED_BY_USER (${TrackFlags.describe(last.flags)})",
                )
                T.check(
                    !TrackFlags.has(last.flags, TrackFlags.TRUNCATED),
                    "kein TRUNCATED-Flag bei Nutzerstopp",
                )
            }
        }

        T.test("supervisor: nach Senderschluss wird sofort weiterverbunden") {
            val bodyA = icyBody(listOf("Artist A - Song A" to 40))
            val bodyB = icyBody(listOf("Artist B - Song B" to 10))
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), bodyA),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icy(), bodyB),
                ),
            ).use { server ->
                val outcome = supervisor(server, InMemoryTrackWriterFactory())
                    .run(server.baseUrl + "/stream", Fixtures.station())

                T.eq(outcome.segments.size, 2, "zwei Abschnitte")
                T.eq(outcome.trackCount, 2, "zwei Titel")
                T.eq(outcome.segments[1].waitedMs, 0L, "kein Backoff nach sauberem Ende")
                T.check(
                    outcome.tracks.first().durationMs >= 900,
                    "erster Titel enthält die Nutzdauer (${outcome.tracks.first().durationMs} ms)",
                )
            }
        }
    }
}
