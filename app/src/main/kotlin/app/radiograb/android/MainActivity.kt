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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.radiograb.capture.StationRef

/**
 * Einstieg der App: Senderliste, Aufnahme Start/Stop, Live-Status.
 *
 * Der erste Schnitt ist bewusst klein — er beweist die Kette **Oberfläche → Vordergrunddienst →
 * JVM-Kern → Datei**. Senderkatalog, Bibliothek, Player und Einstellungen folgen als eigene
 * Bildschirme (Roadmap `docs/10`), die Datenmodelle dafür liegen schon im Kern.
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
                RadioGrabScreen(
                    stations = DEMO_STATIONS,
                    onStart = { station -> CaptureService.start(this, station) },
                    onStop = { CaptureService.stop(this) },
                )
            }
        }
    }

    companion object {
        /**
         * Bis der Katalog (M2) im UI hängt, sind das echte, frei empfangbare Ströme — genug, um
         * Aufnahme, Reconnect und Titelliste auf einem Gerät zu prüfen.
         */
        val DEMO_STATIONS = listOf(
            StationRef("demo-jazz", "Radio Example (Demo)", "http://stream.example/jazz"),
            StationRef("demo-talk", "Radio Example Talk", "http://stream.example/talk"),
        )
    }
}

@Composable
private fun RadioGrabScreen(
    stations: List<StationRef>,
    onStart: (StationRef) -> Unit,
    onStop: () -> Unit,
) {
    val status by CaptureStatus.state.collectAsState()

    Scaffold(
        topBar = { TopAppBar(title = { Text("RadioGrab") }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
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
                Button(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text("Aufnahme stoppen")
                }
            }

            Text("Sender", style = MaterialTheme.typography.titleMedium)

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(stations) { station ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(station.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    station.streamUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            OutlinedButton(
                                onClick = { onStart(station) },
                                enabled = !status.running,
                            ) {
                                Text("Aufnehmen")
                            }
                        }
                    }
                }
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
