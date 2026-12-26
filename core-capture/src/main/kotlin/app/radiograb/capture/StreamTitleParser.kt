package app.radiograb.capture

import java.text.Normalizer

/**
 * Ergebnis der Interpretation eines ICY-`StreamTitle`.
 *
 * [confidence] ist bewusst konservativ: Der ICY-Titel ist eine Selbstauskunft des Senders, keine
 * verifizierte Metadatenquelle. Erst Stations-APIs oder MusicBrainz heben die Confidence an.
 */
data class ParsedTitle(
    val artist: String?,
    val title: String,
    val version: String?,
    val raw: String,
    val confidence: Double,
) {
    val isUsable: Boolean get() = title.isNotBlank() && confidence > 0.0
}

/**
 * Interpretiert die wilden Formate, die Sender in `StreamTitle` schicken.
 *
 * Beispiele, die alle abgedeckt sind:
 * ```
 * "Miles Davis - So What"
 * "Miles Davis – So What (Remastered)"          (en dash + Versions-Suffix)
 * "ARTIST: Miles Davis  TITLE: So What"          (Key-Value-Automation)
 * "Now playing: Bill Evans | Waltz for Debby"
 * "Radio Example: Depeche Mode - Personal Jesus"
 * "https://example.com/song/1234"                → null (kein Titel)
 * ```
 */
object StreamTitleParser {

    private val KEY_VALUE = Regex("""(?i)\b(artist|title|song|track|interpret)\s*[:=]\s*""")
    private val KEY_VALUE_KEYS = setOf("artist", "title", "song", "track", "interpret")
    private val SEPARATORS = listOf(" - ", " – ", " — ", " | ", " · ", " ~ ")
    private val VERSION_SUFFIX = Regex("""\s*[\(\[\{]([^\)\]\}]{2,40})[\)\]\}]\s*$""")
    private val PREFIXES = listOf(
        "now playing:", "on air:", "currently playing:", "playing now:", "jetzt läuft:",
    )
    private val URL_LIKE = Regex("""^(https?://|www\.)""", RegexOption.IGNORE_CASE)
    private val CONTROL_CHARS = Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F]""")

    /**
     * @param stationName wenn gesetzt, werden Sender-Präfixe („Sender: Artist - Titel“) entfernt.
     * @return `null`, wenn der String offensichtlich keinen Titel beschreibt (leer, URL).
     */
    @JvmStatic
    fun parse(raw: String, stationName: String? = null): ParsedTitle? {
        var s = normalize(raw)
        if (s.isEmpty()) return null
        if (URL_LIKE.containsMatchIn(s)) return null

        s = stripStationPrefix(s, stationName)

        parseKeyValue(s)?.let { (artist, title) ->
            val (cleanTitle, version) = splitVersion(title)
            return ParsedTitle(
                artist = artist?.trim()?.takeIf { it.isNotEmpty() },
                title = cleanTitle,
                version = version,
                raw = raw,
                confidence = if (artist.isNullOrBlank()) 0.55 else 0.90,
            )
        }

        val (head, tail) = splitArtistTitle(s)
        if (tail == null) {
            val (cleanTitle, version) = splitVersion(s)
            return ParsedTitle(null, cleanTitle, version, raw, confidenceFor(cleanTitle, null))
        }
        val (cleanTail, version) = splitVersion(tail)
        val artist = head.trim().takeIf { it.isNotEmpty() }
        return ParsedTitle(artist, cleanTail, version, raw, confidenceFor(cleanTail, artist))
    }

    /** Nur die Textnormalisierung (auch separat nutzbar, z. B. für Dateinamen). */
    @JvmStatic
    fun normalize(raw: String): String {
        var s = raw.replace('\u00A0', ' ')
        s = CONTROL_CHARS.replace(s, "")
        s = repairMojibake(s)
        s = Normalizer.normalize(s, Normalizer.Form.NFC)
        s = s.replace(Regex("\\s+"), " ").trim()
        s = s.trim(' ', '-', '|', ':', ';', ',')
        return s
    }

    /**
     * Repariert den Klassiker: UTF-8-Bytes, die als ISO-8859-1 interpretiert wurden
     * (`"MÃ¼nchen"` → `"München"`). Nur wenn das Ergebnis sauber ist.
     */
    private fun repairMojibake(s: String): String {
        val suspicious = s.contains("Ã") || s.contains("Â") || s.contains("â€") || s.contains("Ð")
        if (!suspicious) return s
        val repaired = String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        return if (repaired.contains('\uFFFD')) s else repaired
    }

    private fun stripStationPrefix(s: String, stationName: String?): String {
        var out = s
        for (prefix in PREFIXES) {
            if (out.length > prefix.length && out.startsWith(prefix, ignoreCase = true)) {
                out = out.substring(prefix.length).trim()
            }
        }
        if (!stationName.isNullOrBlank()) {
            val marker = stationName.trim() + ":"
            if (out.length > marker.length && out.startsWith(marker, ignoreCase = true)) {
                out = out.substring(marker.length).trim()
            }
        }
        return out
    }

    /**
     * Key-Value-Formen wie `ARTIST: X  TITLE: Y`. Gibt `(artist, title)` zurück.
     * Bei mehreren Schlüsseln gewinnt der jeweils letzte Wert (Sender hängen gern Müll an).
     */
    private fun parseKeyValue(s: String): Pair<String?, String>? {
        val matches = KEY_VALUE.findAll(s).toList()
        if (matches.isEmpty()) return null
        var artist: String? = null
        var title: String? = null
        matches.forEachIndexed { index, match ->
            val key = match.groupValues[1].lowercase()
            if (key !in KEY_VALUE_KEYS) return@forEachIndexed
            val valueStart = match.range.last + 1
            val valueEnd = if (index + 1 < matches.size) matches[index + 1].range.first else s.length
            val value = s.substring(valueStart, valueEnd).trim().trim('-', '|', ':', ';', ' ')
            if (value.isEmpty()) return@forEachIndexed
            when (key) {
                "artist", "interpret" -> artist = value
                else -> title = value
            }
        }
        val t = title?.takeIf { it.isNotEmpty() } ?: return null
        return artist to t
    }

    /**
     * Trennt `Artist - Title`. Es gilt die **erste** Trenner-Fundstelle: Interpretennamen enthalten
     * praktisch nie „ - “, Titel dagegen häufig („AC/DC - Back in Black - Live“).
     */
    private fun splitArtistTitle(s: String): Pair<String, String?> {
        for (separator in SEPARATORS) {
            val idx = s.indexOf(separator)
            if (idx > 0) {
                val artist = s.substring(0, idx)
                val title = s.substring(idx + separator.length)
                if (artist.isNotBlank() && title.isNotBlank()) return artist to title
            }
        }
        return s to null
    }

    /** Zieht ein Versions-/Zusatz-Suffix ab: `"So What (Remastered)"` → `("So What", "Remastered")`. */
    private fun splitVersion(s: String): Pair<String, String?> {
        val match = VERSION_SUFFIX.find(s) ?: return s to null
        val version = match.groupValues[1].trim()
        val stripped = s.substring(0, match.range.first).trim()
        return if (stripped.isEmpty()) s to null else stripped to version
    }

    private fun confidenceFor(title: String, artist: String?): Double = when {
        title.length < 2 -> 0.20
        artist.isNullOrBlank() -> 0.55
        title.length > 120 -> 0.70
        else -> 0.90
    }
}
