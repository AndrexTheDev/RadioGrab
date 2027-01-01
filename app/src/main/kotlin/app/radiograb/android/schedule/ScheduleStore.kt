package app.radiograb.android.schedule

import android.content.Context
import android.content.SharedPreferences

/**
 * Zeitpläne in `SharedPreferences` (JSON) — dieselbe Ablage wie Favoriten und Einstellungen.
 *
 * Wenige Zeilen ohne Beziehungen und ohne Abfragen: eine Datenbank wäre hier Aufwand ohne Nutzen.
 * Sobald Zeitpläne mit dem Verlauf verknüpft werden („hat der 7:30-Lauf geklappt?“), ziehen sie in
 * Room um — das JSON-Format ist deshalb schon eine Liste von Objekten.
 */
class ScheduleStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun list(): List<Schedule> = ScheduleJson.decode(prefs.getString(KEY, null))

    fun find(id: String): Schedule? = list().firstOrNull { it.id == id }

    /**
     * Einfügen oder ersetzen (per [Schedule.id]).
     *
     * Ersetzen behält den **Platz** in der Liste: Ein bearbeiteter Plan springt sonst ans Ende,
     * und der Nutzer sucht ihn dort, wo er vorher stand. (Gefunden von `ScheduleStoreTest`.)
     */
    fun save(schedule: Schedule) {
        val normalized = schedule.normalized()
        val current = list()
        val index = current.indexOfFirst { it.id == schedule.id }
        val updated = if (index >= 0) {
            current.toMutableList().also { it[index] = normalized }
        } else {
            current + normalized
        }
        write(updated)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = list()
        val target = current.firstOrNull { it.id == id } ?: return
        write(current.map { if (it.id == id) target.copy(enabled = enabled) else it })
    }

    fun delete(id: String) {
        write(list().filterNot { it.id == id })
    }

    private fun write(schedules: List<Schedule>) {
        prefs.edit().putString(KEY, ScheduleJson.encodeList(schedules)).apply()
    }

    private companion object {
        const val NAME = "schedules"
        const val KEY = "list"
    }
}
