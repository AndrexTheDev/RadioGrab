package app.radiograb.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** Verlauf der Sitzungen: schreiben beim Beenden, neueste zuerst lesen. */
@Dao
interface SessionDao {

    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("SELECT * FROM sessions ORDER BY startedAtMs DESC LIMIT :limit")
    suspend fun recent(limit: Int = 20): List<SessionEntity>

    @Query("SELECT * FROM sessions WHERE stationName = :station ORDER BY startedAtMs DESC LIMIT :limit")
    suspend fun forStation(station: String, limit: Int = 10): List<SessionEntity>

    @Query("DELETE FROM sessions WHERE id NOT IN (SELECT id FROM sessions ORDER BY startedAtMs DESC LIMIT :keep)")
    suspend fun prune(keep: Int = 200)

    @Query("DELETE FROM sessions")
    suspend fun clear()
}
