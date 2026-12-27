package app.radiograb.metadata

import app.radiograb.capture.StationRef
import app.radiograb.capture.StreamTitleParser
import app.radiograb.catalog.HttpTextClient
import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import java.net.URI

/**
 * Ein Sender-Metadaten-Endpunkt (Stufe 2, `docs/05` § 3).
 *
 * `matches` ist absichtlich **ohne Netz** und billig: Wo der Host verrät, welches System läuft
 * (SomaFM, Spinitron), wird vorab sortiert. Bei Icecast/SHOUTcast/AzuraCast sieht man es dem Host
 * nicht an — dort wird geraten **und gemessen**: [NowPlayingService] merkt sich pro Sender, welcher
 * Connector zuletzt geantwortet hat, und fragt zuerst den.
 */
interface NowPlayingConnector {

    val id: String

    /** Passt Host/URL (plausibel) zu diesem System? */
    fun matches(host: String, streamUrl: String): Boolean

    /** Fragt ab; `null` = „nicht zuständig“ oder „nichts Brauchbares“. */
    fun fetch(station: StationRef): NowPlaying?

    /** Basis-URL eines Streams ohne Pfad (`https://host:port`). */
    fun baseOf(streamUrl: String): String? {
        val uri = runCatching { URI(streamUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.takeIf { it.equals("http", true) || it.equals("https", true) } ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return "$scheme://$host$port"
    }
}

/** `GET /status-json.xsl` — Icecast 2.4+ (`icestats.source` als Objekt **oder** Array). */
class IcecastConnector(private val http: HttpTextClient = HttpTextClient()) : NowPlayingConnector {

    override val id: String get() = NowPlayingSource.ICECAST.id

    override fun matches(host: String, streamUrl: String): Boolean = true // nicht am Host erkennbar

    override fun fetch(station: StationRef): NowPlaying? {
        val base = baseOf(station.streamUrl) ?: return null
        val root = fetchJson("$base/status-json.xsl") ?: return null
        val icestats = root.objectOrNull("icestats") ?: return null
        val sources = when (val source = icestats.field("source")) {
            is JsonValue.Obj -> listOf(source)
            is JsonValue.Arr -> source.items.filterIsInstance<JsonValue.Obj>()
            else -> emptyList()
        }
        if (sources.isEmpty()) return null
        val source = sources.firstOrNull { matchesStation(it, station) } ?: sources.first()

        val rawTitle = source.string("title")?.takeIf { it.isNotBlank() }
        val artist = source.string("artist")?.takeIf { it.isNotBlank() }
        val directTitle = source.string("song")?.takeIf { it.isNotBlank() }
        val parsed = rawTitle?.let { StreamTitleParser.parse(it) }
        val title = directTitle ?: parsed?.title
        if (title.isNullOrBlank()) return null
        return NowPlaying(
            artist = artist ?: parsed?.artist,
            title = title,
            album = source.string("album")?.takeIf { it.isNotBlank() },
            source = NowPlayingSource.ICECAST,
            raw = rawTitle,
        )
    }

    private fun matchesStation(source: JsonValue, station: StationRef): Boolean {
        val listen = source.string("listenurl") ?: source.string("listen_url") ?: return false
        return HostRateLimiter.hostOf(listen) == HostRateLimiter.hostOf(station.streamUrl)
    }

    private fun fetchJson(url: String): JsonValue? =
        runCatching { Json.parse(http.getText(url)) }.getOrNull()
}

/** SHOUTcast DNAS 2: `/stats?sid=1&json=1` und `/currentsong?sid=1&json=1`. */
class ShoutcastConnector(private val http: HttpTextClient = HttpTextClient()) : NowPlayingConnector {

    override val id: String get() = NowPlayingSource.SHOUTCAST.id

    override fun matches(host: String, streamUrl: String): Boolean = true

    override fun fetch(station: StationRef): NowPlaying? {
        val base = baseOf(station.streamUrl) ?: return null
        for (path in listOf("/stats?sid=1&json=1", "/currentsong?sid=1&json=1")) {
            val root = runCatching { Json.parse(http.getText(base + path)) }.getOrNull() ?: continue
            val songTitle = songTitleOf(root) ?: continue
            val parsed = StreamTitleParser.parse(songTitle, station.name)
            return NowPlaying(
                artist = parsed?.artist,
                title = parsed?.title ?: songTitle,
                album = null,
                source = NowPlayingSource.SHOUTCAST,
                raw = songTitle,
            )
        }
        return null
    }

    /** Tolerant: `songtitle` kann oben, in `streams[0]` oder als Teil von `currentsong` stehen. */
    private fun songTitleOf(root: JsonValue): String? {
        root.string("songtitle")?.takeIf { it.isNotBlank() }?.let { return it }
        root.string("currentsong")?.takeIf { it.isNotBlank() }?.let { return it }
        val streams = root.array("streams") ?: return null
        val first = streams.firstOrNull() as? JsonValue.Obj ?: return null
        return first.string("songtitle")?.takeIf { it.isNotBlank() }
            ?: first.objectOrNull("song")?.string("title")?.takeIf { it.isNotBlank() }
    }
}

/**
 * AzuraCast: `GET /api/nowplaying` (Liste aller Stationen der Instanz) oder
 * `/api/nowplaying/{shortcode}` (eine Station). Felder: `now_playing.song.{artist,title,album,art}`,
 * `elapsed`/`duration` in Sekunden.
 */
class AzuraCastConnector(private val http: HttpTextClient = HttpTextClient()) : NowPlayingConnector {

    override val id: String get() = NowPlayingSource.AZURA_CAST.id

    override fun matches(host: String, streamUrl: String): Boolean = true

    override fun fetch(station: StationRef): NowPlaying? {
        val base = baseOf(station.streamUrl) ?: return null
        val shortcode = shortcodeOf(station.streamUrl)
        val candidates = buildList {
            if (shortcode != null) add("$base/api/nowplaying/$shortcode")
            add("$base/api/nowplaying")
        }
        for (url in candidates) {
            val root = runCatching { Json.parse(http.getText(url)) }.getOrNull() ?: continue
            val entries = when (root) {
                is JsonValue.Arr -> root.items
                is JsonValue.Obj -> listOf(root)
                else -> emptyList()
            }
            val entry = entries.filterIsInstance<JsonValue.Obj>()
                .firstOrNull { matchesStation(it, station) }
                ?: entries.filterIsInstance<JsonValue.Obj>().firstOrNull { it.objectOrNull("now_playing") != null }
            entry?.let { toNowPlaying(it) }?.let { return it }
        }
        return null
    }

    private fun toNowPlaying(entry: JsonValue): NowPlaying? {
        val nowPlaying = entry.objectOrNull("now_playing") ?: return null
        val song = nowPlaying.objectOrNull("song") ?: return null
        val title = song.string("title")?.takeIf { it.isNotBlank() } ?: return null
        val durationSec = numberOrNull(nowPlaying.field("duration"))
        val elapsedSec = numberOrNull(nowPlaying.field("elapsed"))
        val playedAtSec = numberOrNull(nowPlaying.field("played_at"))
        val startedAt = playedAtSec?.let { (it * 1000).toLong() }
            ?: elapsedSec?.let { System.currentTimeMillis() - (it * 1000).toLong() }
        return NowPlaying(
            artist = song.string("artist")?.takeIf { it.isNotBlank() },
            title = title,
            album = song.string("album")?.takeIf { it.isNotBlank() },
            coverUrl = song.string("art")?.takeIf { it.isNotBlank() },
            startedAtEpochMs = startedAt,
            durationMs = durationSec?.takeIf { it > 0 }?.let { (it * 1000).toLong() },
            source = NowPlayingSource.AZURA_CAST,
            raw = listOfNotNull(song.string("artist"), title).joinToString(" - "),
        )
    }

    private fun matchesStation(entry: JsonValue, station: StationRef): Boolean {
        val listen = entry.objectOrNull("station")?.string("listen_url")
            ?: entry.string("listen_url")
        val host = HostRateLimiter.hostOf(station.streamUrl)
        if (listen != null && HostRateLimiter.hostOf(listen) == host) return true
        val name = entry.objectOrNull("station")?.string("name") ?: return false
        return name.equals(station.name, ignoreCase = true)
    }

    /** `…/listen/jazz` oder `…/listen/jazz_high` → `jazz`. */
    private fun shortcodeOf(streamUrl: String): String? {
        val path = runCatching { URI(streamUrl).path }.getOrNull() ?: return null
        val segments = path.split('/').filter { it.isNotBlank() }
        val index = segments.indexOfFirst { it.equals("listen", ignoreCase = true) }
        if (index < 0 || index + 1 >= segments.size) return null
        return segments[index + 1].substringBefore('_').substringBefore('.')
    }

    private fun numberOrNull(value: JsonValue?): Double? = when (value) {
        is JsonValue.Num -> value.value
        is JsonValue.Str -> value.value.toDoubleOrNull()
        else -> null
    }
}

/** SomaFM: `GET /songs/{channel}.json` → `songs[0].{artist,title,album,cover}`. */
class SomaFmConnector(private val http: HttpTextClient = HttpTextClient()) : NowPlayingConnector {

    override val id: String get() = NowPlayingSource.SOMAFM.id

    override fun matches(host: String, streamUrl: String): Boolean =
        host.endsWith("somafm.com") || host.endsWith("somafm.org")

    override fun fetch(station: StationRef): NowPlaying? {
        val channel = channelOf(station.streamUrl) ?: return null
        val root = runCatching {
            Json.parse(http.getText("https://somafm.com/songs/$channel.json"))
        }.getOrNull() ?: return null
        val songs = root.array("songs") ?: (root as? JsonValue.Arr)?.items ?: return null
        val first = songs.firstOrNull() as? JsonValue.Obj ?: return null
        val title = first.string("title")?.takeIf { it.isNotBlank() } ?: return null
        return NowPlaying(
            artist = first.string("artist")?.takeIf { it.isNotBlank() },
            title = title,
            album = first.string("album")?.takeIf { it.isNotBlank() },
            coverUrl = first.string("cover")?.takeIf { it.isNotBlank() },
            source = NowPlayingSource.SOMAFM,
            raw = listOfNotNull(first.string("artist"), title).joinToString(" - "),
        )
    }

    /** `https://ice1.somafm.com/groovesalad-128-mp3` → `groovesalad`. */
    private fun channelOf(streamUrl: String): String? {
        val path = runCatching { URI(streamUrl).path }.getOrNull() ?: return null
        val segment = path.split('/').firstOrNull { it.isNotBlank() } ?: return null
        return segment.substringBefore('-').takeIf { it.isNotBlank() }
    }
}

/**
 * Nutzer-Konfiguration (`docs/05` § 3, Zeile „Custom“): URL plus Pfad-Ausdrücke in den JSON-Baum.
 *
 * ```
 * CustomJsonConnector(
 *     url = "https://radio.example/api/now",
 *     artistPath = "data.track.artist",
 *     titlePath  = "data.track.name",
 *     albumPath  = "data.track.release",
 *     coverPath  = "data.track.artwork",
 * )
 * ```
 * Pfade dürfen Array-Indizes enthalten (`songs.0.title`).
 */
class CustomJsonConnector(
    private val url: String,
    private val artistPath: String? = null,
    private val titlePath: String = "title",
    private val albumPath: String? = null,
    private val coverPath: String? = null,
    private val http: HttpTextClient = HttpTextClient(),
) : NowPlayingConnector {

    override val id: String get() = NowPlayingSource.CUSTOM.id

    override fun matches(host: String, streamUrl: String): Boolean = false // nur auf Wunsch

    override fun fetch(station: StationRef): NowPlaying? {
        val root = runCatching { Json.parse(http.getText(url)) }.getOrNull() ?: return null
        val title = stringAt(root, titlePath)?.takeIf { it.isNotBlank() } ?: return null
        return NowPlaying(
            artist = artistPath?.let { stringAt(root, it) }?.takeIf { it.isNotBlank() },
            title = title,
            album = albumPath?.let { stringAt(root, it) }?.takeIf { it.isNotBlank() },
            coverUrl = coverPath?.let { stringAt(root, it) }?.takeIf { it.isNotBlank() },
            source = NowPlayingSource.CUSTOM,
            raw = title,
        )
    }

    companion object {
        /** `a.b.0.c` → Wert; `null`, wenn der Pfad nicht existiert. */
        fun stringAt(root: JsonValue, path: String): String? {
            var current: JsonValue = root
            for (segment in path.split('.').filter { it.isNotEmpty() }) {
                current = when (val node = current) {
                    is JsonValue.Obj -> node.fields[segment] ?: return null
                    is JsonValue.Arr -> node.items.getOrNull(segment.toIntOrNull() ?: return null) ?: return null
                    else -> return null
                }
            }
            return when (val value = current) {
                is JsonValue.Str -> value.value
                is JsonValue.Num -> value.raw
                is JsonValue.Bool -> value.value.toString()
                else -> null
            }
        }
    }
}

/**
 * Fragt die Connectoren der Reihe nach; der erste brauchbare Treffer gewinnt.
 *
 * Reihenfolge: erst die, deren Host das System verrät (SomaFM), dann die Probanden. Das kostet im
 * schlechtesten Fall drei Anfragen — deshalb merkt sich [NowPlayingService] den Gewinner.
 */
class ConnectorRegistry(private val connectors: List<NowPlayingConnector>) {

    /** Alle Connectoren, die den Host kennen, zuerst — die Reihenfolge bleibt sonst stabil. */
    fun candidates(station: StationRef): List<NowPlayingConnector> {
        val host = HostRateLimiter.hostOf(station.streamUrl)
        return connectors.sortedByDescending { if (it.matches(host, station.streamUrl)) 1 else 0 }
    }

    /** Erster Treffer samt Quelle (für Diagnose/„Warum dieses Cover?“) oder `null`. */
    fun fetch(station: StationRef): Pair<NowPlayingConnector, NowPlaying>? {
        for (connector in candidates(station)) {
            val result = runCatching { connector.fetch(station) }.getOrNull() ?: continue
            if (result.isUsable) return connector to result
        }
        return null
    }

    companion object {
        /** Sinnvolle Voreinstellung: die Systeme ohne API-Key (`docs/05` § 3). */
        fun defaults(http: HttpTextClient = HttpTextClient()): ConnectorRegistry = ConnectorRegistry(
            listOf(
                SomaFmConnector(http),
                AzuraCastConnector(http),
                IcecastConnector(http),
                ShoutcastConnector(http),
            ),
        )
    }
}

/**
 * Abfrage-Logik für **eine** Aufnahme: Polling alle 15 s, bei Fehlern exponentiell bis 60 s zurück
 * (`docs/05` § 3), und der zuletzt erfolgreiche Connector wird bevorzugt.
 */
class NowPlayingService(
    private val registry: ConnectorRegistry = ConnectorRegistry.defaults(),
    private val rateLimiter: HostRateLimiter? = null,
) {

    private val preferred = HashMap<String, String>() // station.uuid → connector.id
    private val backoff = HashMap<String, Int>() // station.uuid → Fehlerzähler

    /** Nächster Abstand in ms — 15 s, verdoppelt je Fehler, höchstens 60 s. */
    fun pollIntervalMs(stationKey: String): Long {
        val failures = backoff[stationKey] ?: 0
        if (failures == 0) return BASE_INTERVAL_MS
        var interval = BASE_INTERVAL_MS
        repeat(failures) { interval *= 2 }
        return minOf(interval, MAX_INTERVAL_MS)
    }

    fun fetch(station: StationRef): NowPlaying? {
        val key = station.uuid.ifBlank { station.streamUrl }
        rateLimiter?.acquireHost(HostRateLimiter.hostOf(station.streamUrl))
        val preferredId = preferred[key]
        val ordered = if (preferredId == null) {
            registry.candidates(station)
        } else {
            val all = registry.candidates(station)
            all.sortedByDescending { if (it.id == preferredId) 1 else 0 }
        }
        for (connector in ordered) {
            val result = runCatching { connector.fetch(station) }.getOrNull()
            if (result != null && result.isUsable) {
                preferred[key] = connector.id
                backoff[key] = 0
                return result
            }
        }
        backoff[key] = (backoff[key] ?: 0) + 1
        return null
    }

    /** Nach einem Nutzer-Wechsel des Senders: nichts merken, neu probieren. */
    fun forget(stationKey: String) {
        preferred.remove(stationKey)
        backoff.remove(stationKey)
    }

    companion object {
        const val BASE_INTERVAL_MS = 15_000L
        const val MAX_INTERVAL_MS = 60_000L
    }
}

