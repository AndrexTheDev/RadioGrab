package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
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
    ) {
        val sizeLabel: String get() = "%.1f MB".format(sizeBytes / 1024.0 / 1024.0)

        /** Zweite Zeile: Künstler, sonst Sender, sonst nichts. */
        val byline: String? get() = artist ?: station

        /** Kleines Etikett für Sendungen („MIX“/„SHOW“), sonst `null`. */
        val kindLabel: String? get() = tags?.kind?.uppercase(Locale.ROOT)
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

    fun play(entry: Entry) {
        _state.update { it.copy(playing = entry.file, isPlaying = true) }
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(entry.file)))
        player.prepare()
        player.play()
    }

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

    override fun onCleared() {
        player.release()
        super.onCleared()
    }

    companion object {
        /** Alle MP3s unterhalb [dir], neueste zuerst; Ordnerstruktur bleibt egal. */
        fun scan(dir: File): List<Entry> {
            if (!dir.isDirectory) return emptyList()
            return dir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".mp3", ignoreCase = true) }
                .map { file ->
                    val tags = runCatching { TrackTags.read(file) }.getOrNull()
                    Entry(
                        file = file,
                        name = file.name,
                        sizeBytes = file.length(),
                        recordedAt = Instant.ofEpochMilli(file.lastModified()),
                        title = tags?.title ?: file.name.removeSuffix(".mp3"),
                        artist = tags?.artist,
                        station = tags?.station,
                        tags = tags,
                    )
                }
                .sortedByDescending { it.recordedAt }
                .toList()
        }
    }
}
