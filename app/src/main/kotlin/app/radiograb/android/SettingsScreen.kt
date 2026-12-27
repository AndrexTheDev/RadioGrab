@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.radiograb.capture.SplitMode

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
        Text("Schnitt", style = MaterialTheme.typography.titleMedium)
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

        Text("Sendungen und Mixe", style = MaterialTheme.typography.titleMedium)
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

        Text("Metadaten", style = MaterialTheme.typography.titleMedium)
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

        Text("Ablage", style = MaterialTheme.typography.titleMedium)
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
    }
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
