package app.radiograb.catalog

import app.radiograb.capture.T
import java.io.File
import java.nio.file.Files

/**
 * Kurzzeit-Cache des Katalogs (`docs/10` M2, „10-Minuten-Cache“).
 *
 * Wichtig sind drei Eigenschaften: Er darf **nichts Falsches** liefern (anderer Filter → anderer
 * Treffer), er darf **nicht ewig** liefern (TTL) und er darf eine **kaputte Datei** nicht als
 * Absturz behandeln.
 */
object CatalogCacheTests {

    private fun station(name: String, url: String = "http://radio.example/$name") = CatalogStation(
        uuid = "uuid-$name",
        name = name,
        streamUrl = url,
        homepage = "https://$name.example",
        tags = listOf("jazz", "talk"),
        country = "Germany",
        countryCode = "DE",
        language = "german",
        codec = "MP3",
        bitrateKbps = 128,
        hls = false,
        lastCheckOk = true,
        clickCount = 42,
        votes = 7,
    )

    private fun file(): File = File(Files.createTempDirectory("radiograb-cache").toFile(), "catalog-cache.txt")

    private fun cache(target: File?, now: () -> Long) = CatalogCache(file = target, clock = now)

    fun register() {
        T.test("cache: Treffer kommt aus der Datei zurueck (gleiche Felder)") {
            val target = file()
            var now = 1_000_000L
            val first = cache(target) { now }
            val stations = listOf(station("a"), station("b"))
            first.put(StationQuery(name = "jazz"), stations)
            T.check(target.isFile, "Datei angelegt")

            // Neue Instanz = App-Neustart: muss aus der Datei lesen.
            val second = cache(target) { now }
            val hit = second.get(StationQuery(name = "jazz"))
            T.eq(hit?.size, 2, "zwei Sender")
            T.eq(hit!![0].name, "a", "Name erhalten")
            T.eq(hit[0].streamUrl, "http://radio.example/a", "Adresse erhalten")
            T.eq(hit[0].tags, listOf("jazz", "talk"), "Tags erhalten")
            T.eq(hit[0].bitrateKbps, 128, "Bitrate erhalten")
            T.eq(hit[0].codec, "MP3", "Codec erhalten")
            T.eq(hit[0].clickCount, 42, "Aufrufe erhalten")
        }

        T.test("cache: anderer Filter ist ein anderer Eintrag") {
            val target = file()
            var now = 1_000_000L
            val c = cache(target) { now }
            c.put(StationQuery(name = "jazz"), listOf(station("a")))
            T.check(c.get(StationQuery(name = "jazz", limit = 10)) == null, "limit aendert den Schluessel")
            T.check(c.get(StationQuery(name = "rock")) == null, "anderer Name")
            T.eq(c.get(StationQuery(name = "jazz"))?.size, 1, "gleicher Filter trifft")
        }

        T.test("cache: nach zehn Minuten verfaellt der Eintrag") {
            val target = file()
            var now = 1_000_000L
            val c = cache(target) { now }
            c.put(StationQuery(name = "jazz"), listOf(station("a")))
            now += 9 * 60 * 1000L
            T.check(c.get(StationQuery(name = "jazz")) != null, "nach 9 Minuten noch da")
            now += 2 * 60 * 1000L
            T.check(c.get(StationQuery(name = "jazz")) == null, "nach 11 Minuten weg")
            T.eq(c.size, 0, "Eintrag entfernt")
        }

        T.test("cache: abgelaufene Eintraege ueberleben den Neustart nicht") {
            val target = file()
            var now = 1_000_000L
            cache(target) { now }.put(StationQuery(name = "jazz"), listOf(station("a")))
            now += CatalogCache.DEFAULT_TTL_MS + 1
            val fresh = cache(target) { now }
            T.eq(fresh.size, 0, "nicht geladen")
            T.check(fresh.get(StationQuery(name = "jazz")) == null, "kein Treffer")
        }

        T.test("cache: zwölf Eintraege sind das Maximum, der aelteste fliegt") {
            val target = file()
            var now = 1_000_000L
            val c = cache(target) { now }
            repeat(CatalogCache.DEFAULT_MAX_ENTRIES + 2) { i ->
                now += 1_000
                c.put(StationQuery(name = "q$i"), listOf(station("s$i")))
            }
            T.eq(c.size, CatalogCache.DEFAULT_MAX_ENTRIES, "gekappt")
            T.check(c.get(StationQuery(name = "q0")) == null, "aeltester weg")
            T.check(c.get(StationQuery(name = "q13")) != null, "neuester da")
        }

        T.test("cache: kaputte Datei wird ignoriert, nicht als Absturz") {
            val target = file()
            target.writeText("kein Format\n@@kaputt\n1\t2\t3\n")
            val c = cache(target) { 1_000_000L }
            T.eq(c.size, 0, "nichts geladen")
            T.check(c.get(StationQuery(name = "jazz")) == null, "kein Treffer")
            // Und danach wieder benutzbar.
            c.put(StationQuery(name = "jazz"), listOf(station("a")))
            T.eq(c.get(StationQuery(name = "jazz"))?.size, 1, "schreibt wieder")
        }

        T.test("cache: ohne Datei arbeitet er nur im Speicher") {
            var now = 5L
            val c = cache(null) { now }
            c.put(StationQuery(name = "jazz"), listOf(station("a")))
            T.eq(c.get(StationQuery(name = "jazz"))?.size, 1, "im Speicher")
            c.clear()
            T.eq(c.size, 0, "geleert")
        }
    }
}
