package app.radiograb.capture

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Erzeugt Dateinamen aus einer Vorlage.
 *
 * Default: `{yyyy-MM-dd}/{HH-mm} {station} - {artist} - {title}` →
 * `2026-12-26/13-45 Radio Example - Miles Davis - So What.mp3`
 *
 * Der Tag steht vorn, damit die Ordneransicht in jedem Dateimanager und auf dem PC die
 * gewünschte „je nach Tag“-Struktur zeigt.
 */
class TrackNaming(
    val template: String = DEFAULT_TEMPLATE,
    val zone: ZoneId = ZoneId.systemDefault(),
    private val maxSegmentLength: Int = 100,
) {

    fun fileNameFor(info: TrackInfo, extension: String = "mp3"): String {
        val start = Instant.ofEpochMilli(info.startEpochMs).atZone(zone)
        val parsed = info.parsed
        val artist = parsed?.artist ?: UNKNOWN
        val title = parsed?.title ?: info.rawTitle ?: UNKNOWN
        val album = info.station.name // Album-Fallback = Sender (siehe docs/05 §7.4)

        var name = template
            .replace("{yyyy-MM-dd}", start.format(DateTimeFormatter.ISO_LOCAL_DATE))
            .replace("{yyyy-MM}", start.format(DateTimeFormatter.ofPattern("yyyy-MM", Locale.ROOT)))
            .replace("{HH-mm-ss}", start.format(DateTimeFormatter.ofPattern("HH-mm-ss", Locale.ROOT)))
            .replace("{HH-mm}", start.format(DateTimeFormatter.ofPattern("HH-mm", Locale.ROOT)))
            .replace("{station}", info.station.name)
            .replace("{artist}", artist)
            .replace("{title}", title)
            .replace("{album}", album)
            .replace("{trackNo}", (info.index + 1).toString().padStart(2, '0'))
            .replace("{ext}", extension)

        name = name.split('/').joinToString("/") { sanitizeSegment(it) }
        if (!name.lowercase().endsWith(".$extension")) name = "$name.$extension"
        return name
    }

    /** Macht aus beliebigem Text ein dateisystemtaugliches Pfadsegment. */
    fun sanitizeSegment(raw: String): String {
        var s = raw
        s = s.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        s = s.replace(Regex("\\s+"), " ").trim()
        s = s.trim('.', ' ', '_')
        if (s.length > maxSegmentLength) s = s.take(maxSegmentLength).trimEnd('.', ' ')
        if (s.isEmpty()) return UNKNOWN
        val stem = s.substringBeforeLast('.', s).uppercase(Locale.ROOT)
        if (stem in WINDOWS_RESERVED) s = "_$s"
        return s
    }

    companion object {
        const val DEFAULT_TEMPLATE = "{yyyy-MM-dd}/{HH-mm} {station} - {artist} - {title}"
        const val UNKNOWN = "unknown"

        private val WINDOWS_RESERVED = setOf(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
        )
    }
}

/**
 * Vergibt eindeutige Namen innerhalb einer Session (bzw. eines Ordners): bei Kollision
 * ` (2)`, ` (3)` … — wie im Dateimanager üblich, ohne den Originalnamen zu zerstören.
 */
class FileNameAllocator(private val existing: MutableSet<String> = mutableSetOf()) {

    /**
     * Liefert den ersten freien Namen (inkl. ` (2)`, ` (3)` …).
     *
     * [isTaken] prüft zusätzlich das Dateisystem: auf POSIX würde `renameTo` eine vorhandene
     * Datei stillschweigend überschreiben, ein Titelwechsel nach einem Neustart also den Track
     * der vorigen Sitzung vernichten.
     */
    @Synchronized
    fun allocate(candidate: String, isTaken: (String) -> Boolean = { false }): String {
        if (tryTake(candidate, isTaken)) return candidate
        val dot = candidate.lastIndexOf('.')
        val stem = if (dot > 0) candidate.substring(0, dot) else candidate
        val ext = if (dot > 0) candidate.substring(dot) else ""
        var counter = 2
        while (true) {
            val next = "$stem ($counter)$ext"
            if (tryTake(next, isTaken)) return next
            counter++
        }
    }

    private fun tryTake(name: String, isTaken: (String) -> Boolean): Boolean {
        if (existing.contains(name) || isTaken(name)) return false
        existing.add(name)
        return true
    }

    @Synchronized
    fun reserve(name: String) {
        existing.add(name)
    }
}
