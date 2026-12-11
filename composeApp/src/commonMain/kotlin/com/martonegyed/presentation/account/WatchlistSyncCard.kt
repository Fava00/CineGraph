package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
    if (review) WatchlistSyncReview(worker) { review = false }
}

@Composable
internal fun WatchlistSyncReview(worker: WatchlistSyncWorker, entryKey: String? = null, close: () -> Unit) {
    val state by worker.state.collectAsState()
    val conflict = if (entryKey == null) state.conflicts.firstOrNull() else state.conflicts.firstOrNull { it.key == entryKey }
    if (conflict == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    var filmChoice by remember(conflict.key) { mutableStateOf<String?>(null) }
    SyncReviewLayout(inline = entryKey != null, onDismissRequest = close,
        title = { Text(conflict.title) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose which watchlist state to keep. Your ratings and viewing logs will not change.")
                Text("This device: " + when (conflict.local) { true -> "On watchlist"; false -> "Not on watchlist"; null -> "Film identity needs linking" })
                Text("Cloud: " + when (conflict.cloud) { true -> "On watchlist"; false -> "Not on watchlist"; null -> "No cloud record" })
                if (conflict.pendingUpload) Text("A watchlist upload is pending for this film. Sync it before choosing a version.")
                if (conflict.needsFilmChoice) {
                    Text("Choose the film on this device that matches the account film.")
                    conflict.candidates.forEach { candidate ->
                        OutlinedCard(onClick = { filmChoice = candidate.id }, enabled = candidate.selectable && !state.busy,
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp)) {
                                Text(candidate.title + if (candidate.year > 0) " (${candidate.year})" else "")
                                Text(if (!candidate.selectable) "Identifiers or account link disagree" else if (filmChoice == candidate.id) "Selected" else "Choose this film", style = MaterialTheme.typography.bodySmall)
                                candidate.tmdbId?.let { Text("TMDB $it", style = MaterialTheme.typography.bodySmall) }
                                candidate.imdbId?.let { Text("IMDb $it", style = MaterialTheme.typography.bodySmall) }
                                candidate.letterboxdUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                Text(if (candidate.inWatchlist) "On watchlist" else "Not on watchlist", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    filmChoice?.takeIf { id -> conflict.candidates.any { it.id == id && it.selectable } }?.let { id ->
                        Button(onClick = { worker.chooseFilm(conflict, id); filmChoice = null }, enabled = !state.busy) { Text("Confirm film") }
                    }
                }
                Text("${state.conflicts.size} remaining", style = MaterialTheme.typography.labelMedium)
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { if (!conflict.needsFilmChoice) TextButton(onClick = { worker.resolve(conflict, false) }, enabled = !state.busy && !conflict.pendingUpload) { Text("Use cloud") } },
        dismissButton = {
            Row {
                TextButton(onClick = close) { Text("Decide later") }
                if (conflict.canKeepLocal) TextButton(onClick = { worker.resolve(conflict, true) }, enabled = !state.busy && !conflict.pendingUpload) { Text("Keep this device") }
            }
        })
}
