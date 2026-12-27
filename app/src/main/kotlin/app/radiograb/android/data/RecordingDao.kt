package app.radiograb.android.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/**
 * Zugriff auf [RecordingEntity]. Alles `suspend` — Aufrufe laufen im IO-Dispatcher des ViewModels,
 * nie auf dem Main-Thread (`Room` würde das sonst ohnehin verbieten).
 */
@Dao
interface RecordingDao {

    @Query("SELECT * FROM recordings")
    suspend fun all(): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE path = :path LIMIT 1")
    suspend fun byPath(path: String): RecordingEntity?

    @Upsert
    suspend fun upsert(entity: RecordingEntity)

    @Upsert
    suspend fun upsertAll(entities: List<RecordingEntity>)

    @Query("UPDATE recordings SET playCount = playCount + 1, lastPlayedAtMs = :at WHERE path = :path")
    suspend fun markPlayed(path: String, at: Long)

    @Query("UPDATE recordings SET exportedAtMs = :at WHERE path = :path")
    suspend fun markExported(path: String, at: Long)

    @Query("DELETE FROM recordings WHERE path = :path")
    suspend fun delete(path: String)

    /** Zeilen löschen, deren Datei es nicht mehr gibt (Papierkorb, Neuinstallation der Datei). */
    @Query("DELETE FROM recordings WHERE path NOT IN (:keep)")
    suspend fun prune(keep: List<String>)
}
