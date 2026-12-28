package app.radiograb.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Die eine Datenbank der App (`docs/02`, `docs/07`).
 *
 * Klein gehalten und bewusst **ohne** Schema-Export: Beide Tabellen enthalten abgeleitete Daten —
 * geht das Schema verloren, ist nichts verloren (die Dateien tragen die Wahrheit, der Verlauf ist
 * Komfort). Deshalb `fallbackToDestructiveMigration`: eine Migration, die Metadaten wegwirft, ist
 * billiger als eine App, die nach einem Update nicht startet.
 *
 * Mit `version = 4` kam `sessions.scheduleLabel` dazu („durch welchen Zeitplan gestartet?“).
 *
 * Mit `version = 3` kam `recordings.positionMs` („weiterhören“) dazu.
 *
 * Mit `version = 2` kam die Tabelle `sessions` (Verlauf) dazu. Dedup-Kandidaten und
 * „Needs review“-Details folgen (M5) — dann mit echter Migration, sobald Daten darin stecken, die
 * man nicht verlieren will.
 */
@Database(entities = [RecordingEntity::class, SessionEntity::class], version = 4, exportSchema = false)
abstract class RadioGrabDatabase : RoomDatabase() {

    abstract fun recordings(): RecordingDao

    abstract fun sessions(): SessionDao

    companion object {
        private const val NAME = "radiograb.db"

        @Volatile
        private var instance: RadioGrabDatabase? = null

        fun get(context: Context): RadioGrabDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                RadioGrabDatabase::class.java,
                NAME,
            )
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
                .also { instance = it }
        }
    }
}
