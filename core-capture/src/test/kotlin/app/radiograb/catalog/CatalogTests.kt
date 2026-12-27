package app.radiograb.catalog

import app.radiograb.capture.FakeHttpServer
import app.radiograb.capture.T
import app.radiograb.json.Json
import app.radiograb.json.JsonException
import app.radiograb.json.JsonValue

/** Tests für JSON-Parser, Text-Client und den radio-browser-Katalog (M2-Vorleistung). */
object CatalogTests {

    private val STATION_JSON = """
        [
          {
            "stationuuid": "11111111-1111-1111-1111-111111111111",
            "name": "Radio Example – Jazz",
            "url": "http://stream.example/jazz-low",
            "url_resolved": "http://stream.example/jazz",
            "homepage": "https://example.org",
            "favicon": "https://example.org/favicon.ico",
            "tags": "jazz, smooth , ",
            "country": "Germany",
            "countrycode": "de",
            "language": "german",
            "codec": "MP3",
            "bitrate": 128,
            "hls": 0,
            "lastcheckok": 1,
            "clickcount": 4711,
            "votes": 12
          },
          {
            "stationuuid": "22222222-2222-2222-2222-222222222222",
            "name": "Radio Example – AAC",
            "url_resolved": "https://stream.example/aac",
            "tags": "",
            "codec": "AAC+",
            "bitrate": 64,
            "hls": 1,
            "lastcheckok": 1
          },
          {
            "stationuuid": "",
            "name": "Ohne UUID",
            "url_resolved": "http://stream.example/broken"
          },
          {
            "stationuuid": "33333333-3333-3333-3333-333333333333",
            "name": "Ohne URL",
            "url_resolved": ""
          }
        ]
    """.trimIndent()

    private fun jsonResponse(body: String) = FakeHttpServer.CannedResponse(
        statusLine = "HTTP/1.1 200 OK",
        headers = listOf("Content-Type" to "application/json; charset=utf-8"),
        body = body.toByteArray(Charsets.UTF_8),
    )

    private fun chunkedResponse(body: String): FakeHttpServer.CannedResponse {
        val chunks = body.chunked(20)
        val text = buildString {
            chunks.forEach { chunk ->
                append(Integer.toHexString(chunk.toByteArray(Charsets.UTF_8).size)).append("\r\n")
                append(chunk).append("\r\n")
            }
            append("0\r\n\r\n")
        }
        return FakeHttpServer.CannedResponse(
            statusLine = "HTTP/1.1 200 OK",
            headers = listOf("Content-Type" to "application/json", "Transfer-Encoding" to "chunked"),
            body = text.toByteArray(Charsets.UTF_8),
        )
    }

    private fun client(server: FakeHttpServer, mirrors: List<String> = listOf(server.baseUrl)) =
        RadioBrowserClient(
            http = HttpTextClient(),
            mirrors = mirrors,
            minIntervalMs = 0, // Tests sollen nicht warten
        )

    private fun failingServer() = FakeHttpServer(
        listOf(FakeHttpServer.CannedResponse("HTTP/1.1 503 Busy")),
    )

    fun register() {
        // ---------------------------------------------------------------- JSON

        T.test("json: Objekte, Arrays, Zahlen, Wahrheitswerte") {
            val value = Json.parse("""{"a":[1,2.5,-3e2],"b":{"c":true,"d":null},"e":"x"}""")
            T.eq(value.string("e"), "x", "String-Feld")
            T.eq(value.array("a")?.size, 3, "Array-Größe")
            T.eq((value.array("a")!![1] as JsonValue.Num).value, 2.5, "Dezimalzahl")
            T.eq((value.array("a")!![2] as JsonValue.Num).value, -300.0, "Exponent")
            T.eq(value.objectOrNull("b")?.bool("c"), true, "verschachteltes Bool")
            T.eq(value.objectOrNull("b")?.field("d"), JsonValue.Null, "null")
        }

        T.test("json: Escapes, Unicode und Surrogatpaare") {
            val value = Json.parse("""{"s":"a\"b\\c\/d\n\t\u00e4\ud83c\udfb5"}""")
            val text = value.string("s")!!
            T.check(text.contains("\"b\\c/d"), "Anführungszeichen und Backslash: $text")
            T.check(text.contains("\n") && text.contains("\t"), "Steuerzeichen")
            T.check(text.startsWith("a") && text.endsWith("\u00e4\uD83C\uDFB5"), "Umlaut und Emoji: $text")
            // Nach dem Zusammensetzen der Surrogate muss ein Codepoint außerhalb der BMP stehen.
            T.eq(java.lang.Character.codePointBefore(text, text.length), 0x1F3B5, "Emoji als Codepoint")
        }

        T.test("json: kaputtes JSON wird erkannt, nicht geraten") {
            for (bad in listOf("", "{", "[1,", "{\"a\":}", "{\"a\" 1}", "1 2", "{'a':1}", "nul")) {
                var thrown = false
                try {
                    Json.parse(bad)
                } catch (_: JsonException) {
                    thrown = true
                }
                T.check(thrown, "muss scheitern: '$bad'")
            }
            T.eq(Json.parseOrNull("<html>error</html>"), null, "HTML ist kein JSON")
        }

        // ---------------------------------------------------------------- Text-Client

        T.test("json: Text-Client liest Body mit Content-Length") {
            FakeHttpServer(listOf(jsonResponse("""{"ok":true}"""))).use { server ->
                val text = HttpTextClient().getText(server.baseUrl + "/json/x")
                T.eq(text, """{"ok":true}""", "Body vollständig")
                T.check(server.requests().first().contains("Accept: application/json"), "Accept-Header")
            }
        }

        T.test("json: Text-Client versteht chunked und UTF-8 mit BOM") {
            val body = """[{"stationuuid":"a","name":"Sender Ä"}]"""
            FakeHttpServer(listOf(chunkedResponse(body))).use { server ->
                val text = HttpTextClient().getText(server.baseUrl + "/json/stations/search")
                T.eq(text, body, "chunked korrekt zusammengesetzt")
            }
            val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "{\"a\":\"ö\"}".toByteArray()
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("Content-Type" to "application/json; charset=utf-8"),
                        bom,
                    ),
                ),
            ).use { server ->
                T.eq(HttpTextClient().getJson(server.baseUrl + "/x").string("a"), "ö", "BOM entfernt")
            }
        }

        // ---------------------------------------------------------------- Katalog

        T.test("catalog: Suche mappt Sender und lässt kaputte Einträge weg") {
            FakeHttpServer(listOf(jsonResponse(STATION_JSON))).use { server ->
                val stations = client(server).search(StationQuery(name = "jazz"))
                T.eq(stations.size, 2, "zwei brauchbare Sender")
                val first = stations[0]
                T.eq(first.name, "Radio Example – Jazz", "Name inkl. Gedankenstrich")
                T.eq(first.streamUrl, "http://stream.example/jazz", "url_resolved gewinnt")
                T.eq(first.countryCode, "DE", "Ländercode groß")
                T.eq(first.tags, listOf("jazz", "smooth"), "Tags getrimmt, leere raus")
                T.eq(first.bitrateKbps, 128, "Bitrate")
                T.eq(first.hls, false, "kein HLS")
                T.eq(first.clickCount, 4711, "Klicks")
                T.eq(first.lastCheckOk, true, "lastcheckok als Zahl")
                T.eq(stations[1].hls, true, "HLS-Flag als 1")
                T.eq(stations[1].codec, "AAC+", "Codec")
                T.check(stations[1].isDirectIcecast.not(), "HLS ist kein direkter Stream")
            }
        }

        T.test("catalog: Query-String enthält die Parameter in stabiler Reihenfolge") {
            val query = StationQuery(
                name = "Deutschlandfunk Nova",
                countryCode = "DE",
                tag = "talk",
                codec = "MP3",
                minBitrateKbps = 128,
                limit = 25,
                offset = 50,
            )
            val qs = query.toQueryString()
            T.check(qs.startsWith("name=Deutschlandfunk%20Nova&countrycode=DE&tag=talk&codec=MP3"), "Anfang: $qs")
            T.check(qs.contains("bitrateMin=128"), "Mindestbitrate")
            T.check(qs.contains("hidebroken=true"), "kaputte ausblenden")
            T.check(qs.contains("order=clickcount&reverse=true"), "Sortierung")
            T.check(qs.endsWith("limit=25&offset=50"), "Paging am Ende: $qs")
            T.check(!qs.contains("+"), "Leerzeichen als %20, nicht als +")
        }

        T.test("catalog: Anfrage geht an den Spiegel mit Pfad und User-Agent") {
            FakeHttpServer(listOf(jsonResponse("[]"))).use { server ->
                client(server).search(StationQuery(name = "jazz", limit = 10))
                val request = server.requests().single()
                T.check(
                    request.startsWith("GET /json/stations/search?name=jazz"),
                    "Pfad: ${request.lineSequence().first()}",
                )
                T.check(request.contains("User-Agent: RadioGrab/0.1"), "User-Agent mit App-Namen")
                T.check(request.contains("Accept: application/json"), "Accept")
            }
        }

        T.test("catalog: ausgefallener Spiegel wird übersprungen, der nächste antwortet") {
            val bad = failingServer()
            FakeHttpServer(listOf(jsonResponse(STATION_JSON))).use { good ->
                bad.use {
                    val catalog = client(good, mirrors = listOf(bad.baseUrl, good.baseUrl))
                    val stations = catalog.search(StationQuery())
                    T.eq(stations.size, 2, "Antwort vom zweiten Spiegel")
                    T.eq(catalog.activeMirror, good.baseUrl, "guter Spiegel wird gemerkt")
                    T.eq(bad.requests().size, 1, "erster Spiegel genau einmal gefragt")
                }
            }
        }

        T.test("catalog: alle Spiegel kaputt ergibt CatalogException, kein Crash") {
            val bad = failingServer()
            bad.use {
                val catalog = client(bad, mirrors = listOf(bad.baseUrl))
                var error: CatalogException? = null
                try {
                    catalog.search(StationQuery())
                } catch (e: CatalogException) {
                    error = e
                }
                T.check(error != null, "CatalogException erwartet")
                T.eq(error!!.statusCode, 503, "Statuscode durchgereicht")
            }
        }

        T.test("catalog: ungültiges JSON ist ein Katalogfehler, kein Parserabbruch") {
            FakeHttpServer(listOf(jsonResponse("<html>maintenance</html>"))).use { server ->
                var error: CatalogException? = null
                try {
                    client(server).search(StationQuery())
                } catch (e: CatalogException) {
                    error = e
                }
                T.check(error != null, "CatalogException erwartet")
            }
        }

        T.test("catalog: Rate-Limit hält eine Sekunde Abstand (ohne echtes Warten)") {
            val waits = mutableListOf<Long>()
            var now = 1_000L
            val client = RadioBrowserClient(
                http = HttpTextClient(),
                mirrors = listOf("http://127.0.0.1:1"), // wird nie erreicht: Anfrage scheitert vorher
                minIntervalMs = 1_000,
                clock = { now },
                sleeper = { waits += it; now += it },
            )
            // Zwei Anfragen, beide scheitern (Port 1) — gemessen wird nur der Abstand.
            runCatching { client.search(StationQuery()) }
            runCatching { client.search(StationQuery()) }
            T.eq(waits.size, 1, "genau einmal gewartet (${waits})")
            T.eq(waits.first(), 1_000L, "volle Sekunde")
        }

        T.test("catalog: Duplikate fliegen raus, erster Treffer gewinnt") {
            val base = CatalogStation(uuid = "1", name = "A", streamUrl = "https://Stream.Example/live/")
            val hostDup = CatalogStation(uuid = "2", name = "A (HLS)", streamUrl = "http://stream.example/live")
            val other = CatalogStation(uuid = "3", name = "B", streamUrl = "http://other.example/x")
            val catalog = RadioBrowserClient(minIntervalMs = 0)
            val unique = catalog.dedupe(listOf(base, hostDup, other))
            T.eq(unique.map { it.uuid }, listOf("1", "3"), "nur der erste Eintrag je Strom")
            T.eq(CatalogStation.normalizeUrl("HTTPS://user:pw@Host.Example/a/"), "host.example/a", "Normalisierung")
        }

        T.test("catalog: Paging rechnet das Offset weiter") {
            val page = RadioBrowserClient.SearchPage(
                stations = List(50) { CatalogStation(uuid = "$it", name = "S$it", streamUrl = "http://x/$it") },
                query = StationQuery(limit = 50, offset = 0),
            )
            T.eq(page.hasMore, true, "volle Seite ⇒ weiter")
            T.eq(page.next().offset, 50, "nächstes Offset")
            val empty = page.copy(stations = emptyList())
            T.eq(empty.hasMore, false, "leere Seite ⇒ Ende")
        }
    }
}
