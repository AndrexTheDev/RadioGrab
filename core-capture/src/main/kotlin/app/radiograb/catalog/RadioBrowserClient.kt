package app.radiograb.catalog

import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import java.net.URLEncoder

/** Was ein Sender im Katalog ist — nur die Felder, die die App wirklich zeigt/filtert. */
data class CatalogStation(
    val uuid: String,
    val name: String,
    /** `url_resolved` — die vom Katalog bereits aufgelöste Adresse (bevorzugt). */
    val streamUrl: String,
    val homepage: String? = null,
    val faviconUrl: String? = null,
    val tags: List<String> = emptyList(),
    val country: String? = null,
    val countryCode: String? = null,
    val language: String? = null,
    val codec: String? = null,
    val bitrateKbps: Int = 0,
    val hls: Boolean = false,
    val lastCheckOk: Boolean = true,
    val clickCount: Int = 0,
    val votes: Int = 0,
) {
    /** Mehr als eine Spur? Für die Aufnahme entscheidend (HLS wird noch nicht unterstützt). */
    val isDirectIcecast: Boolean get() = !hls && streamUrl.startsWith("http", ignoreCase = true)

    /** Normalisierter Schlüssel für die Duplikaterkennung (Katalog führt dieselbe URL mehrfach). */
    fun dedupeKey(): String = normalizeUrl(streamUrl)

    companion object {
        internal fun normalizeUrl(url: String): String = url.trim()
            .lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .removeSuffix("/")
            .substringAfter('@') // User:Passwort@ weg, kommt bei Katalogeinträgen vor
    }
}

enum class StationOrder(val apiValue: String) {
    CLICK_COUNT("clickcount"),
    CLICK_TREND("clicktrend"),
    VOTES("votes"),
    NAME("name"),
    BITRATE("bitrate"),
    RANDOM("random"),
}

/**
 * Suchanfrage an den Katalog. Defaults sind die des Projekts: kaputte Sender ausblenden, nach
 * Beliebtheit sortieren, 50 Treffer pro Seite (`hidebroken`, `order=clickcount`, `reverse=true`).
 */
data class StationQuery(
    val name: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
    val state: String? = null,
    val language: String? = null,
    val tag: String? = null,
    val codec: String? = null,
    val minBitrateKbps: Int? = null,
    val maxBitrateKbps: Int? = null,
    val onlyHttps: Boolean? = null,
    val hideBroken: Boolean = true,
    val order: StationOrder = StationOrder.CLICK_COUNT,
    val reverse: Boolean = true,
    val limit: Int = 50,
    val offset: Int = 0,
) {
    init {
        require(limit in 1..500) { "limit must be within 1..500" }
        require(offset >= 0) { "offset must be >= 0" }
    }

    /** Query-String in der Reihenfolge, in der ihn der Katalog erwartet (stabil ⇒ cachebar). */
    fun toQueryString(): String {
        val parts = ArrayList<Pair<String, String>>()
        name?.takeIf { it.isNotBlank() }?.let { parts += "name" to it }
        country?.takeIf { it.isNotBlank() }?.let { parts += "country" to it }
        countryCode?.takeIf { it.isNotBlank() }?.let { parts += "countrycode" to it }
        state?.takeIf { it.isNotBlank() }?.let { parts += "state" to it }
        language?.takeIf { it.isNotBlank() }?.let { parts += "language" to it }
        tag?.takeIf { it.isNotBlank() }?.let { parts += "tag" to it }
        codec?.takeIf { it.isNotBlank() }?.let { parts += "codec" to it }
        minBitrateKbps?.let { parts += "bitrateMin" to it.toString() }
        maxBitrateKbps?.let { parts += "bitrateMax" to it.toString() }
        onlyHttps?.let { parts += "is_https" to if (it) "true" else "false" }
        parts += "order" to order.apiValue
        parts += "reverse" to if (reverse) "true" else "false"
        parts += "hidebroken" to if (hideBroken) "true" else "false"
        parts += "limit" to limit.toString()
        parts += "offset" to offset.toString()
        return parts.joinToString("&") { (k, v) -> "$k=" + encode(v) }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

/**
 * Client für **radio-browser.info** (Senderkatalog, ~50 000 Sender, kein API-Key).
 *
 * Was hier bewusst drin ist (und in Tests festgenagelt wird):
 *  * **Mirror-Failover** — die Community betreibt mehrere Spiegel; ein 5xx/Timeout wechselt zum
 *    nächsten, der erfolgreiche bleibt „der aktuelle“ und wird zuerst gefragt.
 *  * **Rate-Limit** — höchstens eine Anfrage pro Sekunde (`docs/05` § 11: Fair Use). Uhr und
 *    `sleep` sind injizierbar, damit Tests nicht wirklich warten.
 *  * **User-Agent mit App-Namen** — Pflicht laut Katalog-Betreibern (`docs/09`), kein Geräte-ID.
 *  * **Tolerantes Mapping** — fehlende/falsch typisierte Felder werden übersprungen, ein kaputter
 *    Eintrag killt nicht die ganze Seite.
 *  * **Duplikate** — derselbe Strom taucht mehrfach auf; `dedupeKey` (URL-normalisiert) entfernt sie.
 */
class RadioBrowserClient(
    private val http: HttpTextClient = HttpTextClient(),
    private val mirrors: List<String> = DEFAULT_MIRRORS,
    private val userAgent: String = DEFAULT_USER_AGENT,
    /** Mindestabstand zwischen zwei Anfragen (Fair Use). */
    private val minIntervalMs: Long = 1_000,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { ms -> if (ms > 0) Thread.sleep(ms) },
    /** Kurzzeit-Cache (10 Minuten, `CatalogCache`); `null` = immer ans Netz. */
    private val cache: CatalogCache? = null,
) {

    private var preferredMirror = 0
    private var lastRequestAt = Long.MIN_VALUE

    /** Welcher Spiegel zuletzt geantwortet hat (Diagnose/„Danke an radio-browser“). */
    val activeMirror: String? get() = mirrors.getOrNull(preferredMirror)

    fun search(query: StationQuery): List<CatalogStation> = searchPage(query).stations

    /** Eine Seite inklusive Angabe, ob es weitergeht (Paging im UI). */
    data class SearchPage(val stations: List<CatalogStation>, val query: StationQuery) {
        val hasMore: Boolean get() = stations.size >= query.limit
        fun next(): StationQuery = query.copy(offset = query.offset + query.limit)
    }

    /**
     * @param fresh `true` ignoriert den Cache („neu laden“ nach einem Fehlversuch oder wenn der
     *   Nutzer ausdrücklich aktuelle Daten will).
     */
    fun searchPage(query: StationQuery, fresh: Boolean = false): SearchPage {
        if (!fresh) {
            cache?.get(query)?.let { hit -> return SearchPage(hit, query) }
        }
        val path = "/json/stations/search?" + query.toQueryString()
        val text = requestWithFailover(path)
        val stations = parseStations(text)
        // Nur Treffer werden gespeichert: Ein Fehlversuch (Exception oben) kommt hier nie an.
        cache?.put(query, stations)
        return SearchPage(stations, query)
    }

    /** Direkter Treffer auf eine bekannte `stationuuid` (Favoriten auffrischen). */
    fun byUuid(uuid: String): CatalogStation? {
        if (uuid.isBlank()) return null
        val text = requestWithFailover("/json/stations/byuuid/" + urlEncode(uuid))
        return parseStations(text).firstOrNull { it.uuid == uuid }
    }

    /** Für den Katalog-Betreiber relevante Zählung; bewusst „best effort“ (Fehler werden geschluckt). */
    fun reportClick(uuid: String): Boolean {
        if (uuid.isBlank()) return false
        return runCatching {
            requestWithFailover("/json/url/" + urlEncode(uuid))
            true
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- Intern

    // Bewusst `Exception` (detekt: `TooGenericExceptionCaught`): Beim Mirror-Failover ist jeder
    // Fehler ein Grund, den nächsten Server zu probieren — der letzte Fehler wird mitgegeben.
    @Suppress("TooGenericExceptionCaught")
    private fun requestWithFailover(path: String): String {
        if (mirrors.isEmpty()) throw CatalogException("no catalog mirrors configured")
        var lastError: Throwable? = null
        for (i in mirrors.indices) {
            val index = (preferredMirror + i) % mirrors.size
            val url = mirrors[index].trimEnd('/') + path
            throttle()
            try {
                val text = http.getText(url, mapOf("User-Agent" to userAgent))
                preferredMirror = index
                return text
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw CatalogException(
            "all catalog mirrors failed: ${lastError?.message}",
            statusCode = (lastError as? app.radiograb.capture.IcyHttpException)?.statusCode ?: 0,
            cause = lastError,
        )
    }

    private fun throttle() {
        val now = clock()
        if (lastRequestAt != Long.MIN_VALUE) {
            val elapsed = now - lastRequestAt
            if (elapsed in 0 until minIntervalMs) sleeper(minIntervalMs - elapsed)
        }
        lastRequestAt = clock()
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** JSON-Seite → Sender; kaputte Einträge fallen einzeln raus (kein „alles oder nichts“). */
    fun parseStations(text: String): List<CatalogStation> {
        val root = Json.parseOrNull(text) ?: throw CatalogException("catalog answered with invalid JSON")
        val items = root.asArray() ?: throw CatalogException("catalog answered with no station list")
        return items.mapNotNull { toStation(it) }
    }

    fun toStation(value: JsonValue): CatalogStation? {
        val uuid = value.string("stationuuid")?.takeIf { it.isNotBlank() } ?: return null
        val name = (value.string("name") ?: value.string("stationname"))?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val streamUrl = (value.string("url_resolved")?.takeIf { it.isNotBlank() }
            ?: value.string("url")?.takeIf { it.isNotBlank() })
            ?: return null
        return CatalogStation(
            uuid = uuid,
            name = name,
            streamUrl = streamUrl.trim(),
            homepage = value.string("homepage")?.takeIf { it.isNotBlank() },
            faviconUrl = value.string("favicon")?.takeIf { it.isNotBlank() },
            tags = value.string("tags")
                .orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() },
            country = value.string("country")?.takeIf { it.isNotBlank() },
            countryCode = value.string("countrycode")?.takeIf { it.isNotBlank() }?.uppercase(),
            language = value.string("language")?.takeIf { it.isNotBlank() },
            codec = value.string("codec")?.takeIf { it.isNotBlank() },
            bitrateKbps = (value.int("bitrate") ?: 0).coerceAtLeast(0),
            hls = value.bool("hls") ?: false,
            lastCheckOk = value.bool("lastcheckok") ?: true,
            clickCount = value.int("clickcount") ?: 0,
            votes = value.int("votes") ?: 0,
        )
    }

    /** Entfernt Doppelte (gleiche aufgelöste URL), der erste Treffer gewinnt. */
    fun dedupe(stations: List<CatalogStation>): List<CatalogStation> {
        val seen = HashSet<String>()
        val out = ArrayList<CatalogStation>(stations.size)
        for (station in stations) {
            val key = station.dedupeKey()
            if (key.isEmpty() || !seen.add(key)) continue
            out += station
        }
        return out
    }

    companion object {
        const val DEFAULT_USER_AGENT = "RadioGrab/0.1 (Android; +https://github.com/AndrexTheDev/RadioGrab)"

        /**
         * Spiegel in der Reihenfolge, in der sie probiert werden. `all.api…` ist der Round-Robin-
         * Name des Projekts; die konkreten Hosts stehen davor, weil ein einzelner Ausfall damit
         * sofort umgangen wird.
         */
        val DEFAULT_MIRRORS = listOf(
            "https://de2.api.radio-browser.info",
            "https://de1.api.radio-browser.info",
            "https://at1.api.radio-browser.info",
            "https://nl1.api.radio-browser.info",
            "https://all.api.radio-browser.info",
        )
    }
}
