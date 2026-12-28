package app.radiograb.android

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.radiograb.capture.StationRef
import app.radiograb.catalog.CatalogStation
import app.radiograb.catalog.StationQuality
import app.radiograb.android.schedule.ScheduleDialog
import app.radiograb.android.schedule.SchedulesViewModel

/**
 * Eine Senderzeile für **beide** Listen (Aufnahme und Live) — Name, URL, Stern, eine Aktion.
 *
 * Bewusst eine gemeinsame Composable statt zweier Kopien: Der Stern muss sich in beiden Tabs
 * gleich verhalten, und die Aktion ist der einzige Unterschied („Aufnehmen“ vs. „Live hören“).
 */
@Composable
fun StationCard(
    station: StationRef,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    actionLabel: String,
    onAction: () -> Unit,
    actionEnabled: Boolean = true,
    /** Katalog-Zusatzwissen (Codec, Bitrate, HLS, Homepage) — `null` bei eigenen Adressen. */
    details: CatalogStation? = null,
) {
    var showDetails by remember { mutableStateOf(false) }
    if (showDetails && details != null) {
        StationDetailDialog(
            station = station,
            details = details,
            favorite = favorite,
            onToggleFavorite = onToggleFavorite,
            onDismiss = { showDetails = false },
        )
    }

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
                // Technische Zeile nur, wenn der Katalog etwas weiß — sonst kein Rauschen.
                details?.let { info ->
                    Text(
                        StationQuality.describe(info.codec, info.bitrateKbps, info.hls),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            // Stern: „☆“ = noch nicht gemerkt, „★“ = Favorit. Für TalkBack mit Text.
            TextButton(
                onClick = onToggleFavorite,
                modifier = Modifier.semantics {
                    contentDescription = if (favorite) {
                        "${station.name} aus den Favoriten entfernen"
                    } else {
                        "${station.name} zu den Favoriten hinzufügen"
                    }
                },
            ) {
                Text(if (favorite) "★" else "☆")
            }
            if (details != null) {
                TextButton(
                    onClick = { showDetails = true },
                    modifier = Modifier.semantics { contentDescription = "Details zu ${station.name}" },
                ) {
                    Text("Info")
                }
            }
            OutlinedButton(onClick = onAction, enabled = actionEnabled) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * Sender-Detail (`docs/08`, M2): alles, was der Katalog über einen Sender weiß, an einer Stelle.
 *
 * Warum ein Dialog und keine eigene Seite: Es gibt keine Aktion, die eine Seite rechtfertigt — der
 * Nutzer will vor dem Aufnehmen prüfen (Codec, Bitrate, erreichbar?) und danach wieder in der Liste
 * stehen. Alles ist Text, damit TalkBack nichts vorlesen muss, was nicht dasteht.
 */
@Composable
private fun StationDetailDialog(
    station: StationRef,
    details: CatalogStation,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val schedules: SchedulesViewModel = viewModel()
    var showSchedule by remember { mutableStateOf(false) }
    var scheduled by remember { mutableStateOf(false) }

    if (showSchedule) {
        ScheduleDialog(
            stations = listOf(station),
            preselected = station,
            onDismiss = { showSchedule = false },
            onConfirm = { chosen, hour, minute, duration, days, onceDate, skipDates ->
                schedules.add(chosen, hour, minute, duration, days, onceDate, skipDates)
                showSchedule = false
                scheduled = true
            },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(station.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    StationQuality.describe(details.codec, details.bitrateKbps, details.hls),
                    style = MaterialTheme.typography.bodyLarge,
                )
                listOfNotNull(
                    details.country,
                    details.language?.let { "Sprache: $it" },
                    details.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    "${details.clickCount} Aufrufe, ${details.votes} Stimmen",
                ).forEach { line -> Text(line, style = MaterialTheme.typography.bodySmall) }

                StationQuality.recordingHint(details.hls)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.bodySmall)
                }
                if (!details.lastCheckOk) {
                    Text(
                        "Der Katalog hat diesen Sender zuletzt nicht erreicht — er kann offline sein.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(station.streamUrl, style = MaterialTheme.typography.labelSmall)

                // Zeitplan direkt aus dem Detail: derselbe Dialog wie in den Einstellungen,
                // nur mit diesem Sender vorausgewählt.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showSchedule = true; scheduled = false }) {
                        Text("Zeitplan")
                    }
                    if (scheduled) Text("angelegt", style = MaterialTheme.typography.labelSmall)
                }

                details.homepage?.takeIf { it.isNotBlank() }?.let { page ->
                    TextButton(onClick = {
                        // Ohne Browser-App oder mit kaputter Adresse passiert nichts — kein Absturz.
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
                        }
                    }) { Text("Homepage öffnen") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onToggleFavorite) {
                Text(if (favorite) "Aus Favoriten entfernen" else "Zu Favoriten")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}
