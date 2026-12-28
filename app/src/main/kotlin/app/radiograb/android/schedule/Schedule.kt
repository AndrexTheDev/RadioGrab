package app.radiograb.android.schedule

import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Ein Zeitplan: „jeden Werktag um 7:30 für 90 Minuten Sender X aufnehmen“ (`docs/10`, M5).
 *
 * Bewusst **ohne** Android-Abhängigkeiten — Rechnen und Serialisieren sind reine JVM-Logik und
 * damit ohne Gerät testbar (`ScheduleTest`). Was Zeitpläne wirklich schwierig macht, ist nicht der
 * Wecker, sondern die Frage *„wann ist der nächste Termin?“* (Wochentage, heute schon vorbei,
 * Sommerzeit) — genau die steckt hier drin.
 */
data class Schedule(
    val id: String,
    val stationName: String,
    val streamUrl: String,
    /** Stunde 0–23 in der lokalen Zeitzone. */
    val hour: Int,
    /** Minute 0–59. */
    val minute: Int,
    /** Aufnahmedauer in Minuten (5–720). */
    val durationMinutes: Int,
    /** Wochentage; **leer = täglich**. Wird ignoriert, wenn [onceDate] gesetzt ist. */
    val days: Set<DayOfWeek> = emptySet(),
    val enabled: Boolean = true,
    /**
     * Einmaliger Termin an genau diesem Datum — `null` = wiederholend nach [days].
     *
     * Warum beides in einem Modell: „Aufnahme am 31.12. um 22:00“ ist derselbe Ablauf wie ein
     * wiederholender Plan, nur mit einem anderen Ende (`ScheduleReceiver` schaltet nach dem Lauf
     * ab). Zwei getrennte Modelle hätten zwei Wecker, zwei Löschwege und zwei Fehlerquellen.
     */
    val onceDate: LocalDate? = null,
    /**
     * Tage, an denen **nicht** aufgenommen wird (Feiertage, Urlaub) — auch wenn der Plan sonst
     * passen würde. Gilt für wiederholende Pläne und für den einmaligen Termin gleichermaßen.
     *
     * Warum Datum statt „Feiertags-Kalender je Bundesland“: Ein eingebauter Feiertagskalender wäre
     * für 16 Bundesländer plus Nachbarländer falsch, sobald jemand umzieht; eine Liste von Daten
     * ist dagegen immer richtig und in einer Zeile erklärt. Die App rät nichts.
     */
    val skipDates: Set<LocalDate> = emptySet(),
) {
    val timeLabel: String
        get() = hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
    val daysLabel: String
        get() = onceDate?.let { "einmalig am ${ScheduleTimes.dateLabel(it)}" }
            ?: ScheduleTimes.daysLabel(days)
    /** „außer 25.12.2026, 26.12.2026“ — leer, wenn keine Ausnahmen gesetzt sind. */
    val skipLabel: String
        get() = if (skipDates.isEmpty()) {
            ""
        } else {
            "außer " + skipDates.sorted().joinToString(", ") { ScheduleTimes.dateLabel(it) }
        }

    /**
     * Kurzform für den Verlauf („Letzte Sitzungen“): „Mo–Fr 07:30, 90 min“.
     *
     * Wozu: Ein Eintrag im Verlauf soll sagen, **warum** damals aufgenommen wurde — von Hand oder
     * durch diesen Plan. Der Text wird beim Feuern mitgeschrieben, nicht später aus der Plan-ID
     * rekonstruiert: Wird der Plan gelöscht, bleibt der Verlauf trotzdem lesbar.
     */
    val sessionLabel: String get() = "$daysLabel $timeLabel, $durationLabel"

    val durationLabel: String get() = if (durationMinutes >= 60) {
        val h = durationMinutes / 60
        val m = durationMinutes % 60
        if (m == 0) "${h} h" else "${h} h ${m} min"
    } else {
        "$durationMinutes min"
    }

    /** Aufgeräumte Kopie (gültige Werte, Sortierung der Tage). */
    fun normalized(): Schedule = copy(
        hour = hour.coerceIn(0, 23),
        minute = minute.coerceIn(0, 59),
        durationMinutes = durationMinutes.coerceIn(MIN_DURATION, MAX_DURATION),
        days = days.sortedBy { it.value }.toSet(),
        skipDates = skipDates.sorted().toSet(),
        stationName = stationName.trim().ifBlank { streamUrl },
    )

    companion object {
        const val MIN_DURATION = 5
        const val MAX_DURATION = 720
    }
}

/** Reine Zeitrechnung rund um Zeitpläne. */
object ScheduleTimes {

    private val SHORT = mapOf(
        DayOfWeek.MONDAY to "Mo",
        DayOfWeek.TUESDAY to "Di",
        DayOfWeek.WEDNESDAY to "Mi",
        DayOfWeek.THURSDAY to "Do",
        DayOfWeek.FRIDAY to "Fr",
        DayOfWeek.SATURDAY to "Sa",
        DayOfWeek.SUNDAY to "So",
    )

    val WEEKDAYS: Set<DayOfWeek> = setOf(
        DayOfWeek.MONDAY,
        DayOfWeek.TUESDAY,
        DayOfWeek.WEDNESDAY,
        DayOfWeek.THURSDAY,
        DayOfWeek.FRIDAY,
    )

    /** „31.12.2026“ — bewusst deutsch und ohne Jahr-Abkürzung. */
    fun dateLabel(date: LocalDate): String =
        date.dayOfMonth.toString().padStart(2, '0') + "." +
            date.monthValue.toString().padStart(2, '0') + "." + date.year

    /** „Mo–Fr“, „täglich“ oder „Mo, Mi, Fr“. */
    fun daysLabel(days: Set<DayOfWeek>): String = when {
        days.isEmpty() || days.size == 7 -> "täglich"
        days == WEEKDAYS -> "Mo–Fr"
        else -> days.sortedBy { it.value }.joinToString(", ") { SHORT.getValue(it) }
    }

    /**
     * Nächster Termin **strikt nach** [now] (heute, wenn die Uhrzeit noch kommt — sonst der
     * nächste passende Tag; höchstens eine Woche voraus, sonst wäre die Tagesauswahl leer).
     *
     * Sommerzeit: `atZone` verschiebt eine nicht existierende Uhrzeit (Lücke) nach vorn und
     * wiederholt keine doppelte Stunde — das ist für einen Radiowecker die richtige Wahl.
     */
    fun nextOccurrence(
        hour: Int,
        minute: Int,
        days: Set<DayOfWeek>,
        now: ZonedDateTime,
        onceDate: LocalDate? = null,
        skipDates: Set<LocalDate> = emptySet(),
    ): ZonedDateTime? {
        if (onceDate != null) {
            // Fällt der einmalige Termin auf einen Ausnahmetag, gibt es keinen Ersatz: Der Nutzer
            // hat genau diesen Tag gemeint, nicht „den nächsten freien“.
            if (onceDate in skipDates) return null
            val candidate = onceDate.atTime(hour, minute).atZone(now.zone)
            return if (candidate.isAfter(now)) candidate else null
        }
        // Zwei Wochen vorausschauen: Eine Woche Ausnahmedaten hintereinander darf den Plan nicht
        // stillschweigend abschalten (er soll am Tag danach wieder greifen).
        for (offset in 0..14L) {
            val date = now.toLocalDate().plusDays(offset)
            if (date in skipDates) continue
            if (days.isNotEmpty() && days.size < 7 && date.dayOfWeek !in days) continue
            val candidate = date.atTime(hour, minute).atZone(now.zone)
            if (candidate.isAfter(now)) return candidate
        }
        return null
    }

    fun nextOccurrence(schedule: Schedule, now: ZonedDateTime): ZonedDateTime? =
        nextOccurrence(
            hour = schedule.hour,
            minute = schedule.minute,
            days = schedule.days,
            now = now,
            onceDate = schedule.onceDate,
            skipDates = schedule.skipDates,
        )

    /** „Mo 07:30“ für die Anzeige des nächsten Termins. */
    fun shortLabel(at: ZonedDateTime): String =
        "${SHORT.getValue(at.dayOfWeek)} ${at.format(TIME)}"

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMAN)
}

/** Zeitpläne als JSON — dasselbe handgeschriebene Format wie bei den Favoriten. */
object ScheduleJson {

    fun encode(schedule: Schedule): String = buildString {
        append('{')
        append("\"id\":").append(quote(schedule.id)).append(',')
        append("\"name\":").append(quote(schedule.stationName)).append(',')
        append("\"url\":").append(quote(schedule.streamUrl)).append(',')
        append("\"hour\":").append(schedule.hour).append(',')
        append("\"minute\":").append(schedule.minute).append(',')
        append("\"duration\":").append(schedule.durationMinutes).append(',')
        append("\"days\":[").append(schedule.days.sortedBy { it.value }.joinToString(",") { it.value.toString() }).append("],")
        schedule.onceDate?.let { append("\"date\":").append(quote(it.toString())).append(',') }
        if (schedule.skipDates.isNotEmpty()) {
            append("\"skip\":[")
            append(schedule.skipDates.sorted().joinToString(",") { quote(it.toString()) })
            append("],")
        }
        append("\"enabled\":").append(schedule.enabled)
        append('}')
    }

    fun encodeList(schedules: List<Schedule>): String =
        schedules.joinToString(prefix = "[", postfix = "]") { encode(it) }

    fun decode(text: String?): List<Schedule> {
        if (text.isNullOrBlank()) return emptyList()
        val root = Json.parseOrNull(text) as? JsonValue.Arr ?: return emptyList()
        return root.items.mapNotNull { item ->
            val fields = item.asObject() ?: return@mapNotNull null
            val url = (fields["url"] as? JsonValue.Str)?.value ?: return@mapNotNull null
            if (url.isBlank()) return@mapNotNull null
            val id = (fields["id"] as? JsonValue.Str)?.value ?: url
            val name = (fields["name"] as? JsonValue.Str)?.value ?: url
            val hour = (fields["hour"] as? JsonValue.Num)?.value?.toInt() ?: 0
            val minute = (fields["minute"] as? JsonValue.Num)?.value?.toInt() ?: 0
            val duration = (fields["duration"] as? JsonValue.Num)?.value?.toInt() ?: 60
            val days = (fields["days"] as? JsonValue.Arr)?.items.orEmpty()
                .mapNotNull { (it as? JsonValue.Num)?.value?.toInt() }
                .filter { it in 1..7 }
                .map { DayOfWeek.of(it) }
                .toSet()
            val onceDate = (fields["date"] as? JsonValue.Str)?.value
                ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val skipDates = (fields["skip"] as? JsonValue.Arr)?.items.orEmpty()
                .mapNotNull { (it as? JsonValue.Str)?.value }
                .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
                .toSet()
            val enabled = when (val flag = fields["enabled"]) {
                is JsonValue.Bool -> flag.value
                is JsonValue.Num -> flag.value != 0.0
                else -> true
            }
            Schedule(
                id = id,
                stationName = name,
                streamUrl = url,
                hour = hour,
                minute = minute,
                durationMinutes = duration,
                days = days,
                enabled = enabled,
                onceDate = onceDate,
                skipDates = skipDates,
            ).normalized()
        }
    }

    private fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
