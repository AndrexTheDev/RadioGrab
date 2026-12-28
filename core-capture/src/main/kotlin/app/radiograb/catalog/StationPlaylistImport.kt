package app.radiograb.catalog

import app.radiograb.capture.StationRef
import java.net.URI

/**
 * Import einer Senderliste aus einer Datei (`.m3u`, `.m3u8`, `.pls`) — **nur Einlesen, kein Netz**.
 *
 * Warum im Kern und nicht in der App: Das ist reine Textlogik mit klaren Regeln, und die Regeln
 * entscheiden darüber, ob ein Import etwas Kaputtes in die Favoriten schreibt. Hier ist sie ohne
 * Android und ohne Dateisystem testbar; die App reicht nur den Text hinein und die Treffer weiter
 * (`FavoritesViewModel.addAll`).
 *
 * Was bewusst **nicht** passiert:
 *  * Es wird keine Adresse aufgelöst oder geprüft (kein Netz im Import) — kaputte Sender fallen
 *    erst beim Abspielen auf.
 *  * Relative Pfade, `file://` und HLS-Manifeste werden **übersprungen**: Eine Aufnahme braucht
 *    einen absoluten `http(s)`-Stream; alles andere wäre ein Eintrag, der nie funktioniert.
 *  * Es wird nichts erfunden: Der Name kommt aus `#EXTINF`/`TitleN`, sonst aus dem Host der URL.
 */
object StationPlaylistImport {

    /**
     * Ergebnis eines Imports.
     *
     * @param stations übernommene Sender in Dateireihenfolge, ohne Dubletten.
     * @param skipped Zeilen, die keine brauchbare Stream-Adresse waren (relativ, `file://`, Müll).
     * @param duplicates Adressen, die schon vorher in der Datei standen.
     * @param truncated Einträge, die über [parse]s `limit` hinausgingen.
     * @param hls Die Datei war ein HLS-Manifest (Segmentliste, keine Senderliste).
     */
    data class Result(
        val stations: List<StationRef>,
        val skipped: Int = 0,
        val duplicates: Int = 0,
        val truncated: Int = 0,
        val hls: Boolean = false,
    ) {
        val isEmpty: Boolean get() = stations.isEmpty()
    }

    /**
     * @param limit Höchstzahl übernommener Sender (die Favoritenliste ist selbst begrenzt).
     */
    fun parse(text: String, limit: Int = 200): Result {
        val lines = text.lineSequence().map { it.trim().removePrefix("\uFEFF").trim() }.toList()
        val first = lines.firstOrNull { it.isNotEmpty() } ?: return Result(emptyList())
        // HLS-Manifeste sind Segmentlisten: Die Segmente sind keine Sender, und die erste Zeile
        // (`#EXTM3U`) sieht genauso aus wie bei einer Senderliste.
        if (text.contains("#EXT-X-", ignoreCase = true)) return Result(emptyList(), hls = true)
        val isPls = first.startsWith("[playlist]", ignoreCase = true) ||
            (first.startsWith(";") && text.contains("[playlist]", ignoreCase = true))
        return if (isPls) parsePls(lines, limit) else parseM3u(lines, limit)
    }

    // ---------------------------------------------------------------- M3U

    private fun parseM3u(lines: List<String>, limit: Int): Result {
        val kept = LinkedHashSet<String>()
        val out = ArrayList<StationRef>()
        var pending: String? = null
        var skipped = 0
        var duplicates = 0
        var truncated = 0

        for (line in lines) {
            when {
                line.isEmpty() -> continue
                line.startsWith("#") -> {
                    if (line.startsWith("#EXTINF", ignoreCase = true)) pending = nameOfExtinf(line)
                }
                else -> {
                    val url = line.trim()
                    if (!isStreamUrl(url)) {
                        skipped++
                        pending = null
                        continue
                    }
                    if (!kept.add(url)) {
                        duplicates++
                        pending = null
                        continue
                    }
                    if (out.size >= limit) {
                        truncated++
                        pending = null
                        continue
                    }
                    out += StationRef(uuid = url, name = pending ?: nameOfUrl(url), streamUrl = url)
                    pending = null
                }
            }
        }
        return Result(out, skipped, duplicates, truncated)
    }

    /** `#EXTINF:-1 tvg-id="x" group-title="Jazz",Radio Beispiel` → „Radio Beispiel“. */
    private fun nameOfExtinf(line: String): String? {
        val comma = line.lastIndexOf(',')
        if (comma < 0) return null
        return line.substring(comma + 1).trim().takeIf { it.isNotEmpty() }
    }

    // ---------------------------------------------------------------- PLS

    private fun parsePls(lines: List<String>, limit: Int): Result {
        val entries = sortedMapOf<Int, Pair<String?, String?>>()
        for (line in lines) {
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            val match = Regex("(?i)(file|title)(\\d+)").matchEntire(key) ?: continue
            val index = match.groupValues[2].toIntOrNull() ?: continue
            val isFile = match.groupValues[1].equals("file", ignoreCase = true)
            val current = entries[index]
            entries[index] = if (isFile) value to current?.second else current?.first to value
        }

        val kept = LinkedHashSet<String>()
        val out = ArrayList<StationRef>()
        var skipped = 0
        var duplicates = 0
        var truncated = 0
        for ((_, pair) in entries) {
            val url = pair.first?.trim().orEmpty()
            if (url.isEmpty()) continue
            if (!isStreamUrl(url)) {
                skipped++
                continue
            }
            if (!kept.add(url)) {
                duplicates++
                continue
            }
            if (out.size >= limit) {
                truncated++
                continue
            }
            val name = pair.second?.trim()?.takeIf { it.isNotEmpty() } ?: nameOfUrl(url)
            out += StationRef(uuid = url, name = name, streamUrl = url)
        }
        return Result(out, skipped, duplicates, truncated)
    }

    // ---------------------------------------------------------------- Helfer

    private fun isStreamUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** Notname aus der Adresse: Host, sonst die Adresse selbst. */
    private fun nameOfUrl(url: String): String = runCatching {
        val host = URI(url).host?.removePrefix("www.")
        host?.takeIf { it.isNotBlank() } ?: url
    }.getOrDefault(url)
}
