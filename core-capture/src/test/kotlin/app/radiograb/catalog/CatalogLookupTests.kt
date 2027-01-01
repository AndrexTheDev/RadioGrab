package app.radiograb.catalog

import app.radiograb.capture.FakeHttpServer
import app.radiograb.capture.T

/**
 * Tests für die beiden Katalog-Aufrufe, die **kein** Suchformular benutzt:
 * den Einzelabruf über die UUID und die „Danke“-Zählung (`/json/url/…`).
 *
 * Warum eigene Datei: `CatalogTests` deckt Suche, Failover, Paging und Cache ab. Diese beiden
 * Pfade sind anders — der eine muss fremde Treffer wegfiltern, der andere darf **nie** werfen
 * (er läuft im Hintergrund, nachdem der Nutzer einen Sender gestartet hat).
 */
object CatalogLookupTests {

    private const val TWO_STATIONS = """
        [
          {
            "stationuuid": "11111111-1111-1111-1111-111111111111",
            "name": "Radio Eins",
            "url_resolved": "http://stream.example/one",
            "codec": "MP3",
            "bitrate": 128,
            "lastcheckok": 1
          },
          {
            "stationuuid": "22222222-2222-2222-2222-222222222222",
            "name": "Radio Zwei",
            "url_resolved": "http://stream.example/two",
            "codec": "MP3",
            "bitrate": 192,
            "lastcheckok": 1
          }
        ]
    """

    private fun jsonServer(body: String) = FakeHttpServer(
        listOf(
            FakeHttpServer.CannedResponse(
                statusLine = "HTTP/1.1 200 OK",
                headers = listOf("Content-Type" to "application/json; charset=utf-8"),
                body = body.toByteArray(),
            ),
        ),
    )

    private fun client(server: FakeHttpServer) = RadioBrowserClient(
        http = HttpTextClient(),
        mirrors = listOf(server.baseUrl),
        minIntervalMs = 0,
        clock = { 0L },
        sleeper = { },
    )

    fun register() {
        T.test("lookup: byUuid liefert genau den Sender mit dieser UUID") {
            jsonServer(TWO_STATIONS).use { server ->
                val station = client(server).byUuid("22222222-2222-2222-2222-222222222222")
                T.eq(station?.name, "Radio Zwei", "richtiger Treffer")
                T.eq(station?.bitrateKbps, 192, "Bitrate übernommen")
                T.check(
                    server.requestPaths().first().startsWith("/json/stations/byuuid/22222222"),
                    "Pfad /json/stations/byuuid/<uuid>, war: ${server.requestPaths()}",
                )
            }
        }

        T.test("lookup: byUuid verwirft Treffer mit fremder UUID") {
            // Der Katalog antwortet mit einem anderen Sender (alter Index, kaputter Spiegel):
            // Dann gibt es keinen Treffer — statt irgendeinen Sender unterzuschieben.
            jsonServer(TWO_STATIONS).use { server ->
                val station = client(server).byUuid("33333333-3333-3333-3333-333333333333")
                T.eq(station, null, "kein Treffer bei fremder UUID")
            }
        }

        T.test("lookup: byUuid mit leerer UUID fragt gar nicht erst") {
            jsonServer(TWO_STATIONS).use { server ->
                T.eq(client(server).byUuid("   "), null, "null bei leerer UUID")
                T.eq(server.requests().size, 0, "keine Anfrage an den Katalog")
            }
        }

        T.test("lookup: reportClick zählt den Start und meldet Erfolg") {
            jsonServer("""{"ok":true,"message":"retrieved station url","stationuuid":"11111111-1111-1111-1111-111111111111"}""")
                .use { server ->
                    val ok = client(server).reportClick("11111111-1111-1111-1111-111111111111")
                    T.eq(ok, true, "Erfolg gemeldet")
                    T.eq(
                        server.requestPaths().first(),
                        "/json/url/11111111-1111-1111-1111-111111111111",
                        "Pfad /json/url/<uuid>",
                    )
                }
        }

        T.test("lookup: reportClick schluckt Serverfehler (best effort)") {
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("HTTP/1.1 500 Kaputt"))).use { server ->
                T.eq(client(server).reportClick("11111111-1111-1111-1111-111111111111"), false, "Fehler gemeldet")
            }
        }

        T.test("lookup: reportClick mit leerer UUID fragt gar nicht erst") {
            jsonServer("""{"ok":true}""").use { server ->
                T.eq(client(server).reportClick(""), false, "false bei leerer UUID")
                T.eq(server.requests().size, 0, "keine Anfrage an den Katalog")
            }
        }
    }
}
