package app.radiograb.android.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.time.ZonedDateTime

/**
 * Der Wecker für einen Zeitplan (`AlarmManager`).
 *
 * Warum `setAlarmClock` und nicht ein Handler im Dienst: Der Dienst läuft nur während einer
 * Aufnahme. Der Wecker muss aus dem Tiefschlaf heraus wecken — sonst nimmt die App nichts auf, weil
 * das Telefon im Standby ist. `setAlarmClock` ist außerdem der **einzige** Alarmtyp, der ab
 * Android 12 den Start eines Vordergrunddienstes aus dem Hintergrund erlaubt (`docs/06` § 3.1).
 *
 * **Android 12+:** exakte Alarme brauchen die Nutzer-Freigabe (`SCHEDULE_EXACT_ALARM`). Fehlt sie,
 * wird bewusst auf `setAndAllowWhileIdle` (unbedingt, aber ungenau — bis zu einige Minuten später)
 * zurückgefallen, statt gar nichts zu tun; die Oberfläche weist auf die fehlende Freigabe hin. Dann
 * kann der Dienststart scheitern — [ScheduleReceiver] schreibt das in den Verlauf, statt es zu
 * verschweigen.
 */
object ScheduleAlarms {

    private const val REQUEST_CODE_BASE = 7_300

    fun arm(context: Context, schedule: Schedule) {
        val next = ScheduleTimes.nextOccurrence(schedule, ZonedDateTime.now()) ?: return
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = next.toInstant().toEpochMilli()
        val pending = pendingIntent(context, schedule.id)
        runCatching {
            if (exactAlarmsAllowed(context)) {
                // Alarmuhr statt „nur exakt“: erlaubt den FGS-Start aus dem Hintergrund.
                manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAt, showIntent(context)),
                    pending,
                )
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        }.onFailure {
            // Letzter Ausweg: ohne „exact“ läuft es trotzdem, nur später.
            runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending) }
        }
    }

    fun cancel(context: Context, scheduleId: String) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { manager.cancel(pendingIntent(context, scheduleId)) }
    }

    /** Alle aktiven Zeitpläne neu stellen (App-Start, Boot, Freigabe erteilt). */
    fun armAll(context: Context) {
        val store = ScheduleStore(context)
        store.list().forEach { schedule ->
            if (schedule.enabled) arm(context, schedule) else cancel(context, schedule.id)
        }
    }

    fun exactAlarmsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val manager = context.getSystemService(AlarmManager::class.java) ?: return false
        return manager.canScheduleExactAlarms()
    }

    /** Was passiert, wenn der Nutzer auf das Wecker-Symbol tippt: die App öffnen. */
    private fun showIntent(context: Context): PendingIntent {
        val intent = Intent(context, app.radiograb.android.MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun pendingIntent(context: Context, scheduleId: String): PendingIntent {
        val intent = Intent(context, ScheduleReceiver::class.java)
            .setAction(ScheduleReceiver.ACTION_FIRE)
            .putExtra(ScheduleReceiver.EXTRA_ID, scheduleId)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_BASE + scheduleId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
