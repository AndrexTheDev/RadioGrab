package app.radiograb.android

import android.content.Context
import app.radiograb.capture.StationRef

/**
 * Merkt sich, dass eine Aufnahme **läuft** (`docs/06` § 6, „Prozess-Tod-Recovery“).
 *
 * Der Marker ist die einzige Information, die den Prozess überlebt: Sender, Startzeit und die
 * Info „sauber beendet oder nicht“. Wird der Dienst vom System beendet (Prozess-Kill) oder greift
 * das `dataSync`-Zeitbudget (`onTimeout`, Android 15), bleibt der Marker **unrein** stehen — beim
 * nächsten Start bietet die Oberfläche „Fortsetzen“ an. Ein normaler Stop (Nutzer oder
 * Sitzungsende) räumt ihn ab.
 *
 * Bewusst kein Room: eine Zeile, drei Felder. Dieselbe Ablage wie Favoriten/Einstellungen, damit
 * die App auch ohne Datenbank vollständig funktioniert.
 */
object SessionMarker {

    private const val NAME = "radiograb_session"
    private const val KEY_STATION = "station"
    private const val KEY_STARTED = "started_at"
    private const val KEY_INTERRUPTED = "interrupted"

    data class Session(val station: StationRef, val startedAtMs: Long)

    fun markStarted(context: Context, station: StationRef) {
        prefs(context).edit()
            .putString(KEY_STATION, StationJson.encode(station))
            .putLong(KEY_STARTED, System.currentTimeMillis())
            .putBoolean(KEY_INTERRUPTED, true)
            .apply()
    }

    /** Sauberer Abschluss: nichts mehr anbieten. */
    fun markStopped(context: Context) {
        prefs(context).edit().putBoolean(KEY_INTERRUPTED, false).apply()
    }

    /** Unterbrochene Sitzung, sonst `null`. */
    fun interrupted(context: Context): Session? {
        val prefs = prefs(context)
        if (!prefs.getBoolean(KEY_INTERRUPTED, false)) return null
        val station = StationJson.decode(prefs.getString(KEY_STATION, null)) ?: return null
        return Session(station = station, startedAtMs = prefs.getLong(KEY_STARTED, 0L))
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}
