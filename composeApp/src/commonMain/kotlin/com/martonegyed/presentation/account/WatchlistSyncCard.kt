package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun WatchlistSyncCard(worker: WatchlistSyncWorker) {
    val state by worker.state.collectAsState()
    val restriction = worker.syncPause?.state?.collectAsState()?.value
    val globallyPaused = restriction?.blocked == true
    val visibleBusy = rememberVisibleSyncActivity(state.busy, state.userInitiated || !state.enabled || state.pending > 0 || state.pauseRequested)
    var confirmEnable by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(false) }
    Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Watchlist sync", style = MaterialTheme.typography.titleMedium)
            Text(when {
                state.message != null -> "Sync needs attention"
                restriction?.paused == true -> "Sync paused in preferences"
                restriction?.waitingForWifi == true -> "Waiting for Wi-Fi"
                visibleBusy && state.retrying -> "Sync interrupted. Retrying..."
                visibleBusy && state.pauseRequested -> "Pausing after current requests..."
                visibleBusy && state.downloading -> "Checking changes from your other devices..."
                visibleBusy && state.total > 0 -> "Sending changes: ${state.completed} of ${state.total}"
                visibleBusy -> "Connecting your watchlist..."
                !state.enabled -> "Connect your watchlist across devices."
                state.paused -> "Paused - Changes stay on this device until resumed."
                state.conflicts.isNotEmpty() -> "${state.conflicts.size} changes need your decision"
                state.pending > 0 -> "${state.pending} changes waiting to upload"
                !state.checked -> "Ready to check for changes"
                else -> "Watchlist is up to date"
            }, style = MaterialTheme.typography.bodyMedium)
            Text("Watchlist membership syncs here. Enable viewing history below to sync your logs, ratings and reviews. Other library data still needs backups.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            SyncFailureDetails(state.failure ?: state.lastFailure, state.failure != null)
            if (state.backupPending > 0) Text("${state.backupPending} restored watchlist changes are waiting for reconciliation.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!state.enabled) Button(onClick = { if (state.failure?.duringEnable == true) worker.retryFromUser() else confirmEnable = true }, enabled = !state.busy && !globallyPaused) { Text(if (state.failure?.duringEnable == true) "Retry enabling" else "Enable watchlist sync") }
            else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { worker.pause(!state.paused) }, enabled = !globallyPaused && (!state.pauseRequested || state.paused)) { Text(if (state.paused) "Resume" else "Pause") }
                    TextButton(onClick = worker::retryFromUser, enabled = !visibleBusy && !state.paused && !globallyPaused) { Text("Sync now") }
                }
                if (state.conflicts.isNotEmpty()) Button(onClick = { review = true }) { Text("Review changes (${state.conflicts.size})") }
            }
        }
    }
    if (state.enabled) worker.viewings?.let { ViewingSyncCard(it, globallyPaused) }
    if (confirmEnable) AlertDialog(onDismissRequest = { confirmEnable = false },
        title = { Text("Sync this account's watchlist?") },
        text = { Text("Your watchlist and the film identifiers needed to match it will be sent to your private CineGraph account. Cloud watchlist changes will download here. Conflicting changes will ask for your decision.") },
        confirmButton = { TextButton(onClick = { confirmEnable = false; worker.enable() }) { Text("Enable sync") } },
        dismissButton = { TextButton(onClick = { confirmEnable = false }) { Text("Cancel") } })
    val conflict = state.conflicts.firstOrNull()
    if (review && conflict != null) AlertDialog(onDismissRequest = { review = false },
        title = { Text(conflict.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose which watchlist state to keep. Your ratings and viewing logs will not change.")
                Text("This device: " + when (conflict.local) { true -> "On watchlist"; false -> "Not on watchlist"; null -> "Film identity needs linking" })
                Text("Cloud: " + when (conflict.cloud) { true -> "On watchlist"; false -> "Not on watchlist"; null -> "No cloud record" })
                Text("${state.conflicts.size} remaining", style = MaterialTheme.typography.labelMedium)
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { worker.resolve(conflict.key, false) }, enabled = !state.busy) { Text("Use cloud") } },
        dismissButton = {
            Row {
                TextButton(onClick = { review = false }) { Text("Later") }
                if (conflict.canKeepLocal) TextButton(onClick = { worker.resolve(conflict.key, true) }, enabled = !state.busy) { Text("Keep this device") }
            }
        })
    LaunchedEffect(state.conflicts.isEmpty()) { if (state.conflicts.isEmpty()) review = false }
}
