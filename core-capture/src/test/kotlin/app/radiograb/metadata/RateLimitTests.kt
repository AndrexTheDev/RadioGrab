package app.radiograb.metadata

import app.radiograb.capture.T

/**
 * Tests für den Abstands-Wächter, die über den einen bestehenden Fall („hält den Abstand pro Host
 * ein“) hinausgehen: die **Vererbung** an Subdomains, die Auswahl des genauesten Eintrags und die
 * Frage, ob wirklich genau die fehlende Zeit gewartet wird.
 *
 * Warum das zählt: Die APIs sperren bei zu vielen Anfragen (MusicBrainz 1 req/s). Ein Fehler hier
 * fällt im Betrieb erst auf, wenn der Sender schon 503 liefert.
 */
object RateLimitTests {

    private val DEFAULTS = HostRateLimiter.DEFAULT_LIMITS

    fun register() {
        T.test("rate: Subdomain erbt die Grenze ihres Eltern-Hosts") {
            val limiter = HostRateLimiter(limits = mapOf("musicbrainz.org" to 1_000L), defaultIntervalMs = 500)
            T.eq(limiter.intervalFor("api.musicbrainz.org"), 1_000L, "api.musicbrainz.org erbt von musicbrainz.org")
            T.eq(limiter.intervalFor("MUSICBRAINZ.ORG"), 1_000L, "Groß-/Kleinschreibung egal")
            T.eq(limiter.intervalFor("www.api.musicbrainz.org"), 1_000L, "auch zwei Ebenen tiefer")
            T.eq(limiter.intervalFor("example.org"), 500L, "fremder Host bekommt den Standard")
        }

        T.test("rate: der längste passende Eintrag gewinnt") {
            val limiter = HostRateLimiter(
                limits = mapOf("deezer.com" to 900L, "api.deezer.com" to 100L),
                defaultIntervalMs = 500,
            )
            T.eq(limiter.intervalFor("api.deezer.com"), 100L, "genauer Eintrag schlägt Eltern-Eintrag")
            T.eq(limiter.intervalFor("cdn.deezer.com"), 900L, "andere Subdomain erbt den Eltern-Eintrag")
        }

        T.test("rate: Musikbrainz-Grenze aus der Standardliste ist eine Sekunde") {
            T.eq(DEFAULTS["musicbrainz.org"], 1_000L, "MusicBrainz 1/s")
            T.eq(DEFAULTS["api.deezer.com"], 100L, "Deezer 50/5 s")
            T.eq(
                HostRateLimiter().intervalFor("coverartarchive.org"),
                1_000L,
                "Standardliste wird ohne Argument benutzt",
            )
        }

        T.test("rate: acquire wartet genau die fehlende Zeit und merkt den Aufruf") {
            var now = 1_000L
            val waits = mutableListOf<Long>()
            val limiter = HostRateLimiter(
                limits = mapOf("example.org" to 1_000L),
                clock = { now },
                sleeper = { ms ->
                    waits += ms
                    now += ms // die Uhr läuft beim Warten mit
                },
            )

            T.eq(limiter.acquire("http://example.org/a"), 0L, "erster Aufruf wartet nicht")
            T.eq(limiter.remainingMs("example.org"), 1_000L, "danach ist der Host eine Sekunde gesperrt")

            now += 400
            T.eq(limiter.remainingMs("example.org"), 600L, "Restzeit nach 400 ms")
            T.eq(limiter.acquire("http://example.org/b"), 600L, "zweiter Aufruf wartet die Restzeit")
            T.eq(waits, listOf(600L), "genau einmal geschlafen")
            T.eq(limiter.remainingMs("example.org"), 1_000L, "nach dem Warten wieder voll gesperrt")

            T.eq(limiter.acquire("http://other.example/a"), 0L, "anderer Host ist unabhängig")
            T.eq(limiter.remainingMs("example.org"), 1_000L, "der erste Host bleibt gesperrt")
        }

        T.test("rate: acquire schläft nicht, wenn der Abstand längst vorbei ist") {
            var now = 0L
            var slept = 0L
            val limiter = HostRateLimiter(
                limits = mapOf("example.org" to 1_000L),
                clock = { now },
                sleeper = { ms -> slept += ms },
            )
            limiter.acquire("http://example.org/a")
            now = 5_000
            T.eq(limiter.acquire("http://example.org/b"), 0L, "kein Warten nach 5 s")
            T.eq(slept, 0L, "nie geschlafen")
            T.eq(limiter.remainingMs("example.org"), 1_000L, "Aufruf wurde trotzdem gemerkt")
        }

        T.test("rate: Host aus der URL, kaputte URL ergibt leeren Host") {
            T.eq(
                HostRateLimiter.hostOf("https://API.Deezer.com/x/y"),
                "api.deezer.com",
                "Host kleingeschrieben, Port und Pfad fallen weg",
            )
            T.eq(HostRateLimiter.hostOf("http://127.0.0.1:8000/stream"), "127.0.0.1", "IP-Adresse bleibt")
            T.eq(HostRateLimiter.hostOf("kein-url"), "", "Unsinn ergibt leeren Host statt Ausnahme")
            T.eq(HostRateLimiter.hostOf(""), "", "leere Eingabe ergibt leeren Host")
        }
    }
}
