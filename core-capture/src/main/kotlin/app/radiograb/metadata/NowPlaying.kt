package app.radiograb.metadata

import app.radiograb.capture.ParsedTitle
import app.radiograb.capture.StreamTitleParser

/**
 * Was ein Sender gerade spielt — Stufe 2 der Quellen-Hierarchie (`docs/05` § 1/§ 3).
 *
 * Bewusst getrennt vom ICY-Titel: Eine Stations-API liefert **Album** und oft eine Dauer, also
 * genau das, was der `StreamTitle` nicht hergibt. Die Zusammenführung passiert in
 * [MetadataMerge], damit die Regel „höchste verfügbare Stufe gewinnt, niedrigere füllen Lücken“
 * an genau einer Stelle steht und getestet werden kann.
 */
data class NowPlaying(
    val artist: String? = null,
    val title: String? = null,
    val album: String? = null,
    val coverUrl: String? = null,
    val startedAtEpochMs: Long? = null,
    val durationMs: Long? = null,
    val source: NowPlayingSource = NowPlayingSource.CUSTOM,
    /** Rohzeile, wie die API sie geliefert hat (für `TXXX:RAW_STREAM_TITLE`-Vergleich/Debug). */
    val raw: String? = null,
) {
    /** Nur mit Titel ist der Datensatz brauchbar; Artist allein reicht nicht. */
    val isUsable: Boolean get() = !title.isNullOrBlank()

    /** Hat der Datensatz etwas, das der ICY-Titel nicht hat (Album, Cover, Dauer)? */
    val addsValue: Boolean
        get() = !album.isNullOrBlank() || !coverUrl.isNullOrBlank() || (durationMs ?: 0) > 0
}

/**
 * Woher ein [NowPlaying] stammt. Die Confidence-Werte folgen `docs/05` § 1 und landen später im
 * `confidence`-Feld der Bibliothek („Low confidence“-Filter, „Needs review“).
 */
enum class NowPlayingSource(val id: String, val confidence: Double) {
    AZURA_CAST("azuracast", 0.98),
    ICECAST("icecast", 0.90),
    SHOUTCAST("shoutcast", 0.90),
    SOMAFM("somafm", 0.95),
    CUSTOM("custom", 0.90),
    SPINITRON("spinitron", 0.95),
}

/** Ergebnis der Zusammenführung von ICY-Titel und Stations-API. */
data class ResolvedMeta(
    val artist: String?,
    val title: String?,
    val album: String?,
    val coverUrl: String?,
    val durationMs: Long?,
    val startedAtEpochMs: Long?,
    val source: String,
    val confidence: Double,
    /** `true`, wenn die API den ICY-Titel ersetzt hat (nicht nur ergänzt). */
    val replacedIcy: Boolean = false,
)

/**
 * „Die höchste verfügbare Stufe gewinnt, niedrigere Stufen füllen nur Lücken“ (`docs/05` § 1).
 *
 * Regeln, die hier festgenagelt werden:
 *  * Die Stations-API gewinnt gegen den ICY-Titel, **wenn** sie Artist **und** Titel kennt — die
 *    Sender-Automation liefert dort die gepflegten Felder, der ICY-String ist oft nur eine Kopie
 *    davon („Artist - Title (Remix)“), manchmal auch Müll (Werbung, „Live“).
 *  * Kennt die API nur den Titel, bleibt der ICY-Interpret stehen.
 *  * Album/Cover/Dauer kommen ausschließlich von der API; der ICY-Titel liefert so etwas nie.
 *  * Ohne API bleibt es beim ICY-Ergebnis (Confidence aus dem Parser), nichts wird erfunden.
 */
object MetadataMerge {

    fun resolve(icy: ParsedTitle?, nowPlaying: NowPlaying?): ResolvedMeta? {
        val api = nowPlaying?.takeIf { it.isUsable }

        if (api == null) {
            if (icy == null) return null
            return ResolvedMeta(
                artist = icy.artist?.takeIf { it.isNotBlank() },
                title = icy.title?.takeIf { it.isNotBlank() },
                album = null,
                coverUrl = null,
                durationMs = null,
                startedAtEpochMs = null,
                source = "icy",
                confidence = icy.confidence.coerceIn(0.0, 1.0),
            )
        }

        val apiArtist = api.artist?.takeIf { it.isNotBlank() }
        val apiTitle = api.title!!.takeIf { it.isNotBlank() }
        // „Ersetzt“ heißt: die API sagt dasselbe **und** der ICY-Titel hatte nichts Zusätzliches
        // (z. B. ein Versions-Suffix wie „(Remastered)“, das die API weglässt).
        val sameAsIcy = apiArtist != null && apiTitle != null &&
            icy != null && apiArtist.equals(icy.artist, ignoreCase = true) &&
            apiTitle.equals(icy.title, ignoreCase = true) && icy.version == null

        // Artist: API, sonst ICY. Manche APIs schreiben den Artist in den Titel („A - B“).
        val artist = apiArtist ?: icy?.artist?.takeIf { it.isNotBlank() }
        val title = apiTitle

        return ResolvedMeta(
            artist = artist,
            title = title,
            album = api.album?.takeIf { it.isNotBlank() },
            coverUrl = api.coverUrl?.takeIf { it.isNotBlank() },
            durationMs = api.durationMs?.takeIf { it > 0 },
            startedAtEpochMs = api.startedAtEpochMs,
            source = api.source.id,
            confidence = api.source.confidence,
            replacedIcy = !sameAsIcy,
        )
    }

    /**
     * Praktischere Variante für die Aufnahme: derselbe Titel in der Sprache der Engine — die API
     * darf den ICY-Titel ersetzen, `rawTitle` bleibt als Herkunft erhalten.
     */
    fun refineIcy(rawTitle: String, stationName: String?, nowPlaying: NowPlaying?): ParsedTitle {
        val icy = StreamTitleParser.parse(rawTitle, stationName)
        val api = nowPlaying?.takeIf { it.isUsable }
        if (api == null) return icy ?: unusable(rawTitle)
        val apiArtist = api.artist?.takeIf { it.isNotBlank() }
        val apiTitle = api.title?.takeIf { it.isNotBlank() } ?: return icy ?: unusable(rawTitle)
        // Kein Austausch, wenn die API nur wiederholt, was im ICY-String stand.
        if (icy != null && apiArtist != null && apiArtist.equals(icy.artist, ignoreCase = true) &&
            apiTitle.equals(icy.title, ignoreCase = true)
        ) {
            return icy
        }
        return ParsedTitle(
            artist = apiArtist ?: icy?.artist,
            title = apiTitle,
            version = icy?.version,
            raw = rawTitle,
            // Die API ist die bessere Quelle: höhere Confidence als der reine String.
            confidence = maxOf(icy?.confidence ?: 0.0, api.source.confidence),
        )
    }

    /** Kein parsebarer ICY-Titel (URL, leerer String) — Rohzeile bleibt als Titel stehen. */
    private fun unusable(raw: String): ParsedTitle =
        ParsedTitle(artist = null, title = raw, version = null, raw = raw, confidence = 0.4)
}
