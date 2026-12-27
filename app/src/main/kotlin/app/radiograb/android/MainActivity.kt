@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.capture.StationRef

/**
 * Einstieg der App: Sender suchen, aufnehmen, Status sehen.
 *
 * Der erste Schnitt beweist die Kette **Oberfläche → Katalog (Netz) → Vordergrunddienst →
 * JVM-Kern → Datei**. Ohne Netz bleibt die App benutzbar (Beispiel-Sender), weil eine
 * Radiorecorder-App, die offline nicht startet, im Zug unbrauchbar ist.
 */
class MainActivity : ComponentActivity() {

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* nicht kritisch */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme {
                RadioGrabApp()
            }
        }
    }
}

private val DEMO_STATIONS = listOf(
    StationRef("demo-jazz", "Radio Example (Demo)", "http://stream.example/jazz"),
    StationRef("demo-talk", "Radio Example Talk", "http://stream.example/talk"),
)

@Composable
private fun RadioGrabApp(viewModel: StationViewModel = viewModel()) {
    val status by CaptureStatus.state.collectAsState()
    val catalog by viewModel.state.collectAsState()
    val context = LocalContext.current

    // Erster Aufruf: beliebte Sender; scheitert das (kein Netz), bleiben die Beispiel-Sender.
    LaunchedEffect(Unit) { viewModel.loadPopular() }

    Scaffold(topBar = { TopAppBar(title = { Text("RadioGrab") }) }) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusCard(
                running = status.running,
                station = status.station?.name,
                artist = status.artist,
                title = status.title,
                message = status.lastMessage,
                files = status.files,
                bytes = status.bytes,
            )

            if (status.running) {
                Button(onClick = { CaptureService.stop(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Aufnahme stoppen")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = catalog.query,
                    onValueChange = viewModel::onQueryChange,
                    label = { Text("Sender suchen") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { viewModel.search() }),
                )
                OutlinedButton(onClick = { viewModel.search() }, enabled = !catalog.loading) {
                    Text("Suchen")
                }
            }

            if (catalog.loading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                    Text("Lade Sender …", style = MaterialTheme.typography.bodySmall)
                }
            }

            catalog.error?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall)
            }

            val stations = if (catalog.stations.isEmpty() && !catalog.fromCatalog) {
                DEMO_STATIONS
            } else {
                catalog.stations.map(StationViewModel::toStationRef)
            }

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(stations, key = { it.uuid + it.streamUrl }) { station ->
                    StationRow(
                        station = station,
                        enabled = !status.running,
                        onRecord = { CaptureService.start(context, station) },
                    )
                }
            }
        }
    }
}

@Composable
private fun StationRow(
    station: StationRef,
    enabled: Boolean,
    onRecord: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    station.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    station.streamUrl,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(onClick = onRecord, enabled = enabled) {
                Text("Aufnehmen")
            }
        }
    }
}

@Composable
private fun StatusCard(
    running: Boolean,
    station: String?,
    artist: String?,
    title: String?,
    message: String,
    files: Int,
    bytes: Long,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                if (running) "● Aufnahme läuft" else "○ Bereit",
                style = MaterialTheme.typography.titleMedium,
            )
            station?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (running) {
                Text(
                    listOfNotNull(artist, title).joinToString(" – ").ifEmpty { "warte auf Titel …" },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(message, style = MaterialTheme.typography.bodySmall)
            Text(
                "Dateien: $files · ${"%.1f".format(bytes / 1024.0 / 1024.0)} MB",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
