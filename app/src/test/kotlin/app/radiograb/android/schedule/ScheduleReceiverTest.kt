package app.radiograb.android.schedule

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.radiograb.android.CaptureService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.DayOfWeek

/**
 * Der **Feuer-Pfad** eines Zeitplans (Ebene **L1**, `docs/12`).
 *
 * Hier läuft zusammen, was vorher einzeln geprüft war: Wecker → Receiver → nächster Alarm, Plan
 * abschalten, Aufnahmedienst starten. Genau diese Reihenfolge ist die Zusage der App („jeden
 * Werktag um 7:30 aufnehmen“); ein Fehler darin fällt erst beim Nutzer auf — als Aufnahme, die
 * nicht kommt, oder als Plan, der sich nie wieder meldet.
 *
 * Was hier **nicht** geht: der Dienst wirklich starten (Robolectric zeichnet nur den Aufruf auf) und
 * ein von Android blockierter Start (`ForegroundServiceStartNotAllowedException`) — dafür braucht es
 * ein echtes Gerät, siehe `docs/11` § 4b.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleReceiverTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun plan(
        id: String = "plan-1",
        hour: Int = 7,
        minute: Int = 30,
        duration: Int = 90,
        enabled: Boolean = true,
        onceDate: java.time.LocalDate? = null,
    ) = Schedule(
        id = id,
        stationName = "DRS 3",
        streamUrl = "http://stream.example/$id",
        hour = hour,
        minute = minute,
        durationMinutes = duration,
        days = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
        enabled = enabled,
        onceDate = onceDate,
    )

    private fun fire(id: String?) {
        val intent = Intent(ScheduleReceiver.ACTION_FIRE).setPackage(context.packageName)
        if (id != null) intent.putExtra(ScheduleReceiver.EXTRA_ID, id)
        ScheduleReceiver().onReceive(context, intent)
    }

    private fun broadcast(action: String) {
        ScheduleReceiver().onReceive(context, Intent(action).setPackage(context.packageName))
    }

    private fun alarmManager(): AlarmManager = context.getSystemService(AlarmManager::class.java)

    private fun startedService(): Intent? = shadowOf(app).nextStartedService

    @Test
    fun `Feuern startet den Aufnahmedienst mit den Werten des Plans`() {
        val store = ScheduleStore(context)
        val schedule = plan(duration = 90)
        store.save(schedule)

        fire(schedule.id)

        val started = requireNotNull(startedService()) { "Der Aufnahmedienst wurde gestartet" }
        assertEquals(CaptureService::class.java.name, started.component?.className)
        assertEquals("Sender-URL", schedule.streamUrl, started.getStringExtra(CaptureService.EXTRA_URL))
        assertEquals("Sendername", "DRS 3", started.getStringExtra(CaptureService.EXTRA_NAME))
        assertEquals(
            "Aufnahmedauer als Stop-Zeit",
            90 * 60_000L,
            started.getLongExtra(CaptureService.EXTRA_STOP_AFTER_MS, 0L),
        )
        assertEquals(
            "Zeitplan-Kurzform landet im Verlauf",
            schedule.sessionLabel,
            started.getStringExtra(CaptureService.EXTRA_SCHEDULE_LABEL),
        )
    }

    @Test
    fun `Feuern stellt den naechsten Termin, bevor aufgenommen wird`() {
        val store = ScheduleStore(context)
        val schedule = plan()
        store.save(schedule)

        fire(schedule.id)

        assertNotNull(
            "nach dem Feuern steht der nächste Wecker",
            shadowOf(alarmManager()).nextScheduledAlarm,
        )
    }

    @Test
    fun `Einmaliger Termin schaltet sich selbst ab und stellt keinen neuen Wecker`() {
        val store = ScheduleStore(context)
        val schedule = plan(onceDate = java.time.LocalDate.now().plusDays(2))
        store.save(schedule)

        fire(schedule.id)

        val danach = store.find(schedule.id)
        assertNotNull("der Plan bleibt sichtbar", danach)
        assertFalse("aber er ist aus", danach!!.enabled)
        assertNull("und es steht kein Wecker mehr", shadowOf(alarmManager()).nextScheduledAlarm)
        assertNotNull("die Aufnahme wurde trotzdem gestartet", startedService())
    }

    @Test
    fun `abgeschalteter Plan startet nichts und wird aufgeraeumt`() {
        val store = ScheduleStore(context)
        val schedule = plan(enabled = false)
        store.save(schedule)
        // Ein Wecker von früher steht noch (der Nutzer hat kurz vor dem Feuern abgeschaltet).
        ScheduleAlarms.arm(context, plan(enabled = true))
        assertNotNull(shadowOf(alarmManager()).nextScheduledAlarm)

        fire(schedule.id)

        assertNull("kein Dienststart für einen abgeschalteten Plan", startedService())
        assertNull(
            "der Wecker wird weggeräumt statt jede Woche neu gestellt",
            shadowOf(alarmManager()).nextScheduledAlarm,
        )
    }

    @Test
    fun `unbekannte ID tut nichts`() {
        val store = ScheduleStore(context)
        store.save(plan(id = "anderer-plan"))

        fire("gibt-es-nicht")

        assertNull("kein Dienststart", startedService())
        assertNull("kein Wecker gestellt", shadowOf(alarmManager()).nextScheduledAlarm)
    }

    @Test
    fun `fehlende ID tut nichts`() {
        fire(null)

        assertNull("kein Dienststart", startedService())
        assertNull("kein Wecker gestellt", shadowOf(alarmManager()).nextScheduledAlarm)
    }

    @Test
    fun `Boot und App-Update stellen alle Plaene neu`() {
        val store = ScheduleStore(context)
        store.save(plan(id = "a", hour = 6))
        store.save(plan(id = "b", hour = 8))
        store.save(plan(id = "aus", hour = 9, enabled = false))

        broadcast(Intent.ACTION_BOOT_COMPLETED)

        assertEquals(
            "beide aktiven Pläne haben einen Wecker, der abgeschaltete nicht",
            2,
            shadowOf(alarmManager()).scheduledAlarms.size,
        )

        // Ein App-Update ist derselbe Fall: Alarme überleben es nicht zuverlässig.
        shadowOf(alarmManager()).scheduledAlarms.toList().forEach { alarm ->
            alarm.operation?.let { alarmManager().cancel(it) }
        }
        broadcast(Intent.ACTION_MY_PACKAGE_REPLACED)
        assertEquals(2, shadowOf(alarmManager()).scheduledAlarms.size)
    }

    @Test
    fun `ein anderer Broadcast loest nichts aus`() {
        val store = ScheduleStore(context)
        store.save(plan())

        broadcast("app.radiograb.action.IRGENDWAS")

        assertNull("kein Dienststart", startedService())
        assertNull("kein Wecker gestellt", shadowOf(alarmManager()).nextScheduledAlarm)
    }

    @Test
    fun `der Receiver traegt keine Berechtigung vor sich her`() {
        // Nur eine Erinnerung an den Vertrag: Das Feuern kommt von unserem eigenen Alarm, nicht von
        // außen. Der Test hält fest, dass der Action-Name der App gehört (Präfix `app.radiograb`).
        assertTrue(ScheduleReceiver.ACTION_FIRE.startsWith("app.radiograb."))
    }
}
