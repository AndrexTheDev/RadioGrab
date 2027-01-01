package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Ebene **L0** (`docs/12`): die Textzeilen des Verlaufs (`SessionRowText`).
 *
 * Diese Beschriftungen sind die Antwort auf „ist die Nachtsitzung durchgelaufen?“. Sie stehen im
 * Verlauf, in der Abnahme (`docs/11` § 4b) und in der Antwort an den Nutzer — ein „-1 h -5 min“ bei
 * einem kaputten Zeitstempel wäre peinlich und wäre auf einem Gerät nie aufgefallen.
 */
class SessionRowTextTest {

    @Test
    fun dauer_unter_einer_stunde_ohne_stundenanteil() {
        assertEquals("0 min", SessionRowText.duration(0))
        assertEquals("0 min", SessionRowText.duration(59_999)) // 59,999 s runden nicht auf
        assertEquals("1 min", SessionRowText.duration(60_000))
        assertEquals("45 min", SessionRowText.duration(45 * 60_000L))
        assertEquals("59 min", SessionRowText.duration(59 * 60_000L + 59_000))
    }

    @Test
    fun dauer_ab_einer_stunde_mit_stunden_und_minuten() {
        assertEquals("1 h 0 min", SessionRowText.duration(3_600_000))
        assertEquals("2 h 5 min", SessionRowText.duration(7_500_000))
        // 1 h 59 min 59 s bleibt bei 59 Minuten — Sekunden werden bewusst nicht gezeigt.
        assertEquals("1 h 59 min", SessionRowText.duration(7_199_000))
    }

    @Test
    fun kaputte_zeitstempel_werden_zu_null_minuten() {
        // Kann passieren, wenn eine Sitzung ohne Endzeit in der Datenbank steht (Prozess-Kill).
        assertEquals("0 min", SessionRowText.duration(-5_000))
    }

    @Test
    fun wann_zeigt_datum_und_uhrzeit_in_der_zeitzone_des_geraets() {
        val start = Instant.parse("2026-12-26T06:30:00Z").toEpochMilli()

        // Zürich ist im Winter UTC+1, UTC bleibt UTC — dieselbe Sitzung, zwei Uhren.
        assertEquals("26.12. 07:30", SessionRowText.whenLabel(start, ZoneId.of("Europe/Zurich")))
        assertEquals("26.12. 06:30", SessionRowText.whenLabel(start, ZoneOffset.UTC))
        assertEquals("26.12. 20:30", SessionRowText.whenLabel(start, ZoneId.of("Pacific/Kiritimati")))
        // Über Mitternacht hinweg muss das Datum mitwandern (Nachtexporte laufen 23:30 los).
        val spaet = Instant.parse("2026-12-26T23:30:00Z").toEpochMilli()
        assertEquals("26.12. 23:30", SessionRowText.whenLabel(spaet, ZoneOffset.UTC))
        assertEquals("27.12. 00:30", SessionRowText.whenLabel(spaet, ZoneId.of("Europe/Zurich")))
        assertEquals("27.12. 13:30", SessionRowText.whenLabel(spaet, ZoneId.of("Pacific/Kiritimati")))
    }
}
