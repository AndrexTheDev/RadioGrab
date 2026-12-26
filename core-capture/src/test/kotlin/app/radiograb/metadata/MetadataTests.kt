package app.radiograb.metadata

import app.radiograb.capture.FakeHttpServer
import app.radiograb.capture.CutReason
import app.radiograb.capture.FileTrackWriter
import app.radiograb.capture.FileNameAllocator
import app.radiograb.capture.Id3v23Reader
import app.radiograb.capture.ShowKind
import app.radiograb.capture.TrackInfo
import app.radiograb.capture.TrackNaming
import app.radiograb.capture.StationRef
import app.radiograb.capture.StreamTitleParser
import app.radiograb.capture.T
import app.radiograb.catalog.HttpTextClient

/** Tests für Stations-APIs (Stufe 2), Zusammenführung mit dem ICY-Titel und Rate-Limits. */
object MetadataTests {

    private fun station(url: String, name: String = "Radio Example", uuid: String = "uuid-1") =
        StationRef(uuid = uuid, name = name, streamUrl = url)

    private fun json(body: String) = FakeHttpServer.CannedResponse(
        statusLine = "HTTP/1.1 200 OK",
        headers = listOf("Content-Type" to "application/json"),
        body = body.toByteArray(Charsets.UTF_8),
    )

    private fun notFound() = FakeHttpServer.CannedResponse("HTTP/1.1 404 Not Found")

    private fun server(vararg responses: FakeHttpServer.CannedResponse) = FakeHttpServer(responses.toList())

    private val icecastJson = """
        {"icestats":{
          "server_id":"Icecast 2.4.4",
          "source":[
            {"listenurl":"http://other.example:8000/other","title":"Someone Else - Other"},
            {"listenurl":"{base}/jazz","server_name":"Radio Example","title":"Miles Davis - So What"}
          ]}}
    """.trimIndent()

    private val azuraCastJson = """
        [
          {
            "station": {"id":1, "name":"Radio Example", "listen_url":"{base}/listen/jazz"},
            "listeners": {"current": 42},
            "now_playing": {
              "song": {"artist":"Bill Evans","title":"Waltz for Debby","album":"Waltz for Debby","art":"https://cdn.example/cover.jpg"},
              "elapsed": 12.5,
              "duration": 200,
              "played_at": 1766800000
            }
          }
        ]
    """.trimIndent()

    fun register() {
        // ---------------------------------------------------------------- Icecast

        T.test("metadata: Icecast liefert Titel, Artist und wählt die richtige Quelle") {
            server(json(icecastJson)).use { srv ->
                val connector = IcecastConnector(HttpTextClient())
                val result = connector.fetch(station(srv.baseUrl + "/jazz"))
                T.check(result != null, "Treffer erwartet")
                T.eq(result!!.artist, "Miles Davis", "Artist aus 'Artist - Title'")
                T.eq(result.title, "So What", "Titel")
                T.eq(result.source, NowPlayingSource.ICECAST, "Quelle")
                T.eq(srv.requestPaths().single(), "/status-json.xsl", "Pfad")
            }
        }

        T.test("metadata: Icecast ohne Titel ist kein Treffer") {
            server(json("""{"icestats":{"source":{"listenurl":"{base}/x"}}}""")).use { srv ->
                T.eq(IcecastConnector(HttpTextClient()).fetch(station(srv.baseUrl + "/x")), null, "nichts")
            }
        }

        // ---------------------------------------------------------------- SHOUTcast

        T.test("metadata: SHOUTcast liest songtitle (DNAS 1 und 2)") {
            server(json("""{"songtitle":"Four Tet - Baby"}""")).use { srv ->
                val result = ShoutcastConnector(HttpTextClient()).fetch(station(srv.baseUrl + "/stream"))
                T.eq(result?.artist, "Four Tet", "Artist")
                T.eq(result?.title, "Baby", "Titel")
                T.eq(result?.source, NowPlayingSource.SHOUTCAST, "Quelle")
            }
            // DNAS 2 verpackt es in streams[]:
            server(json("""{"streams":[{"songtitle":"Autechre - Amber"}]}""")).use { srv ->
                val result = ShoutcastConnector(HttpTextClient()).fetch(station(srv.baseUrl + "/"))
                T.eq(result?.title, "Amber", "aus streams[0]")
            }
        }

        T.test("metadata: SHOUTcast fällt auf /currentsong zurück, wenn /stats nichts liefert") {
            server(notFound(), json("""{"currentsong":"Aphex Twin - Xtal"}""")).use { srv ->
                val result = ShoutcastConnector(HttpTextClient()).fetch(station(srv.baseUrl + "/"))
                T.eq(result?.artist, "Aphex Twin", "zweiter Endpunkt")
                T.eq(srv.requestPaths(), listOf("/stats?sid=1&json=1", "/currentsong?sid=1&json=1"), "Reihenfolge")
            }
        }

        // ---------------------------------------------------------------- AzuraCast

        T.test("metadata: AzuraCast liefert Album, Cover, Dauer und Startzeit") {
            server(json(azuraCastJson)).use { srv ->
                val result = AzuraCastConnector(HttpTextClient())
                    .fetch(station(srv.baseUrl + "/listen/jazz", name = "Anderer Name"))
                T.check(result != null, "Treffer erwartet")
                T.eq(result!!.artist, "Bill Evans", "Artist")
                T.eq(result.title, "Waltz for Debby", "Titel")
                T.eq(result.album, "Waltz for Debby", "Album")
                T.eq(result.coverUrl, "https://cdn.example/cover.jpg", "Cover")
                T.eq(result.durationMs, 200_000L, "Dauer aus Sekunden")
                T.eq(result.startedAtEpochMs, 1_766_800_000_000L, "played_at")
                T.eq(result.addsValue, true, "bringt mehr als der ICY-Titel")
            }
        }

        T.test("metadata: AzuraCast findet die Station über den Shortcode im Pfad") {
            server(json("""{"now_playing":{"song":{"artist":"A","title":"B"},"elapsed":5,"duration":100}}"""))
                .use { srv ->
                    val result = AzuraCastConnector(HttpTextClient())
                        .fetch(station(srv.baseUrl + "/listen/jazz_high"))
                    T.eq(result?.title, "B", "Einzelstation-Endpunkt")
                    T.eq(srv.requestPaths().first(), "/api/nowplaying/jazz", "Shortcode aus dem Pfad")
                }
        }

        T.test("metadata: AzuraCast ohne now_playing ist kein Treffer") {
            server(json("""[{"station":{"name":"X"},"now_playing":null}]""")).use { srv ->
                T.eq(AzuraCastConnector(HttpTextClient()).fetch(station(srv.baseUrl + "/listen/x")), null, "nichts")
            }
        }

        // ---------------------------------------------------------------- SomaFM

        T.test("metadata: SomaFM erkennt den Host und baut den Kanal aus der URL") {
            T.eq(SomaFmConnector().matches("ice1.somafm.com", "https://ice1.somafm.com/groovesalad-128-mp3"), true, "Host")
            T.eq(SomaFmConnector().matches("stream.example", "http://stream.example/x"), false, "kein SomaFM")
        }

        // ---------------------------------------------------------------- Custom

        T.test("metadata: Custom-Connector liest Pfade inklusive Array-Index") {
            val body = """{"data":{"songs":[{"track":{"artist":"Boards of Canada","name":"Roygbiv"}}]}}"""
            server(json(body)).use { srv ->
                val connector = CustomJsonConnector(
                    url = srv.baseUrl + "/api/now",
                    artistPath = "data.songs.0.track.artist",
                    titlePath = "data.songs.0.track.name",
                )
                val result = connector.fetch(station("http://stream.example/x"))
                T.eq(result?.artist, "Boards of Canada", "Artist über Pfad")
                T.eq(result?.title, "Roygbiv", "Titel über Pfad")
                T.eq(result?.source, NowPlayingSource.CUSTOM, "Quelle")
            }
            T.eq(CustomJsonConnector.stringAt(app.radiograb.json.Json.parse("""{"a":[{"b":"x"}]}"""), "a.0.b"), "x", "Pfad-Helfer")
            T.eq(
                CustomJsonConnector.stringAt(app.radiograb.json.Json.parse("""{"a":1}"""), "a.b.c"),
                null,
                "fehlender Pfad",
            )
        }

        // ---------------------------------------------------------------- Zusammenführung

        T.test("metadata: Stations-API schlägt den ICY-Titel, ICY füllt Lücken") {
            val icy = StreamTitleParser.parse("Miles Davis - So What (Remastered)", "Radio Example")!!
            val api = NowPlaying(
                artist = "Miles Davis",
                title = "So What",
                album = "Kind of Blue",
                coverUrl = "https://cdn.example/kob.jpg",
                durationMs = 545_000,
                source = NowPlayingSource.AZURA_CAST,
            )
            val resolved = MetadataMerge.resolve(icy, api)!!
            T.eq(resolved.artist, "Miles Davis", "Artist")
            T.eq(resolved.title, "So What", "Titel ohne Versions-Suffix (API ist gepflegt)")
            T.eq(resolved.album, "Kind of Blue", "Album nur von der API")
            T.eq(resolved.source, "azuracast", "Quelle")
            T.eq(resolved.confidence, 0.98, "Confidence der Stufe")
            T.eq(resolved.replacedIcy, true, "hat den ICY-Titel ersetzt")

            // API ohne Artist: der ICY-Interpret bleibt stehen.
            val partial = MetadataMerge.resolve(icy, api.copy(artist = null))!!
            T.eq(partial.artist, "Miles Davis", "ICY-Artist bleibt")
            T.eq(partial.title, "So What", "API-Titel bleibt")

            // Ohne API: nichts erfinden.
            val onlyIcy = MetadataMerge.resolve(icy, null)!!
            T.eq(onlyIcy.album, null, "kein Album")
            T.eq(onlyIcy.source, "icy", "Quelle ICY")
            T.check(onlyIcy.confidence > 0.5, "Confidence aus dem Parser (${onlyIcy.confidence})")
        }

        T.test("metadata: identische API-Antwort ersetzt den ICY-Titel nicht") {
            val icy = StreamTitleParser.parse("Four Tet - Baby", "Radio Example")!!
            val api = NowPlaying(artist = "Four Tet", title = "Baby", source = NowPlayingSource.ICECAST)
            val resolved = MetadataMerge.resolve(icy, api)!!
            T.eq(resolved.replacedIcy, false, "gleiche Aussage")
            // refineIcy gibt in dem Fall das ICY-Objekt unverändert zurück.
            val refined = MetadataMerge.refineIcy("Four Tet - Baby", "Radio Example", api)
            T.eq(refined.raw, "Four Tet - Baby", "Rohzeile bleibt")
            T.eq(refined.artist, "Four Tet", "Artist")
        }

        T.test("metadata: refineIcy übernimmt die API und hebt die Confidence") {
            val api = NowPlaying(
                artist = "Bill Evans Trio",
                title = "Waltz for Debby",
                source = NowPlayingSource.AZURA_CAST,
            )
            val refined = MetadataMerge.refineIcy("Various - Jazz Nonstop", "Radio Example", api)
            T.eq(refined.artist, "Bill Evans Trio", "API-Artist")
            T.eq(refined.title, "Waltz for Debby", "API-Titel")
            T.eq(refined.confidence >= 0.9, true, "Confidence angehoben (${refined.confidence})")
            T.eq(refined.raw, "Various - Jazz Nonstop", "Herkunft bleibt nachvollziehbar")

            // Nicht parsebarer ICY-Titel + API ⇒ API gewinnt trotzdem.
            val afterJunk = MetadataMerge.refineIcy("http://example.com/x", null, api)
            T.eq(afterJunk.title, "Waltz for Debby", "API schlägt Müll")
        }

        // ---------------------------------------------------------------- Registry & Service

        T.test("metadata: Registry probiert die Connectoren und merkt sich keinen Zustand") {
            // Erster Connector (AzuraCast-Pfad) liefert 404, Icecast antwortet.
            server(notFound(), json(icecastJson)).use { srv ->
                val registry = ConnectorRegistry(
                    listOf(AzuraCastConnector(HttpTextClient()), IcecastConnector(HttpTextClient())),
                )
                val hit = registry.fetch(station(srv.baseUrl + "/jazz"))
                T.check(hit != null, "Treffer erwartet")
                T.eq(hit!!.first.id, "icecast", "zweiter Connector war erfolgreich")
                T.eq(hit.second.title, "So What", "Titel")
            }
        }

        T.test("metadata: Service bevorzugt den Connector, der zuletzt geantwortet hat") {
            // 1. Runde: AzuraCast 404, Icecast ok. 2. Runde: Icecast antwortet sofort.
            server(
                notFound(), json(icecastJson),
                json(icecastJson),
            ).use { srv ->
                val service = NowPlayingService(
                    ConnectorRegistry(
                        listOf(AzuraCastConnector(HttpTextClient()), IcecastConnector(HttpTextClient())),
                    ),
                )
                val first = service.fetch(station(srv.baseUrl + "/jazz"))
                T.eq(first?.title, "So What", "erste Runde")
                val second = service.fetch(station(srv.baseUrl + "/jazz"))
                T.eq(second?.title, "So What", "zweite Runde")
                T.eq(srv.requestPaths().last(), "/status-json.xsl", "gemerkter Connector zuerst")
                T.eq(service.pollIntervalMs("uuid-1"), NowPlayingService.BASE_INTERVAL_MS, "15 s nach Erfolg")
            }
        }

        T.test("metadata: Polling-Abstand wächst bei Fehlern bis 60 s") {
            val service = NowPlayingService(ConnectorRegistry(emptyList()))
            T.eq(service.fetch(station("http://127.0.0.1:1/x")), null, "kein Connector, kein Treffer")
            T.eq(service.pollIntervalMs("uuid-1"), 30_000L, "1 Fehler ⇒ 30 s")
            service.fetch(station("http://127.0.0.1:1/x"))
            T.eq(service.pollIntervalMs("uuid-1"), 60_000L, "2 Fehler ⇒ 60 s")
            service.fetch(station("http://127.0.0.1:1/x"))
            T.eq(service.pollIntervalMs("uuid-1"), 60_000L, "gedeckelt")
            service.forget("uuid-1")
            T.eq(service.pollIntervalMs("uuid-1"), NowPlayingService.BASE_INTERVAL_MS, "zurück auf 15 s")
        }

        // ---------------------------------------------------------------- Rate-Limit

        T.test("metadata: HostRateLimiter hält den Abstand pro Host ein") {
            var now = 1_000L
            val waits = mutableListOf<Long>()
            val limiter = HostRateLimiter(
                limits = mapOf("musicbrainz.org" to 1_000, "api.deezer.com" to 100),
                clock = { now },
                sleeper = { waits += it; now += it },
            )
            T.eq(limiter.acquire("https://musicbrainz.org/ws/2/recording"), 0L, "erste Anfrage frei")
            T.eq(limiter.acquire("https://musicbrainz.org/ws/2/recording"), 1_000L, "zweite wartet 1 s")
            T.eq(limiter.acquire("https://api.deezer.com/search"), 0L, "anderer Host, eigenes Konto")
            T.eq(limiter.acquire("https://api.deezer.com/search"), 100L, "Deezer: 100 ms")
            T.eq(limiter.intervalFor("coverartarchive.org"), 1_000L, "bekannter Host")
            T.eq(limiter.intervalFor("api.musicbrainz.org"), 1_000L, "Subdomain erbt die Grenze")
            T.eq(limiter.intervalFor("example.com"), 1_000L, "Default")
            T.eq(waits, listOf(1_000L, 100L), "genau zwei Wartezeiten")
        }

        T.test("metadata: Stations-API landet im Tag (Album, Artist, Titel)") {
            val dir = java.nio.file.Files.createTempDirectory("radiograb-meta").toFile()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = java.time.ZoneId.of("Europe/Berlin")),
                allocator = FileNameAllocator(),
                tagMapper = app.radiograb.capture.TagMapper(java.time.ZoneId.of("Europe/Berlin")),
                nowPlaying = {
                    NowPlaying(
                        artist = "Bill Evans Trio",
                        title = "Waltz for Debby",
                        album = "Sunday at the Village Vanguard",
                        source = NowPlayingSource.AZURA_CAST,
                    )
                },
            )
            val info = TrackInfo(
                index = 0,
                startElapsedMs = 0,
                startEpochMs = 1_766_800_000_000L,
                station = app.radiograb.capture.StationRef("uuid", "Radio Example", "http://stream.example/jazz"),
                rawTitle = "Various - Jazz Nonstop",
                parsed = StreamTitleParser.parse("Various - Jazz Nonstop", "Radio Example"),
                openedBy = CutReason.SESSION_START,
                kind = ShowKind.SONGS,
            )
            repeat(40) { writer.write(app.radiograb.capture.Fixtures.mp3Frame()) }
            writer.finish(info, 1_045)

            val file = java.io.File(dir, writer.fileName!!)
            val tag = Id3v23Reader.read(file.readBytes())!!
            T.eq(tag.frames["TIT2"], "Waltz for Debby", "Titel aus der API")
            T.eq(tag.frames["TPE1"], "Bill Evans Trio", "Artist aus der API")
            T.eq(tag.frames["TALB"], "Sunday at the Village Vanguard", "Album aus der API")
            T.eq(tag.frames["TPE2"], "Bill Evans Trio", "Album-Artist folgt dem Artist")
            dir.deleteRecursively()
        }

        T.test("metadata: ohne API bleibt der ICY-Titel, Album ist der Sender") {
            val dir = java.nio.file.Files.createTempDirectory("radiograb-meta2").toFile()
            val writer = FileTrackWriter(
                directory = dir,
                naming = TrackNaming(zone = java.time.ZoneId.of("Europe/Berlin")),
                allocator = FileNameAllocator(),
                tagMapper = app.radiograb.capture.TagMapper(java.time.ZoneId.of("Europe/Berlin")),
                nowPlaying = { null },
            )
            val info = TrackInfo(
                index = 3,
                startElapsedMs = 0,
                startEpochMs = 1_766_800_000_000L,
                station = app.radiograb.capture.StationRef("uuid", "Radio Example", "http://stream.example/jazz"),
                rawTitle = "Miles Davis - So What",
                parsed = StreamTitleParser.parse("Miles Davis - So What", "Radio Example"),
                openedBy = CutReason.TITLE_CHANGE,
                kind = ShowKind.SONGS,
            )
            repeat(10) { writer.write(app.radiograb.capture.Fixtures.mp3Frame()) }
            writer.finish(info, 261)

            val tag = Id3v23Reader.read(java.io.File(dir, writer.fileName!!).readBytes())!!
            T.eq(tag.frames["TIT2"], "So What", "ICY-Titel")
            T.eq(tag.frames["TPE1"], "Miles Davis", "ICY-Artist")
            T.eq(tag.frames["TALB"], "Radio Example", "Sender als Album")
            T.eq(tag.frames["TRCK"], "4", "Track-Nummer")
            dir.deleteRecursively()
        }
    }
}
