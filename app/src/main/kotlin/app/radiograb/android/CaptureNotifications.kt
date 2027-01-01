package app.radiograb.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * Eine Benachrichtigung, zwei Hosts.
 *
 * Ab Android 14 kann eine lange Aufnahme in einem *user-initiated data transfer job* laufen
 * ([UserInitiatedTransferService]) statt in einem Vordergrunddienst. Beide zeigen dieselbe
 * Benachrichtigung — der Unterschied ist nur, **wie** sie angezeigt wird
 * (`startForeground`/`notify` bzw. `JobService.setNotification`). Deshalb wird sie hier gebaut und
 * nicht zweimal.
 *
 * Der „Stop“-Knopf schickt einen **expliziten Broadcast** an [StopCaptureReceiver] statt einen
 * Dienst zu starten: Wenn die Aufnahme in einem Job läuft, ist der Vordergrunddienst gar nicht
 * aktiv, und ein Dienststart aus dem Hintergrund wäre auf Android 8+ verboten.
 */
object CaptureNotifications {

    const val CHANNEL_ID = "capture"
    const val NOTIFICATION_ID = 42

    fun ensureChannel(context: Context) {
        // Kein Versionscheck: `minSdk 26` heißt, die Kanal-API ist immer vorhanden (Lint:
        // `ObsoleteSdkInt` — der Zweig wäre toter Code).
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.capture_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.capture_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun runningTitle(context: Context): String = context.getString(R.string.capture_running)

    fun build(context: Context, title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, StopCaptureReceiver::class.java).setAction(StopCaptureReceiver.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }
}
