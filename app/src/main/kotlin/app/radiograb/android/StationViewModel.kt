package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.radiograb.capture.StationRef
import app.radiograb.catalog.CatalogCache
import app.radiograb.catalog.CatalogException
import app.radiograb.catalog.CatalogStation
import app.radiograb.catalog.RadioBrowserClient
import app.radiograb.catalog.StationQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Senderkatalog im UI (M2): Suche nach Name, Ergebnisliste mit Codec/Bitrate/Land.
 *
 * Der Client ist **blockierend** (bewusst — der Kern soll ohne Coroutinen testbar bleiben), die
 * Anfrage läuft deshalb in `Dispatchers.IO`. Die Suche bricht die vorherige ab, damit schnelles
 * Tippen keine Antworten überholt; das Rate-Limit des Katalogs (1 Anfrage/s) hält der Client
 * selbst ein.
 *
 * Suchen werden **zehn Minuten** zwischengespeichert (`CatalogCache`): Tippfehler korrigieren oder
 * zwischen zwei Filtern wechseln kostet dann kein Netz. Ein Fehlversuch landet nie im Cache, damit
 * ein kurzer Ausfall nicht zehn Minuten nachwirkt.
 */
class StationViewModel @JvmOverloads constructor(
    application: Application,
    private val catalog: RadioBrowserClient = RadioBrowserClient(
        // Cache-Datei im privaten App-Ordner; 10 Minuten TTL (`CatalogCache`).
        cache = CatalogCache(File(application.filesDir, CACHE_FILE)),
    ),
) : AndroidViewModel(application) {

    data class UiState(
        val query: String = "",
        val loading: Boolean = false,
        val stations: List<CatalogStation> = emptyList(),
        val error: String? = null,
        val searched: Boolean = false,
        /** Kommt die Liste aus dem Katalog oder ist es die eingebaute Beispiel-Liste? */
        val fromCatalog: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var searchJob: Job? = null

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value) }
    }

    fun search() {
        val query = _state.value.query.trim()
        if (query.length < 2) {
            _state.update {
                it.copy(error = "Mindestens zwei Zeichen eingeben.", stations = emptyList(), searched = true)
            }
            return
        }
        searchJob?.cancel()
        _state.update { it.copy(loading = true, error = null, searched = true) }
        searchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { catalog.search(StationQuery(name = query, limit = 30)) }
            }
            result
                .onSuccess { stations ->
                    _state.update {
                        it.copy(
                            loading = false,
                            stations = catalog.dedupe(stations),
                            error = if (stations.isEmpty()) "Kein Sender gefunden." else null,
                            fromCatalog = true,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(
                            loading = false,
                            error = when (error) {
                                is CatalogException -> "Katalog nicht erreichbar (${error.message})."
                                else -> "Katalog nicht erreichbar (${error.message})."
                            },
                            fromCatalog = false,
                        )
                    }
                }
        }
    }

    /** Beliebte Sender für den Startbildschirm (leere Suche, sortiert nach Klicks). */
    fun loadPopular() {
        searchJob?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        searchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { catalog.search(StationQuery(limit = 20)) }
            }
            result.onSuccess { stations ->
                _state.update {
                    it.copy(
                        loading = false,
                        stations = catalog.dedupe(stations),
                        error = if (stations.isEmpty()) "Katalog lieferte nichts." else null,
                        fromCatalog = true,
                    )
                }
            }.onFailure {
                // Ohne Netz bleibt die App benutzbar: eingebaute Sender als Rückfallebene.
                _state.update { state ->
                    state.copy(
                        loading = false,
                        stations = emptyList(),
                        error = "Katalog offline — Beispiel-Sender werden angeboten.",
                        fromCatalog = false,
                    )
                }
            }
        }
    }

    companion object {
        /** Katalog-Eintrag → das, was der Aufnahmedienst braucht. */
        fun toStationRef(station: CatalogStation): StationRef =
            StationRef(uuid = station.uuid, name = station.name, streamUrl = station.streamUrl)
    }

    private companion object {
        /** Ablage im privaten App-Ordner — kein Zugriff für andere Apps. */
        const val CACHE_FILE = "catalog-cache.txt"
    }
}
