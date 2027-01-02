package app.radiograb.android.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.radiograb.android.CaptureRuntime
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.SessionEntity
import app.radiograb.capture.StationRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Weckt die App für einen Zeitplan und stellt den nächsten Termin gleich wieder.
 *
 * Reihenfolge ist Absicht: **erst** den nächsten Alarm stellen, **dann** aufnehmen. Geht beim
 * Aufnahmestart etwas schief, ist der Zeitplan trotzdem nicht „verloren“.
 *
 * Der Aufnahmedienst startet aus dem Hintergrund; ab Android 12 ist das nur erlaubt, weil der
 * Alarm ein exakter Alarm mit `SCHEDULE_EXACT_ALARM` ist. Wird der Start trotzdem blockiert
 * (`ForegroundServiceStartNotAllowedException`), landet ein Eintrag im Verlauf — der Nutzer sieht
 * im Aufnahme-Tab, dass es geklemmt hat, statt auf eine Aufnahme zu warten, die nie kommt.
 */
class ScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FIRE -> onFire(context, intent.getStringExtra(EXTRA_ID))
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_EXACT_ALARM_PERMISSION_CHANGED,
            -> ScheduleAlarms.armAll(context)
        }
    }

    private fun onFire(context: Context, id: String?) {
        if (id == null) return
        val store = ScheduleStore(context)
        val schedule = store.find(id) ?: return
        if (schedule.onceDate != null) {
            // Einmaliger Termin: kein nächster Termin, der Plan schaltet sich selbst ab. Er bleibt
            // sichtbar („aus“), damit man nachvollziehen kann, was gelaufen ist.
            ScheduleAlarms.cancel(context, schedule.id)
            store.setEnabled(schedule.id, false)
        } else if (schedule.enabled) {
            // Erst den nächsten Termin stellen, dann aufnehmen — ein Fehler beim Start darf den
            // Plan nicht verlieren.
            ScheduleAlarms.arm(context, schedule)
        } else {
            // Abgeschalteter Plan: Der Wecker hat trotzdem gefeuert (der Nutzer hat kurz vorher
            // abgeschaltet, oder ein alter Alarm lag noch). Ihn jetzt neu zu stellen hieße, jede
            // Woche einen Wecker zu setzen, der nichts tut — also aufräumen.
            ScheduleAlarms.cancel(context, schedule.id)
        }
        if (!schedule.enabled) return

        val station = StationRef(
            uuid = schedule.streamUrl,
            name = schedule.stationName,
            streamUrl = schedule.streamUrl,
        )
        val outcome = runCatching {
            CaptureRuntime.start(
                context = context,
                station = station,
                stopAfterMs = schedule.durationMinutes * 60_000L,
                scheduleLabel = schedule.sessionLabel,
            )
        }
        if (outcome.isFailure) {
            val now = System.currentTimeMillis()
            runCatching {
                runBlocking(Dispatchers.IO) {
                    RadioGrabDatabase.get(context).sessions().insert(
                        SessionEntity(
                            stationName = schedule.stationName,
                            streamUrl = schedule.streamUrl,
                            startedAtMs = now,
                            endedAtMs = now,
                            files = 0,
                            bytes = 0,
                            endReason = "Zeitplan: Start nicht erlaubt (Android-Hintergrundgrenze)",
                            interrupted = true,
                            scheduleLabel = schedule.sessionLabel,
                        ),
                    )
                }
            }
        }
    }

    companion object {
        const val ACTION_FIRE = "app.radiograb.action.SCHEDULE_FIRE"
        const val EXTRA_ID = "app.radiograb.extra.SCHEDULE_ID"
        private const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}
