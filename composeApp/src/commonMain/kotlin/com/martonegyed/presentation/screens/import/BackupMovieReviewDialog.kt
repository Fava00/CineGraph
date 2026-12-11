package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.transfer.export.BackupMovieReviewItem

@Composable
internal fun BackupMovieReviewDialog(item: BackupMovieReviewItem, choose: (BackupMovieReviewItem, String?) -> Unit,
    retry: (BackupMovieReviewItem) -> Unit, skip: (BackupMovieReviewItem) -> Unit, close: () -> Unit) {
    var confirmSkip by remember(item.key) { mutableStateOf(false) }
    if (confirmSkip) {
        AlertDialog(onDismissRequest = { confirmSkip = false }, title = { Text("Skip this film?") },
            text = { Text("This film and its pending viewings, credits and list entries will not be restored from this backup. Existing library and account data will stay as they are.") },
            confirmButton = { TextButton(onClick = { skip(item) }) { Text("Skip film") } },
            dismissButton = { TextButton(onClick = { confirmSkip = false }) { Text("Cancel") } })
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Review ${item.incoming.name}") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (item.syncBlocked) {
                    item { Text("This film is waiting for its account sync state to be resolved. Check Account for sync issues or entries needing review, then try again.") }
                    item { TextButton(onClick = { retry(item) }) { Text("Try again") } }
                    item { TextButton(onClick = { confirmSkip = true }) { Text("Skip this film") } }
                } else {
                item { Text("Choose the local film that corresponds to the backup entry.") }
                item { Text("Backup: ${item.incoming.name} (${item.incoming.year})") }
                if (item.candidates.isEmpty()) item { Text("No matching local film was found.") }
                if (item.canAddSeparate) item { TextButton(onClick = { choose(item, null) }) { Text("Add as a separate film") } }
                items(item.candidates, key = { it.stableId }) { candidate ->
                    OutlinedCard(onClick = { choose(item, candidate.stableId) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("${candidate.title} (${candidate.year})")
                            candidate.tmdbId?.let { Text("TMDB: $it") }
                            candidate.imdbId?.let { Text("IMDb: $it") }
                        }
                    }
                }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Decide later") } }
    )
}
