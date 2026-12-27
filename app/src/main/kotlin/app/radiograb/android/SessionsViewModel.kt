package app.radiograb.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.SessionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Verlauf der Aufnahme-Sitzungen (`data/SessionEntity`).
 *
 * Zeigt die letzten Läufe — auch solche, die **nichts** geschrieben haben (Stream tot, sofort
 * gestoppt). Genau das ist der Fall, in dem der Nutzer wissen will, was passiert ist; eine Liste
 * der Dateien allein beantwortet ihn nicht.
 */
class SessionsViewModel(application: Application) : AndroidViewModel(application) {

    data class Row(
        val id: Long,
        val stationName: String,
        val whenLabel: String,
        val durationLabel: String,
        val detailLabel: String,
        val interrupted: Boolean,
    )

    private val _rows = MutableStateFlow<List<Row>>(emptyList())
    val rows: StateFlow<List<Row>> = _rows.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            val sessions = withContext(Dispatchers.IO) {
                runCatching {
                    RadioGrabDatabase.get(getApplication()).sessions().recent(LIMIT)
                }.getOrDefault(emptyList())
            }
            _rows.value = sessions.map(::toRow)
        }
    }

    private fun toRow(session: SessionEntity): Row = Row(
        id = session.id,
        stationName = session.stationName,
        whenLabel = WHEN.format(Instant.ofEpochMilli(session.startedAtMs)),
        durationLabel = duration(session.durationMs),
        detailLabel = buildString {
            append("${session.files} Dateien")
            if (session.bytes > 0) append(" · ${"%.1f".format(session.bytes / 1024.0 / 1024.0)} MB")
            session.endReason?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        },
        interrupted = session.interrupted,
    )

    private fun duration(ms: Long): String {
        val seconds = ms / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) "${hours} h ${minutes} min" else "$minutes min"
    }

    companion object {
        private const val LIMIT = 5

        private val WHEN: DateTimeFormatter = DateTimeFormatter
            .ofPattern("dd.MM. HH:mm", Locale.GERMAN)
            .withZone(ZoneId.systemDefault())
    }
}
