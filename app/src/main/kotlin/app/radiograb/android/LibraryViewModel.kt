package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.RecordingEntity
import app.radiograb.capture.Mp3Probe
import app.radiograb.capture.TagMetadata
import app.radiograb.capture.TagRewriter
import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import app.radiograb.recovery.Quarantine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Bibliothek (M4): was wurde aufgenommen, wie groß, wann — und abspielbar.
 *
 * Die Dateien liegen im App-Verzeichnis (Arbeitsdatei, `docs/07` § 1); der Export in den
 * Musikordner läuft über [MediaStoreExport]. Die Room-Datenbank (Favoriten, Verlauf, Dedup-Sicht)
 * folgt (M5). Ein `ExoPlayer` genügt fürs Abhören — er spielt MP3 aus dem Dateisystem, ohne dass
 * die Datei kopiert werden muss.
 *
 * Angezeigt wird, was im **Tag** steht (Titel/Künstler aus `TrackTags`), nicht der Dateiname: der
 * ist nur ein Sortier- und Suchschlüssel.
 */
class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    data class Entry(
        val file: File,
        val name: String,
        val sizeBytes: Long,
        val recordedAt: Instant,
        /** Anzeigetitel: aus dem Tag, sonst der Dateiname ohne Endung. */
        val title: String,
        val artist: String? = null,
        /** Sender aus `TXXX:RADIO_STATION` — fehlt bei Fremddateien ohne Tag. */
        val station: String? = null,
        /** Album aus dem Tag (`TALB`) — Basis der Alben-Ansicht. */
        val album: String? = null,
        /** Gelesene Tags; `null`, wenn die Datei keinen (lesbaren) ID3v2.3-Tag hat. */
        val tags: TrackTags.Tags? = null,
        /** Pfad relativ zum Aufnahmeordner (`2026-12-26/13-45 ….mp3`) — Schlüssel der Datenbank. */
        val relativePath: String,
        /** Sendungstitel aus `…​.tracklist.json` (nur bei `MIX`/`SHOW`). */
        val showTitle: String? = null,
        /** Kapitel der Sendung aus `…​.tracklist.json` — leer bei Einzeltiteln. */
        val chapters: List<Chapter> = emptyList(),
        /** Aus der Datenbank: wann zuletzt exportiert (`null` = noch nicht). */
        val exportedAtMs: Long? = null,
        /** Aus der Datenbank: wie oft gehört. */
        val playCount: Int = 0,
        /** Liegt die Datei in `_quarantine` (absichtlich aus dem Bestand genommen)? */
        val quarantined: Boolean = false,
        /** Aus der Datenbank: „bitte prüfen“ (niedrige Confidence, kaputter Tag). */
        val needsReview: Boolean = false,
        /** Aus der Datenbank: letzte Wiedergabeposition (0 = von vorn). */
        val positionMs: Long = 0,
        /** Bitrate aus dem MPEG-Kopf (`Mp3Probe`); `0`, wenn unbekannt. */
        val bitrateKbps: Int = 0,
        /** Aus der Dateigröße geschätzte Dauer in Millisekunden (`0`, wenn unbekannt). */
        val durationMs: Long = 0,
        /** Ergebnis der Dubletten-Prüfung (`DuplicateScan`), `null` = keine Dublette. */
        val copyStatus: DuplicateScan.Status? = null,
    ) {
        val sizeLabel: String get() = "%.1f MB".format(sizeBytes / 1024.0 / 1024.0)

        /** Zweite Zeile: Künstler, sonst Sender, sonst nichts. */
        val byline: String? get() = artist ?: station

        /** Kleines Etikett für Sendungen („MIX“/„SHOW“), sonst `null`. */
        val kindLabel: String? get() = tags?.kind?.uppercase(Locale.ROOT)

        /** „26.12.2026“ — Tag der Aufnahme, wie er im Ordnernamen steht. */
        val dayLabel: String get() = LibraryQuery.dayLabel(recordedAt)

        /** „3:45“ aus der CBR-Schätzung, sonst `null`. */
        val durationLabel: String? get() = durationMs.takeIf { it > 0 }?.let(ResumePolicy::timecode)

        /** „192 kbit/s“, sonst `null`. */
        val bitrateLabel: String? get() = bitrateKbps.takeIf { it > 0 }?.let { "$it kbit/s" }

        /** „12 Kapitel“ für die Listenzeile, sonst `null`. */
        val chapterLabel: String? get() = chapters.size.takeIf { it > 0 }?.let { "$it Kapitel" }

        /** Zustand aus der Datenbank als kurze Etiketten. */
        val stateLabels: List<String>
            get() = buildList {
                if (exportedAtMs != null) add("exportiert")
                if (needsReview) add("prüfen")
                if (copyStatus == DuplicateScan.Status.DUPLICATE) add("Duplikat")
                if (playCount > 0) add("${playCount}× gehört")
                if (positionMs >= ResumePolicy.MIN_RESUME_MS) {
                    add("ab ${ResumePolicy.timecode(positionMs)}")
                }
            }
        val timeLabel: String
            get() = DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.GERMAN)
                .withZone(ZoneId.systemDefault())
                .format(recordedAt)
    }

    data class UiState(
        val entries: List<Entry> = emptyList(),
        val loading: Boolean = false,
        val playing: File? = null,
        val isPlaying: Boolean = false,
        val error: String? = null,
        /** Läuft gerade ein Export? (Kopieren kann bei vielen Dateien dauern.) */
        val exporting: Boolean = false,
        /** Ergebniszeile nach einem Export, sonst `null`. */
        val message: String? = null,
        /** Aktuelle Wiedergabeposition in Millisekunden (für Regler und Zeitangabe). */
        val playbackPositionMs: Long = 0,
        /** Länge der laufenden Datei in Millisekunden (`0`, solange unbekannt). */
        val playbackDurationMs: Long = 0,
        /** Suchtext der Bibliothek (Titel/Künstler/Sender/Dateiname). */
        val query: String = "",
        /** Sortierung der Liste. */
        val sort: LibrarySort = LibrarySort.NEWEST,
        /** Filter (alle / zu prüfen / Dubletten). */
        val filter: LibraryFilter = LibraryFilter.ALL,
        /** Gruppierung: zeigt statt der Liste Gruppen (Künstler/Alben/Sender). */
        val group: LibraryGroup = LibraryGroup.NONE,
    ) {
        /** Was die Liste tatsächlich zeigt: gefiltert und sortiert (`LibraryQuery`). */
        val visible: List<Entry> get() = LibraryQuery.apply(entries, query, sort, filter)

        val reviewCount: Int get() = entries.count { it.needsReview }

        val duplicateCount: Int get() = entries.count { it.copyStatus == DuplicateScan.Status.DUPLICATE }

        /** Wie viele Aufnahmen in Quarantäne liegen (eigenes Fach in der Bibliothek). */
        val quarantineCount: Int get() = entries.count { it.quarantined }
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Metadaten-Cache und Zustand (Export, Wiedergaben) — die Dateien bleiben die Wahrheit. */
    private val database by lazy { RadioGrabDatabase.get(getApplication()) }

    /** Pollt Position/Länge für den Regler, solange etwas läuft. */
    private var progressJob: Job? = null

    private val player: ExoPlayer by lazy {
        ExoPlayer.Builder(application).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    _state.update { it.copy(isPlaying = isPlaying) }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        // Durchgehört: beim nächsten Mal wieder von vorn.
                        forgetPosition()
                        _state.update { it.copy(isPlaying = false, playing = null) }
                    }
                }
            })
        }
    }

    /** Ordner, in den der Dienst schreibt (`CaptureService`). */
    fun recordingsDir(): File = File(getApplication<Application>().filesDir, "RadioGrab")

    fun setQuery(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun setSort(sort: LibrarySort) {
        _state.update { it.copy(sort = sort) }
    }

    fun setFilter(filter: LibraryFilter) {
        _state.update { it.copy(filter = filter) }
    }

    fun setGroup(group: LibraryGroup) {
        _state.update { it.copy(group = group) }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val entries = withContext(Dispatchers.IO) {
                val root = recordingsDir()
                val scanned = scan(root)
                val rows = runCatching { syncDatabase(scanned) }.getOrDefault(emptyMap())
                scanned.map { entry ->
                    val row = rows[entry.relativePath]
                    if (row == null) {
                        entry
                    } else {
                        entry.copy(
                            exportedAtMs = row.exportedAtMs,
                            playCount = row.playCount,
                            needsReview = row.needsReview,
                            positionMs = row.positionMs,
                        )
                    }
                }
            }
            // Dubletten einmal pro Aktualisierung bestimmen; die Anzeige liest nur noch nach.
            val duplicates = DuplicateScan.scan(entries)
            val withStatus = entries.map { entry ->
                entry.copy(copyStatus = duplicates.statusOf(entry.relativePath))
            }
            _state.update { it.copy(loading = false, entries = withStatus) }
        }
    }

    /**
     * Bringt die Datenbank auf den Stand des Dateisystems: fehlende Zeilen anlegen, gelöschte
     * Dateien ausräumen, vorhandenen Zustand (Export/Wiedergaben) bewahren.
     */
    private suspend fun syncDatabase(entries: List<Entry>): Map<String, RecordingEntity> {
        val dao = database.recordings()
        val existing = dao.all().associateBy { it.path }
        val currentPaths = entries.map { it.relativePath }.toSet()
        existing.keys.filterNot { it in currentPaths }
            .chunked(PATH_CHUNK)
            .forEach { stale -> dao.deletePaths(stale) }
        val newRows = entries.filter { it.relativePath !in existing }.map { entry ->
            RecordingEntity(
                path = entry.relativePath,
                station = entry.station,
                title = entry.title,
                artist = entry.artist,
                album = entry.tags?.album,
                kind = entry.tags?.kind,
                sizeBytes = entry.sizeBytes,
                recordedAtMs = entry.recordedAt.toEpochMilli(),
            )
        }
        if (newRows.isNotEmpty()) dao.upsertAll(newRows)

        // „Needs review“ ist abgeleitet (Heuristik über den Tag) und muss bei jedem Einlesen
        // nachgezogen werden — anders als Export-Status und Wiedergaben, die der Nutzer erzeugt hat
        // und die unangetastet bleiben.
        entries.forEach { entry ->
            val row = existing[entry.relativePath]
            if (row != null && row.needsReview != entry.needsReview) {
                runCatching { dao.setNeedsReview(entry.relativePath, entry.needsReview) }
            }
        }
        return dao.all().associateBy { it.path }
    }

    /**
     * @param startMs `-1` = automatisch (weiterhören, wenn sinnvoll — `ResumePolicy`),
     *   sonst exakt diese Position (Kapitel).
     */
    /**
     * Regler-Position setzen (Nutzer zieht den Slider oder springt 15 s zurück).
     *
     * Begrenzt auf die bekannte Länge: `seekTo` hinter das Ende würde die Datei beenden.
     */
    fun seekTo(positionMs: Long) {
        val duration = _state.value.playbackDurationMs
        val target = positionMs.coerceAtLeast(0L).let { if (duration > 0) it.coerceAtMost(duration) else it }
        runCatching { player.seekTo(target) }
        _state.update { it.copy(playbackPositionMs = target) }
    }

    /** Vor-/Zurückspringen (negativ = zurück), z. B. −15 s / +30 s für Podcasts. */
    fun skipBy(deltaMs: Long) {
        val current = if (_state.value.playbackDurationMs > 0) {
            runCatching { player.currentPosition }.getOrDefault(_state.value.playbackPositionMs)
        } else {
            _state.value.playbackPositionMs
        }
        seekTo(current + deltaMs)
    }

    /** Startet das Nachführen der Position; endet von selbst, wenn nichts mehr läuft. */
    private fun startProgressUpdates() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (_state.value.playing != null) {
                val duration = runCatching { player.duration }.getOrDefault(0L)
                    .takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L
                val position = runCatching { player.currentPosition }.getOrDefault(0L)
                _state.update {
                    it.copy(playbackPositionMs = position, playbackDurationMs = duration)
                }
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    fun play(entry: Entry, startMs: Long = -1L) {
        savePosition() // was bisher lief, merken
        val start = if (startMs >= 0) startMs else ResumePolicy.resumeAt(entry.positionMs)
        _state.update { it.copy(playing = entry.file, isPlaying = true) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { database.recordings().markPlayed(entry.relativePath, System.currentTimeMillis()) }
        }
        // startPositionMs direkt beim Setzen: kein hörbarer Sprung vom Anfang in das Kapitel.
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(entry.file)), start)
        player.prepare()
        player.play()
        startProgressUpdates()
    }

    /** Von vorn abspielen — der Gegenknopf zu „weiterhören“. */
    fun playFromStart(entry: Entry) {
        rememberPosition(entry, 0L)
        play(entry, startMs = 0L)
    }

    /** Position der laufenden Datei sichern (Pause, Stopp, Wechsel, Löschen). */
    private fun savePosition() {
        val current = _state.value.playing ?: return
        val entry = _state.value.entries.firstOrNull { it.file == current } ?: return
        val position = runCatching { player.currentPosition }.getOrDefault(0L)
        rememberPosition(entry, position.coerceAtLeast(0L))
    }

    private fun rememberPosition(entry: Entry, positionMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                database.recordings()
                    .savePosition(entry.relativePath, positionMs, System.currentTimeMillis())
            }
        }
        _state.update { state ->
            state.copy(
                entries = state.entries.map {
                    if (it.file == entry.file) it.copy(positionMs = positionMs) else it
                },
            )
        }
    }

    /** Nach dem Durchhören: Position vergessen (nicht in der Liste „ab …“ anzeigen). */
    private fun forgetPosition() {
        val current = _state.value.playing ?: return
        val entry = _state.value.entries.firstOrNull { it.file == current } ?: return
        rememberPosition(entry, 0L)
    }

    /**
     * „Keep best copy“ (`docs/10`, M4): alle als Duplikat markierten Dateien in die **Quarantäne**
     * verschieben — nicht löschen.
     *
     * Warum nicht löschen: Dieselbe Begründung wie beim Einzel-Löschen — eine Maschine entscheidet
     * hier über Dateien (Bitrate, Dauer, Alter), und genau da irrt sie sich am ehesten (VBR-Kopie,
     * abgebrochener Mitschnitt). In der Quarantäne kostet ein Fehlgriff Platz, beim Löschen die
     * Aufnahme. Der Knopf bleibt trotzdem ein Aufräumer: der Bestand ist danach dublettenfrei, die
     * Verlierer liegen unter `_quarantine/…` und lassen sich mit „Zurückholen“ zurücknehmen.
     *
     * Die Auswahl kommt aus `DuplicateScan` (Bitrate/Dauer/Alter, Kern-Regel `Dedup`) — hier wird
     * nichts nachgeschätzt. Aufgerufen wird das nur nach einer Rückfrage in der Oberfläche.
     */
    fun quarantineDuplicates() {
        val victims = _state.value.entries.filter { it.copyStatus == DuplicateScan.Status.DUPLICATE }
        if (victims.isEmpty()) return
        if (_state.value.playing in victims.map { it.file }) stop()
        viewModelScope.launch {
            val root = recordingsDir()
            val moved = withContext(Dispatchers.IO) {
                var count = 0
                for (entry in victims) {
                    val outcome = runCatching { Quarantine.quarantine(root, entry.file) }.getOrNull()
                    if (outcome is Quarantine.Outcome.Moved) {
                        // Pfad in der Datenbank nachziehen, damit Wiedergabezähler und Export-Zeitpunkt
                        // den Umzug überleben (gleiche Regel wie beim Einzel-Löschen in die Quarantäne).
                        val newPath = outcome.to.relativeTo(root).path.replace(File.separatorChar, '/')
                        runCatching { database.recordings().movePath(entry.relativePath, newPath) }
                        count++
                    }
                }
                count
            }
            // Neu einlesen: neue Dateiliste heißt neue Bewertung — die Regel wird nicht nachgebaut.
            refresh()
            _state.update { state ->
                state.copy(
                    message = if (moved > 0) {
                        "$moved ${if (moved == 1) "Dublette" else "Dubletten"} in die Quarantäne " +
                            "verschoben (rückholbar)"
                    } else {
                        null
                    },
                    error = if (moved < victims.size) {
                        "Einige Dateien konnten nicht verschoben werden."
                    } else {
                        null
                    },
                )
            }
        }
    }

    /**
     * Tag bearbeiten (`docs/10`, M4 „Edit-Dialog“): Titel, Künstler, Album neu schreiben.
     *
     * Die Datei ist die Wahrheit — deshalb wird zuerst der ID3-Tag in der Datei ersetzt
     * (`TagRewriter`: temporäre Datei, Prüfung der Audiolänge, atomarer Austausch, alte
     * Änderungszeit) und erst danach die Datenbankzeile nachgezogen. Geht das Schreiben schief,
     * bleibt alles wie es war und der Nutzer sieht einen Fehler statt einer kaputten Aufnahme.
     */
    fun updateTags(entry: Entry, title: String, artist: String?, album: String?) {
        val cleanTitle = title.trim().ifBlank { entry.title }
        val cleanArtist = artist?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            _state.update { it.copy(message = null, error = null) }
            val meta = TagMetadata(
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                albumArtist = cleanArtist,
                year = entry.tags?.year,
                genre = entry.tags?.genre,
                stationName = entry.station ?: entry.tags?.station,
                streamUrl = entry.tags?.streamUrl,
                rawTitle = entry.tags?.rawTitle,
                contentKind = entry.tags?.kind,
            )
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    TagRewriter.rewriteInPlace(entry.file, meta, entry.tags?.cover)
                }.getOrDefault(false)
            }
            if (!ok) {
                _state.update { it.copy(error = "Tag konnte nicht geschrieben werden.") }
                return@launch
            }
            withContext(Dispatchers.IO) {
                runCatching {
                    database.recordings()
                        .updateTags(entry.relativePath, cleanTitle, cleanArtist, cleanAlbum)
                }
            }
            _state.update { it.copy(message = "Tag gespeichert: $cleanTitle") }
            refresh()
        }
    }

    /** Kapitel einer Sendung anspringen (`docs/08` § 7b). */
    fun playChapter(entry: Entry, chapter: Chapter) = play(entry, chapter.offsetMs)

    fun pause() {
        savePosition()
        player.pause()
        progressJob?.cancel()
        _state.update { it.copy(isPlaying = false) }
    }

    fun toggle(entry: Entry) {
        if (_state.value.playing == entry.file && player.isPlaying) pause() else play(entry)
    }

    fun stop() {
        savePosition()
        player.stop()
        progressJob?.cancel()
        _state.update { it.copy(playbackPositionMs = 0, playbackDurationMs = 0) }
        _state.update { it.copy(playing = null, isPlaying = false) }
    }

    /**
     * Löschen mit Rückfrage in der UI. Der Player wird vorher gestoppt, damit die Datei nicht
     * unter der laufenden Wiedergabe verschwindet.
     */
    fun delete(entry: Entry) {
        if (_state.value.playing == entry.file) stop()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { database.recordings().delete(entry.relativePath) }
        }
        val deleted = entry.file.delete()
        _state.update {
            it.copy(
                entries = if (deleted) it.entries.filterNot { e -> e.file == entry.file } else it.entries,
                error = if (deleted) null else "Datei konnte nicht gelöscht werden.",
            )
        }
    }

    // ---------------------------------------------------------------- Quarantäne

    /**
     * Verschiebt eine Aufnahme nach `_quarantine` (`Quarantine` im Kern) statt sie zu löschen.
     *
     * Gedacht für den Fall „Datei ist kaputt oder falsch beschriftet, aber ich will sie nicht
     * verlieren“: Der Eintrag verschwindet aus dem Bestand, bleibt aber im Fach „Quarantäne“ mit
     * „Zurückholen“ erreichbar. Wiedergabezähler und Export-Zeitpunkt wandern mit (DAO-Pfad wird
     * umgeschrieben), damit ein Umzug keine Historie kostet.
     */
    fun quarantine(entry: Entry) {
        moveInLibrary(entry) { Quarantine.quarantine(it, entry.file) }
    }

    /** Holt eine Aufnahme aus der Quarantäne an ihren ursprünglichen Platz zurück. */
    fun restore(entry: Entry) {
        moveInLibrary(entry) { Quarantine.restore(it, entry.file) }
    }

    private fun moveInLibrary(
        entry: Entry,
        move: (File) -> Quarantine.Outcome,
    ) {
        if (_state.value.playing == entry.file) stop()
        viewModelScope.launch {
            val root = recordingsDir()
            val outcome = withContext(Dispatchers.IO) { runCatching { move(root) }.getOrElse {
                // E/A-Fehler beim Verschieben sind hier kein Absturz, sondern eine Meldung.
                Quarantine.Outcome.Refused("Verschieben fehlgeschlagen: ${it.message}")
            } }
            when (outcome) {
                is Quarantine.Outcome.Refused -> _state.update { it.copy(error = outcome.reason) }
                is Quarantine.Outcome.Moved -> {
                    val moved = outcome.to
                    val newPath = moved.relativeTo(root).path.replace(File.separatorChar, '/')
                    withContext(Dispatchers.IO) {
                        runCatching {
                            database.recordings().movePath(entry.relativePath, newPath)
                        }
                    }
                    _state.update {
                        it.copy(
                            error = null,
                            message = if (entry.quarantined) {
                                "Zurückgeholt: ${moved.name}"
                            } else {
                                "In Quarantäne: ${moved.name}"
                            },
                        )
                    }
                    refresh()
                }
            }
        }
    }

    // ---------------------------------------------------------------- Export (Musikordner)

    /** Exportiert einzelne Einträge — oder mit `exportAll()` die ganze Bibliothek. */
    fun export(entries: List<Entry>) {
        if (entries.isEmpty() || _state.value.exporting) return
        viewModelScope.launch {
            _state.update { it.copy(exporting = true, message = null) }
            val summary = withContext(Dispatchers.IO) { exportNow(entries) }
            _state.update { it.copy(exporting = false, message = summary) }
        }
    }

    fun exportAll() = export(_state.value.entries)

    /** Blockiert nur den IO-Thread; idempotent, also beliebig oft ausführbar. */
    private suspend fun exportNow(entries: List<Entry>): String {
        val context = getApplication<Application>()
        val settings = SettingsRepository(context).state.value
        val targets = RecordingExport.Targets.of(context, settings)
        if (!targets.any) {
            return "Kein Exportziel aktiv — in den Einstellungen unter „Ablage“ einschalten."
        }
        val summary = RecordingExport.run(context, entries.map { it.file }, targets) { file ->
            TrackTags.read(file)
        }
        rememberExport(entries, summary.failed)
        val where = when {
            targets.mediaStore && targets.saf -> "Musik/${MediaStoreExport.FOLDER} + eigener Ordner"
            targets.mediaStore -> "Musik/${MediaStoreExport.FOLDER}"
            else -> "eigener Ordner"
        }
        return summary.message(where) ?: "Nichts exportiert"
    }

    /** Export-Zeitstempel in Datenbank und Anzeige nachziehen (nur wenn nichts schiefging). */
    private suspend fun rememberExport(entries: List<Entry>, failed: Int) {
        if (failed > 0) return
        val now = System.currentTimeMillis()
        val dao = database.recordings()
        val paths = entries.map { it.relativePath }
        runCatching { paths.forEach { path -> dao.markExported(path, now) } }
        // Anzeige sofort mitziehen, ohne neu zu scannen.
        _state.update { state ->
            state.copy(
                entries = state.entries.map { entry ->
                    if (entry.relativePath in paths) entry.copy(exportedAtMs = now) else entry
                },
            )
        }
    }

    override fun onCleared() {
        progressJob?.cancel()
        player.release()
        super.onCleared()
    }

    /** Ein Kapitel einer Sendung aus `…​.tracklist.json`. */
    data class Chapter(val offsetMs: Long, val timecode: String, val label: String)

    companion object {
        /** SQLite bindet nur begrenzt viele Platzhalter pro Abfrage. */
        private const val PATH_CHUNK = 500

        /** Zwei Aktualisierungen pro Sekunde reichen für einen Regler — und kosten kaum Akku. */
        private const val PROGRESS_INTERVAL_MS = 500L

        /** Alle MP3s unterhalb [dir], neueste zuerst; Ordnerstruktur bleibt egal. */
        fun scan(dir: File): List<Entry> {
            if (!dir.isDirectory) return emptyList()
            return dir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".mp3", ignoreCase = true) }
                .map { file ->
                    val tags = runCatching { TrackTags.read(file) }.getOrNull()
                    val probe = runCatching { probeFile(file) }.getOrNull()
                    val tracklist = runCatching { tracklistOf(file) }.getOrNull()
                    Entry(
                        relativePath = file.relativeTo(dir).path.replace(File.separatorChar, '/'),
                        file = file,
                        name = file.name,
                        sizeBytes = file.length(),
                        recordedAt = Instant.ofEpochMilli(file.lastModified()),
                        title = tags?.title ?: file.name.removeSuffix(".mp3"),
                        artist = tags?.artist,
                        station = tags?.station,
                        album = tags?.album,
                        tags = tags,
                        showTitle = tracklist?.showTitle,
                        chapters = tracklist?.chapters ?: emptyList(),
                        quarantined = file.relativeTo(dir).path
                            .replace(File.separatorChar, '/')
                            .startsWith(Quarantine.FOLDER + "/"),
                        needsReview = ReviewHeuristic.assess(tags, tags?.station),
                        bitrateKbps = probe?.bitrateKbps ?: 0,
                        durationMs = probe?.estimateDurationMs(file.length()) ?: 0,
                    )
                }
                .sortedByDescending { it.recordedAt }
                .toList()
        }

        /** Bitrate/Samplerate aus den ersten 16 kB — billig, weil nur der Frame-Kopf gelesen wird. */
        private fun probeFile(file: File): Mp3Probe.Info? {
            val head = ByteArray(Mp3Probe.MAX_SCAN_BYTES)
            val read = file.inputStream().use { input -> input.read(head) }
            if (read <= 0) return null
            return Mp3Probe.probe(if (read == head.size) head else head.copyOf(read))
        }

        /** Inhalt der Titelliste neben der Aufnahme (`…​.tracklist.json`, geschrieben vom Kern). */
        data class Tracklist(val showTitle: String?, val chapters: List<Chapter>)

        /** `null`/leer, wenn es keine Titelliste gibt (Einzeltitel) oder sie unlesbar ist. */
        fun tracklistOf(audioFile: File): Tracklist? {
            val name = audioFile.name
            val stem = if (name.contains('.')) name.substringBeforeLast('.') else name
            val jsonFile = File(audioFile.parentFile, "$stem.tracklist.json")
            if (!jsonFile.isFile) return null
            val text = runCatching { jsonFile.readText() }.getOrNull() ?: return null
            val root = Json.parseOrNull(text) ?: return null
            val tracks = root.array("tracks") ?: emptyList()
            val chapters = tracks.mapIndexedNotNull { index, item ->
                val offset = when (val value = item.field("offsetMs")) {
                    is JsonValue.Num -> value.raw.toLongOrNull()
                    else -> null
                } ?: return@mapIndexedNotNull null
                val artist = item.string("artist")
                val title = item.string("title") ?: item.string("raw") ?: "Kapitel ${index + 1}"
                Chapter(
                    offsetMs = offset,
                    timecode = item.string("timecode") ?: clock(offset),
                    label = listOfNotNull(artist, title).joinToString(" – "),
                )
            }
            return Tracklist(showTitle = root.string("show"), chapters = chapters)
        }

        /** `3725000` → `1:02:05` (Fallback, wenn die Datei keinen `timecode` hat). */
        private fun clock(offsetMs: Long): String {
            val totalSeconds = offsetMs / 1000
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%d:%02d".format(minutes, seconds)
            }
        }
    }
}
