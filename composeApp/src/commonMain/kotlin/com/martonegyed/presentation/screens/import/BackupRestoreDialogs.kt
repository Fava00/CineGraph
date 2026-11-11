package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
    when {
        movie != null -> BackupMovieReviewDialog(movie, { item, candidate -> movieKey = null; model.chooseMovie(item, candidate) }, { movieKey = null })
        list != null -> BackupListReviewDialog(list, { item, candidate, name -> listKey = null; model.chooseList(item, candidate, name) }, { listKey = null })
        logOpen -> BackupLogReviewDialog(state.logsToReview, { item, choice, candidate -> model.chooseLog(item, choice, candidate) }, { logOpen = false })
        confirmDiscard -> AlertDialog(onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard pending backup entries?") },
            text = { Text("Entries already merged into your library will remain. Unprocessed entries and their reviews will be discarded.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; model.discard(); close() }) { Text("Discard pending") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") } })
        else -> AlertDialog(onDismissRequest = close,
            title = { Text("Review CineGraph backup") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item { Text("Backup contains ${state.films} films, ${state.logs} log entries and ${state.lists} lists.") }
                    item { Text("Estimated matches: ${state.newFilms} new films, ${state.existingFilms} existing films; ${state.newLogs} new logs, ${state.existingLogs} matching logs.") }
                    item { Text("${state.watchlistEntries} backup films are on its watchlist. List conflicts may appear during merging.", style = MaterialTheme.typography.bodySmall) }
                    item { Text("Existing library entries are kept. Matches that need a decision remain here until reviewed.") }
                    item { Text("${state.pending} records left to process · ${state.reviews} reviews") }
                    if (state.busy) item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator()
                            Text(if (state.progress > 0) "Processing ${state.progress} records…" else "Processing backup…")
                            if (state.cancellable) TextButton(onClick = model::cancel) { Text("Cancel") }
                        }
                    }
                    state.message?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                    if (state.moviesToReview.isNotEmpty()) {
                        item { Text("Films", style = MaterialTheme.typography.titleSmall) }
                        state.moviesToReview.forEach { review -> item(key = "movie:${review.key}") {
                            OutlinedCard(onClick = { movieKey = review.key }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                                Text(review.incoming.name, Modifier.padding(12.dp))
                            }
                        } }
                    }
                    if (state.logsToReview.isNotEmpty()) item {
                        OutlinedCard(onClick = { logOpen = true }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                            Text("Review ${state.logsToReview.size} viewing or rating entries", Modifier.padding(12.dp))
                        }
                    }
                    if (state.listsToReview.isNotEmpty()) {
                        item { Text("Lists", style = MaterialTheme.typography.titleSmall) }
                        state.listsToReview.forEach { review -> item(key = "list:${review.key}") {
                            OutlinedCard(onClick = { listKey = review.key }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy) {
                                Text(review.incoming.name, Modifier.padding(12.dp))
                            }
                        } }
                    }
                }
            },
            confirmButton = {
                if (state.pending == 0L && state.reviews == 0) Button(onClick = { model.finish(); close() }, enabled = !state.busy) { Text("Finish") }
                else Button(onClick = model::apply, enabled = !state.busy) { Text("Merge available entries") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = true }, enabled = !state.busy) { Text("Discard pending") }
                TextButton(onClick = close, enabled = !state.busy) { Text("Later") }
            })
    }
}
