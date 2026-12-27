package app.radiograb.android.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Eine Aufnahme, wie die Datenbank sie kennt (`docs/02`: „Bibliothek = Ordner + DB“).
 *
 * **Die Datei bleibt die Wahrheit.** Die Zeile ist ein Cache der Metadaten (damit die Liste nicht
 * bei jedem Öffnen alle ID3-Tags neu lesen muss) plus Zustand, den eine Datei nicht tragen kann:
 * wurde sie schon exportiert, wie oft wurde sie gehört, ist sie zum Prüfen markiert.
 *
 * Primärschlüssel ist der **relative Pfad** innerhalb von `filesDir/RadioGrab` — stabil über
 * Neustarts, unabhängig vom absoluten App-Pfad (der sich bei Backup/Restore ändern kann).
 */
@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey val path: String,
    val station: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    /** `mix`/`show` bei Sendungen (`TXXX:RADIOGRAB_KIND`), sonst `null`. */
    val kind: String? = null,
    val sizeBytes: Long = 0,
    val recordedAtMs: Long = 0,
    /** Zeitpunkt des letzten erfolgreichen Exports (MediaStore oder SAF), `null` = noch nicht. */
    val exportedAtMs: Long? = null,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long? = null,
    /** Für „Needs review“ (Heuristik über den Tag, s. `ReviewHeuristic`). */
    val needsReview: Boolean = false,
    /** Letzte Wiedergabeposition in Millisekunden — Basis für „weiterhören“ (`ResumePolicy`). */
    val positionMs: Long = 0,
)
