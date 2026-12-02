package dev.fblz.wearcalendar.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Text

/**
 * "No internet": send the change later (it waits in the queue, ADR 8) or drop it. Shown when
 * the watch is offline, or when the connection dropped while sending.
 */
@Composable
fun OfflineDialog(visible: Boolean, onPushAnyway: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onCancel,
        title = { Text("No internet") },
        text = { Text("Push anyway? It syncs on the next connection.") },
    ) {
        item {
            Button(
                onClick = onPushAnyway,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Push anyway") },
            )
        }
        item {
            FilledTonalButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Cancel") },
            )
        }
    }
}
