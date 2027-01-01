package app.radiograb.android.schedule

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Die Ablage der Zeitpläne (Ebene **L1**, `docs/12`).
 *
 * `ScheduleTest` prüft Rechnen und JSON-Format. Hier geht es um die Datei dahinter: Was passiert
 * beim **Ersetzen**, beim **Abschalten** und beim **Löschen**? Ein Fehler an dieser Stelle heißt
 * nicht „falsche Anzeige“, sondern „die Aufnahme kommt nicht“ — oder schlimmer: sie kommt zweimal,
 * weil ein alter Eintrag stehen bleibt.
 */
@RunWith(RobolectricTestRunner::class)
class ScheduleStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun schedule(
        id: String = "plan-1",
        name: String = "DRS 3",
        hour: Int = 7,
        minute: Int = 30,
        duration: Int = 90,
        days: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
        enabled: Boolean = true,
    ) = Schedule(
        id = id,
        stationName = name,
        streamUrl = "http://stream.example/$id",
        hour = hour,
        minute = minute,
        durationMinutes = duration,
        days = days,
        enabled = enabled,
    )

    @Test
    fun `leere Ablage liefert eine leere Liste`() {
        assertEquals(emptyList<Schedule>(), ScheduleStore(context).list())
        assertNull(ScheduleStore(context).find("gibt-es-nicht"))
    }

    @Test
    fun `Speichern und Lesen ist ein Rundlauf`() {
        val store = ScheduleStore(context)
        val plan = schedule()
        store.save(plan)

        val gelesen = ScheduleStore(context).list()
        assertEquals(1, gelesen.size)
        assertEquals(plan.id, gelesen[0].id)
        assertEquals("DRS 3", gelesen[0].stationName)
        assertEquals("07:30", gelesen[0].timeLabel)
        assertEquals(90, gelesen[0].durationMinutes)
        assertEquals(setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), gelesen[0].days)
        assertTrue(gelesen[0].enabled)
    }

    @Test
    fun `gleiche ID ersetzt den Eintrag, statt ihn zu verdoppeln`() {
        val store = ScheduleStore(context)
        store.save(schedule(hour = 7))
        store.save(schedule(hour = 9, duration = 45))

        val gelesen = store.list()
        assertEquals("genau ein Eintrag nach dem Ersetzen", 1, gelesen.size)
        assertEquals("09:30", gelesen[0].timeLabel)
        assertEquals(45, gelesen[0].durationMinutes)
    }

    @Test
    fun `save raeumt den Plan auf - Klemmen, Sortierung, leerer Name`() {
        val store = ScheduleStore(context)
        store.save(
            schedule(name = "   ", hour = 99, minute = -5, duration = 5_000)
                .copy(days = setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY)),
        )

        val gelesen = store.list().single()
        assertEquals("Stunde geklemmt", 23, gelesen.hour)
        assertEquals("Minute geklemmt", 0, gelesen.minute)
        assertEquals("Dauer geklemmt", Schedule.MAX_DURATION, gelesen.durationMinutes)
        assertEquals(
            "leerer Sendername fällt auf die URL zurück",
            "http://stream.example/plan-1",
            gelesen.stationName,
        )
        assertEquals(
            "Tage sind sortiert",
            listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY),
            gelesen.days.toList(),
        )
    }

    @Test
    fun `mehrere Pläne bleiben in der Reihenfolge des Speicherns`() {
        val store = ScheduleStore(context)
        store.save(schedule(id = "a", name = "Erster"))
        store.save(schedule(id = "b", name = "Zweiter"))
        store.save(schedule(id = "c", name = "Dritter"))

        assertEquals(listOf("a", "b", "c"), store.list().map { it.id })

        // Ersetzen ändert die Position nicht — die Liste springt im UI nicht.
        store.save(schedule(id = "b", name = "Zweiter, neu"))
        assertEquals(listOf("a", "b", "c"), store.list().map { it.id })
        assertEquals("Zweiter, neu", store.find("b")?.stationName)
    }

    @Test
    fun `setEnabled schaltet genau einen Plan und lässt den Rest stehen`() {
        val store = ScheduleStore(context)
        store.save(schedule(id = "a"))
        store.save(schedule(id = "b"))

        store.setEnabled("a", false)

        assertFalse("a ist aus", store.find("a")!!.enabled)
        assertTrue("b bleibt an", store.find("b")!!.enabled)
        store.setEnabled("a", true)
        assertTrue("a wieder an", store.find("a")!!.enabled)
    }

    @Test
    fun `setEnabled mit unbekannter ID ändert nichts`() {
        val store = ScheduleStore(context)
        store.save(schedule(id = "a"))

        store.setEnabled("gibt-es-nicht", false)

        assertEquals("unverändert ein Eintrag", 1, store.list().size)
        assertTrue(store.find("a")!!.enabled)
    }

    @Test
    fun `delete entfernt nur den einen Plan`() {
        val store = ScheduleStore(context)
        store.save(schedule(id = "a"))
        store.save(schedule(id = "b"))

        store.delete("a")

        assertEquals(listOf("b"), store.list().map { it.id })
        store.delete("a") // zweimal löschen ist kein Fehler
        assertEquals(listOf("b"), store.list().map { it.id })
    }

    @Test
    fun `einmaliger Termin und Ausnahmen überleben die Ablage`() {
        val store = ScheduleStore(context)
        val termin = LocalDate.of(2026, 12, 31)
        store.save(
            schedule().copy(
                onceDate = termin,
                skipDates = setOf(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 25)),
            ),
        )

        val gelesen = store.list().single()
        assertEquals(termin, gelesen.onceDate)
        assertEquals(
            setOf(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 25)),
            gelesen.skipDates,
        )
        assertEquals("einmalig am 31.12.2026", gelesen.daysLabel)
    }
}
