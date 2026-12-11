package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ViewingSyncCard(worker: ViewingSyncWorker, globallyPaused: Boolean = false) {
    val state by worker.state.collectAsState()
    val visibleBusy = rememberVisibleSyncActivity(state.busy, state.userInitiated || !state.enabled || state.pending > 0)
    var confirm by remember { mutableStateOf(false) }
    var showIssues by remember { mutableStateOf(false) }
    var showFilmMerges by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Viewing history", style = MaterialTheme.typography.titleMedium)
            Text("Sync viewing logs, ratings and reviews between devices, including edits and deletions. Some changes may need your review.", style = MaterialTheme.typography.bodySmall)
            Text(when {
                state.failed -> "Sync needs attention"
                globallyPaused -> "Sync paused or waiting for Wi-Fi"
                visibleBusy && state.retrying -> "Sync interrupted. Retrying..."
                visibleBusy -> viewingSyncPhaseLabel(state.phase) + if (state.pending > 0) " · ${state.pending} changes pending" else ""
                state.paused -> "Paused"
                !state.enabled -> "Not enabled"
                state.pending > 0 -> "${state.pending} changes pending"
                state.localMergeReviews.isNotEmpty() -> "Film details need review"
                state.blocked > 0 -> "Some entries need review"
                else -> "Viewing history is up to date"
            })
            state.message?.let { Text(it, color = if (state.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
            SyncFailureDetails(state.failure ?: state.lastFailure, state.failure != null)
            if (!state.enabled) Button(onClick = { if (state.failure?.duringEnable == true) worker.retryFromUser() else confirm = true }, enabled = !state.busy && !globallyPaused) { Text(if (state.failure?.duringEnable == true) "Retry enabling" else "Enable viewing sync") }
            else Row {
                TextButton(onClick = { worker.pause(!state.paused) }, enabled = !globallyPaused) { Text(if (state.paused) "Resume" else "Pause") }
                TextButton(onClick = worker::retryFromUser, enabled = !visibleBusy && !state.paused && !globallyPaused) { Text("Sync now") }
            }
            if (state.blocked > 0) TextButton(onClick = { showIssues = !showIssues }) { Text("${state.blocked} entries held for review") }
            if (state.localMergeReviews.isNotEmpty()) TextButton(onClick = { showFilmMerges = true }) { Text("Review film details (${state.localMergeReviews.size})") }
        }
    }
    if (showIssues) ViewingSyncReview(worker) { showIssues = false }
    if (showFilmMerges) LocalFilmMergeReviewDialog(state.localMergeReviews, state.busy, state.supportsViewingPairChoice, worker::saveLocalFilmMergeReview) { showFilmMerges = false }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Copy your viewing history?") },
        text = { Text("Your watched films, viewing logs, ratings and reviews will sync with your private account, including later edits and deletions. Clear same-day matches are combined automatically; ambiguous entries stay pending for review.") },
        confirmButton = { TextButton(onClick = { confirm = false; worker.enable() }) { Text("Enable") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
internal fun ViewingSyncReview(worker: ViewingSyncWorker, entryKey: String? = null, close: () -> Unit) {
    val state by worker.state.collectAsState()
    ViewingReviewDialog(state, worker::resolve, worker::retryBaseline, worker::inspectBaseline, worker::inspectViewingPair,
        worker::saveViewingPair, worker::closeObsoleteViewingPair, worker::resolveSharedPair, worker::addMissingViewing,
        worker::discardMissingBackupReview, worker::stopMissingDeletion, worker::restoreDeletedFilm, worker::linkReviewFilm,
        worker::applySharedWatched, worker::inspectOutgoingFilm, worker::previewOutgoingMerge, worker::queueAccountFilmMerge,
        worker::chooseOutgoingFilm, worker::queueSelectedViewing, worker::saveFilmIdentityChoice, worker::clearFilmIdentityChoice,
        worker::queueFilmIdentityChoice, entryKey, close)
}
