package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.radiograb.capture.TrackNaming
import app.radiograb.recovery.PartRecovery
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
 * Aufräumen nach einem Absturz (`docs/06` § 6).
 *
 * Beim Start der App passieren zwei Dinge, beide auf `Dispatchers.IO` und beide idempotent:
 *  1. **`.part`-Dateien retten.** Der Aufnahme-Dienst schreibt in `tmp-….part` und benennt erst am
 *     Ende um. Bleibt eine solche Datei liegen, enthält sie fast immer Musik — `PartRecovery` (im
 *     Kern getestet) schreibt daraus einen abspielbaren Track nach `RadioGrab/_recovered/…`.
 *  2. **Unterbrochene Sitzung melden.** Steht der Marker noch auf „läuft“, hat der Prozess nicht
 *     sauber abgeschlossen; die Oberfläche bietet dann „Fortsetzen“ an.
 *
 * Wichtig: hier wird nichts automatisch neu gestartet. Ein Vordergrunddienst darf nicht ohne
 * Nutzeraktion aus dem Hintergrund starten — deshalb der Hinweis statt eines Auto-Resume.
 */
class RecoveryViewModel(application: Application) : AndroidViewModel(application) {

    data class UiState(
        val session: SessionMarker.Session? = null,
        val recovering: Boolean = false,
        val scanned: Boolean = false,
        /** Gerettete Dateien (Anzeigename), neueste zuerst. */
        val recovered: List<String> = emptyList(),
        /** Kurze Zeile für die Oberfläche, `null` wenn es nichts zu sagen gibt. */
        val message: String? = null,
    ) {
        val sessionTimeLabel: String
            get() = session?.let {
                DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.GERMAN)
                    .withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(it.startedAtMs))
            } ?: ""
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Einmal pro Prozess aufrufen (macht der Aufnahme-Bildschirm beim ersten Anzeigen). */
    fun onAppStart() {
        if (_state.value.scanned) return
        _state.update { it.copy(scanned = true, recovering = true) }
        val app = getApplication<Application>()
        viewModelScope.launch {
            val session = SessionMarker.interrupted(app)
            val salvaged = withContext(Dispatchers.IO) { salvage(app) }
            val recovered = salvaged.mapNotNull { it.file?.name }
            _state.update {
                it.copy(
                    recovering = false,
                    session = session,
                    recovered = recovered,
                    message = buildMessage(recovered.size, salvaged.count { salvage -> salvage.discarded }),
                )
            }
        }
    }

    /** „Fortsetzen“ → Aufnahme mit demselben Sender neu starten; der Marker wird neu gesetzt. */
    fun resume(context: android.content.Context) {
        val session = _state.value.session ?: return
        CaptureRuntime.start(context, session.station)
        _state.update { it.copy(session = null) }
    }

    /** „Verwerfen“ → Marker abräumen, nichts weiter. */
    fun dismiss() {
        SessionMarker.markStopped(getApplication())
        _state.update { it.copy(session = null) }
    }

    private fun salvage(app: Application): List<PartRecovery.Salvage> {
        val root = File(app.filesDir, "RadioGrab")
        if (!root.isDirectory) return emptyList()
        val recovery = PartRecovery(naming = TrackNaming(zone = ZoneId.systemDefault()))
        return runCatching { recovery.scan(root) }.getOrDefault(emptyList())
    }

    private fun buildMessage(recovered: Int, discarded: Int): String? = when {
        recovered > 0 && discarded > 0 -> "$recovered abgebrochene Aufnahme(n) gerettet, $discarded Rest(e) verworfen."
        recovered > 0 -> "$recovered abgebrochene Aufnahme(n) gerettet (Ordner _recovered)."
        discarded > 0 -> "$discarded Rest(e) abgebrochener Verbindungen aufgeräumt."
        else -> null
    }
}
