package app.radiograb.android

import android.content.Context
import app.radiograb.capture.StationRef

/**
 * Die Anfrage „nimm diesen Sender auf“, gemerkt für den Fall, dass ein Job später startet.
 *
 * Warum das gespeichert wird: Ein user-initiated Job kann vom System zu einem anderen Zeitpunkt
 * gestartet werden als er geplant wurde (z. B. sobald das WLAN wieder da ist) — und der Prozess
 * dazwischen sterben. Die Absicht muss also auf der Platte liegen, nicht in einem Feld im Speicher.
 */
object CaptureRequest {

    private const val NAME = "radiograb_pending_capture"
    private const val KEY_URL = "url"
    private const val KEY_NAME = "name"
    private const val KEY_UUID = "uuid"
    private const val KEY_STOP_AFTER = "stop_after_ms"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun save(context: Context, station: StationRef, stopAfterMs: Long) {
        prefs(context).edit()
            .putString(KEY_URL, station.streamUrl)
            .putString(KEY_NAME, station.name)
            .putString(KEY_UUID, station.uuid)
            .putLong(KEY_STOP_AFTER, stopAfterMs)
            .apply()
    }

    /** Liest die gemerkte Anfrage und löscht sie — ein Job soll genau einmal starten. */
    fun take(context: Context): Pending? {
        val p = prefs(context)
        val url = p.getString(KEY_URL, null) ?: return null
        val name = p.getString(KEY_NAME, null) ?: url
        val uuid = p.getString(KEY_UUID, null) ?: name
        val stopAfter = p.getLong(KEY_STOP_AFTER, 0L)
        p.edit().clear().apply()
        return Pending(StationRef(uuid = uuid, name = name, streamUrl = url), stopAfter)
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    data class Pending(val station: StationRef, val stopAfterMs: Long)
}
