package app.radiograb.android.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * Die eine Datenbank der App (`docs/02`, `docs/07`).
 *
 * Klein gehalten und bewusst **ohne** Schema-Export: In diesem Schnitt gibt es genau eine Tabelle
 * mit abgeleiteten Daten — geht das Schema verloren, ist nichts verloren (die Dateien tragen die
 * Wahrheit). Deshalb `fallbackToDestructiveMigration`: eine Migration, die Metadaten wegwirft, ist
 * billiger als eine App, die nach einem Update nicht startet.
 *
 * Später (M5) kommen Sessions/Verlauf und Dedup-Kandidaten als weitere Tabellen dazu; dann wird
 * `version` erhöht und für diese Tabellen eine echte Migration geschrieben.
 */
@Database(entities = [RecordingEntity::class], version = 1, exportSchema = false)
abstract class RadioGrabDatabase : RoomDatabase() {

    abstract fun recordings(): RecordingDao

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
