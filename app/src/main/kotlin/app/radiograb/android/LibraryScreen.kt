@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Bibliothek: aufgenommene Dateien, abspielbar und löschbar.
 *
 * Bewusst ohne Room: In diesem Schnitt ist das Dateisystem die Wahrheit (der Dienst schreibt
 * dorthin), angereichert um die **Tags** der Datei (`TrackTags`). Sobald Dedup/„Needs review“
 * dazukommen, wird daraus eine Datenbank-Sicht (M5) — die Anzeige bleibt gleich.
 */
@Composable
fun LibraryScreen(modifier: Modifier = Modifier, viewModel: LibraryViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }

    // Beim Öffnen und nach jeder Aufnahme neu einlesen — das Verzeichnis ist klein.
    LaunchedEffect(Unit) { viewModel.refresh() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                when {
                    state.loading -> "Lade …"
                    state.entries.isEmpty() -> "Noch keine Aufnahmen"
                    else -> "${state.entries.size} Aufnahmen"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = viewModel::exportAll,
                    enabled = state.entries.isNotEmpty() && !state.exporting,
                ) {
                    Text(if (state.exporting) "Exportiere …" else "Alle exportieren")
                }
                OutlinedButton(onClick = viewModel::refresh, enabled = !state.loading) {
                    Text("Aktualisieren")
                }
            }
        }

        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(
            "Aufnahmen liegen im App-Speicher; „Exportieren“ kopiert sie nach " +
                "Musik/${MediaStoreExport.FOLDER} und macht sie damit für andere Player sichtbar.",
            style = MaterialTheme.typography.bodySmall,
        )

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.entries, key = { it.file.absolutePath }) { entry ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            entry.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        entry.byline?.let { byline ->
                            Text(
                                byline,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            listOfNotNull(entry.timeLabel, entry.sizeLabel, entry.kindLabel)
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val isCurrent = state.playing == entry.file
                            OutlinedButton(onClick = { viewModel.toggle(entry) }) {
                                Text(if (isCurrent && state.isPlaying) "Pause" else "Abspielen")
                            }
                            OutlinedButton(
                                onClick = { viewModel.export(listOf(entry)) },
                                enabled = !state.exporting,
                            ) {
                                Text("Exportieren")
                            }
                            OutlinedButton(onClick = {
                                pendingDelete = entry.file.absolutePath
                            }) {
                                Text("Löschen")
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { path ->
        val entry = state.entries.firstOrNull { it.file.absolutePath == path }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Datei löschen?") },
            text = { Text(entry?.title ?: path) },
            confirmButton = {
                TextButton(onClick = {
                    entry?.let(viewModel::delete)
                    pendingDelete = null
                }) { Text("Löschen") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Abbrechen") }
            },
        )
    }
}
