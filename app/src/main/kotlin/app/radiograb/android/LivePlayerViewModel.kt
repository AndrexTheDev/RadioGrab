package app.radiograb.android

import android.app.Application
import android.content.ComponentName
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.radiograb.capture.StationRef
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Live-Radio hören (M3): die Oberfläche hält **keinen** Player, sondern einen `MediaController`
 * am [PlaybackService].
 *
 * Warum der Umweg: Nur so klingt es weiter, wenn die App im Hintergrund ist, und nur so gibt es
 * Benachrichtigung, Lockscreen-Tasten, Bluetooth und Android Auto — alles Aufgaben der
 * `MediaSession`, nicht der Activity. Der Controller ist ein billiges Proxy-Objekt; stirbt die
 * Activity, spielt der Dienst (solange er darf) weiter.
 *
 * Bewusst kein On-Demand-Verbinden bei jedem Klick: einmal verbinden, dann Kommandos senden.
 */
class LivePlayerViewModel(application: Application) : AndroidViewModel(application) {

    data class UiState(
        /** Was gerade (oder zuletzt) im Player liegt. */
        val station: StationRef? = null,
        val connecting: Boolean = false,
        val playing: Boolean = false,
        val buffering: Boolean = false,
        val error: String? = null,
        /** Gesetzter Sleep-Timer in Minuten (`null` = aus). Die Uhr läuft im Dienst. */
        val sleepMinutes: Int? = null,
        /** Wiedergabegeschwindigkeit (1.0 = original); für Talk-Sender. */
        val speed: Float = 1f,
    ) {
        val statusLabel: String
            get() = when {
                error != null -> error
                connecting -> "Verbinde mit dem Player …"
                station == null -> "Kein Sender gewählt"
                buffering -> "Puffere …"
                playing -> "Live: ${station.name}"
                else -> "Pausiert: ${station.name}"
            }

        val hasStation: Boolean get() = station != null

        val sleepLabel: String? get() = sleepMinutes?.let { "Sleep-Timer: $it min" }
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(playing = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update {
                it.copy(
                    buffering = playbackState == Player.STATE_BUFFERING,
                    playing = playbackState == Player.STATE_READY && controller?.isPlaying == true,
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // Streams sterben ständig (Sender wechselt Codec, Netz weg). Deshalb nur eine Meldung,
            // kein Absturz — der Nutzer kann den Sender erneut starten.
            _state.update {
                it.copy(
                    playing = false,
                    buffering = false,
                    error = "Wiedergabe fehlgeschlagen (${error.errorCodeName}).",
                )
            }
        }
    }

    /** Verbindet einmalig und reicht den Controller weiter. */
    private fun withController(action: (MediaController) -> Unit) {
        controller?.let { action(it); return }
        _state.update { it.copy(connecting = true, error = null) }
        val app = getApplication<Application>()
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val pending = MediaController.Builder(app, token).buildAsync()
        future = pending
        pending.addListener(
            {
                runCatching { pending.get() }
                    .onSuccess { created ->
                        controller = created
                        created.addListener(listener)
                        _state.update { it.copy(connecting = false) }
                        action(created)
                    }
                    .onFailure { failure ->
                        _state.update {
                            it.copy(
                                connecting = false,
                                error = "Player nicht erreichbar (${failure.message}).",
                            )
                        }
                    }
            },
            ContextCompat.getMainExecutor(app),
        )
    }

    /** Sender live abspielen; ein laufender anderer Sender wird ersetzt. */
    fun play(station: StationRef) {
        _state.update { it.copy(station = station, error = null, buffering = true) }
        withController { player ->
            val item = MediaItem.Builder()
                .setUri(station.streamUrl)
                .setMediaId(station.uuid)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(station.name)
                        .setArtist("Live")
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .build(),
                )
                .build()
            player.setMediaItem(item)
            player.setPlaybackParameters(PlaybackParameters(_state.value.speed))
            player.prepare()
            player.play()
        }
    }

    fun togglePlayPause() {
        val player = controller ?: return
        when {
            player.isPlaying -> player.pause()
            player.playbackState == Player.STATE_IDLE -> {
                // Nach einem Fehler/Stop liegt nichts mehr an → denselben Sender neu starten.
                _state.value.station?.let { play(it) }
            }
            else -> player.play()
        }
    }

    /**
     * Sleep-Timer setzen (`0` = aus). Der Timer läuft im [PlaybackService] — die Wiedergabe stoppt
     * also auch dann, wenn die App längst geschlossen ist.
     */
    fun setSleepTimer(minutes: Int) {
        if (!_state.value.hasStation && minutes > 0) return
        PlaybackService.setSleepTimer(getApplication(), minutes)
        _state.update { it.copy(sleepMinutes = minutes.takeIf { value -> value > 0 }) }
    }

    /**
     * Tempo ändern (0.75–2.0). Musik klingt bei 1.25× seltsam, Talk wird damit hörbar — die
     * Tonhöhe bleibt dank `PlaybackParameters(speed)` unverändert (kein „Chipmunk“-Effekt).
     */
    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.75f, 2f)
        controller?.setPlaybackParameters(PlaybackParameters(clamped))
        _state.update { it.copy(speed = clamped) }
    }

    fun stop() {
        controller?.apply {
            stop()
            clearMediaItems()
        }
        _state.update { it.copy(playing = false, buffering = false) }
    }

    override fun onCleared() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        super.onCleared()
    }
}
