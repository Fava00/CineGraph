package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
fun SyncPreferencesCard(pause: SyncPause) {
    val status by pause.state.collectAsState()
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sync preferences", style = MaterialTheme.typography.titleMedium)
            Text(when {
                status.until < 0 -> "Sync is paused until you resume it."
                status.paused -> "Sync is paused until ${Instant.fromEpochMilliseconds(status.until).toLocalDateTime(TimeZone.currentSystemDefault()).toString().replace('T', ' ')}."
                status.waitingForWifi -> "Waiting for Wi-Fi. Changes stay on this device."
                else -> "Automatic sync is allowed."
            }, style = MaterialTheme.typography.bodyMedium)
            if (status.paused) {
                Text("Changes stay on this device while sync is paused.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = pause::resume) { Text("Resume sync") }
            } else {
                Box {
                    OutlinedButton(onClick = { menu = true }) { Text("Pause sync") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        listOf("For 1 hour" to 3_600_000L, "For 8 hours" to 28_800_000L,
                            "For 24 hours" to 86_400_000L, "Until I resume" to null).forEach { (label, duration) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; pause.pause(duration) })
                        }
                    }
                }
            }
            HorizontalDivider()
            Text("Network", style = MaterialTheme.typography.titleSmall)
            if (status.networkSupported) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RadioButton(selected = !status.wifiOnly, onClick = { pause.setWifiOnly(false) })
                    TextButton(onClick = { pause.setWifiOnly(false) }) { Text("Wi-Fi and mobile data") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RadioButton(selected = status.wifiOnly, onClick = { pause.setWifiOnly(true) })
                    TextButton(onClick = { pause.setWifiOnly(true) }) { Text("Wi-Fi only") }
                }
                Text("A Wi-Fi hotspot may still use mobile data. This setting applies to this device.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Network restrictions are not available on this platform yet.", style = MaterialTheme.typography.bodySmall)
                if (status.wifiOnly) TextButton(onClick = { pause.setWifiOnly(false) }) { Text("Allow all networks") }
            }
        }
    }
}
