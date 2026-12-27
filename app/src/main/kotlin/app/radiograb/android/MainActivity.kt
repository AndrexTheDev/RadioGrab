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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Einstieg der App: live hören, Sender suchen, aufnehmen, Status sehen.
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
            // Helles/dunkles Farbschema aus dem System — die App hat keine eigene Markenfarbe,
            // Material 3 Default passt zu „Werkzeug, nicht Spielzeug“ (docs/08).
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme(),
            ) {
                RadioGrabApp()
            }
        }
    }
}

/** Vier Bereiche: hören (live), aufnehmen, nachhören, einstellen. */
private enum class Tab(val label: String, val icon: String) {
    LIVE("Live", "▷"),
    RECORD("Aufnehmen", "●"),
    LIBRARY("Bibliothek", "≡"),
    SETTINGS("Einstellungen", "⚙"),
}

@Composable
private fun RadioGrabApp() {
    var tab by rememberSaveable { mutableStateOf(Tab.RECORD) }
    // Ein Live-Player für die ganze App: Mini-Leiste unten und Live-Tab teilen sich den Zustand.
    val player: LivePlayerViewModel = viewModel()
    val playerState by player.state.collectAsState()

    Scaffold(
        topBar = { TopAppBar(title = { Text("RadioGrab") }) },
        bottomBar = {
            Column {
                if (playerState.hasStation && tab != Tab.LIVE) {
                    MiniPlayer(
                        title = playerState.station?.name ?: "",
                        status = playerState.statusLabel,
                        playing = playerState.playing,
                        onToggle = player::togglePlayPause,
                        onOpen = { tab = Tab.LIVE },
                        onStop = player::stop,
                    )
                }
                NavigationBar {
                    Tab.entries.forEach { entry ->
                        NavigationBarItem(
                            selected = tab == entry,
                            onClick = { tab = entry },
                            icon = { Text(entry.icon) },
                            label = { Text(entry.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        when (tab) {
            Tab.LIVE -> LivePlayerScreen(modifier = Modifier.padding(padding))
            Tab.RECORD -> RecordScreen(modifier = Modifier.padding(padding))
            Tab.LIBRARY -> LibraryScreen(modifier = Modifier.padding(padding))
            Tab.SETTINGS -> SettingsScreen(modifier = Modifier.padding(padding))
        }
    }
}

/**
 * Mini-Leiste über der Navigation (`docs/08` § 7): zeigt, was im Live-Tab läuft, und lässt sich
 * bedienen, ohne den Tab zu wechseln. Bewusst ohne Cover/Slider — sie soll die Navigation nicht
 * verdrängen, sondern nur „wohin tippen“ anbieten.
 */
@Composable
private fun MiniPlayer(
    title: String,
    status: String,
    playing: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Button(onClick = onOpen) { Text("Live") }
            Button(onClick = onToggle) { Text(if (playing) "Pause" else "Play") }
            Button(onClick = onStop) { Text("Stop") }
        }
    }
}
