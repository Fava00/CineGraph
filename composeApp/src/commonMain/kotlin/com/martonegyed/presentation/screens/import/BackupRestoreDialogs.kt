package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BackupRestoreDialogs(model: BackupRestoreModel, state: BackupRestoreStatus, close: () -> Unit) {
    var movieKey by remember { mutableStateOf<String?>(null) }
    var logOpen by remember { mutableStateOf(false) }
    var listKey by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val movie = state.moviesToReview.firstOrNull { it.key == movieKey }
    val list = state.listsToReview.firstOrNull { it.key == listKey }
    val complete = state.staged && state.pending == 0L && state.reviews == 0
    when {
        state.busy -> AlertDialog(
            onDismissRequest = {},
            title = { Text(if (state.merging) "Restoring backup" else "Preparing backup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(if (state.merging) {
                        when {
                            state.stopping -> "Stopping after the current step…"
                            state.phase == "movies" -> "Restoring movies…"
                            state.phase == "logs" -> "Restoring viewing history…"
                            state.phase == "people" -> "Restoring cast and crew…"
                            state.phase == "customLists" || state.phase == "listEntries" -> "Restoring lists…"
                            state.phase == "ignoredMovies" -> "Restoring discovery preferences…"
                            state.phase == "csvFilmReviews" || state.phase == "csvRatingReviews" -> "Restoring pending CSV reviews…"
                            else -> "Getting ready…"
                        }
                    } else if (state.stopping) "Cancelling…" else "Preparing your backup…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (state.merging && state.phase in listOf("movies", "logs") && state.moviesRemaining != null && state.logsRemaining != null &&
                        (state.moviesRemaining > 0 || state.logsRemaining > 0)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${state.moviesRemaining} movies left to check")
                            Text("${state.logsRemaining} viewing logs left to check")
                        }
                    }
                }
            },
            confirmButton = { if (state.cancellable) TextButton(onClick = model::cancel) { Text(if (state.merging) "Stop" else "Cancel") } }
        )
        movie != null -> BackupMovieReviewDialog(movie, { item, candidate -> movieKey = null; model.chooseMovie(item, candidate) },
            { item -> movieKey = null; model.retrySyncReview("movies", item.key, item) },
            { item -> movieKey = null; model.skipSyncReview("movies", item.key, item) }, { movieKey = null })
        list != null -> BackupListReviewDialog(list, { item, candidate, name -> listKey = null; model.chooseList(item, candidate, name) }, { listKey = null })
        logOpen -> BackupLogReviewDialog(state.logsToReview, { item, choice, candidate -> model.chooseLog(item, choice, candidate) },
            { item -> logOpen = false; model.retrySyncReview("logs", item.key, item) },
            { item -> logOpen = false; model.skipSyncReview("logs", item.key, item) }, { logOpen = false })
        confirmDiscard -> AlertDialog(onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard pending backup entries?") },
            text = { Text("Entries already merged into your library will remain. Unprocessed entries and their reviews will be discarded.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; model.discard(); close() }) { Text("Discard pending") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") } })
        else -> AlertDialog(onDismissRequest = if (complete) model::finish else close,
            title = { Text(if (complete) "Merge complete" else "Restore backup") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Your backup", style = MaterialTheme.typography.titleSmall)
                                Text("${state.films} movies · ${state.logs} viewing logs · ${state.lists} lists")
                                if (state.pendingMovies > 0 || state.pendingLogs > 0) {
                                    Text("${state.pendingMovies} movies and ${state.pendingLogs} logs awaiting merge or review",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (state.reviews > 0 && !state.hasReadyWork) item {
                        Text("${state.reviews} need your review", style = MaterialTheme.typography.titleSmall)
                    }
                    if (state.hasReadyWork && state.reviews > 0) item {
                        Text("Some entries will be ready for review after available items are restored.", style = MaterialTheme.typography.bodySmall)
                    }
                    state.message?.let { item { Text(it, color = if (state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) } }
                    if (!state.hasReadyWork && state.moviesToReview.isNotEmpty()) {
                        item { Text("Films", style = MaterialTheme.typography.titleSmall) }
                        state.moviesToReview.forEach { review -> item(key = "movie:${review.key}") {
                            OutlinedCard(onClick = { movieKey = review.key }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                                Text(review.incoming.name, Modifier.padding(12.dp))
                            }
                        } }
                    }
                    if (!state.hasReadyWork && state.logsToReview.isNotEmpty()) item {
                        OutlinedCard(onClick = { logOpen = true }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                            Text("Review ${state.logsToReview.size} viewing or rating entries", Modifier.padding(12.dp))
                        }
                    }
                    if (!state.hasReadyWork && state.listsToReview.isNotEmpty()) {
                        item { Text("Lists", style = MaterialTheme.typography.titleSmall) }
                        state.listsToReview.forEach { review -> item(key = "list:${review.key}") {
                            OutlinedCard(onClick = { listKey = review.key }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                                Text(review.incoming.name, Modifier.padding(12.dp))
                            }
                        } }
                    }
                    if (state.pending > 0 || state.reviews > 0) item {
                        TextButton(onClick = { confirmDiscard = true }) { Text("Discard pending backup", color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = {
                if (complete) Button(onClick = model::finish) { Text("Done") }
                else if (state.hasReadyWork) Button(onClick = model::apply, enabled = !state.busy) {
                    Text(if (state.hasStarted) "Resume restore" else "Start restore")
                }
            },
            dismissButton = {
                if (!complete) TextButton(onClick = close, enabled = !state.busy) { Text("Later") }
            })
    }
}
