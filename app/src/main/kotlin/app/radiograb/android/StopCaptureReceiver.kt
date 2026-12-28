package app.radiograb.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * „Stop“ aus der Aufnahme-Benachrichtigung.
 *
 * Warum Broadcast und kein Dienst-Intent: Die Aufnahme kann in einem Vordergrunddienst **oder** in
 * einem user-initiated Job laufen; ein `startService` aus dem Hintergrund ist auf Android 8+ nicht
 * erlaubt. Ein expliziter Broadcast an eine Empfängerkomponente der eigenen App ist es.
 */
class StopCaptureReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_STOP) return
        CaptureRuntime.stop(context)
    }

    companion object {
        const val ACTION_STOP = "app.radiograb.action.RECEIVER_STOP"
    }
}
