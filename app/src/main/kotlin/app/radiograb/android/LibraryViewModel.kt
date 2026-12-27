package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import kotlinx.coroutines.Dispatchers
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
        /** Gelesene Tags; `null`, wenn die Datei keinen (lesbaren) ID3v2.3-Tag hat. */
        val tags: TrackTags.Tags? = null,
        /** Sendungstitel aus `…​.tracklist.json` (nur bei `MIX`/`SHOW`). */
        val showTitle: String? = null,
        /** Kapitel der Sendung aus `…​.tracklist.json` — leer bei Einzeltiteln. */
        val chapters: List<Chapter> = emptyList(),
    ) {
        val sizeLabel: String get() = "%.1f MB".format(sizeBytes / 1024.0 / 1024.0)

        /** Zweite Zeile: Künstler, sonst Sender, sonst nichts. */
        val byline: String? get() = artist ?: station

        /** Kleines Etikett für Sendungen („MIX“/„SHOW“), sonst `null`. */
        val kindLabel: String? get() = tags?.kind?.uppercase(Locale.ROOT)

        /** „12 Kapitel“ für die Listenzeile, sonst `null`. */
        val chapterLabel: String? get() = chapters.size.takeIf { it > 0 }?.let { "$it Kapitel" }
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
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val player: ExoPlayer by lazy {
        ExoPlayer.Builder(application).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    _state.update { it.copy(isPlaying = isPlaying) }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        _state.update { it.copy(isPlaying = false, playing = null) }
                    }
                }
            })
        }
    }

    /** Ordner, in den der Dienst schreibt (`CaptureService`). */
    fun recordingsDir(): File = File(getApplication<Application>().filesDir, "RadioGrab")

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val entries = withContext(Dispatchers.IO) { scan(recordingsDir()) }
            _state.update { it.copy(loading = false, entries = entries) }
        }
    }

    fun play(entry: Entry, startMs: Long = 0L) {
        _state.update { it.copy(playing = entry.file, isPlaying = true) }
        // startPositionMs direkt beim Setzen: kein hörbarer Sprung vom Anfang in das Kapitel.
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(entry.file)), startMs)
        player.prepare()
        player.play()
    }

    /** Kapitel einer Sendung anspringen (`docs/08` § 7b). */
    fun playChapter(entry: Entry, chapter: Chapter) = play(entry, chapter.offsetMs)

    fun pause() {
        player.pause()
        _state.update { it.copy(isPlaying = false) }
    }

    fun toggle(entry: Entry) {
        if (_state.value.playing == entry.file && player.isPlaying) pause() else play(entry)
    }

    fun stop() {
        player.stop()
        _state.update { it.copy(playing = null, isPlaying = false) }
    }

    /**
     * Löschen mit Rückfrage in der UI. Der Player wird vorher gestoppt, damit die Datei nicht
     * unter der laufenden Wiedergabe verschwindet.
     */
    fun delete(entry: Entry) {
        if (_state.value.playing == entry.file) stop()
        val deleted = entry.file.delete()
        _state.update {
            it.copy(
                entries = if (deleted) it.entries.filterNot { e -> e.file == entry.file } else it.entries,
                error = if (deleted) null else "Datei konnte nicht gelöscht werden.",
            )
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
    private fun exportNow(entries: List<Entry>): String {
        val context = getApplication<Application>()
        var copied = 0
        var skipped = 0
        var failed = 0
        for (entry in entries) {
            runCatching { MediaStoreExport.export(context, entry.file, entry.tags) }
                .onSuccess { if (it.skipped) skipped++ else copied++ }
                .onFailure { failed++ }
        }
        return buildString {
            append(
                when {
                    copied > 0 && skipped > 0 -> "$copied exportiert, $skipped schon vorhanden"
                    copied > 0 -> "$copied exportiert (Musik/${MediaStoreExport.FOLDER})"
                    skipped == entries.size -> "Alles lag schon in Musik/${MediaStoreExport.FOLDER}"
                    else -> "Nichts exportiert"
                },
            )
            if (failed > 0) append(" · $failed fehlgeschlagen")
        }
    }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }

    /** Ein Kapitel einer Sendung aus `…​.tracklist.json`. */
    data class Chapter(val offsetMs: Long, val timecode: String, val label: String)

    companion object {
        /** Alle MP3s unterhalb [dir], neueste zuerst; Ordnerstruktur bleibt egal. */
        fun scan(dir: File): List<Entry> {
            if (!dir.isDirectory) return emptyList()
            return dir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".mp3", ignoreCase = true) }
                .map { file ->
                    val tags = runCatching { TrackTags.read(file) }.getOrNull()
                    val tracklist = runCatching { tracklistOf(file) }.getOrNull()
                    Entry(
                        file = file,
                        name = file.name,
                        sizeBytes = file.length(),
                        recordedAt = Instant.ofEpochMilli(file.lastModified()),
                        title = tags?.title ?: file.name.removeSuffix(".mp3"),
                        artist = tags?.artist,
                        station = tags?.station,
                        tags = tags,
                        showTitle = tracklist?.showTitle,
                        chapters = tracklist?.chapters ?: emptyList(),
                    )
                }
                .sortedByDescending { it.recordedAt }
                .toList()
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
