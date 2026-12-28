package app.radiograb.android.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Zeitplan-Logik: „wann ist der nächste Termin?“ und das Speicherformat.
 *
 * Der Wecker selbst (AlarmManager) ist Android — hier wird das geprüft, was man im Feld falsch
 * macht: Wochentage, „heute schon vorbei“, Mitternacht, Sommerzeit, kaputtes JSON.
 */
class ScheduleTest {

    private val berlin = ZoneId.of("Europe/Berlin")

    /** 26.12.2026 ist ein Samstag. */
    private fun saturdayAt(hour: Int, minute: Int = 0): ZonedDateTime =
        ZonedDateTime.of(LocalDateTime.of(2026, 12, 26, hour, minute), berlin)

    @Test
    fun `taeglich - heute noch nicht vorbei bleibt heute`() {
        val next = ScheduleTimes.nextOccurrence(7, 30, emptySet(), saturdayAt(6))
        assertEquals(LocalDateTime.of(2026, 12, 26, 7, 30), next?.toLocalDateTime())
    }

    @Test
    fun `taeglich - heute vorbei wird morgen`() {
        val next = ScheduleTimes.nextOccurrence(7, 30, emptySet(), saturdayAt(8))
        assertEquals(LocalDateTime.of(2026, 12, 27, 7, 30), next?.toLocalDateTime())
    }

    @Test
    fun `genau jetzt ist kein Termin mehr`() {
        val next = ScheduleTimes.nextOccurrence(7, 30, emptySet(), saturdayAt(7, 30))
        assertEquals(LocalDateTime.of(2026, 12, 27, 7, 30), next?.toLocalDateTime())
    }

    @Test
    fun `nur montag - vom samstag aus zwei tage voraus`() {
        val next = ScheduleTimes.nextOccurrence(7, 30, setOf(DayOfWeek.MONDAY), saturdayAt(10))
        assertEquals(LocalDateTime.of(2026, 12, 28, 7, 30), next?.toLocalDateTime())
        assertEquals(DayOfWeek.MONDAY, next?.dayOfWeek)
    }

    @Test
    fun `werkstage - vom samstag auf montag`() {
        val next = ScheduleTimes.nextOccurrence(6, 0, ScheduleTimes.WEEKDAYS, saturdayAt(22))
        assertEquals(DayOfWeek.MONDAY, next?.dayOfWeek)
        assertEquals(LocalDateTime.of(2026, 12, 28, 6, 0), next?.toLocalDateTime())
    }

    @Test
    fun `mitternacht als startzeit`() {
        val next = ScheduleTimes.nextOccurrence(0, 0, emptySet(), saturdayAt(23, 59))
        assertEquals(LocalDateTime.of(2026, 12, 27, 0, 0), next?.toLocalDateTime())
    }

    @Test
    fun `tage-Label`() {
        assertEquals("täglich", ScheduleTimes.daysLabel(emptySet()))
        assertEquals("Mo–Fr", ScheduleTimes.daysLabel(ScheduleTimes.WEEKDAYS))
        assertEquals("Sa, So", ScheduleTimes.daysLabel(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)))
        assertEquals("Mi", ScheduleTimes.daysLabel(setOf(DayOfWeek.WEDNESDAY)))
    }

    @Test
    fun `Verlaufs-Label nennt Tage, Zeit und Dauer`() {
        val weekdays = Schedule(
            id = "a", stationName = "Sender", streamUrl = "http://stream",
            hour = 7, minute = 30, durationMinutes = 90, days = ScheduleTimes.WEEKDAYS,
        )
        assertEquals("Mo–Fr 07:30, 1 h 30 min", weekdays.sessionLabel)

        val daily = weekdays.copy(days = emptySet(), durationMinutes = 45)
        assertEquals("täglich 07:30, 45 min", daily.sessionLabel)

        val once = weekdays.copy(onceDate = LocalDate.of(2026, 12, 31), hour = 22, minute = 5, durationMinutes = 120)
        assertEquals("einmalig am 31.12.2026 22:05, 2 h", once.sessionLabel)
    }

    @Test
    fun `kurzes Label fuer den naechsten Termin`() {
        val next = ScheduleTimes.nextOccurrence(7, 30, setOf(DayOfWeek.MONDAY), saturdayAt(10))!!
        assertEquals("Mo 07:30", ScheduleTimes.shortLabel(next))
    }

    @Test
    fun `einmaliger Termin in der Zukunft`() {
        val once = LocalDate.of(2026, 12, 31)
        val next = ScheduleTimes.nextOccurrence(22, 0, emptySet(), saturdayAt(10), once)
        assertEquals(LocalDateTime.of(2026, 12, 31, 22, 0), next?.toLocalDateTime())
    }

    @Test
    fun `einmaliger Termin vorbei ergibt keinen Termin`() {
        val once = LocalDate.of(2026, 12, 26)
        assertNull(ScheduleTimes.nextOccurrence(6, 0, emptySet(), saturdayAt(10), once))
        // derselbe Tag, Uhrzeit noch offen → heute
        assertEquals(
            LocalDateTime.of(2026, 12, 26, 22, 0),
            ScheduleTimes.nextOccurrence(22, 0, emptySet(), saturdayAt(10), once)?.toLocalDateTime(),
        )
    }

    @Test
    fun `Ausnahmedatum verschiebt den Termin auf den naechsten freien Tag`() {
        // 26.12.2026 ist ein Samstag; der Plan läuft täglich um 7:30.
        val skip = setOf(LocalDate.of(2026, 12, 27))
        val next = ScheduleTimes.nextOccurrence(
            hour = 7,
            minute = 30,
            days = emptySet(),
            now = saturdayAt(10),
            skipDates = skip,
        )
        // Samstag 10:00 → nächster Termin ist Sonntag 27.12. — der ist ausgenommen, also Montag.
        assertEquals(LocalDate.of(2026, 12, 28), next?.toLocalDate())
    }

    @Test
    fun `Ausnahmen duerfen den Plan nicht abschalten`() {
        // Eine ganze Woche ausgenommen: Der Plan muss am achten Tag wieder greifen.
        val start = LocalDate.of(2026, 12, 26)
        val skip = (0..6).map { start.plusDays(it.toLong()) }.toSet()
        val next = ScheduleTimes.nextOccurrence(
            hour = 7,
            minute = 30,
            days = emptySet(),
            now = saturdayAt(10),
            skipDates = skip,
        )
        assertEquals(LocalDate.of(2027, 1, 2), next?.toLocalDate())
    }

    @Test
    fun `einmaliger Termin auf einem Ausnahmetag faellt aus`() {
        val once = LocalDate.of(2026, 12, 31)
        val next = ScheduleTimes.nextOccurrence(
            hour = 22,
            minute = 0,
            days = emptySet(),
            now = saturdayAt(10),
            onceDate = once,
            skipDates = setOf(once),
        )
        assertNull(next)
    }

    @Test
    fun `Ausnahmen ueberleben den JSON-Umweg und sind sortiert`() {
        val schedule = Schedule(
            id = "s1",
            stationName = "Radio Beispiel",
            streamUrl = "http://radio.example/live",
            hour = 7,
            minute = 30,
            durationMinutes = 60,
            skipDates = setOf(LocalDate.of(2026, 12, 26), LocalDate.of(2026, 12, 25)),
        ).normalized()

        val back = ScheduleJson.decode(ScheduleJson.encodeList(listOf(schedule))).single()
        assertEquals(
            listOf(LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26)),
            back.skipDates.toList(),
        )
        assertEquals("außer 25.12.2026, 26.12.2026", back.skipLabel)
        // Ohne Ausnahmen bleibt das Feld leer und das JSON schlank.
        val plain = schedule.copy(skipDates = emptySet())
        assertEquals("", plain.skipLabel)
        assertFalse(ScheduleJson.encode(plain).contains("\"skip\""))
    }

    @Test
    fun `einmaliger Termin ignoriert Wochentage`() {
        // 31.12.2026 ist ein Donnerstag; ein Plan nur für Montag darf trotzdem am 31.12. laufen.
        val once = LocalDate.of(2026, 12, 31)
        val next = ScheduleTimes.nextOccurrence(22, 0, setOf(DayOfWeek.MONDAY), saturdayAt(10), once)
        assertEquals(DayOfWeek.THURSDAY, next?.dayOfWeek)
    }

    @Test
    fun `einmaliger Termin ueberlebt JSON`() {
        val schedule = Schedule(
            id = "once",
            stationName = "Radio Beispiel",
            streamUrl = "http://stream.example/once",
            hour = 22,
            minute = 15,
            durationMinutes = 120,
            days = setOf(DayOfWeek.MONDAY),
            onceDate = LocalDate.of(2026, 12, 31),
        )
        val back = ScheduleJson.decode(ScheduleJson.encodeList(listOf(schedule))).single()
        assertEquals(LocalDate.of(2026, 12, 31), back.onceDate)
        assertEquals("einmalig am 31.12.2026", back.daysLabel)
    }

    @Test
    fun `JSON hin und zurueck`() {
        val schedule = Schedule(
            id = "abc",
            stationName = "Radio \"Beispiel\"",
            streamUrl = "http://stream.example/jazz?a=1&b=2",
            hour = 7,
            minute = 5,
            durationMinutes = 90,
            days = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            enabled = false,
        )
        val text = ScheduleJson.encodeList(listOf(schedule))
        val back = ScheduleJson.decode(text)
        assertEquals(1, back.size)
        assertEquals(schedule, back.single())
    }

    @Test
    fun `kaputtes JSON ergibt leere Liste`() {
        assertTrue(ScheduleJson.decode("kein json").isEmpty())
        assertTrue(ScheduleJson.decode(null).isEmpty())
        assertTrue(ScheduleJson.decode("[{\"hour\":3}]").isEmpty())
    }

    @Test
    fun `normalized begrenzt und repariert`() {
        val fixed = Schedule(
            id = "x",
            stationName = "  ",
            streamUrl = "http://stream.example/x",
            hour = 30,
            minute = -5,
            durationMinutes = 5_000,
            days = setOf(DayOfWeek.SUNDAY, DayOfWeek.MONDAY),
        ).normalized()
        assertEquals(23, fixed.hour)
        assertEquals(0, fixed.minute)
        assertEquals(720, fixed.durationMinutes)
        assertEquals("http://stream.example/x", fixed.stationName)
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.SUNDAY), fixed.days.toList())
    }
}
