@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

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
            MaterialTheme {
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

    Scaffold(
        topBar = { TopAppBar(title = { Text("RadioGrab") }) },
        bottomBar = {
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

