package app.radiograb.android

import java.io.File
import java.net.URLEncoder
import java.time.LocalDate

/**
 * Tagesweise Auslieferung im [LanServer] (`docs/07` § 2b): ZIP je Tag, M3U je Tag und ein
 * JSON-Manifest aller Tage.
 *
 * Warum je Tag: Der Ganzordner-Download ist für „ich will die Sendung von gestern“ die falsche
 * Granularität — 2 000 Dateien, 2 GB. Die Ordnernamen sind bereits Tage (`2026-12-26`), also ist die
 * Tagesauswahl nur ein Filter und keine neue Ablage.
 *
 * Regeln:
 *  * **Tage sind Ordner**, deren Name ein echtes Datum ist (`2026-12-26`, nicht `2026-13-45`);
 *    Dateien direkt im Wurzelordner gehören zu keinem Tag.
 *  * **Kein Raten von Titeln:** Die M3U beschriftet mit dem Dateinamen ohne Endung — der enthält
 *    Sender und Titel so, wie die Datei heißt; ein erfundenes „Artist – Title“ wäre schlimmer.
 *  * **Absolute Adressen in der M3U**, weil ein PC-Player die Liste als Datei bekommt und relative
 *    Pfade dann nicht mehr auflösen kann. Der Zugriffscode (falls gesetzt) steckt in jeder Adresse.
 */
object DayExport {

    const val MANIFEST_NAME = "manifest.json"

    /** Ein Tag: Ordner `yyyy-MM-dd` und die Dateien, die mit ausgeliefert werden. */
    data class Day(val date: String, val files: List<File>) {
        val bytes: Long get() = files.sumOf { it.length() }
        val mp3Count: Int get() = files.count { it.extension.equals("mp3", true) }
    }

    /** Echter Kalendertag — `2026-13-45` ist ein Ordnername, aber kein Tag. */
    fun isDay(name: String): Boolean = runCatching { LocalDate.parse(name) }.isSuccess

    /** Alle Tage, neueste zuerst; leere Tagesordner tauchen nicht auf. */
    fun days(root: File): List<Day> {
        if (!root.isDirectory) return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory && isDay(it.name) }
            .sortedByDescending { it.name }
            .map { dir -> Day(dir.name, filesIn(dir)) }
            .filter { it.files.isNotEmpty() }
    }

    /** Ein bestimmter Tag oder `null` — der Server antwortet dann `404`, ohne zu raten. */
    fun day(root: File, date: String): Day? = days(root).firstOrNull { it.date == date }

    private fun filesIn(dir: File): List<File> = dir.listFiles().orEmpty()
        .filter { it.isFile && it.extension.lowercase() in ZipExport.INCLUDED_EXTENSIONS }
        .sortedBy { it.name }

    /**
     * M3U8 für einen Tag. Nur MP3s kommen hinein (Cue/JSON sind Beiwerk, kein Player spielt sie).
     *
     * @param baseUrl Adresse des Servers, z. B. `http://192.168.0.42:8080` (aus `LanServer.url()`).
     * @param token Zugriffscode, falls gesetzt — hängt an jeder Adresse.
     */
    fun m3u(root: File, day: Day, baseUrl: String, token: String? = null): String = buildString {
        append("#EXTM3U\n")
        for (file in day.files.filter { it.extension.equals("mp3", true) }) {
            append("#EXTINF:-1,").append(file.nameWithoutExtension).append('\n')
            append(link(root, file, baseUrl, token)).append('\n')
        }
    }

    /**
     * JSON-Manifest (`/manifest.json`): was liegt da, wie viel, wie groß. Bewusst von Hand gebaut —
     * im Kern gibt es keinen JSON-Encoder, und ein zweiter wäre für vier Felder zu viel.
     */
    fun manifest(root: File): String {
        val days = days(root)
        val totalFiles = days.sumOf { it.files.size }
        val totalBytes = days.sumOf { it.bytes }
        val out = StringBuilder(256)
        out.append("{\"days\":[")
        days.forEachIndexed { index, day ->
            if (index > 0) out.append(',')
            out.append("{\"date\":\"").append(jsonEscape(day.date)).append("\",")
            out.append("\"files\":").append(day.files.size).append(',')
            out.append("\"mp3\":").append(day.mp3Count).append(',')
            out.append("\"bytes\":").append(day.bytes).append('}')
        }
        out.append("],\"total\":{\"days\":").append(days.size)
        out.append(",\"files\":").append(totalFiles)
        out.append(",\"bytes\":").append(totalBytes).append("}}\n")
        return out.toString()
    }

    /** Absolute Adresse einer Datei; Pfadsegmente werden kodiert, der Code kommt als `?t=`. */
    fun link(root: File, file: File, baseUrl: String, token: String? = null): String {
        val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
        val encoded = relative.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        val base = baseUrl.trimEnd('/')
        return base + "/" + encoded + (token?.takeIf { it.isNotEmpty() }?.let { "?t=$it" } ?: "")
    }

    private fun jsonEscape(value: String): String = buildString(value.length) {
        for (char in value) {
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') append("\\u").append(char.code.toString(16).padStart(4, '0')) else append(char)
            }
        }
    }
}
