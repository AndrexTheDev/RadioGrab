package app.radiograb.android

import app.radiograb.metadata.Dedup

/**
 * Dubletten in der Bibliothek (`docs/10`, M4: „Dedup + keep best copy“).
 *
 * Der Kern hat die Regel längst (`Dedup`, getestet): Bitrate schlägt Dauer, Dauer schlägt Alter,
 * unvollständige Kopien verlieren immer. Was fehlte, waren die **Zahlen** — Bitrate und Dauer
 * stehen nicht im ID3-Tag, sondern im MPEG-Frame-Kopf; `Mp3Probe` liest sie beim Einlesen.
 *
 * Diese Klasse gießt beides zusammen: Sie gruppiert nach `Dedup.keyOf` (Künstler + Titel ohne
 * Versionszusätze) und markiert je Gruppe genau eine **behaltene** und den Rest als **Duplikat**.
 * Die Anzeige nutzt das für einen Filter („Dubletten (n)“) und ein Etikett in der Zeile.
 *
 * Grenze: Gruppen entstehen nur aus Titel + Künstler. Sender ohne Titelangaben (Blöcke aus fester
 * Intervallteilung) haben zwar Dateinamen wie `13:45–14:00`, aber keinen sinnvollen Schlüssel —
 * sie werden nicht gruppiert, sonst wären alle „12:00“-Blöcke aller Tage Dubletten.
 */
object DuplicateScan {

    enum class Status {
        /** Diese Kopie bleibt. */
        KEEPER,

        /** Gleichnamige Kopie, die `Dedup` verlieren lässt. */
        DUPLICATE,
    }

    data class Result(
        val statuses: Map<String, Status>,
        /** Wie viele Gruppen mehr als eine Kopie haben. */
        val groupCount: Int,
    ) {
        val duplicateCount: Int get() = statuses.count { it.value == Status.DUPLICATE }

        fun statusOf(relativePath: String): Status? = statuses[relativePath]
    }

    fun scan(entries: List<LibraryViewModel.Entry>): Result {
        val groups = LinkedHashMap<String, MutableList<LibraryViewModel.Entry>>()
        for (entry in entries) {
            val key = keyOf(entry) ?: continue
            groups.getOrPut(key) { mutableListOf() }.add(entry)
        }

        val statuses = HashMap<String, Status>()
        var groupCount = 0
        for ((_, copies) in groups) {
            if (copies.size < 2) continue
            groupCount++
            val better = copies.map(::toCopy)
            val losers = Dedup.duplicatesOf(better).toSet()
            copies.forEach { entry ->
                statuses[entry.relativePath] =
                    if (entry.relativePath in losers) Status.DUPLICATE else Status.KEEPER
            }
        }
        return Result(statuses = statuses, groupCount = groupCount)
    }

    /** Schlüssel für die Gruppierung; `null`, wenn Titel/Künstler nichts hergeben. */
    private fun keyOf(entry: LibraryViewModel.Entry): String? {
        val title = entry.title.trim()
        if (title.isEmpty()) return null
        // Titel, der nur den Sendernamen wiederholt, ist eine Rückfall-Beschriftung (s. `ReviewHeuristic`).
        val station = (entry.station ?: entry.tags?.station).orEmpty().trim()
        if (station.isNotEmpty() && title.equals(station, ignoreCase = true)) return null
        val key = Dedup.keyOf(entry.artist, entry.title)
        return key.takeIf { it != "|" }
    }

    private fun toCopy(entry: LibraryViewModel.Entry): Dedup.Copy = Dedup.Copy(
        id = entry.relativePath,
        // Eine Aufnahme unter 32 kB ist praktisch immer ein abgebrochener Anfang.
        incomplete = entry.sizeBytes < MIN_COMPLETE_BYTES,
        bitrateKbps = entry.bitrateKbps,
        durationMs = entry.durationMs,
        recordedAtEpochMs = entry.recordedAt.toEpochMilli(),
    )

    private const val MIN_COMPLETE_BYTES = 32L * 1024
}
