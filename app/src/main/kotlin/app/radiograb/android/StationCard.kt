package app.radiograb.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.radiograb.capture.StationRef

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
) {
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
            OutlinedButton(onClick = onAction, enabled = actionEnabled) {
                Text(actionLabel)
            }
        }
    }
}
