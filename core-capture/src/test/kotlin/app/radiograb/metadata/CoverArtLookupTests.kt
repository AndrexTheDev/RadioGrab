package app.radiograb.metadata

import app.radiograb.capture.FakeHttpServer
import app.radiograb.capture.T
import app.radiograb.catalog.HttpTextClient

/**
 * Cover-Suche über MusicBrainz → Cover Art Archive — gegen einen echten Socket (`FakeHttpServer`).
 *
 * Damit ist nicht nur das JSON-Parsen geprüft, sondern auch, **was** die App über die Leitung
 * schickt: die Suchabfrage, der `User-Agent` (MusicBrainz blockt nackte Clients) und die zweite
 * Anfrage an das Archiv nur bei einem Treffer mit Release-Gruppe.
 */
object CoverArtLookupTests {

    private const val SEARCH_JSON = """
        {
          "created": "2026-12-26T10:00:00.000Z",
          "count": 1,
          "recordings": [
            {
              "id": "11111111-1111-1111-1111-111111111111",
              "score": 98,
              "title": "So What",
              "artist-credit": [ { "name": "Miles Davis", "artist": { "id": "a" } } ],
              "releases": [
                { "id": "r1", "release-group": { "id": "22222222-2222-2222-2222-222222222222" } }
              ]
            }
          ]
        }
    """

    private const val ARCHIVE_JSON = """
        {
          "images": [
            {
              "image": "https://archive.org/full.jpg",
              "thumbnails": { "250": "https://archive.org/250.jpg", "500": "https://archive.org/500.jpg" }
            }
          ]
        }
    """

    private fun lookupOn(server: FakeHttpServer, slept: MutableList<Long> = mutableListOf()): CoverArtLookup =
        CoverArtLookup(
            http = HttpTextClient(),
            musicBrainzBase = server.baseUrl,
            coverArtBase = server.baseUrl,
            minIntervalMs = 1_000,
            sleeper = { slept += it },
            // Uhr fest: ohne echten Zeitverlust im Test, aber die Drosselung bleibt prüfbar.
            clock = { 0L },
        )

    private fun response(body: String) = FakeHttpServer.CannedResponse(
        statusLine = "HTTP/1.1 200 OK",
        headers = listOf("Content-Type" to "application/json"),
        body = body.toByteArray(),
    )

    fun register() {
        T.test("cover: Treffer liefert die 500-px-Adresse aus dem Archiv") {
            FakeHttpServer(listOf(response(SEARCH_JSON), response(ARCHIVE_JSON))).use { server ->
                val hit = lookupOn(server).lookup("Miles Davis", "So What")
                T.check(hit != null, "Treffer erwartet")
                T.eq(hit!!.imageUrl, "https://archive.org/500.jpg", "Thumbnail bevorzugt")
                T.eq(hit.releaseGroupId, "22222222-2222-2222-2222-222222222222", "Release-Gruppe")
                T.eq(hit.score, 98, "Score uebernommen")
                val paths = server.requestPaths()
                T.check(paths[0].startsWith("/ws/2/recording?query="), "erste Anfrage an MusicBrainz: ${paths[0]}")
                T.check(paths[1] == "/release-group/22222222-2222-2222-2222-222222222222", "zweite an das Archiv: ${paths[1]}")
                T.check(server.requests()[0].contains("User-Agent: RadioGrab/"), "User-Agent gesetzt")
                // `URLEncoder` kodiert Leerzeichen als „+“ (Query-String, nicht Pfad).
                T.check(
                    server.requests()[0].contains("Miles+Davis") ||
                        server.requests()[0].contains("Miles%20Davis"),
                    "Interpret in der Abfrage: ${server.requests()[0].lineSequence().first()}",
                )
            }
        }

        T.test("cover: ohne Release-Gruppe wird das Archiv nicht gefragt") {
            val noGroup = SEARCH_JSON.replace(
                """"release-group": { "id": "22222222-2222-2222-2222-222222222222" }""",
                """"release-group": { }""",
            )
            FakeHttpServer(listOf(response(noGroup))).use { server ->
                val hit = lookupOn(server).lookup("Miles Davis", "So What")
                T.check(hit == null, "kein Treffer")
                T.eq(server.requestPaths().size, 1, "nur eine Anfrage")
            }
        }

        T.test("cover: leere Antwort und Fehler ergeben null") {
            FakeHttpServer(listOf(response("""{"count":0,"recordings":[]}"""))).use { server ->
                T.check(lookupOn(server).lookup("Niemand", "Nichts") == null, "leere Trefferliste")
            }
            FakeHttpServer(
                listOf(FakeHttpServer.CannedResponse("HTTP/1.1 503 Service Unavailable")),
            ).use { server ->
                T.check(lookupOn(server).lookup("Miles Davis", "So What") == null, "Serverfehler")
            }
            // Ohne Titel gibt es nichts zu suchen — und keine Anfrage.
            FakeHttpServer(listOf(response(SEARCH_JSON))).use { server ->
                T.check(lookupOn(server).lookup("Miles Davis", "  ") == null, "leerer Titel")
                T.eq(server.requestPaths().size, 0, "keine Anfrage ohne Titel")
            }
        }

        T.test("cover: MusicBrainz wird gedrosselt, das Archiv nicht") {
            val slept = mutableListOf<Long>()
            FakeHttpServer(listOf(response(SEARCH_JSON), response(ARCHIVE_JSON))).use { server ->
                lookupOn(server, slept).lookup("Miles Davis", "So What")
            }
            T.check(slept.isEmpty(), "erste Anfrage wartet nicht: $slept")
            // Zweite Suche (neuer Server, gleicher Client-Takt) muss warten.
            val slept2 = mutableListOf<Long>()
            FakeHttpServer(listOf(response(SEARCH_JSON), response(ARCHIVE_JSON))).use { server ->
                val lookup = lookupOn(server, slept2)
                lookup.lookup("Miles Davis", "So What")
                lookup.lookup("Bill Evans", "Waltz for Debby")
                // Genau eine Wartezeit für die zweite Suche — das Archiv danach nicht noch einmal.
                T.eq(slept2, listOf(1_000L), "zweite Suche wartet genau einmal: $slept2")
            }
        }

        T.test("cover: Anfuehrungszeichen im Titel werden maskiert") {
            FakeHttpServer(listOf(response("""{"recordings":[]}"""))).use { server ->
                lookupOn(server).lookup("Weird \" Artist", "Track \"Quote\"")
                val path = server.requestPaths().first()
                T.check(!path.contains("\" "), "keine kaputte Abfrage: $path")
                T.check(path.contains("%5C%22") || path.contains("%22"), "maskiert: $path")
            }
        }
    }
}
