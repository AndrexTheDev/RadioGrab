package app.radiograb.capture

/** Tests für das Parsen der Sender-Selbstauskunft. */
object StreamTitleTests {

    fun register() {
        T.test("title: einfaches Format 'Artist - Title'") {
            val parsed = requireNotNull(StreamTitleParser.parse("Miles Davis - So What"))
            T.eq(parsed.artist, "Miles Davis", "artist")
            T.eq(parsed.title, "So What", "title")
            T.eq(parsed.version, null, "version")
            T.near(parsed.confidence, 0.90, 0.001, "confidence")
        }

        T.test("title: en dash und Versions-Suffix") {
            val parsed = requireNotNull(StreamTitleParser.parse("Miles Davis – So What (Remastered)"))
            T.eq(parsed.artist, "Miles Davis", "artist")
            T.eq(parsed.title, "So What", "Titel ohne Suffix")
            T.eq(parsed.version, "Remastered", "version")
        }

        T.test("title: Voranstellung des Senders wird entfernt") {
            val parsed = requireNotNull(
                StreamTitleParser.parse("Radio Example: Depeche Mode - Personal Jesus", "Radio Example"),
            )
            T.eq(parsed.artist, "Depeche Mode", "artist")
            T.eq(parsed.title, "Personal Jesus", "title")
        }

        T.test("title: Key-Value-Form") {
            val parsed = requireNotNull(StreamTitleParser.parse("ARTIST: Miles Davis  TITLE: So What"))
            T.eq(parsed.artist, "Miles Davis", "artist")
            T.eq(parsed.title, "So What", "title")
        }

        T.test("title: 'Now playing:'-Präfix und Pipe-Trenner") {
            val parsed = requireNotNull(StreamTitleParser.parse("Now playing: Bill Evans | Waltz for Debby"))
            T.eq(parsed.artist, "Bill Evans", "artist")
            T.eq(parsed.title, "Waltz for Debby", "title")
        }

        T.test("title: erster Trenner gewinnt (Titel dürfen ' - ' enthalten)") {
            val parsed = requireNotNull(StreamTitleParser.parse("AC/DC - Back in Black - Live"))
            T.eq(parsed.artist, "AC/DC", "artist")
            T.eq(parsed.title, "Back in Black - Live", "title")
        }

        T.test("title: Mojibake wird repariert") {
            val broken = "MÃ¼nchen - Test"
            val parsed = requireNotNull(StreamTitleParser.parse(broken))
            T.eq(parsed.artist, "München", "artist")
        }

        T.test("title: Emoji und Sonderzeichen überleben") {
            val parsed = requireNotNull(StreamTitleParser.parse("Beyoncé - Crazy in Love 🎧"))
            T.eq(parsed.artist, "Beyoncé", "artist")
            T.eq(parsed.title, "Crazy in Love 🎧", "title")
        }

        T.test("title: URLs und leere Strings ergeben null") {
            T.eq(StreamTitleParser.parse("https://example.com/song/1234"), null, "URL")
            T.eq(StreamTitleParser.parse("   "), null, "leer")
            T.eq(StreamTitleParser.parse(""), null, "leer2")
        }

        T.test("title: ohne Trenner bleibt nur der Titel") {
            val parsed = requireNotNull(StreamTitleParser.parse("Werder Bremen gegen Bayern"))
            T.eq(parsed.artist, null, "artist")
            T.eq(parsed.title, "Werder Bremen gegen Bayern", "title")
            T.near(parsed.confidence, 0.55, 0.001, "confidence")
        }

        T.test("title: Steuerzeichen und Mehrfach-Leerzeichen werden normalisiert") {
            T.eq(StreamTitleParser.normalize("  A\u0000\u0007  -   B  "), "A - B", "normalisiert")
        }
    }
}
