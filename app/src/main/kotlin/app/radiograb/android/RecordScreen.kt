@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.capture.StationRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Eingebaute Sender, damit die App ohne Netz sofort etwas aufnehmen **und hören** kann
 * (Aufnahme- und Live-Tab nutzen dieselbe Liste).
 */
internal val DEMO_STATIONS = listOf(
    StationRef(
        uuid = "demo-1",
        name = "Radio Example (Demo)",
        streamUrl = "http://stream.example/jazz",
    ),
)

/**
 * Aufnahme-Ansicht: Status, Suche im Katalog, Senderliste — mit Favoriten ganz oben.
 *
 * Der Status kommt aus [CaptureStatus] (vom Dienst gefüllt), die Sender aus dem Katalog
 * ([StationViewModel]), die Favoriten aus [FavoritesViewModel]. Alles sind `StateFlow`s — die
 * Oberfläche muss nichts abfragen, sie beobachtet nur.
 */
@Composable
fun RecordScreen(
    modifier: Modifier = Modifier,
    viewModel: StationViewModel = viewModel(),
    favorites: FavoritesViewModel = viewModel(),
    recovery: RecoveryViewModel = viewModel(),
    sessions: SessionsViewModel = viewModel(),
) {
    val status by CaptureStatus.state.collectAsState()
    val catalog by viewModel.state.collectAsState()
    val favoriteStations by favorites.favorites.collectAsState()
    val recoveryState by recovery.state.collectAsState()
    val sessionRows by sessions.rows.collectAsState()
    val context = LocalContext.current
    var showCustom by rememberSaveable { mutableStateOf(false) }
    var customNotice by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var importNotice by remember { mutableStateOf<String?>(null) }

    // Senderliste aus einer Datei (m3u/m3u8/pls) übernehmen — Lesen und Parsen sind getrennt
    // (StationImport liest, StationPlaylistImport im Kern parst).
    val pickPlaylist = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val parsed = StationImport.read(context, uri)
        importNotice = when {
            parsed == null -> "Datei nicht lesbar (zu groß oder kein Zugriff)."
            parsed.hls -> "Das ist ein HLS-Manifest (Segmentliste), keine Senderliste."
            parsed.stations.isEmpty() ->
                "Keine Sender gefunden (${parsed.skipped} Zeilen ohne http(s)-Adresse)."
            else -> {
                val added = favorites.addAll(parsed.stations)
                buildString {
                    append("$added Sender übernommen")
                    if (parsed.duplicates > 0) append(", ${parsed.duplicates} doppelt")
                    if (parsed.skipped > 0) append(", ${parsed.skipped} übersprungen")
                    if (parsed.truncated > 0) append(", ${parsed.truncated} über der Grenze")
                    append(".")
                }
            }
        }
    }
    val scope = rememberCoroutineScope()

    // Beim ersten Anzeigen beliebte Sender laden; scheitert das, bleiben Favoriten und Beispiele.
    LaunchedEffect(Unit) { viewModel.loadPopular() }
    // Einmal pro Prozess: abgebrochene Aufnahmen retten, unterbrochene Sitzung melden.
    LaunchedEffect(Unit) { recovery.onAppStart() }
    // Verlauf laden — und nach jedem Ende einer Aufnahme neu (der Dienst schreibt die Zeile).
    LaunchedEffect(Unit) { sessions.refresh() }
    LaunchedEffect(status.running) { if (!status.running) sessions.refresh() }

    Column(
        modifier = modifier
            .fillMaxSize()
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
            backend = status.backend,
        )

        if (status.running) {
            Button(onClick = { CaptureRuntime.stop(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Aufnahme stoppen")
            }
        }

        recoveryState.session?.let { session ->
            InterruptedCard(
                stationName = session.station.name,
                timeLabel = recoveryState.sessionTimeLabel,
                onResume = { recovery.resume(context) },
                onDismiss = recovery::dismiss,
            )
        }

        recoveryState.message?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall)
        }

        if (sessionRows.isNotEmpty()) {
            SessionHistoryCard(sessionRows)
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

        // Sender, die der Katalog nicht kennt: Direkt-URL (docs/10, M2).
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Sender fehlt? Stream-Adresse direkt eingeben.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { showCustom = true; customNotice = null }) { Text("Eigene URL") }
            OutlinedButton(onClick = { importNotice = null; pickPlaylist.launch(StationImport.MIME_TYPES) }) {
                Text("Liste")
            }
        }

        customNotice?.let { note ->
            Text(note, style = MaterialTheme.typography.bodySmall)
        }

        importNotice?.let { note ->
            Text(note, style = MaterialTheme.typography.bodySmall)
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

        val fromCatalog = catalog.stations.isNotEmpty()
        val stations = if (fromCatalog) {
            catalog.stations.map(StationViewModel::toStationRef)
        } else {
            DEMO_STATIONS
        }
        // Katalogwissen je Adresse: Favoriten sind nur Adressen, ihre Details kommen von hier.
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
                        // HLS lässt sich nicht aufnehmen (Segmentliste, docs/03) — Knopf sagt das,
                        // statt eine Aufnahme zu starten, die nur eine Fehlermeldung erzeugt.
                        actionLabel = if (detailsByUrl[station.streamUrl]?.hls == true) "Nur live" else "Aufnehmen",
                        onAction = { CaptureRuntime.start(context, station) },
                        actionEnabled = !status.running && detailsByUrl[station.streamUrl]?.hls != true,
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
            items(stations, key = { it.uuid + it.streamUrl }) { station ->
                StationCard(
                    station = station,
                    favorite = favorites.isFavorite(station.streamUrl),
                    onToggleFavorite = { favorites.toggle(station) },
                    actionLabel = if (detailsByUrl[station.streamUrl]?.hls == true) "Nur live" else "Aufnehmen",
                    onAction = { CaptureRuntime.start(context, station) },
                    actionEnabled = !status.running && detailsByUrl[station.streamUrl]?.hls != true,
                    details = detailsByUrl[station.streamUrl],
                )
            }
        }
    }

    if (showCustom) {
        CustomStationDialog(
            resolving = resolving,
            errorText = customNotice,
            onDismiss = { showCustom = false },
            onSubmit = { station, saveAsFavorite ->
                resolving = true
                customNotice = null
                scope.launch {
                    // Platten-URLs, Playlist-Dateien, HLS: erst klären, dann aufnehmen.
                    val outcome = withContext(Dispatchers.IO) { StreamResolver.resolve(station) }
                    resolving = false
                    when (outcome) {
                        is StreamResolver.Outcome.Ready -> {
                            if (saveAsFavorite) favorites.add(outcome.station)
                            CaptureRuntime.start(context, outcome.station)
                            showCustom = false
                            customNotice = outcome.note
                        }
                        is StreamResolver.Outcome.Unsupported -> customNotice = outcome.reason
                    }
                }
            },
        )
    }
}

/**
 * Direkteingabe eines Streams (`docs/10`, M2 „eigene URL“): Name optional, Adresse Pflicht.
 *
 * Absichtlich nur `http(s)` — `file:`/`content:`-URIs ergeben beim Aufnehmen keinen Sinn, und
 * `m3u`/`pls`-Playlists löst der Kern erst später auf.
 */
@Composable
private fun CustomStationDialog(
    resolving: Boolean,
    errorText: String?,
    onDismiss: () -> Unit,
    onSubmit: (StationRef, Boolean) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var favorite by rememberSaveable { mutableStateOf(true) }
    val trimmedUrl = url.trim()
    val valid = trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Eigene Stream-Adresse") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Stream-URL (http/https)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Als Favorit merken", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = favorite, onCheckedChange = { favorite = it })
                }
                if (!valid && trimmedUrl.isNotEmpty()) {
                    Text(
                        "Die Adresse muss mit http:// oder https:// beginnen.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (resolving) {
                    Text("Prüfe Adresse (Wiedergabeliste?) …", style = MaterialTheme.typography.bodySmall)
                }
                errorText?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val station = StationRef(
                        uuid = trimmedUrl,
                        name = name.trim().ifEmpty { trimmedUrl.substringAfter("://") },
                        streamUrl = trimmedUrl,
                    )
                    onSubmit(station, favorite)
                },
                enabled = valid && !resolving,
            ) { Text("Aufnehmen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Verlauf der letzten Sitzungen — auch derer ohne Datei (`data/SessionEntity`). */
@Composable
private fun SessionHistoryCard(rows: List<SessionsViewModel.Row>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Letzte Sitzungen", style = MaterialTheme.typography.titleSmall)
            rows.forEach { row ->
                Column {
                    Text(
                        "${row.whenLabel} · ${row.stationName}" +
                            if (row.interrupted) " · unterbrochen" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${row.durationLabel} · ${row.detailLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Hinweis nach Prozess-Kill oder Zeitbudget: fortsetzen oder verwerfen (`docs/06` § 6). */
@Composable
private fun InterruptedCard(
    stationName: String,
    timeLabel: String,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Aufnahme unterbrochen", style = MaterialTheme.typography.titleMedium)
            Text(
                "$stationName · seit $timeLabel. Die Datei ist gesichert, es fehlt nur der Rest.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onResume) { Text("Fortsetzen") }
                OutlinedButton(onClick = onDismiss) { Text("Verwerfen") }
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
    backend: String?,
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
                // Überschrift für die TalkBack-Navigation: Aufnahmestatus ist der Anker der Seite.
                modifier = Modifier.semantics { heading() },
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
            // Sichtbare Fallback-Kette: Der Nutzer soll sehen, wo die Aufnahme läuft (und warum
            // gegebenenfalls doch der 6-h-Dienst).
            if (running && backend != null) {
                Text(backend, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
