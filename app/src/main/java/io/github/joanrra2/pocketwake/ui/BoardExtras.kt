package io.github.joanrra2.pocketwake.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.joanrra2.pocketwake.core.Format
import io.github.joanrra2.pocketwake.core.LastWake
import io.github.joanrra2.pocketwake.core.NewDevice
import io.github.joanrra2.pocketwake.core.WakeHistory
import io.github.joanrra2.pocketwake.ui.components.StatusDot
import io.github.joanrra2.pocketwake.ui.theme.LocalStatusColors

/** Devices the board saw join the network while the app was open (firmware 0.8+). */
@Composable
internal fun NewDevicesCard(devices: List<NewDevice>, now: Long, onClear: () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.testTag("new-devices"),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(LocalStatusColors.current.warning, size = 8.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (devices.size == 1) "New device on your network" else "${devices.size} new devices on your network",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClear) { Text("Dismiss") }
            }
            Column(Modifier.padding(start = 18.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                devices.forEach { d ->
                    Text(
                        d.label + (if (d.mac.isNotEmpty()) " · ${d.mac}" else "") + " · ${Format.ago(now, d.at)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    "Not yours? Block it in the board's web UI (Devices).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
        }
    }
}

/** The last [WakeHistory.KEEP] wakes of one PC, newest first. */
@Composable
internal fun WakeHistoryDialog(name: String, history: List<LastWake>, now: Long, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$name · wake history") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WakeHistory.typicalSeconds(history)?.let {
                    Text("Usually online after ${Format.seconds(it)}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(4.dp))
                }
                history.forEach { w ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusDot(
                            if (w.onlineAfterSeconds != null) LocalStatusColors.current.online else LocalStatusColors.current.offline,
                            size = 8.dp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(Format.clock(now, w.at), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(120.dp))
                        Text(
                            w.onlineAfterSeconds?.let { "online after ${Format.seconds(it)}" } ?: "not confirmed",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    "Wakes from this phone, and from elsewhere while the app was open. Kept on this phone only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
