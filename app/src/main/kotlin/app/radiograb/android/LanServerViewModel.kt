package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Schalter für den [LanServer] (`docs/07` § 5): an, Adresse ablesen, am PC im Browser öffnen.
 *
 * Der Server läuft **nur solange die App läuft** (Prozess-Lebensdauer) — kein Hintergrunddienst,
 * keine Benachrichtigung, kein Port, der nach dem Schließen offen bleibt. Das ist bewusst
 * konservativ: ein Dateiserver im WLAN ist ein Feature, das man einschaltet, benutzt und wieder
 * ausschaltet.
 */
class LanServerViewModel(application: Application) : AndroidViewModel(application) {

    data class UiState(
        val running: Boolean = false,
        val url: String? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Einstellungen nur lesen — der Code wird beim Start des Servers ausgelesen. */
    private val settings = SettingsRepository(application)

    private var server: LanServer? = null

    fun toggle() {
        if (_state.value.running) stop() else start()
    }

    fun start() {
        if (_state.value.running) return
        val root = File(getApplication<Application>().filesDir, "RadioGrab")
        val token = settings.state.value.lanToken.takeIf { it.isNotBlank() }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { LanServer(root = root, token = token).also { it.start() } }
            }
            result
                .onSuccess { started ->
                    server = started
                    _state.update { UiState(running = true, url = started.url()) }
                }
                .onFailure { failure ->
                    _state.update {
                        UiState(error = "Server konnte nicht starten (${failure.message}).")
                    }
                }
        }
    }

    fun stop() {
        server?.stop()
        server = null
        _state.value = UiState()
    }

    override fun onCleared() {
        server?.stop()
        server = null
        super.onCleared()
    }
}
