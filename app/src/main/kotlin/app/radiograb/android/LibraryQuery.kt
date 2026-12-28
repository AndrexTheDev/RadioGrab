package app.radiograb.android

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Suchen und sortieren in der Bibliothek (`docs/08`, M4).
 *
 * Bewusst eine reine Funktion auf einer Liste: Die Datenbank liefert irgendwann mehr Einträge als
 * eine Handvoll, aber bis dahin ist ein Filter über die bereits geladene Liste ehrlicher als eine
 * SQL-Abfrage, die dieselbe Logik ein zweites Mal formuliert. Wenn es zu viele werden, wandert genau
 * diese Regel in `RecordingDao` — die Anzeige bleibt gleich.
 */
/** Welche Aufnahmen die Liste zeigt (alle / zu prüfen / Dubletten). */
enum class LibraryFilter(val label: String) {
    ALL("Alle"),
    REVIEW("prüfen"),
    DUPLICATES("Dubletten"),
    QUARANTINE("Quarantäne"),
}

/** Gruppierung der Bibliothek (docs/10, M4: „Artists/Albums/Genres“). */
enum class LibraryGroup(val label: String) {
    NONE("Keine"),
    DAY("Tage"),
    ARTIST("Künstler"),
    ALBUM("Alben"),
    STATION("Sender"),
    GENRE("Genres"),
}

/** Eine Gruppe in der Übersicht: Beschriftung plus Anzahl der Aufnahmen. */
data class LibraryGroupRow(val label: String, val count: Int)

private val DAY_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMAN)

enum class LibrarySort(val label: String, val hint: String) {
    NEWEST("Neueste", "zuletzt aufgenommen zuerst"),
    OLDEST("Älteste", "älteste Aufnahme zuerst"),
    PLAYED("Gespielt", "am häufigsten gehört zuerst"),
    SIZE("Größte", "größte Datei zuerst"),
}

object LibraryQuery {

    /** „26.12.2026“ — dieselbe Tagesbeschriftung wie im Ordnernamen (`docs/07`). */
    fun dayLabel(instant: Instant): String =
        DAY_FORMAT.format(instant.atZone(ZoneId.systemDefault()))

    /**
     * Filtert nach [query] (Titel, Künstler, Sender, Sendungstitel, Dateiname — Groß-/Kleinschreibung
     * egal, mehrere Wörter müssen alle vorkommen) und sortiert nach [sort].
     */
    fun apply(
        entries: List<LibraryViewModel.Entry>,
        query: String,
        sort: LibrarySort,
        filter: LibraryFilter = LibraryFilter.ALL,
    ): List<LibraryViewModel.Entry> {
        val filtered = filter(entries, query).let { hits ->
            when (filter) {
                // Quarantäne ist ein eigenes Fach: Die Aufnahmen sind absichtlich aus dem Bestand
                // genommen und sollen ihn nicht wieder füllen.
                LibraryFilter.ALL -> hits.filterNot { it.quarantined }
                LibraryFilter.REVIEW -> hits.filter { it.needsReview && !it.quarantined }
                LibraryFilter.DUPLICATES ->
                    hits.filter { it.copyStatus == DuplicateScan.Status.DUPLICATE && !it.quarantined }
                LibraryFilter.QUARANTINE -> hits.filter { it.quarantined }
            }
        }
        val comparator: Comparator<LibraryViewModel.Entry> = when (sort) {
            LibrarySort.NEWEST -> compareByDescending { it.recordedAt }
            LibrarySort.OLDEST -> compareBy { it.recordedAt }
            LibrarySort.PLAYED -> compareByDescending<LibraryViewModel.Entry> { it.playCount }
                .thenByDescending { it.recordedAt }
            LibrarySort.SIZE -> compareByDescending { it.sizeBytes }
        }
        return filtered.sortedWith(comparator.thenBy { it.file.name })
    }

    /**
     * Gruppen für die Übersicht — nach Anzahl absteigend, dann alphabetisch.
     *
     * Die Gruppe wird beim Antippen zur **Suche** (`setQuery`): Damit gibt es genau eine Stelle,
     * die Listen filtert, statt einer zweiten Filterlogik neben der Suche.
     */
    fun groups(
        entries: List<LibraryViewModel.Entry>,
        group: LibraryGroup,
    ): List<LibraryGroupRow> {
        if (group == LibraryGroup.NONE) return emptyList()
        val counts = LinkedHashMap<String, Int>()
        for (entry in entries) {
            val label = when (group) {
                // Tagesansicht: dieselbe Tagesstruktur, nach der der Dienst ablegt (docs/07).
                LibraryGroup.DAY -> dayLabel(entry.recordedAt)
                LibraryGroup.ARTIST -> entry.artist ?: entry.station
                LibraryGroup.ALBUM -> entry.album
                LibraryGroup.STATION -> entry.station ?: entry.tags?.station
                LibraryGroup.GENRE -> entry.tags?.genre
                LibraryGroup.NONE -> null
            }?.trim()?.takeIf { it.isNotEmpty() } ?: when (group) {
                LibraryGroup.ALBUM -> "Ohne Album"
                LibraryGroup.GENRE -> "Ohne Genre"
                else -> "Unbekannt"
            }
            counts[label] = (counts[label] ?: 0) + 1
        }
        val rows = counts.entries.map { LibraryGroupRow(it.key, it.value) }
        // Tage gehören chronologisch sortiert (neueste zuerst), alles andere nach Anzahl.
        return if (group == LibraryGroup.DAY) {
            // „dd.MM.yyyy“ → „yyyyMMdd“, damit chronologisch sortiert wird statt alphabetisch.
            rows.sortedByDescending { row ->
                row.label.substring(6) + row.label.substring(3, 5) + row.label.substring(0, 2)
            }
        } else {
            rows.sortedWith(compareByDescending<LibraryGroupRow> { it.count }.thenBy { it.label })
        }
    }

    fun filter(entries: List<LibraryViewModel.Entry>, query: String): List<LibraryViewModel.Entry> {
        val needles = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        if (needles.isEmpty()) return entries
        return entries.filter { entry ->
            val haystack = buildString {
                append(entry.title).append(' ')
                append(entry.byline.orEmpty()).append(' ')
                append(entry.station.orEmpty()).append(' ')
                append(entry.album.orEmpty()).append(' ')
                append(dayLabel(entry.recordedAt)).append(' ')
                append(entry.showTitle.orEmpty()).append(' ')
                // Die Gruppen-Beschriftungen sind selbst Suchbegriffe — auch die Ersatztexte.
                // Sonst führt „Ohne Genre anzeigen“ in eine leere Liste.
                append(entry.tags?.genre ?: "ohne genre").append(' ')
                append(entry.album ?: "ohne album").append(' ')
                if ((entry.station ?: entry.tags?.station) == null) append("unbekannt ")
                append(entry.file.name)
            }.lowercase()
            needles.all { haystack.contains(it) }
        }
    }
}
