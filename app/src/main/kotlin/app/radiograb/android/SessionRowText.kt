package app.radiograb.android

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Die beiden Textzeilen einer Verlaufszeile („wann“ und „wie lange“).
 *
 * Warum das eine eigene Stelle ist: Diese Beschriftungen stehen im Verlauf, in der Benachrichtigung
 * und in der Abnahmeliste (`docs/11` § 4b, G6) — und bis jetzt waren sie privat in
 * [SessionsViewModel] vergraben und damit ungetestet. „2 h 5 min“ statt „2 h 5 min“ bei 7 500 000 ms
 * fällt auf einem Gerät erst nach einer echten Aufnahme auf.
 */
object SessionRowText {

    /** „26.12. 07:30“ — deutsch, mit der Zeitzone des Geräts. */
    fun whenLabel(startedAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        FORMAT.withZone(zone).format(Instant.ofEpochMilli(startedAtMs))

    /**
     * „45 min“ unter einer Stunde, darüber „2 h 5 min“.
     *
     * Bewusst ohne Sekunden: Bei einer Aufnahme von 45 Minuten interessiert die Sekunde nicht, und
     * die Zeile wird sonst unruhig. Negative Werte (kaputte Zeitstempel) werden zu „0 min“, nicht zu
     * „-1 h -5 min“.
     */
    fun duration(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) "$hours h $minutes min" else "$minutes min"
    }

    private val FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.GERMAN)
}
