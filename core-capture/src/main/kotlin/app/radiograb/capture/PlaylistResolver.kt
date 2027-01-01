package app.radiograb.capture

import java.net.URI
import java.net.URISyntaxException

/**
 * Erkennt Wiedergabelisten und zieht die eigentliche Stream-URL heraus.
 *
 * Warum das in den Aufnahme-Kern gehört: Ein großer Teil der Sender-URLs im Verzeichnis zeigt
 * **nicht** auf den Stream, sondern auf eine Listen-Datei (`.pls`, `.m3u`, `.xspf`, `.asx`) oder
 * auf eine Textdatei, die nur eine URL enthält. Ohne diesen Schritt schlägt „Sender hinzufügen per
 * URL“ bei genau diesen Sendern fehl — mit einer Datei, die wie ein kaputter MP3-Frame aussieht.
 *
 * Bewusste Grenze: HLS (`#EXT-X-…` in `.m3u8`) wird **erkannt, aber nicht abgespielt/aufgenommen** —
 * dafür braucht es einen Segment-Pfad (docs/03). Besser ein klarer Fehler als eine stille
 * 0-Byte-Aufnahme.
 */
object PlaylistResolver {

    sealed interface Result {
        /** Direkte Stream-URL (absolute, gegen die Basis aufgelöst). */
        data class Stream(val url: String) : Result

        /** HLS-Manifest — vom MP3-Copy-Pfad nicht unterstützt. */
        data class Hls(val url: String) : Result

        /** Kein Wiedergabelisten-Format (also vermutlich schon der Stream selbst). */
        data object NotAPlaylist : Result
    }

    /** Obergrenze für das Einlesen einer Liste — schützt vor Endlos-Streams im Sniff-Schritt. */
    const val MAX_PLAYLIST_BYTES = 64 * 1024

    /**
     * @param body die ersten Bytes der Antwort als Text (ISO-8859-1/UTF-8, BOM wird ignoriert)
     * @param baseUrl die URL, von der [body] stammt (für relative Einträge)
     */
    fun parse(body: String, baseUrl: String): Result {
        val text = body.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return Result.NotAPlaylist
        if (looksBinary(body)) return Result.NotAPlaylist

        val firstLine = text.lineSequence().first().trim()
        val path = baseUrl.substringBefore('?').lowercase()

        // 1) Inhalt entscheidet — eine .pls-URL, die in Wahrheit ein XSPF liefert, kommt vor.
        val isXspf = text.contains("<playlist", ignoreCase = true) && text.contains("xspf", ignoreCase = true)
        val isAsx = text.contains("<asx", ignoreCase = true) || text.contains("<entryref", ignoreCase = true)
        val isM3uContent = firstLine.startsWith("#EXTM3U", ignoreCase = true)
        val isPlsContent = firstLine.equals("[playlist]", ignoreCase = true)

        if (isXspf) return locationFrom(text, "location", baseUrl)
        if (isAsx) return locationFrom(text, "ref", baseUrl, attribute = "href")
        if (isM3uContent) return parseM3u(text, baseUrl)
        if (isPlsContent) return parsePls(text, baseUrl)

        // 2) Antwort ist schlicht eine URL — das ist der Stream, egal wie die Datei heißt.
        if (isBareUrl(text)) return Result.Stream(resolve(baseUrl, text))

        // 3) Erst jetzt hilft die Dateiendung weiter (Listen ohne Kopfsatz).
        if (path.endsWith(".m3u") || path.endsWith(".m3u8")) return parseM3u(text, baseUrl)
        if (path.endsWith(".pls")) return parsePls(text, baseUrl)

        return Result.NotAPlaylist
    }

    /** Erkennt am Inhalt, ob überhaupt eine Wiedergabeliste vorliegt (ohne URL-Auflösung). */
    fun looksLikePlaylist(body: String): Boolean = parse(body, "http://example.invalid/stream") !is Result.NotAPlaylist

    // ---------------------------------------------------------------- Formate

    private fun parseM3u(text: String, baseUrl: String): Result {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val isHls = lines.any { it.startsWith("#EXT-X-", ignoreCase = true) }
        val entry = lines.firstOrNull { !it.startsWith("#") } ?: return Result.NotAPlaylist
        val url = resolve(baseUrl, entry)
        return if (isHls) Result.Hls(url) else Result.Stream(url)
    }

    private fun parsePls(text: String, baseUrl: String): Result {
        val entries = LinkedHashMap<Int, String>()
        var fallback: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            if (key.startsWith("File", ignoreCase = true)) {
                val index = key.drop(4).toIntOrNull() ?: Int.MAX_VALUE
                entries[index] = value
            } else if (key.equals("URL", ignoreCase = true) && fallback == null) {
                fallback = value
            }
        }
        val target = entries.minByOrNull { it.key }?.value ?: fallback ?: return Result.NotAPlaylist
        return Result.Stream(resolve(baseUrl, target))
    }

    private fun locationFrom(text: String, tag: String, baseUrl: String, attribute: String? = null): Result {
        val value = if (attribute != null) {
            Regex("<$tag\\b[^>]*\\b$attribute\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)
        } else {
            Regex("<$tag\\b[^>]*>([^<]+)</$tag>", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.trim()
        } ?: return Result.NotAPlaylist
        return Result.Stream(resolve(baseUrl, unescapeXml(value.trim())))
    }

    // ---------------------------------------------------------------- Hilfen

    private fun resolve(baseUrl: String, target: String): String {
        val cleaned = target.trim()
        val absolute = cleaned.startsWith("http://", true) || cleaned.startsWith("https://", true)
        if (absolute) return cleaned
        return try {
            URI(baseUrl).resolve(cleaned).toString()
        } catch (ignored: URISyntaxException) {
            cleaned // Unlesbare Basis: Das Ziel bleibt, wie es in der Playlist stand.
        } catch (ignored: IllegalArgumentException) {
            cleaned
        }
    }

    private fun unescapeXml(value: String): String = value
        .replace("&amp;", "&")
        .replace("&#38;", "&")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    /**
     * Sieht der Anfang nach Binärdaten aus? `ID3`, `0xFF`-Sync, NUL-Bytes oder Steuerzeichen —
     * dann ist es ein MP3/AAC-Strom und definitiv keine Liste.
     */
    private fun looksBinary(body: String): Boolean {
        if (body.isEmpty()) return false
        val head = body.take(512)
        if (head.startsWith("ID3")) return true
        if (head.any { it.code < 0x09 }) return true
        if (head.count { it.code in 0x0E..0x1F } > 0) return true
        return false
    }

    private fun isBareUrl(text: String): Boolean {
        if (text.contains('\n')) return false
        if (text.length > 2048) return false
        return text.startsWith("http://", true) || text.startsWith("https://", true)
    }
}
