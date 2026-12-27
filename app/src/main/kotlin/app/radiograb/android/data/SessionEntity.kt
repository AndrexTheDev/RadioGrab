package app.radiograb.android.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Eine Aufnahme-Sitzung („Verlauf“): wann lief was, wie viele Dateien, wie viele Bytes, und warum
 * ist sie zu Ende gegangen.
 *
 * Warum das in die Datenbank gehört und nicht in die Dateien: Eine Sitzung, die **nichts**
 * geschrieben hat (Stream tot, sofort gestoppt), hinterlässt keine Datei — aber der Nutzer will
 * trotzdem sehen, dass sie lief. Und der Grund (`Nutzer`, `Zeitbudget`, `Fehler`, `Sitzungsende`)
 * ist die erste Frage bei „warum ist die Aufnahme abgebrochen?“.
 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val stationName: String,
    val streamUrl: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val files: Int = 0,
    val bytes: Long = 0,
    /** Kurztext, z. B. „Nutzer hat gestoppt“, „Beendet: stream ended“, „Zeitbudget erschöpft“. */
    val endReason: String? = null,
    /** `true`, wenn die Sitzung nicht sauber endete (Resume-Angebot, Zeitbudget, Fehler). */
    val interrupted: Boolean = false,
) {
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0)
}
