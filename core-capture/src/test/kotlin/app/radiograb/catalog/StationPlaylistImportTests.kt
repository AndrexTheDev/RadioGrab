package app.radiograb.catalog

import app.radiograb.capture.T

/**
 * Import von Senderlisten (`.m3u`/`.m3u8`/`.pls`) — reine Textlogik, kein Netz.
 *
 * Die Fälle sind die, die in echten Listen vorkommen: Attribute vor dem Namen, Windows-Zeilenenden,
 * relative Pfade, doppelte Adressen, `file://` und HLS-Manifeste.
 */
object StationPlaylistImportTests {

    fun register() {
        T.test("import: M3U mit EXTINF-Attributen und Windows-Zeilenenden") {
            val text = "#EXTM3U\r\n" +
                "#EXTINF:-1 tvg-id=\"jazz\" group-title=\"Jazz\",Radio Beispiel 1\r\n" +
                "http://radio.example/one.mp3\r\n" +
                "#EXTINF:-1,Radio Beispiel 2\r\n" +
                "http://radio.example/two.aac\r\n"
            val result = StationPlaylistImport.parse(text)
            T.eq(result.stations.size, 2, "zwei Sender")
            T.eq(result.stations[0].name, "Radio Beispiel 1", "Name aus EXTINF")
            T.eq(result.stations[1].streamUrl, "http://radio.example/two.aac", "Adresse unveraendert")
            T.eq(result.stations[1].uuid, "http://radio.example/two.aac", "uuid = Adresse (stabil)")
            T.eq(result.skipped, 0, "nichts uebersprungen")
        }

        T.test("import: reine URL-Liste bekommt den Host als Namen") {
            val text = "http://www.radio.example/live\nhttps://zwei.example:8000/\n"
            val result = StationPlaylistImport.parse(text)
            T.eq(result.stations.size, 2, "zwei Sender")
            T.eq(result.stations[0].name, "radio.example", "www. entfernt")
            T.eq(result.stations[1].name, "zwei.example", "Port stoert nicht")
        }

        T.test("import: PLS mit Title/File in beliebiger Reihenfolge") {
            val text = "[playlist]\r\nTitle2=Zweiter\r\nTitle1=Erster\r\nNumberOfEntries=2\r\n" +
                "File2=http://radio.example/b.mp3\r\nFile1=http://radio.example/a.mp3\r\n"
            val result = StationPlaylistImport.parse(text)
            T.eq(result.stations.size, 2, "zwei Sender")
            T.eq(result.stations[0].name, "Erster", "File1 zuerst")
            T.eq(result.stations[0].streamUrl, "http://radio.example/a.mp3", "File1-Adresse")
            T.eq(result.stations[1].name, "Zweiter", "Title2 zugeordnet")
        }

        T.test("import: Doppelte und Nicht-HTTP-Zeilen werden gezaehlt, nicht uebernommen") {
            val text = "#EXTM3U\n" +
                "http://radio.example/a.mp3\n" +
                "http://radio.example/a.mp3\n" +
                "stream/lokal.mp3\n" +
                "file:///sdcard/musik.mp3\n" +
                "https://radio.example/b.mp3\n"
            val result = StationPlaylistImport.parse(text)
            T.eq(result.stations.size, 2, "nur die zwei echten Adressen")
            T.eq(result.duplicates, 1, "Dublette erkannt")
            T.eq(result.skipped, 2, "relativ und file:// uebersprungen")
        }

        T.test("import: Obergrenze kappt die Liste und meldet es") {
            val text = (1..5).joinToString("\n") { "http://radio.example/$it.mp3" }
            val result = StationPlaylistImport.parse(text, limit = 3)
            T.eq(result.stations.size, 3, "gekappt")
            T.eq(result.truncated, 2, "zwei nicht uebernommen")
        }

        T.test("import: HLS-Manifest ist keine Senderliste") {
            val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n#EXTINF:10,\nseg1.aac\n"
            val result = StationPlaylistImport.parse(text)
            T.check(result.hls, "als HLS erkannt")
            T.eq(result.stations.size, 0, "keine Sender")
        }

        T.test("import: leerer Inhalt aendert nichts") {
            T.eq(StationPlaylistImport.parse("").stations.size, 0, "leer")
            T.eq(StationPlaylistImport.parse("   \n\n").stations.size, 0, "nur Leerraum")
        }
    }
}
