package app.radiograb.android.schedule

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import app.radiograb.capture.StationRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Zeitpläne: anlegen, abschalten, löschen — und dabei den Wecker mitziehen.
 *
 * Jede Änderung geht **erst** in den Speicher, **dann** zum `AlarmManager`, dann in die Anzeige.
 * Umgekehrt würde ein abgestürzter Weckruf einen Zeitplan hinterlassen, der in der Liste steht,
 * aber nie klingelt.
 */
class SchedulesViewModel(application: Application) : AndroidViewModel(application) {

    data class Row(
        val schedule: Schedule,
        /** „Mo 07:30“ — oder `null`, wenn kein Termin mehr berechnet werden kann. */
        val nextLabel: String?,
        val detailLabel: String,
    )

    private val store = ScheduleStore(application.applicationContext)

    private val _rows = MutableStateFlow<List<Row>>(emptyList())
    val rows: StateFlow<List<Row>> = _rows.asStateFlow()

    private val _exactAlarmsAllowed = MutableStateFlow(true)
    val exactAlarmsAllowed: StateFlow<Boolean> = _exactAlarmsAllowed.asStateFlow()

    fun refresh() {
        val now = ZonedDateTime.now()
        _rows.value = store.list()
            .sortedWith(compareBy({ it.hour }, { it.minute }))
            .map { schedule ->
                Row(
                    schedule = schedule,
                    nextLabel = if (schedule.enabled) {
                        ScheduleTimes.nextOccurrence(schedule, now)?.let(ScheduleTimes::shortLabel)
                    } else {
                        null
                    },
                    detailLabel = listOfNotNull(
                        schedule.timeLabel,
                        schedule.daysLabel,
                        schedule.durationLabel,
                        // Ausnahmen nur zeigen, wenn es welche gibt („außer 25.12.2026“).
                        schedule.skipLabel.takeIf { it.isNotEmpty() },
                    ).joinToString(" · "),
                )
            }
        _exactAlarmsAllowed.value = ScheduleAlarms.exactAlarmsAllowed(getApplication())
    }

    fun add(
        station: StationRef,
        hour: Int,
        minute: Int,
        durationMinutes: Int,
        days: Set<DayOfWeek>,
        onceDate: LocalDate? = null,
        skipDates: Set<LocalDate> = emptySet(),
    ): Schedule {
        val schedule = Schedule(
            id = UUID.randomUUID().toString(),
            stationName = station.name,
            streamUrl = station.streamUrl,
            hour = hour,
            minute = minute,
            durationMinutes = durationMinutes,
            days = days,
            enabled = true,
            onceDate = onceDate,
            skipDates = skipDates,
        ).normalized()
        store.save(schedule)
        ScheduleAlarms.arm(getApplication(), schedule)
        refresh()
        return schedule
    }

    fun setEnabled(schedule: Schedule, enabled: Boolean) {
        store.setEnabled(schedule.id, enabled)
        if (enabled) {
            ScheduleAlarms.arm(getApplication(), schedule.copy(enabled = true))
        } else {
            ScheduleAlarms.cancel(getApplication(), schedule.id)
        }
        refresh()
    }

    fun remove(schedule: Schedule) {
        ScheduleAlarms.cancel(getApplication(), schedule.id)
        store.delete(schedule.id)
        refresh()
    }

    /** Nach Boot, App-Update oder erteilter Freigabe: alles neu stellen und anzeigen. */
    fun resync() {
        ScheduleAlarms.armAll(getApplication())
        refresh()
    }
}
