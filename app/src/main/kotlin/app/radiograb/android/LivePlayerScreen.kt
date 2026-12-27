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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.capture.StationRef

/**
 * Live-Radio (M3): Sender wählen und **ohne** Aufnahme zuhören.
 *
 * Aufnahme und Wiedergabe sind getrennte Wege (`CaptureService` vs. [PlaybackService]) — der eine
 * schreibt Bytes in eine Datei, der andere gibt sie aus. Beides gleichzeitig ist ausdrücklich
 * erlaubt: mithören, was gerade aufgenommen wird.
 *
 * Die Suche teilt sich den [StationViewModel] mit dem Aufnahme-Bildschirm (beide hängen am selben
 * `ViewModelStore` der Activity) — einmal suchen, in beiden Tabs sehen.
 */
@Composable
fun LivePlayerScreen(
    modifier: Modifier = Modifier,
    stations: StationViewModel = viewModel(),
    player: LivePlayerViewModel = viewModel(),
) {
    val catalog by stations.state.collectAsState()
    val state by player.state.collectAsState()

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

        val list: List<StationRef> = if (catalog.stations.isEmpty()) {
            DEMO_STATIONS
        } else {
            catalog.stations.map(StationViewModel::toStationRef)
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(list, key = { it.streamUrl }) { station ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        val isCurrent = state.station?.streamUrl == station.streamUrl
                        OutlinedButton(
                            onClick = { player.play(station) },
                            enabled = !state.connecting,
                        ) {
                            Text(if (isCurrent && state.playing) "Läuft" else "Live hören")
                        }
                    }
                }
            }
        }
    }
}
