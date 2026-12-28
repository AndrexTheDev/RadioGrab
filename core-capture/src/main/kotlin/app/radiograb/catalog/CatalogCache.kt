package app.radiograb.catalog

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Kurzzeit-Cache für Katalog-Suchen (`docs/10` M2: „10-Minuten-Cache“).
 *
 * Warum: Der Radio-Browser ist ein Community-Dienst mit Fair-Use-Regeln (die App hält selbst 1
 * Anfrage/s Abstand). Wer im Suchfeld experimentiert, schickt sonst dieselbe Anfrage mehrfach —
 * das kostet Wartezeit und belastet den Katalog. Zehn Minuten sind der Kompromiss: Neue Sender
 * tauchen schnell auf, und ein Wechsel zwischen „jazz“ und „jazz“ (Tippfehler korrigiert) wartet
 * nicht auf das Netz.
 *
 * Regeln:
 *  * **Nur Treffer, nie Fehler**: Ein Fehlversuch wird nicht gespeichert — sonst bliebe der Nutzer
 *    10 Minuten auf „offline“ sitzen, obwohl das Netz wieder da ist.
 *  * **Abgelaufenes wird beim Laden verworfen**, nicht erst beim Lesen: Eine Datei von gestern darf
 *    nach einem Neustart nicht als „frisch“ gelten.
 *  * **Kein JSON-Encoder im Kern** (bewusste Entscheidung aus `docs/02`): Das Format ist
 *    zeilenweise Text, ein Feld pro Spalte, Tabulatoren/Zeilenumbrüche werden entschärft. Es ist
 *    eine Wegwerf-Datei, kein Vertrag mit anderen Apps.
 *  * **Kaputte Datei ist kein Fehler**: Was nicht lesbar ist, wird ignoriert und beim nächsten
 *    Schreiben ersetzt.
 */
class CatalogCache(
    private val file: File?,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private data class Entry(val savedAtMs: Long, val stations: List<CatalogStation>)

    private val entries = LinkedHashMap<String, Entry>()

    /** Wie viele Suchanfragen gerade im Cache liegen (Tests/Diagnose). */
    val size: Int get() = entries.size

    init {
        load()
    }

    /** Treffer oder `null`; abgelaufene Einträge fliegen dabei raus. */
    fun get(query: StationQuery): List<CatalogStation>? {
        val key = key(query)
        val entry = entries[key] ?: return null
        val age = clock() - entry.savedAtMs
        if (age > ttlMs || age < 0) {
            // Negativ = Uhr wurde zurückgestellt (Zeitumstellung, Fake-Clock im Test) → neu holen.
            entries.remove(key)
            return null
        }
        return entry.stations
    }

    fun put(query: StationQuery, stations: List<CatalogStation>) {
        val key = key(query)
        entries.remove(key)
        entries[key] = Entry(clock(), stations)
        trim()
        save()
    }

    fun clear() {
        entries.clear()
        runCatching { file?.delete() }
    }

    // ---------------------------------------------------------------- Datei

    private fun trim() {
        while (entries.size > maxEntries) {
            val oldest = entries.minByOrNull { it.value.savedAtMs } ?: return
            entries.remove(oldest.key)
        }
    }

    private fun load() {
        val target = file ?: return
        if (!target.isFile) return
        val now = clock()
        runCatching {
            var key: String? = null
            var saved = 0L
            var stations = mutableListOf<CatalogStation>()
            fun flush() {
                val current = key ?: return
                // Abgelaufenes wird schon beim Laden verworfen (Datei von gestern ≠ frisch).
                if (stations.isNotEmpty() && now - saved in 0..ttlMs) {
                    entries[current] = Entry(saved, stations)
                }
            }
            target.useLines { lines ->
                lines.forEach { line ->
                    if (line.startsWith(PREFIX_KEY)) {
                        flush()
                        val rest = line.removePrefix(PREFIX_KEY)
                        saved = rest.substringBefore('\t').toLongOrNull() ?: 0L
                        key = rest.substringAfter('\t', "").ifEmpty { null }
                        stations = mutableListOf()
                    } else if (key != null && line.isNotBlank()) {
                        decode(line)?.let { stations.add(it) }
                    }
                }
            }
            flush()
        }.onFailure {
            // Kaputte Datei ist kein Fehler: ignorieren, beim nächsten Schreiben ersetzen.
            entries.clear()
        }
    }

    private fun save() {
        val target = file ?: return
        val text = buildString {
            appendLine(HEADER)
            for ((key, entry) in entries) {
                append(PREFIX_KEY).append(entry.savedAtMs).append('\t').append(key).append('\n')
                entry.stations.forEach { append(encode(it)).append('\n') }
            }
        }
        runCatching {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(text)
            runCatching { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
                .recoverCatching { Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                .getOrThrow()
        }
    }

    companion object {

        const val DEFAULT_TTL_MS: Long = 10 * 60 * 1000L

        /** Zwölf Suchen reichen; jede Zeile kostet nur wenige hundert Bytes. */
        const val DEFAULT_MAX_ENTRIES: Int = 12

        private const val HEADER = "# radiograb-catalog-cache v1"
        private const val PREFIX_KEY = "@@"

        /**
         * Schlüssel einer Suche: alle Filter, die das Ergebnis ändern. `limit` und `offset` gehören
         * dazu, weil eine zweite Seite ein anderes Ergebnis ist.
         */
        fun key(query: StationQuery): String = listOf(
            query.name.orEmpty(),
            query.country.orEmpty(),
            query.countryCode.orEmpty(),
            query.state.orEmpty(),
            query.language.orEmpty(),
            query.tag.orEmpty(),
            query.codec.orEmpty(),
            query.minBitrateKbps?.toString().orEmpty(),
            query.maxBitrateKbps?.toString().orEmpty(),
            query.onlyHttps?.toString().orEmpty(),
            query.hideBroken.toString(),
            query.order.name,
            query.reverse.toString(),
            query.limit.toString(),
            query.offset.toString(),
        ).joinToString("|") { clean(it) }

        private fun clean(value: String): String =
            value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').replace('|', '/').trim()

        internal fun encode(station: CatalogStation): String = listOf(
            station.uuid,
            station.name,
            station.streamUrl,
            station.homepage.orEmpty(),
            station.faviconUrl.orEmpty(),
            station.tags.joinToString(","),
            station.country.orEmpty(),
            station.countryCode.orEmpty(),
            station.language.orEmpty(),
            station.codec.orEmpty(),
            station.bitrateKbps.toString(),
            if (station.hls) "1" else "0",
            if (station.lastCheckOk) "1" else "0",
            station.clickCount.toString(),
            station.votes.toString(),
        ).joinToString("\t") { clean(it) }

        internal fun decode(line: String): CatalogStation? {
            val f = line.split('\t')
            if (f.size < 15) return null
            val url = f[2].trim()
            if (url.isEmpty()) return null
            return CatalogStation(
                uuid = f[0].ifBlank { url },
                name = f[1].ifBlank { url },
                streamUrl = url,
                homepage = f[3].ifBlank { null },
                faviconUrl = f[4].ifBlank { null },
                tags = f[5].split(',').map { it.trim() }.filter { it.isNotEmpty() },
                country = f[6].ifBlank { null },
                countryCode = f[7].ifBlank { null },
                language = f[8].ifBlank { null },
                codec = f[9].ifBlank { null },
                bitrateKbps = f[10].toIntOrNull() ?: 0,
                hls = f[11] == "1",
                lastCheckOk = f[12] != "0",
                clickCount = f[13].toIntOrNull() ?: 0,
                votes = f[14].toIntOrNull() ?: 0,
            )
        }
    }
}
