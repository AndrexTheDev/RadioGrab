package app.radiograb.android.schedule

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.radiograb.capture.StationRef
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Eingaben des Zeitplan-Dialogs als **reine Funktionen**.
 *
 * Warum getrennt vom Dialog: „Ist `31.12.` gültig?“ ist Logik, kein Layout. Hier ist sie ohne
 * Compose und ohne Gerät testbar (`ScheduleInputTest`) — und der Dialog bleibt eine dünne Hülle.
 *
 * Regel: `null` heißt **ungültig**, nicht „leer“. Eine leere Datumsliste ist gültig und ergibt
 * eine leere Menge; ein Tippfehler dagegen blockiert „Anlegen“, statt still verschluckt zu werden.
 */
internal object ScheduleInput {

    /** „07:30“ → `7 to 30`; `null` bei ungültiger Eingabe. */
    fun time(text: String): Pair<Int, Int>? {
        val parts = text.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour to minute
    }

    /** „31.12.2026“, „31.12.“ (laufendes Jahr) oder „2026-12-31“ → `LocalDate`. */
    fun date(text: String, today: LocalDate = LocalDate.now()): LocalDate? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        // ISO direkt akzeptieren — so schreiben viele Nutzer es aus Kalendern ab.
        if (Regex("""\d{4}-\d{2}-\d{2}""").matches(trimmed)) {
            return runCatching { LocalDate.parse(trimmed) }.getOrNull()
        }
        val parts = trimmed.split(".", "/").filter { it.isNotBlank() }
        if (parts.size !in 2..3) return null
        val day = parts[0].trim().toIntOrNull() ?: return null
        val month = parts[1].trim().toIntOrNull() ?: return null
        val year = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: today.year
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    /** Kommagetrennte Liste („25.12.2026, 26.12.2026“) → Menge; `null` = mindestens ein Fehler. */
    fun dates(text: String, today: LocalDate = LocalDate.now()): Set<LocalDate>? {
        if (text.isBlank()) return emptySet()
        val result = LinkedHashSet<LocalDate>()
        for (token in text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
            val date = date(token, today) ?: return null
            result += date
        }
        return result
    }
}

/**
 * Dialog zum Anlegen eines Zeitplans.
 *
 * Bewusst schlicht: Sender aus den Favoriten, Uhrzeit als `HH:mm`, Dauer in Minuten, Wochentage als
 * Schalter (keine Auswahl = täglich). Freie Eingaben werden geprüft, bevor der Plan gespeichert
 * wird — ein Tippfehler darf keinen Wecker erzeugen, der nie klingelt.
 */
@Composable
internal fun ScheduleDialog(
    stations: List<StationRef>,
    onDismiss: () -> Unit,
    onConfirm: (StationRef, Int, Int, Int, Set<DayOfWeek>, LocalDate?, Set<LocalDate>) -> Unit,
    /** Vorausgewählter Sender (Aufruf aus dem Sender-Detail); sonst der erste der Liste. */
    preselected: StationRef? = null,
) {
    var stationIndex by remember(stations, preselected) {
        mutableStateOf(stations.indexOfFirst { it.streamUrl == preselected?.streamUrl }.coerceAtLeast(0))
    }
    var timeText by remember { mutableStateOf("07:30") }
    var durationText by remember { mutableStateOf("60") }
    var days by remember { mutableStateOf(emptySet<DayOfWeek>()) }
    var onceText by remember { mutableStateOf("") }
    var skipText by remember { mutableStateOf("") }
    val skipDates = ScheduleInput.dates(skipText)
    val skipInvalid = skipDates == null

    val parsedTime = ScheduleInput.time(timeText)
    val duration = durationText.trim().toIntOrNull()
    val valid = parsedTime != null && duration != null && duration in 5..720 &&
        stations.isNotEmpty() && skipDates != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zeitplan") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Sender", style = MaterialTheme.typography.bodyMedium)
                Column(
                    modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    stations.forEachIndexed { index, station ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = stationIndex == index,
                                onClick = { stationIndex = index },
                            )
                            Text(
                                station.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = timeText,
                    onValueChange = { timeText = it },
                    label = { Text("Startzeit (HH:mm)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = durationText,
                    onValueChange = { durationText = it.filter { c -> c.isDigit() } },
                    label = { Text("Dauer in Minuten (5–720)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(
                    "Wochentage — keine Auswahl = täglich (${ScheduleTimes.daysLabel(days)})",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DayOfWeek.entries.forEach { day ->
                        val selected = day in days
                        OutlinedButton(onClick = {
                            days = if (selected) days - day else days + day
                        }) {
                            Text(
                                ScheduleTimes.daysLabel(setOf(day)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                // Einmaliger Termin statt Wiederholung: Datum in `TT.MM.JJJJ` (oder mit Punkten
                // getrennt). Ein ungültiges Datum wird abgelehnt, nicht still ignoriert.
                OutlinedTextField(
                    value = onceText,
                    onValueChange = { onceText = it },
                    label = { Text("Nur einmal am (TT.MM.JJJJ, leer = wiederholend)") },
                    singleLine = true,
                    isError = onceText.isNotBlank() && ScheduleInput.date(onceText) == null,
                )
                // Ausnahmedaten: Feiertage/Urlaub, an denen der Plan pausiert. Bewusst eine Liste
                // von Daten statt eines eingebauten Feiertagskalenders — der wäre je Region falsch.
                OutlinedTextField(
                    value = skipText,
                    onValueChange = { skipText = it },
                    label = { Text("Nicht am (TT.MM.JJJJ, mit Komma, optional)") },
                    singleLine = true,
                    isError = skipInvalid,
                    supportingText = if (skipInvalid) {
                        { Text("Datum prüfen: TT.MM.JJJJ oder JJJJ-MM-TT") }
                    } else {
                        null
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid && (onceText.isBlank() || ScheduleInput.date(onceText) != null),
                onClick = {
                    val time = ScheduleInput.time(timeText) ?: return@TextButton
                    onConfirm(
                        stations[stationIndex],
                        time.first,
                        time.second,
                        duration ?: 60,
                        days,
                        ScheduleInput.date(onceText),
                        skipDates.orEmpty(),
                    )
                },
            ) { Text("Anlegen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/**
 * Kommagetrennte Datumsliste („25.12.2026, 26.12.2026“) → Menge.
