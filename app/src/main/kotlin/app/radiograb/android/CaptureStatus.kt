package app.radiograb.android

import app.radiograb.capture.CaptureEvent
import app.radiograb.capture.StationRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Gemeinsamer Zustand von Dienst und Oberfläche.
 *
 * Bewusst ein Prozess-Singleton statt Binder/Room: Solange die App lebt, reicht das, und die
 * Oberfläche bleibt frei von Dienst-Details. Was hier steht, ist nur Anzeige-Material — die
 * Wahrheit über Dateien und Titel liegt im Kern (`SessionSummary`, `TrackResult`) und landet
 * später in Room (M4).
 */
object CaptureStatus {

    data class State(
        val running: Boolean = false,
        val station: StationRef? = null,
        val title: String? = null,
        val artist: String? = null,
        val lastMessage: String = "Bereit",
        val files: Int = 0,
        val bytes: Long = 0,
        /** Wo die Aufnahme läuft („Vordergrunddienst“ / „lange Aufnahme“) — sichtbar in der App. */
        val backend: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun markStarted(station: StationRef) = _state.update {
        it.copy(running = true, station = station, lastMessage = "Verbinde mit ${station.name} …")
    }

    /** Notiz zum Host der Aufnahme; bleibt über [markStarted] hinweg stehen. */
    fun markBackend(note: String?) = _state.update { it.copy(backend = note) }

    fun markStopped(message: String) = _state.update {
        it.copy(running = false, lastMessage = message)
    }

    fun onEvent(event: CaptureEvent) = _state.update { state ->
        when (event) {
            is CaptureEvent.SessionStarted ->
                state.copy(
                    lastMessage = "Verbunden mit ${event.stationName} " +
                        if (event.metaInt > 0) "(Titel im Strom)" else "(ohne Titel!)",
                )

            is CaptureEvent.TitleChanged ->
                state.copy(artist = event.parsed?.artist, title = event.parsed?.title ?: event.raw)

            is CaptureEvent.TrackStarted ->
                state.copy(lastMessage = "Neuer Titel: ${event.info.rawTitle ?: "unbekannt"}")

            is CaptureEvent.TrackFinished -> state.copy(
                files = state.files + 1,
                bytes = state.bytes + event.result.bytes,
                lastMessage = describe(event) ?: state.lastMessage,
            )

            is CaptureEvent.ShowDetected ->
                state.copy(lastMessage = "Sendung erkannt (${event.kind}, ${"%.2f".format(event.confidence)})")

            is CaptureEvent.TracklistEntryAdded ->
                state.copy(
                    lastMessage = "Titelliste: ${event.entry.rawTitle ?: "Eintrag"} " +
                        "@ ${event.entry.offsetMs / 1000} s",
                )
        }
    }

    /** Kurze Zeile für Benachrichtigung/Log; `null`, wenn das Ereignis nichts anzuzeigen hat. */
    fun describe(event: CaptureEvent): String? = when (event) {
        is CaptureEvent.TitleChanged ->
            listOfNotNull(event.parsed?.artist, event.parsed?.title ?: event.raw).joinToString(" - ")

        is CaptureEvent.TrackFinished -> {
            val name = event.result.fileName ?: "(ohne Datei)"
            val seconds = event.result.durationMs / 1000
            "Fertig: $name (${seconds / 60}:${"%02d".format(seconds % 60)})"
        }

        is CaptureEvent.SessionStarted -> "Verbunden: ${event.stationName}"
        is CaptureEvent.ShowDetected -> "Sendung erkannt: ${event.kind}"
        is CaptureEvent.TrackStarted -> event.info.rawTitle
        is CaptureEvent.TracklistEntryAdded -> event.entry.rawTitle
    }
}
