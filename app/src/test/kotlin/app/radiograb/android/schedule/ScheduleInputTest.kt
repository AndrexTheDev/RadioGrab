package app.radiograb.android.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/**
 * Eingaben des Zeitplan-Dialogs — reine Logik, jetzt aus dem Dialog herausgezogen.
 *
 * Warum das eigene Tests verdient: Ein „31.02.“ oder ein „7.5:30“ darf keinen Wecker erzeugen, der
 * nie klingelt oder im schlimmsten Fall eine Aufnahme zur falschen Zeit startet.
 */
class ScheduleInputTest {

    private val today = LocalDate.of(2026, 12, 26)

    @Test
    fun `Uhrzeit akzeptiert nur echte Stunden und Minuten`() {
        assertEquals(7 to 30, ScheduleInput.time("07:30"))
        assertEquals(0 to 0, ScheduleInput.time("00:00"))
        assertEquals(23 to 59, ScheduleInput.time(" 23:59 "))
        assertEquals(7 to 5, ScheduleInput.time("7:5"))
        assertNull(ScheduleInput.time("24:00"))
        assertNull(ScheduleInput.time("12:60"))
        assertNull(ScheduleInput.time("0730"))
        assertNull(ScheduleInput.time(""))
    }

    @Test
    fun `Datum versteht deutsche und ISO-Schreibweise`() {
        assertEquals(LocalDate.of(2026, 12, 31), ScheduleInput.date("31.12.2026", today))
        assertEquals(LocalDate.of(2026, 12, 31), ScheduleInput.date("2026-12-31", today))
        assertEquals(LocalDate.of(2026, 12, 31), ScheduleInput.date("31/12/2026", today))
        // Ohne Jahr: laufendes Jahr (aus dem Test „heute“).
        assertEquals(LocalDate.of(2026, 12, 31), ScheduleInput.date("31.12.", today))
        assertEquals(LocalDate.of(2027, 1, 2), ScheduleInput.date("2.1.2027", today))
    }

    @Test
    fun `unmoegliche Daten werden abgelehnt`() {
        assertNull(ScheduleInput.date("31.02.2026", today))
        assertNull(ScheduleInput.date("32.12.2026", today))
        assertNull(ScheduleInput.date("12.13.2026", today))
        assertNull(ScheduleInput.date("kein Datum", today))
        assertNull(ScheduleInput.date("", today))
    }

    @Test
    fun `Datumsliste ist leer gueltig, aber mit Fehler ungueltig`() {
        assertEquals(emptySet<LocalDate>(), ScheduleInput.dates("", today))
        assertEquals(emptySet<LocalDate>(), ScheduleInput.dates("   ", today))
        assertEquals(
            setOf(LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 26)),
            ScheduleInput.dates("25.12.2026, 26.12.2026", today),
        )
        // Doppelte Einträge sind harmlos (Menge), ein Fehler macht die ganze Liste ungültig.
        assertEquals(
            setOf(LocalDate.of(2026, 12, 25)),
            ScheduleInput.dates("25.12.2026; 25.12.2026", today),
        )
        assertNull(ScheduleInput.dates("25.12.2026, kaputt", today))
    }
}
