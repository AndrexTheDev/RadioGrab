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

    fun filter(entries: List<LibraryViewModel.Entry>, query: String): List<LibraryViewModel.Entry> {
        val needles = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        if (needles.isEmpty()) return entries
        return entries.filter { entry ->
            val haystack = buildString {
                append(entry.title).append(' ')
                append(entry.byline.orEmpty()).append(' ')
                append(entry.station.orEmpty()).append(' ')
                append(entry.showTitle.orEmpty()).append(' ')
                append(entry.file.name)
            }.lowercase()
            needles.all { haystack.contains(it) }
        }
    }
}
