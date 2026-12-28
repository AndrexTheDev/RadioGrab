@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.android.schedule.ScheduleTimes
import app.radiograb.android.schedule.SchedulesViewModel
import app.radiograb.capture.SplitMode
import app.radiograb.capture.StationRef
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Einstellungen (`docs/08`): was geschnitten wird, ob Sendungen bleiben, ob Stations-APIs gefragt
 * werden. Alle Schalter wirken **ab der nächsten Aufnahme** — mitten im Lauf würde ein Wechsel
 * nur Schnitte an Zufallsstellen erzeugen.
 */
@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val repository = androidx.compose.runtime.remember {
        SettingsRepository(context.applicationContext)
    }
    val settings by repository.state.collectAsState()

    // SAF-Ordner: Auswahl über den Systemdialog, Freigabe wird persistent gespeichert.
    var folderName by remember { mutableStateOf(SafExport.folderLabel(context)) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            SafExport.remember(context, uri)
            folderName = SafExport.folderLabel(context)
            repository.update { it.copy(exportToSaf = true) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        SectionTitle("Schnitt")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SplitMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        androidx.compose.material3.RadioButton(
                            selected = settings.splitMode == mode,
                            onClick = { repository.update { it.copy(splitMode = mode) } },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(labelOf(mode), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                hintOf(mode),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }

        SectionTitle("Stille-Suche")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Im Modus „Titel + Stille“ wird der Schnitt in die Pause zwischen zwei Titeln " +
                        "gelegt. Ein Vorlauf von 100–300 ms rettet den ersten Ton einer Ansage, ein " +
                        "Nachlauf den letzten. 0 = exakt die Mitte der Stille.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PaddingField(
                        label = "Vorlauf (ms)",
                        value = settings.silencePrepadMs,
                        onChange = { ms -> repository.update { it.copy(silencePrepadMs = ms) } },
                        modifier = Modifier.weight(1f),
                    )
                    PaddingField(
                        label = "Nachlauf (ms)",
                        value = settings.silencePostpadMs,
                        onChange = { ms -> repository.update { it.copy(silencePostpadMs = ms) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Nur ab Android 14 sinnvoll: Darunter gibt es keine user-initiated Jobs. Der Schalter
        // steht trotzdem hinter einer Versionprüfung, damit niemand eine wirkungslose Option sieht.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            SectionTitle("Lange Aufnahmen")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Ohne 6-Stunden-Grenze", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Aufnahmen laufen als „lange Aufnahme“ (Job statt Hintergrunddienst) und " +
                                    "werden nicht nach 6 Stunden im 24-Stunden-Fenster beendet. Nachteil: " +
                                    "Der Start ist nur möglich, solange die App offen ist — Zeitpläne und " +
                                    "Starts aus dem Hintergrund fallen automatisch auf den Dienst zurück. " +
                                    "Auf diesem Gerät nicht getestet (Beta).",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        androidx.compose.material3.Switch(
                            checked = settings.longCapture,
                            onCheckedChange = { on -> repository.update { it.copy(longCapture = on) } },
                        )
                    }
                    Text(
                        "Aktuell: " + if (settings.longCapture) {
                            "lange Aufnahme versuchen, sonst Dienst"
                        } else {
                            "Hintergrunddienst (6 h pro 24 h)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }

        SectionTitle("Sendungen und Mixe")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ToggleRow(
                    title = "DJ-Sets als eine Datei behalten",
                    hint = "Erkennt durchgehende Sendungen und schneidet sie nicht in Einzeltitel.",
                    checked = settings.detectShows,
                    onChange = { value -> repository.update { it.copy(detectShows = value) } },
                )
                ToggleRow(
                    title = "Nachlauf abtrennen",
                    hint = "Rutscht der erste Titel nach dem Set in die Datei, wird er wieder abgetrennt.",
                    checked = settings.splitShowTail,
                    onChange = { value -> repository.update { it.copy(splitShowTail = value) } },
                )
            }
        }

        SectionTitle("Metadaten")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                ToggleRow(
                    title = "Stations-API abfragen",
                    hint = "Liefert Album und Cover (AzuraCast, Icecast, SHOUTcast, SomaFM).",
                    checked = settings.useStationApi,
                    onChange = { value -> repository.update { it.copy(useStationApi = value) } },
                )
                ToggleRow(
                    title = "Cover einbetten",
                    hint = "Holt das Sender-Cover (nur mit Stations-API), verkleinert es auf " +
                        "${CoverEncoder.MAX_SIDE} px und schreibt es in die Datei. Ohne Cover " +
                        "bleibt die Aufnahme trotzdem vollständig.",
                    checked = settings.embedCover,
                    onChange = { value -> repository.update { it.copy(embedCover = value) } },
                )
            }
        }

        SectionTitle("Ablage")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ToggleRow(
                    title = "In den Musikordner kopieren",
                    hint = "Jede fertige Aufnahme landet zusätzlich in Musik/" +
                        MediaStoreExport.FOLDER + " — sichtbar für andere Player und am PC. " +
                        "Die App behält ihre Arbeitsdatei.",
                    checked = settings.exportToMediaStore,
                    onChange = { value -> repository.update { it.copy(exportToMediaStore = value) } },
                )
                ToggleRow(
                    title = "In einen eigenen Ordner kopieren",
                    hint = "Für Syncthing/Nextcloud/SD-Karte: einmal Ordner wählen, danach legt " +
                        "die App dort Tagesordner an. Läuft ohne Konto und ohne Cloud-SDK.",
                    checked = settings.exportToSaf && folderName != null,
                    onChange = { value -> repository.update { it.copy(exportToSaf = value) } },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        folderName?.let { "Ordner: $it" } ?: "Kein Ordner gewählt",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { pickFolder.launch(null) }) {
                        Text(if (folderName == null) "Ordner wählen" else "Ändern")
                    }
                    if (folderName != null) {
                        OutlinedButton(onClick = {
                            SafExport.forget(context)
                            folderName = null
                            repository.update { it.copy(exportToSaf = false) }
                        }) {
                            Text("Entfernen")
                        }
                    }
                }
            }
        }

        Text(
            "Schnitt-Regeln und Stations-API gelten ab der nächsten Aufnahme; der Kopier-Schalter " +
                "wirkt sofort.",
            style = MaterialTheme.typography.bodySmall,
        )

        // ---------------------------------------------------------------- Zeitpläne
        SectionTitle("Zeitpläne")
        val schedules: SchedulesViewModel = viewModel()
        val scheduleRows by schedules.rows.collectAsState()
        val exactAllowed by schedules.exactAlarmsAllowed.collectAsState()
        val favorites: FavoritesViewModel = viewModel()
        val favoriteStations by favorites.favorites.collectAsState()
        var showScheduleDialog by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) { schedules.resync() }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Aufnahme zu einer festen Zeit starten — auch wenn das Telefon im Standby liegt.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!exactAllowed) {
                    Text(
                        "Genaue Weckzeiten sind für die App nicht freigegeben. Zeitpläne laufen " +
                            "trotzdem, können aber einige Minuten später starten.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    android.net.Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        }
                    }) { Text("Freigabe erteilen") }
                }
                scheduleRows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.schedule.stationName, style = MaterialTheme.typography.bodyLarge)
                            Text(row.detailLabel, style = MaterialTheme.typography.bodySmall)
                            Text(
                                row.nextLabel?.let { "nächster: $it" }
                                    ?: if (row.schedule.enabled) "kein Termin berechenbar" else "aus",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Switch(
                            checked = row.schedule.enabled,
                            onCheckedChange = { schedules.setEnabled(row.schedule, it) },
                        )
                        TextButton(onClick = { schedules.remove(row.schedule) }) { Text("Löschen") }
                    }
                }
                if (scheduleRows.isEmpty()) {
                    Text("Noch kein Zeitplan.", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    onClick = { showScheduleDialog = true },
                    enabled = favoriteStations.isNotEmpty(),
                ) { Text("Zeitplan hinzufügen") }
                if (favoriteStations.isEmpty()) {
                    Text(
                        "Zeitpläne nehmen Sender aus den Favoriten — im Aufnahme-Tab zuerst einen " +
                            "Stern vergeben.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        // ---------------------------------------------------------------- Über
        SectionTitle("Über")
        var showLicense by remember { mutableStateOf(false) }
        var showSources by remember { mutableStateOf(false) }
        var showPrivacy by remember { mutableStateOf(false) }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "RadioGrab ${AboutInfo.versionName(context)} · ${AboutInfo.LICENSE_NAME}",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Ohne Konten, ohne Cloud, ohne Tracking. Aufnahmen bleiben auf dem Gerät, " +
                        "solange Sie sie nicht selbst exportieren.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showLicense = true }) { Text("Lizenz") }
                    OutlinedButton(onClick = { showSources = true }) { Text("Quellen") }
                    OutlinedButton(onClick = { showPrivacy = true }) { Text("Datenschutz") }
                }
            }
        }

        if (showLicense) {
            val full = remember { AboutInfo.fullLicense(context) }
            AlertDialog(
                onDismissRequest = { showLicense = false },
                title = { Text("Apache License 2.0") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            full ?: AboutInfo.licenseSummary(),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showLicense = false }) { Text("Schließen") }
                },
            )
        }

        if (showSources) {
            AlertDialog(
                onDismissRequest = { showSources = false },
                title = { Text("Quellen und Komponenten") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AboutInfo.attributions.forEach { (name, note) ->
                            Column {
                                Text(name, style = MaterialTheme.typography.bodyMedium)
                                Text(note, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSources = false }) { Text("Schließen") }
                },
            )
        }

        if (showPrivacy) {
            AlertDialog(
                onDismissRequest = { showPrivacy = false },
                title = { Text("Datenschutz") },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AboutInfo.privacySummary.forEach { line ->
                            Text("• $line", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showPrivacy = false }) { Text("Schließen") }
                },
            )
        }

        if (showScheduleDialog) {
            ScheduleDialog(
                stations = favoriteStations,
                onDismiss = { showScheduleDialog = false },
                onConfirm = { station, hour, minute, duration, days, once, skip ->
                    schedules.add(station, hour, minute, duration, days, once, skip)
                    showScheduleDialog = false
                },
            )
        }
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
private fun ScheduleDialog(
    stations: List<StationRef>,
    onDismiss: () -> Unit,
    onConfirm: (StationRef, Int, Int, Int, Set<DayOfWeek>, LocalDate?, Set<LocalDate>) -> Unit,
) {
    var stationIndex by remember { mutableStateOf(0) }
    var timeText by remember { mutableStateOf("07:30") }
    var durationText by remember { mutableStateOf("60") }
    var days by remember { mutableStateOf(emptySet<DayOfWeek>()) }
    var onceText by remember { mutableStateOf("") }
    var skipText by remember { mutableStateOf("") }
    val skipDates = parseDateList(skipText)
    val skipInvalid = skipDates == null

    val parsedTime = parseTime(timeText)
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
                    isError = onceText.isNotBlank() && parseDate(onceText) == null,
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
                enabled = valid && (onceText.isBlank() || parseDate(onceText) != null),
                onClick = {
                    val time = parseTime(timeText) ?: return@TextButton
                    onConfirm(
                        stations[stationIndex],
                        time.first,
                        time.second,
                        duration ?: 60,
                        days,
                        parseDate(onceText),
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
 *
 * `null` heißt **ungültig** (nicht „leer“): Ein Tippfehler soll den Dialog blockieren, nicht still
 * eine Ausnahme verschlucken. Leere Eingabe ist dagegen gültig und ergibt eine leere Menge.
 */
private fun parseDateList(text: String): Set<LocalDate>? {
    if (text.isBlank()) return emptySet()
    val result = LinkedHashSet<LocalDate>()
    for (token in text.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }) {
        val date = parseDate(token) ?: return null
        result += date
    }
    return result
}

/** „31.12.2026“ oder „31.12.“ (laufendes Jahr) → `LocalDate`; `null` bei ungültiger Eingabe. */
private fun parseDate(text: String): LocalDate? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    // ISO („2026-12-31“) direkt akzeptieren — so schreiben viele Nutzer es aus Kalendern ab.
    if (Regex("""\d{4}-\d{2}-\d{2}""").matches(trimmed)) {
        return runCatching { LocalDate.parse(trimmed) }.getOrNull()
    }
    val parts = trimmed.split(".", "/").filter { it.isNotBlank() }
    if (parts.size !in 2..3) return null
    val day = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull() ?: return null
    val year = parts.getOrNull(2)?.toIntOrNull() ?: LocalDate.now().year
    return runCatching { LocalDate.of(year, month, day) }.getOrNull()
}

/** „07:30“ → `7 to 30`; `null` bei ungültiger Eingabe. */
private fun parseTime(text: String): Pair<Int, Int>? {
    val parts = text.trim().split(":")
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour to minute
}

/**
 * Zahlenfeld für Vor-/Nachlauf. Die Eingabe wird **pro Tastendruck** gespeichert, aber auf
 * 0–2000 ms begrenzt — ein Tippfehler („50000“) landet nicht in der Engine.
 */
@Composable
private fun PaddingField(
    label: String,
    value: Int,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value.toString(),
        onValueChange = { text ->
            val digits = text.filter { it.isDigit() }.take(4)
            onChange(digits.toIntOrNull()?.coerceIn(0, 2000) ?: 0)
        },
        label = { Text(label) },
        singleLine = true,
        modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    hint: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun labelOf(mode: SplitMode): String = when (mode) {
    SplitMode.METADATA_AND_SILENCE -> "Titel + Stille (empfohlen)"
    SplitMode.METADATA -> "Nur Titelansagen"
    SplitMode.FIXED_INTERVAL -> "Feste Intervalle"
}

private fun hintOf(mode: SplitMode): String = when (mode) {
    SplitMode.METADATA_AND_SILENCE -> "Schneidet am Titelwechsel, verfeinert in die Stille davor."
    SplitMode.METADATA -> "Für Sender, deren Titel zuverlässig stimmen (ohne Stille-Suche)."
    SplitMode.FIXED_INTERVAL -> "Für Sender ohne Titel: gleich lange Blöcke."
}

/**
 * Abschnittstitel mit `heading()`-Semantik.
 *
 * Ohne das liest TalkBack die Überschriften als gewöhnlichen Text vor — mit ihr springt die
 * Überschriften-Navigation der Einstellungen Punkt für Punkt. Die Optik bleibt unverändert.
 */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}
