package app.radiograb.capture

import java.io.ByteArrayOutputStream

/** Tests für den eigenen HTTP/ICY-Client und den Wiedergabelisten-Auflöser (lokale Sockets). */
object HttpTests {

    private fun icyHeaders(metaInt: Int = 2000) = listOf(
        "icy-name" to "Radio Example",
        "icy-br" to "128",
        "content-type" to "audio/mpeg",
        "icy-metaint" to metaInt.toString(),
    )

    private fun readAll(stream: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    fun register() {
        T.test("http: ICY 200 OK wird gelesen, Anfrage enthält die Pflicht-Header") {
            val audio = Fixtures.concatenate(List(4) { Fixtures.mp3Frame() })
            FakeHttpServer(
                listOf(FakeHttpServer.CannedResponse("ICY 200 OK", icyHeaders(), audio)),
            ).use { server ->
                IcyHttpClient(readTimeoutMs = 3_000).open(server.baseUrl + "/jazz?bitrate=128").use { conn ->
                    T.check(conn.head.isShoutcastV1, "SHOUTcast-v1-Statuszeile erkannt")
                    T.eq(conn.head.statusCode, 200, "Statuscode")
                    T.eq(conn.head.metaInt, 2000, "icy-metaint")
                    T.eq(conn.head.stationName, "Radio Example", "icy-name")
                    T.eq(conn.head.bitrateKbps, 128, "icy-br")
                    T.bytesEq(readAll(conn.stream), audio, "Body vollständig")
                }
                val request = server.requests().single()
                T.check(request.startsWith("GET /jazz?bitrate=128 HTTP/1.1"), "Request-Zeile: ${request.lineSequence().first()}")
                T.check(request.contains("Icy-MetaData: 1", ignoreCase = true), "Icy-MetaData angefordert")
                T.check(request.contains("User-Agent: RadioGrab", ignoreCase = true), "User-Agent gesetzt")
                T.check(request.contains("Host: 127.0.0.1:${server.port}"), "Host mit Port")
            }
        }

        T.test("http: HTTP/1.1-Antwort ohne ICY-Metadaten") {
            val audio = Fixtures.concatenate(List(3) { Fixtures.mp3Frame() })
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "audio/mpeg", "ice-audio-info" to "bitrate=128"),
                        audio,
                    ),
                ),
            ).use { server ->
                IcyHttpClient(readTimeoutMs = 3_000).open(server.baseUrl + "/stream").use { conn ->
                    T.check(!conn.head.isShoutcastV1, "normales HTTP")
                    T.eq(conn.head.metaInt, 0, "kein metaint")
                    T.bytesEq(readAll(conn.stream), audio, "Body vollständig")
                }
            }
        }

        T.test("http: Weiterleitungskette (relativ und absolut) wird aufgelöst") {
            val audio = Fixtures.concatenate(List(2) { Fixtures.mp3Frame() })
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("HTTP/1.1 302 Found", listOf("location" to "/step2")),
                    FakeHttpServer.CannedResponse("HTTP/1.1 301 Moved", listOf("location" to "{base}/final")),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icyHeaders(), audio),
                ),
            ).use { server ->
                IcyHttpClient(readTimeoutMs = 3_000).open(server.baseUrl + "/start").use { conn ->
                    T.eq(conn.url, server.baseUrl + "/final", "finale URL")
                    T.bytesEq(readAll(conn.stream), audio, "Body nach zwei Weiterleitungen")
                }
                T.eq(server.requestPaths(), listOf("/start", "/step2", "/final"), "angefragte Pfade")
            }
        }

        T.test("http: Weiterleitungsschleife wird erkannt") {
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse("HTTP/1.1 302 Found", listOf("location" to "/b")),
                    FakeHttpServer.CannedResponse("HTTP/1.1 302 Found", listOf("location" to "/a")),
                ),
            ).use { server ->
                T.throws(IcyHttpException::class.java, "Schleife") {
                    IcyHttpClient(readTimeoutMs = 3_000, maxRedirects = 10).open(server.baseUrl + "/a").close()
                }
            }
        }

        T.test("http: 404 wird als IcyHttpException mit Code und URL gemeldet") {
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("HTTP/1.1 404 Not Found"))).use { server ->
                var caught: IcyHttpException? = null
                try {
                    IcyHttpClient(readTimeoutMs = 3_000).open(server.baseUrl + "/fehlt").close()
                } catch (e: IcyHttpException) {
                    caught = e
                }
                val error = requireNotNull(caught)
                T.eq(error.statusCode, 404, "Statuscode")
                T.check(error.url.endsWith("/fehlt"), "URL in der Meldung (${error.url})")
                T.check(error.message!!.contains("404"), "Meldung nennt Code (${error.message})")
            }
        }

        T.test("http: zu viele Weiterleitungen") {
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("HTTP/1.1 302 Found", listOf("location" to "/x"))))
                .use { server ->
                    T.throws(IcyHttpException::class.java, "Limit") {
                        IcyHttpClient(readTimeoutMs = 3_000, maxRedirects = 2).open(server.baseUrl + "/a").close()
                    }
                }
        }

        T.test("http: URL ohne Schema wird ergänzt") {
            val audio = Fixtures.concatenate(List(2) { Fixtures.mp3Frame() })
            FakeHttpServer(listOf(FakeHttpServer.CannedResponse("ICY 200 OK", icyHeaders(), audio))).use { server ->
                IcyHttpClient(readTimeoutMs = 3_000).open("127.0.0.1:${server.port}/x").use { conn ->
                    T.eq(conn.head.metaInt, 2000, "Stream erreicht")
                }
            }
        }

        // ------------------------------------------------------------ StreamOpener

        T.test("opener: PLS-Liste wird aufgelöst, Audio bleibt vollständig") {
            val audio = Fixtures.concatenate(List(5) { Fixtures.mp3Frame() })
            val server = FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "audio/x-scpls"),
                        "[playlist]\r\nNumberOfEntries=1\r\nFile1=/stream\r\nTitle1=Jazz\r\n".toByteArray(),
                    ),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icyHeaders(), audio),
                ),
            )
            server.use {
                StreamOpener(IcyHttpClient(readTimeoutMs = 3_000)).open(server.baseUrl + "/tunein.pls").use { opened ->
                    T.eq(opened.url, server.baseUrl + "/stream", "Stream-URL")
                    T.eq(opened.playlistUrl, server.baseUrl + "/tunein.pls", "Herkunfts-Liste")
                    T.eq(opened.metaInt, 2000, "Metadatenintervall")
                    T.bytesEq(readAll(opened.stream), audio, "Audio-Bytes vollständig")
                }
            }
        }

        T.test("opener: M3U mit relativer URL") {
            val audio = Fixtures.concatenate(List(3) { Fixtures.mp3Frame() })
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "audio/x-mpegurl"),
                        "#EXTM3U\r\n#EXTINF:-1,Radio Example\r\nstream/128.mp3\r\n".toByteArray(),
                    ),
                    FakeHttpServer.CannedResponse("ICY 200 OK", icyHeaders(), audio),
                ),
            ).use { server ->
                StreamOpener(IcyHttpClient(readTimeoutMs = 3_000)).open(server.baseUrl + "/listen/liste.m3u").use { opened ->
                    T.eq(opened.url, server.baseUrl + "/listen/stream/128.mp3", "relativ aufgelöste URL")
                    T.bytesEq(readAll(opened.stream), audio, "Audio-Bytes vollständig")
                }
            }
        }

        T.test("opener: HLS-Manifest wird klar abgelehnt") {
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "application/vnd.apple.mpegurl"),
                        "#EXTM3U\r\n#EXT-X-VERSION:3\r\n#EXT-X-STREAM-INF:BANDWIDTH=128000\r\nlow.m3u8\r\n".toByteArray(),
                    ),
                ),
            ).use { server ->
                var message: String? = null
                try {
                    StreamOpener(IcyHttpClient(readTimeoutMs = 3_000)).open(server.baseUrl + "/hls/master.m3u8").close()
                } catch (e: UnsupportedStreamException) {
                    message = e.message
                }
                T.check(message != null, "UnsupportedStreamException geworfen")
                T.check(message!!.contains("HLS"), "Meldung nennt HLS ($message)")
            }
        }

        T.test("opener: Stream ohne metaint wird nicht als Liste verwechselt") {
            val audio = Fixtures.concatenate(List(6) { Fixtures.mp3Frame() })
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "audio/mpeg"),
                        audio,
                    ),
                ),
            ).use { server ->
                StreamOpener(IcyHttpClient(readTimeoutMs = 3_000)).open(server.baseUrl + "/stream").use { opened ->
                    T.eq(opened.playlistUrl, null, "keine Liste beteiligt")
                    T.bytesEq(readAll(opened.stream), audio, "Sniff-Bytes werden vorangestellt, nichts fehlt")
                }
            }
        }

        T.test("opener: Endlosschleife aus Listen wird begrenzt") {
            FakeHttpServer(
                listOf(
                    FakeHttpServer.CannedResponse(
                        "HTTP/1.1 200 OK",
                        listOf("content-type" to "audio/x-mpegurl"),
                        "#EXTM3U\r\n/loop.m3u\r\n".toByteArray(),
                    ),
                ),
            ).use { server ->
                T.throws(UnsupportedStreamException::class.java, "Listen-Schleife") {
                    StreamOpener(IcyHttpClient(readTimeoutMs = 3_000), maxPlaylistHops = 2)
                        .open(server.baseUrl + "/loop.m3u").close()
                }
            }
        }
    }
}
