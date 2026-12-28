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

    /** Metadaten nach einem Tag-Edit nachziehen (die Datei ist die Wahrheit, die Zeile folgt). */
    @Query("UPDATE recordings SET title = :title, artist = :artist, album = :album WHERE path = :path")
    suspend fun updateTags(path: String, title: String?, artist: String?, album: String?)

    /** Wiedergabeposition sichern (0 = von vorn, z. B. nach dem Ende). */
    @Query("UPDATE recordings SET positionMs = :positionMs, lastPlayedAtMs = :at WHERE path = :path")
    suspend fun savePosition(path: String, positionMs: Long, at: Long)

    @Query("DELETE FROM recordings WHERE path = :path")
    suspend fun delete(path: String)

    /** Zeilen löschen, deren Datei es nicht mehr gibt (Papierkorb, Neuinstallation der Datei). */
    /**
     * Löscht Zeilen zu Dateien, die es nicht mehr gibt.
     *
     * Warum nicht „NOT IN (:keep)“: SQLite hat eine Obergrenze für Platzhalter (~999). Bei einer
     * Bibliothek mit tausenden Aufnahmen würde die Abfrage scheitern — hier übergibt der Aufrufer
     * die veralteten Pfade in Häppchen.
     */
    @Query("DELETE FROM recordings WHERE path IN (:paths)")
    suspend fun deletePaths(paths: List<String>)

    /**
     * Pfad umschreiben, ohne die Zeile zu verlieren — beim Verschieben in die Quarantäne und
     * wieder zurück. Sonst würde der nächste Abgleich die Zeile als „gelöscht“ ausräumen und
     * Wiedergabezähler sowie Export-Zeitpunkt wären weg.
     */
    @Query("UPDATE recordings SET path = :to WHERE path = :from")
    suspend fun movePath(from: String, to: String)

    /** Wird beim Einlesen fortgeschrieben: Die Bewertung hängt am Tag, nicht am Nutzer. */
    @Query("UPDATE recordings SET needsReview = :needsReview WHERE path = :path")
    suspend fun setNeedsReview(path: String, needsReview: Boolean)
}
