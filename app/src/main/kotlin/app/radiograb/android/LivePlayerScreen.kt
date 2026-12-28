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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.capture.StationRef

/** Auswahl für den Sleep-Timer (Minuten). */
private val SLEEP_CHOICES = listOf(15, 30, 60, 90)

/** Wiedergabegeschwindigkeiten — für Talk-Sender gedacht, Musik bleibt bei 1,0. */
private val SPEED_CHOICES = listOf(1f, 1.25f, 1.5f, 2f)

/**
 * Live-Radio (M3): Sender wählen und **ohne** Aufnahme zuhören.
 *
 * Aufnahme und Wiedergabe sind getrennte Wege (`CaptureService` vs. [PlaybackService]) — der eine
 * schreibt Bytes in eine Datei, der andere gibt sie aus. Beides gleichzeitig ist ausdrücklich
 * erlaubt: mithören, was gerade aufgenommen wird.
 *
 * Die Suche teilt sich den [StationViewModel] mit dem Aufnahme-Bildschirm, die Favoriten den
 * [FavoritesViewModel] (beide hängen am selben `ViewModelStore` der Activity) — einmal suchen und
 * einmal sternen, in beiden Tabs sichtbar.
 */
@Composable
fun LivePlayerScreen(
    modifier: Modifier = Modifier,
    stations: StationViewModel = viewModel(),
    player: LivePlayerViewModel = viewModel(),
    favorites: FavoritesViewModel = viewModel(),
) {
    val catalog by stations.state.collectAsState()
    val state by player.state.collectAsState()
    val favoriteStations by favorites.favorites.collectAsState()

    LaunchedEffect(Unit) {
        if (!catalog.searched && !catalog.loading) stations.loadPopular()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Live-Radio", style = MaterialTheme.typography.titleMedium)
                Text(state.statusLabel, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = player::togglePlayPause,
                        enabled = state.hasStation && !state.connecting,
                    ) {
                        Text(if (state.playing) "Pause" else "Abspielen")
                    }
                    OutlinedButton(
                        onClick = player::stop,
                        enabled = state.hasStation && !state.connecting,
                    ) {
                        Text("Stop")
                    }
                }
                // Sleep-Timer: stoppt die Wiedergabe im Dienst, auch wenn die App zu ist.
                Text(
                    state.sleepLabel ?: "Sleep-Timer",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SLEEP_CHOICES.forEach { minutes ->
                        OutlinedButton(
                            onClick = { player.setSleepTimer(minutes) },
                            enabled = state.hasStation,
                        ) {
                            Text("$minutes min")
                        }
                    }
                    OutlinedButton(
                        onClick = { player.setSleepTimer(0) },
                        enabled = state.sleepMinutes != null,
                    ) {
                        Text("Aus")
                    }
                }
                // Tempo: Talk-Sender schneller hören, Tonhöhe bleibt gleich.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SPEED_CHOICES.forEach { speed ->
                        OutlinedButton(
                            onClick = { player.setSpeed(speed) },
                            enabled = state.hasStation,
                        ) {
                            Text(
                                if (state.speed == speed) "▶ ${speed}x" else "${speed}x",
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = catalog.query,
                onValueChange = stations::onQueryChange,
                label = { Text("Sender suchen") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { stations.search() }),
            )
            OutlinedButton(onClick = stations::search, enabled = !catalog.loading) {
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

        catalog.error?.let { message -> Text(message, style = MaterialTheme.typography.bodySmall) }

        val fromCatalog = catalog.stations.isNotEmpty()
        val list: List<StationRef> = if (fromCatalog) {
            catalog.stations.map(StationViewModel::toStationRef)
        } else {
            DEMO_STATIONS
        }
        val detailsByUrl = catalog.stations.associateBy { it.streamUrl }

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (favoriteStations.isNotEmpty()) {
                item(key = "fav-header") {
                    Text("Favoriten", style = MaterialTheme.typography.titleSmall)
                }
                items(favoriteStations, key = { "fav-" + it.streamUrl }) { station ->
                    StationCard(
                        station = station,
                        favorite = true,
                        onToggleFavorite = { favorites.toggle(station) },
                        actionLabel = if (state.station?.streamUrl == station.streamUrl && state.playing) {
                            "Läuft"
                        } else {
                            "Live hören"
                        },
                        onAction = { player.play(station) },
                        actionEnabled = !state.connecting,
                        details = detailsByUrl[station.streamUrl],
                    )
                }
            }

            item(key = "list-header") {
                Text(
                    if (fromCatalog) "Katalog" else "Beispiele (Katalog offline)",
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            items(list, key = { it.streamUrl }) { station ->
                StationCard(
                    station = station,
                    favorite = favorites.isFavorite(station.streamUrl),
                    onToggleFavorite = { favorites.toggle(station) },
                    actionLabel = if (state.station?.streamUrl == station.streamUrl && state.playing) {
                        "Läuft"
                    } else {
                        "Live hören"
                    },
                    onAction = { player.play(station) },
                    actionEnabled = !state.connecting,
                    details = detailsByUrl[station.streamUrl],
                )
            }
        }
    }
}
