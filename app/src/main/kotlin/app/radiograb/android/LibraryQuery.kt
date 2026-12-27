package app.radiograb.android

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
}

/** Gruppierung der Bibliothek (docs/10, M4: „Artists/Albums/Genres“). */
enum class LibraryGroup(val label: String) {
    NONE("Keine"),
    ARTIST("Künstler"),
    ALBUM("Alben"),
    STATION("Sender"),
}

/** Eine Gruppe in der Übersicht: Beschriftung plus Anzahl der Aufnahmen. */
data class LibraryGroupRow(val label: String, val count: Int)

enum class LibrarySort(val label: String, val hint: String) {
    NEWEST("Neueste", "zuletzt aufgenommen zuerst"),
    OLDEST("Älteste", "älteste Aufnahme zuerst"),
    PLAYED("Gespielt", "am häufigsten gehört zuerst"),
    SIZE("Größte", "größte Datei zuerst"),
}

object LibraryQuery {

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
                LibraryFilter.ALL -> hits
                LibraryFilter.REVIEW -> hits.filter { it.needsReview }
                LibraryFilter.DUPLICATES ->
                    hits.filter { it.copyStatus == DuplicateScan.Status.DUPLICATE }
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
                LibraryGroup.ARTIST -> entry.artist ?: entry.station
                LibraryGroup.ALBUM -> entry.album
                LibraryGroup.STATION -> entry.station ?: entry.tags?.station
                LibraryGroup.NONE -> null
            }?.trim()?.takeIf { it.isNotEmpty() } ?: when (group) {
                LibraryGroup.ALBUM -> "Ohne Album"
                else -> "Unbekannt"
            }
            counts[label] = (counts[label] ?: 0) + 1
        }
        return counts.entries
            .map { LibraryGroupRow(it.key, it.value) }
            .sortedWith(compareByDescending<LibraryGroupRow> { it.count }.thenBy { it.label })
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
                append(entry.showTitle.orEmpty()).append(' ')
                append(entry.file.name)
            }.lowercase()
            needles.all { haystack.contains(it) }
        }
    }
}
