@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.radiograb.android

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Bibliothek: aufgenommene Dateien, abspielbar und löschbar.
 *
 * Bewusst ohne Room: In diesem Schnitt ist das Dateisystem die Wahrheit (der Dienst schreibt
 * dorthin), angereichert um die **Tags** der Datei (`TrackTags`). Sobald Dedup/„Needs review“
 * dazukommen, wird daraus eine Datenbank-Sicht (M5) — die Anzeige bleibt gleich.
 */
/**
 * Quadratisches Cover; ohne Bild ein neutraler Platzhalter in derselben Größe.
 *
 * [label] ist der TalkBack-Text („Cover von …“): Ein Bild ohne Beschreibung wäre für
 * Screenreader unsichtbar — hier sagt es, wozu es gehört.
 */
@Composable
private fun CoverBox(cover: ImageBitmap?, label: String) {
    if (cover != null) {
        Image(
            bitmap = cover,
            contentDescription = "Cover von $label",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp)),
        )
    } else {
        Card(
            modifier = Modifier.size(48.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("♪", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

/**
 * Tag-Edit-Dialog (`docs/10`, M4).
 *
 * Drei Felder, keine Auswahllisten: Wer hier etwas ändert, weiß meistens genau, was drinstehen
 * soll (falscher Künstler, Sendername als Titel). Der Hinweis darunter sagt offen, dass die Datei
 * umgeschrieben wird — inklusive Erhalt von Cover und Herkunft.
 */
/**
 * Wiedergabeleiste der Bibliothek (`docs/08`).
 *
 * Warum mit Regler: Bei einer 90-Minuten-Sendung ist „Abspielen“ allein nutzlos — man will an eine
 * Stelle. Der Regler schreibt erst beim Loslassen (`onValueChangeFinished`), sonst würde jeder
 * Pixel Zug ein `seekTo` auslösen und die Wiedergabe stottern.
 */
@OptIn(ExperimentalLayoutApi::class) // FlowRow ist in Compose 1.7 noch experimentell
@Composable
private fun PlayerBar(
    entry: LibraryViewModel.Entry,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    var dragging by remember(entry.relativePath) { mutableStateOf<Float?>(null) }
    val range = if (durationMs > 0) durationMs.toFloat() else 1f
    val value = (dragging ?: positionMs.toFloat()).coerceIn(0f, range)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                entry.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Slider(
                // Eigener Name: TalkBack liest sonst nur „Schieberegler“ ohne Bezug.
                modifier = Modifier.semantics { contentDescription = "Position in der Aufnahme" },
                value = value,
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { onSeek(it.toLong()) }
                    dragging = null
                },
                valueRange = 0f..range,
                enabled = durationMs > 0,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "${ResumePolicy.timecode(value.toLong())} / " +
                        if (durationMs > 0) ResumePolicy.timecode(durationMs) else "–",
                    style = MaterialTheme.typography.bodySmall,
                )
                // FlowRow statt Row: Bei 200 % Schriftgröße passen vier Knöpfe nicht mehr in eine
                // Zeile; sie sollen umbrechen statt abgeschnitten zu werden.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onSkip(-15_000L) }) { Text("−15 s") }
                    OutlinedButton(onClick = { onSkip(30_000L) }) { Text("+30 s") }
                    OutlinedButton(onClick = onToggle) { Text(if (isPlaying) "Pause" else "Weiter") }
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                }
            }
        }
    }
}

@Composable
private fun TagEditDialog(
    entry: LibraryViewModel.Entry,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String?, album: String?) -> Unit,
) {
    var title by remember(entry.relativePath) { mutableStateOf(entry.title) }
    var artist by remember(entry.relativePath) { mutableStateOf(entry.artist.orEmpty()) }
    var album by remember(entry.relativePath) { mutableStateOf(entry.album.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tag bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Titel") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Künstler") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Album") },
                    singleLine = true,
                )
                Text(
                    "Der ID3-Tag der Datei wird neu geschrieben; Cover, Sender und Aufnahmezeit " +
                        "bleiben erhalten. Die Audiodaten werden nicht angefasst.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank(),
                onClick = { onSave(title, artist, album) },
            ) { Text("Speichern") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        },
    )
}

@Composable
fun LibraryScreen(
    modifier: Modifier = Modifier,
    viewModel: LibraryViewModel = viewModel(),
    lan: LanServerViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsState()
    val lanState by lan.state.collectAsState()
    var pendingDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var chapterFile by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDeleteDuplicates by rememberSaveable { mutableStateOf(false) }
    var tagFile by rememberSaveable { mutableStateOf<String?>(null) }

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
                    state.visible.size != state.entries.size ->
                        "${state.visible.size} von ${state.entries.size} Aufnahmen"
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

        // „Open on computer“: derselbe Ordner, nur über WLAN im Browser (docs/07 § 5).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Im WLAN am PC", style = MaterialTheme.typography.titleSmall)
                Text(
                    lanState.url ?: "Server aus. Starten, dann die Adresse im Browser öffnen — " +
                        "Dateiliste und Abspielen direkt im Browser, ohne Kabel und ohne Cloud.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = lan::toggle) {
                        Text(if (lanState.running) "Server stoppen" else "Server starten")
                    }
                    lanState.error?.let { message ->
                        Text(message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // Suche + Sortierung: die Liste wächst mit der Zeit, der Filter läuft über die geladenen
        // Einträge (`LibraryQuery` — dieselbe Regel, die später in die Datenbank wandert).
        if (state.entries.isNotEmpty()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                label = { Text("Suchen (Titel, Künstler, Sender)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibrarySort.entries.forEach { sort ->
                    OutlinedButton(onClick = { viewModel.setSort(sort) }) {
                        Text(
                            if (state.sort == sort) "▾ ${sort.label}" else sort.label,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            // Filterleiste: „prüfen“ (Tag taugt nichts) und „Dubletten“ (gleichnamige Kopien).
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        viewModel.setFilter(
                            if (state.filter == LibraryFilter.REVIEW) LibraryFilter.ALL
                            else LibraryFilter.REVIEW,
                        )
                    },
                    enabled = state.reviewCount > 0 || state.filter == LibraryFilter.REVIEW,
                ) {
                    Text(
                        when {
                            state.filter == LibraryFilter.REVIEW -> "✓ prüfen (${state.reviewCount})"
                            state.reviewCount > 0 -> "prüfen (${state.reviewCount})"
                            else -> "nichts zu prüfen"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(
                    onClick = {
                        viewModel.setFilter(
                            if (state.filter == LibraryFilter.DUPLICATES) LibraryFilter.ALL
                            else LibraryFilter.DUPLICATES,
                        )
                    },
                    enabled = state.duplicateCount > 0 || state.filter == LibraryFilter.DUPLICATES,
                ) {
                    Text(
                        when {
                            state.filter == LibraryFilter.DUPLICATES ->
                                "✓ Dubletten (${state.duplicateCount})"
                            state.duplicateCount > 0 -> "Dubletten (${state.duplicateCount})"
                            else -> "keine Dubletten"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(
                    onClick = {
                        viewModel.setFilter(
                            if (state.filter == LibraryFilter.QUARANTINE) LibraryFilter.ALL
                            else LibraryFilter.QUARANTINE,
                        )
                    },
                    enabled = state.quarantineCount > 0 || state.filter == LibraryFilter.QUARANTINE,
                ) {
                    Text(
                        when {
                            state.filter == LibraryFilter.QUARANTINE ->
                                "✓ Quarantäne (${state.quarantineCount})"
                            state.quarantineCount > 0 -> "Quarantäne (${state.quarantineCount})"
                            else -> "Quarantäne leer"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                // Gruppieren nach Künstler/Alben/Sender — die Auswahl wird zur Suche.
                LibraryGroup.entries.filter { it != LibraryGroup.NONE }.forEach { group ->
                    OutlinedButton(onClick = {
                        viewModel.setGroup(if (state.group == group) LibraryGroup.NONE else group)
                    }) {
                        Text(
                            if (state.group == group) "▾ ${group.label}" else group.label,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                // „Keep best copy“: die Verlierer in einem Rutsch in die Quarantäne (nach Rückfrage).
                if (state.filter == LibraryFilter.DUPLICATES && state.duplicateCount > 0) {
                    OutlinedButton(onClick = { confirmDeleteDuplicates = true }) {
                        Text(
                            "Dubletten aufräumen (${state.duplicateCount})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (state.query.isNotBlank() && state.visible.isEmpty()) {
                Text("Keine Aufnahme passt zu „${state.query}“.", style = MaterialTheme.typography.bodySmall)
            }
        }

        // Laufende Datei: Regler, Zeitangabe und Sprungknöpfe (Podcast/Sendung).
        val playingEntry = state.playing?.let { file -> state.entries.firstOrNull { it.file == file } }
        if (playingEntry != null) {
            PlayerBar(
                entry = playingEntry,
                positionMs = state.playbackPositionMs,
                durationMs = state.playbackDurationMs,
                isPlaying = state.isPlaying,
                onSeek = viewModel::seekTo,
                onSkip = viewModel::skipBy,
                onToggle = { viewModel.toggle(playingEntry) },
                onStop = viewModel::stop,
            )
        }

        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(
            "Aufnahmen liegen im App-Speicher; „Exportieren“ kopiert sie nach " +
                "Musik/${MediaStoreExport.FOLDER} und/oder in den in den Einstellungen gewählten " +
                "Ordner — damit sind sie für andere Player und am PC sichtbar.",
            style = MaterialTheme.typography.bodySmall,
        )

        val groups = remember(state.entries, state.group) {
            LibraryQuery.groups(state.entries, state.group)
        }
        if (state.group != LibraryGroup.NONE) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(groups, key = { "${state.group.name}:${it.label}" }) { group ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                group.label,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                viewModel.setQuery(group.label)
                                viewModel.setGroup(LibraryGroup.NONE)
                            }) { Text("${group.count} anzeigen") }
                        }
                    }
                }
            }
        }

        if (state.group == LibraryGroup.NONE) LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.visible, key = { it.file.absolutePath }) { entry ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val cover = remember(entry.file.absolutePath, entry.sizeBytes) {
                            CoverEncoder.thumbnail(entry.tags?.cover)?.asImageBitmap()
                        }
                        CoverBox(cover, entry.title)
                        Column(modifier = Modifier.weight(1f)) {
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
                                (
                                    listOfNotNull(
                                        entry.timeLabel,
                                        entry.sizeLabel,
                                        entry.durationLabel,
                                        entry.bitrateLabel,
                                        entry.kindLabel,
                                        entry.chapterLabel,
                                    ) + entry.stateLabels
                                    ).joinToString(" · "),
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
                                // „ab 1:02:30“ in der Zeile: hier bewusst von vorn starten.
                                if (entry.positionMs >= ResumePolicy.MIN_RESUME_MS) {
                                    OutlinedButton(onClick = { viewModel.playFromStart(entry) }) {
                                        Text("Von vorn")
                                    }
                                }
                                OutlinedButton(onClick = { tagFile = entry.file.absolutePath }) {
                                    Text("Tag")
                                }
                                if (entry.chapters.isNotEmpty()) {
                                    OutlinedButton(onClick = {
                                        chapterFile = entry.file.absolutePath
                                    }) {
                                        Text("Kapitel")
                                    }
                                }
                                OutlinedButton(
                                    onClick = { viewModel.export(listOf(entry)) },
                                    enabled = !state.exporting,
                                ) {
                                    Text("Exportieren")
                                }
                                if (entry.quarantined) {
                                    OutlinedButton(onClick = { viewModel.restore(entry) }) {
                                        Text("Zurückholen")
                                    }
                                } else {
                                    // Erst verschieben, löschen bleibt die letzte Möglichkeit.
                                    OutlinedButton(onClick = { viewModel.quarantine(entry) }) {
                                        Text("Quarantäne")
                                    }
                                }
                                OutlinedButton(onClick = {
                                    pendingDelete = entry.file.absolutePath
                                }) {
                                    Text(if (entry.quarantined) "Endgültig löschen" else "Löschen")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Kapitel einer Sendung: antippen springt in der Datei an die Stelle.
    chapterFile?.let { path ->
        val entry = state.entries.firstOrNull { it.file.absolutePath == path }
        if (entry != null) {
            AlertDialog(
                onDismissRequest = { chapterFile = null },
                title = { Text(entry.showTitle ?: entry.title) },
                text = {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(entry.chapters, key = { it.offsetMs }) { chapter ->
                            TextButton(
                                onClick = {
                                    viewModel.playChapter(entry, chapter)
                                    chapterFile = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "${chapter.timecode} · ${chapter.label}",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { chapterFile = null }) { Text("Schließen") }
                },
            )
        }
    }

    tagFile?.let { path ->
        val entry = state.entries.firstOrNull { it.file.absolutePath == path }
        if (entry != null) {
            TagEditDialog(
                entry = entry,
                onDismiss = { tagFile = null },
                onSave = { title, artist, album ->
                    viewModel.updateTags(entry, title, artist, album)
                    tagFile = null
                },
            )
        }
    }

    if (confirmDeleteDuplicates) {
        AlertDialog(
            onDismissRequest = { confirmDeleteDuplicates = false },
            title = { Text("Dubletten aufräumen?") },
            text = {
                Text(
                    "${state.duplicateCount} gleichnamige Kopien wandern in die Quarantäne. Behalten " +
                        "wird je Titel die bessere Aufnahme (Bitrate, Dauer, Alter) — die anderen " +
                        "bleiben im Fach „Quarantäne“ und lassen sich mit „Zurückholen“ wieder " +
                        "hereinnehmen. Gelöscht wird nichts.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.quarantineDuplicates()
                    confirmDeleteDuplicates = false
                }) { Text("Aufräumen") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteDuplicates = false }) { Text("Abbrechen") }
            },
        )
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
