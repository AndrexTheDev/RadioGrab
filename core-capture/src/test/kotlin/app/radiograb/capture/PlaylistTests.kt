package app.radiograb.capture

/** Tests für das Erkennen und Auflösen von Wiedergabelisten (reine Textlogik). */
object PlaylistTests {

    private const val BASE = "http://radio.example/lists/tunein.pls"

    private fun stream(body: String, baseUrl: String = BASE): String {
        val result = PlaylistResolver.parse(body, baseUrl)
        T.check(result is PlaylistResolver.Result.Stream, "Stream erwartet, war $result")
        return (result as PlaylistResolver.Result.Stream).url
    }

    fun register() {
        T.test("playlist: PLS mit File1 (absolut)") {
            val body = "[playlist]\r\nNumberOfEntries=2\r\nFile2=http://other.example/b\r\nFile1=http://radio.example/a\r\n"
            T.eq(stream(body), "http://radio.example/a", "niedrigster File-Index gewinnt")
        }

        T.test("playlist: PLS mit relativer URL und Kommentaren") {
            val body = "; Kommentar\r\n[Playlist]\r\nFile1=../stream/jazz.mp3\r\n"
            T.eq(stream(body), "http://radio.example/stream/jazz.mp3", "relativ aufgelöst")
        }

        T.test("playlist: M3U ohne HLS") {
            val body = "#EXTM3U\r\n#EXTINF:-1,Radio Example\r\nhttp://radio.example/live.mp3\r\n#EXTINF:-1,Zweiter\r\nhttp://radio.example/zwei.mp3\r\n"
            T.eq(stream(body), "http://radio.example/live.mp3", "erster Eintrag")
        }

        T.test("playlist: M3U mit relativer URL") {
            val body = "#EXTM3U\nstream/128.mp3\n"
            T.eq(stream(body), "http://radio.example/lists/stream/128.mp3", "relativ gegen Basis")
        }

        T.test("playlist: HLS-Manifest wird erkannt, aber nicht aufgelöst") {
            val body = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg1.aac\n"
            val result = PlaylistResolver.parse(body, "http://radio.example/hls/index.m3u8")
            T.check(result is PlaylistResolver.Result.Hls, "Hls erwartet, war $result")
            T.eq((result as PlaylistResolver.Result.Hls).url, "http://radio.example/hls/seg1.aac", "erste Segment-URL")
        }

        T.test("playlist: XSPF (XML) mit Entities") {
            val body = """
                <?xml version="1.0" encoding="UTF-8"?>
                <playlist version="1" xmlns="http://xspf.org/ns/0/">
                  <trackList>
                    <track><location>http://radio.example/stream?a=1&amp;b=2</location></track>
                  </trackList>
                </playlist>
            """.trimIndent()
            T.eq(stream(body), "http://radio.example/stream?a=1&b=2", "Entities aufgelöst")
        }

        T.test("playlist: ASX (Windows Media)") {
            val body = """
                <ASX version="3.0">
                  <ENTRY><REF HREF="http://radio.example/winamp.mp3" /></ENTRY>
                </ASX>
            """.trimIndent()
            T.eq(stream(body), "http://radio.example/winamp.mp3", "REF HREF")
        }

        T.test("playlist: reine URL als Antwort") {
            T.eq(stream("  http://radio.example/direkt.mp3 \r\n"), "http://radio.example/direkt.mp3", "Body = URL")
        }

        T.test("playlist: Binärdaten werden nicht als Liste missverstanden") {
            val mp3 = String(Fixtures.mp3Frame(), Charsets.ISO_8859_1)
            T.check(PlaylistResolver.parse(mp3, BASE) is PlaylistResolver.Result.NotAPlaylist, "MP3-Frame")
            T.check(
                PlaylistResolver.parse("ID3\u0004\u0000\u0000\u0000\u0000\u0000\u0000", BASE) is PlaylistResolver.Result.NotAPlaylist,
                "ID3-Kopf",
            )
            T.check(PlaylistResolver.parse("", BASE) is PlaylistResolver.Result.NotAPlaylist, "leer")
            T.check(PlaylistResolver.parse("   \r\n\t", BASE) is PlaylistResolver.Result.NotAPlaylist, "nur Whitespace")
        }

        T.test("playlist: BOM wird ignoriert") {
            val body = "\uFEFF#EXTM3U\r\nhttp://radio.example/x.mp3\r\n"
            T.eq(stream(body), "http://radio.example/x.mp3", "BOM + M3U")
        }

        T.test("playlist: looksLikePlaylist erkennt Listen, aber keine Streams") {
            T.check(PlaylistResolver.looksLikePlaylist("[playlist]\nFile1=http://a/b"), "PLS")
            T.check(PlaylistResolver.looksLikePlaylist("#EXTM3U\nhttp://a/b"), "M3U")
            T.check(!PlaylistResolver.looksLikePlaylist("\u00FF\u00FB\u0090\u0000dummy"), "MP3")
        }
    }
}
