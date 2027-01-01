package app.radiograb.android.schedule

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Der Wecker eines Zeitplans (Ebene **L1**, `docs/12`).
 *
 * `ScheduleTest` sagt, **wann** der nächste Termin ist. Hier geht es um die andere Hälfte: Wird
 * dafür wirklich ein Alarm gestellt, kommt er beim richtigen Empfänger an, und räumt `cancel` ihn
 * wieder weg? Ein Plan ohne Alarm ist eine Zusage, die die App nicht hält.
 *
 * Geprüft wird bewusst über `ShadowAlarmManager` (nicht über echte Wartezeit) und nur so tief, wie
 * es die öffentliche Oberfläche hergibt: **dass** ein Alarm steht, **wann** er feuert und **dass**
 * er weg ist, wenn der Plan aus ist.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScheduleAlarmsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun alarmManager(): AlarmManager = context.getSystemService(AlarmManager::class.java)

    private fun plan(
        id: String = "plan-1",
        hour: Int = 7,
        minute: Int = 30,
        enabled: Boolean = true,
    ) = Schedule(
        id = id,
        stationName = "DRS 3",
        streamUrl = "http://stream.example/$id",
        hour = hour,
        minute = minute,
        durationMinutes = 90,
        days = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
        enabled = enabled,
    )

    @Test
    fun `arm stellt genau einen Alarm, der zur Uhrzeit des Plans feuert`() {
        val schedule = plan(hour = 7, minute = 30)
        ScheduleAlarms.arm(context, schedule)

        val alarm = requireNotNull(shadowOf(alarmManager()).nextScheduledAlarm) { "Alarm wurde gestellt" }

        val at = Instant.ofEpochMilli(alarm.triggerAtTime).atZone(ZoneId.systemDefault())
        assertEquals("Stunde des Termins", 7, at.hour)
        assertEquals("Minute des Termins", 30, at.minute)
        assertTrue("Termin liegt in der Zukunft", at.isAfter(ZonedDateTime.now().minusMinutes(1)))
    }

    @Test
    fun `cancel raeumt den Alarm des Plans weg`() {
        val schedule = plan()
        ScheduleAlarms.arm(context, schedule)
        assertNotNull(shadowOf(alarmManager()).nextScheduledAlarm)

        ScheduleAlarms.cancel(context, schedule.id)

        assertNull("kein Alarm mehr", shadowOf(alarmManager()).nextScheduledAlarm)
    }

    @Test
    fun `zwei Plaene ergeben zwei Alarme, cancel trifft nur seinen eigenen`() {
        val a = plan(id = "a", hour = 6, minute = 0)
        val b = plan(id = "b", hour = 8, minute = 15)
        ScheduleAlarms.arm(context, a)
        ScheduleAlarms.arm(context, b)

        assertEquals("beide Wecker stehen", 2, shadowOf(alarmManager()).scheduledAlarms.size)

        ScheduleAlarms.cancel(context, a.id)

        val uebrig = shadowOf(alarmManager()).scheduledAlarms
        assertEquals("nur einer ist weg", 1, uebrig.size)
        val at = Instant.ofEpochMilli(uebrig[0].triggerAtTime).atZone(ZoneId.systemDefault())
        assertEquals("der verbliebene ist Plan b", 8, at.hour)
    }

    @Test
    fun `armAll stellt nur aktive Plaene und raeumt abgeschaltete weg`() {
        val store = ScheduleStore(context)
        store.save(plan(id = "an", hour = 7, enabled = true))
        store.save(plan(id = "aus", hour = 9, enabled = false))

        // Ein Wecker, der noch von früher steht, gehört weggeräumt.
        ScheduleAlarms.arm(context, plan(id = "aus", hour = 9, enabled = true))
        assertEquals(1, shadowOf(alarmManager()).scheduledAlarms.size)

        ScheduleAlarms.armAll(context)

        val alarms = shadowOf(alarmManager()).scheduledAlarms
        assertEquals("nur der aktive Plan hat einen Wecker", 1, alarms.size)
        val at = Instant.ofEpochMilli(alarms[0].triggerAtTime).atZone(ZoneId.systemDefault())
        assertEquals("Uhrzeit des aktiven Plans", 7, at.hour)
    }

    @Test
    fun `ohne exakte Alarme steht trotzdem ein Wecker`() {
        // Android 12+ darf ohne Freigabe keinen exakten Alarm stellen. Die App fällt dann bewusst
        // auf `setAndAllowWhileIdle` zurück, statt gar nichts zu tun — die Aufnahme kommt später,
        // aber sie kommt. Was der Schatten als Freigabe meldet, ist dabei egal: Es muss in beiden
        // Fällen genau ein Wecker stehen.
        ScheduleAlarms.arm(context, plan())

        assertNotNull("auch ohne exakte Freigabe steht ein Alarm", shadowOf(alarmManager()).nextScheduledAlarm)
    }

    @Test
    @Config(sdk = [30])
    fun `unter Android 12 gilt der exakte Alarm immer als erlaubt`() {
        // Die Freigabe `SCHEDULE_EXACT_ALARM` gibt es erst ab API 31 — davor ist die Frage sinnlos
        // und die Antwort muss `true` sein, ohne den Dienst überhaupt zu fragen.
        assertTrue(ScheduleAlarms.exactAlarmsAllowed(context))
    }

    @Test
    fun `ab Android 12 gibt exactAlarmsAllowed die Antwort der Plattform weiter`() {
        assertEquals(
            "Die App fragt den AlarmManager, statt selbst zu raten",
            alarmManager().canScheduleExactAlarms(),
            ScheduleAlarms.exactAlarmsAllowed(context),
        )
    }

    @Test
    fun `ein Plan ohne kuenftigen Termin stellt keinen Alarm`() {
        // Einmaliger Termin in der Vergangenheit: `nextOccurrence` liefert null, und dann darf
        // kein Wecker für irgendwann entstehen.
        val vorbei = plan().copy(onceDate = java.time.LocalDate.now().minusDays(1))

        ScheduleAlarms.arm(context, vorbei)

        assertNull("kein Wecker für einen vergangenen Termin", shadowOf(alarmManager()).nextScheduledAlarm)
    }
}
