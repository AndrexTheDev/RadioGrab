package app.radiograb.metadata

import java.net.URI

/**
 * Ein Abstands-Wächter **pro Host** (`docs/05` § 11).
 *
 * Die APIs, die wir benutzen, haben unterschiedliche Fair-Use-Regeln (MusicBrainz 1 req/s,
 * Deezer 50/5 s, AcoustID 3/s, radio-browser 1/s). Statt in jedem Client eine eigene Bremse zu
 * bauen, sitzt hier eine gemeinsame: Vor jeder Anfrage wird der Host aus der URL geholt und –
 * falls der letzte Aufruf zu kurz her ist – die fehlende Zeit gewartet. Uhr und `sleep` sind
 * injizierbar, damit Tests nicht wirklich schlafen.
 *
 * Bewusst **einfach** (kein Token-Bucket mit Burst): Radio-Metadaten werden höchstens alle 15 s
 * abgefragt, ein harter Mindestabstand ist da die ehrlichere Regel.
 */
class HostRateLimiter(
    /** Host → Mindestabstand in ms. Subdomains erben den Eintrag ihres Eltern-Hosts. */
    private val limits: Map<String, Long> = DEFAULT_LIMITS,
    private val defaultIntervalMs: Long = 1_000,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) },
) {

    private val lastCall = HashMap<String, Long>()

    /** Wartet, bis der Host wieder dran ist, und merkt den Aufruf. @return tatsächlich gewartet. */
    fun acquire(url: String): Long = acquireHost(hostOf(url))

    fun acquireHost(host: String): Long {
        val interval = intervalFor(host)
        val previous = lastCall[host]
        var waited = 0L
        if (previous != null) {
            val elapsed = clock() - previous
            if (elapsed in 0 until interval) {
                waited = interval - elapsed
                sleeper(waited)
            }
        }
        lastCall[host] = clock()
        return waited
    }

    fun intervalFor(host: String): Long {
        val clean = host.lowercase()
        limits[clean]?.let { return it }
        // api.musicbrainz.org erbt von musicbrainz.org
        limits.entries
            .filter { clean.endsWith("." + it.key) }
            .maxByOrNull { it.key.length }
            ?.let { return it.value }
        return defaultIntervalMs
    }

    /** Nur für Diagnose/Tests: wie lange der Host noch gesperrt ist. */
    fun remainingMs(host: String): Long {
        val previous = lastCall[host.lowercase()] ?: return 0
        val interval = intervalFor(host)
        val elapsed = clock() - previous
        return if (elapsed >= interval) 0 else interval - elapsed
    }

    companion object {
        /** Die Grenzen aus `docs/05` § 11 (in ms). */
        val DEFAULT_LIMITS: Map<String, Long> = mapOf(
            "musicbrainz.org" to 1_000,
            "coverartarchive.org" to 1_000,
            "api.deezer.com" to 100, // 50 Anfragen / 5 s
            "api.acoustid.org" to 333, // 3 / s
            "radio-browser.info" to 1_000,
        )

        fun hostOf(url: String): String = runCatching { URI(url).host ?: "" }.getOrDefault("").lowercase()
    }
}
