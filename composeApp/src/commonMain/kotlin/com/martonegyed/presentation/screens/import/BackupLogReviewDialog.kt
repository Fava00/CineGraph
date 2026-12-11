package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.transfer.export.BackupLogReviewItem
import com.martonegyed.data.local.transfer.export.BackupLogChoice
import com.martonegyed.data.local.transfer.export.MovieLogBackupRow

@Composable
internal fun BackupLogReviewDialog(
    reviews: List<BackupLogReviewItem>,
    choose: (BackupLogReviewItem, BackupLogChoice, String?) -> Unit,
    retry: (BackupLogReviewItem) -> Unit,
    skip: (BackupLogReviewItem) -> Unit,
    close: () -> Unit
) {
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var candidateKey by remember { mutableStateOf<String?>(null) }
    var confirmSkip by remember { mutableStateOf(false) }
    val selected = reviews.firstOrNull { it.key == selectedKey }
    if (confirmSkip && selected != null) {
        AlertDialog(onDismissRequest = { confirmSkip = false }, title = { Text("Skip this viewing?") },
            text = { Text("This viewing will not be restored from this backup. Existing library and account data will stay as they are.") },
            confirmButton = { TextButton(onClick = { skip(selected) }) { Text("Skip viewing") } },
            dismissButton = { TextButton(onClick = { confirmSkip = false }) { Text("Cancel") } })
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(selected?.title ?: "Backup viewings to review") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (selected == null) {
                    item { Text("Unresolved entries remain saved until you decide.") }
                    items(reviews, key = { it.key }) { review ->
                        itemCard(review) { selectedKey = review.key; candidateKey = null }
                    }
                } else {
                    if (selected.syncBlocked) {
                        item { Text("This viewing is waiting for its account sync state to be resolved. Check Account for sync issues or entries needing review, then try again.") }
                        item { backupVersion("Backup", selected.incoming) }
                        item { OutlinedButton(onClick = { retry(selected); selectedKey = null }, modifier = Modifier.fillMaxWidth()) { Text("Try again") } }
                        item { TextButton(onClick = { confirmSkip = true }) { Text("Skip this viewing") } }
                    } else {
                    item { Text(selected.reason, style = MaterialTheme.typography.bodySmall) }
                    if (selected.candidates.size <= 1) item { backupVersion("This device", selected.local) }
                    else {
                        item { Text("Choose a local entry to compare:") }
                        items(selected.candidates, key = { it.stableId ?: it.id.toString() }) { candidate ->
                            OutlinedButton(onClick = { candidateKey = candidate.stableId }, modifier = Modifier.fillMaxWidth()) {
                                Text((if (candidateKey == candidate.stableId) "Selected · " else "") +
                                    (candidate.watchedDate ?: "Viewing date unknown") + " · " +
                                    (candidate.rating?.let { "$it stars" } ?: "Unrated"))
                            }
                        }
                        selected.candidates.firstOrNull { it.stableId == candidateKey }?.let { item { backupVersion("This device", it) } }
                    }
                    item { backupVersion("Backup", selected.incoming) }
                    val candidate = if (selected.candidates.size == 1) selected.local else selected.candidates.firstOrNull { it.stableId == candidateKey }
                    val compatible = candidate != null &&
                        (candidate.watchedDate == null && candidate.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")) ==
                        (selected.incoming.watchedDate == null && selected.incoming.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING"))
                    if (compatible) {
                        item {
                            OutlinedButton(onClick = { choose(selected, BackupLogChoice.LOCAL, candidate?.stableId); selectedKey = null }, modifier = Modifier.fillMaxWidth()) {
                                Text("Keep this device's version")
                            }
                        }
                        item {
                            OutlinedButton(onClick = { choose(selected, BackupLogChoice.BACKUP, candidate?.stableId); selectedKey = null }, modifier = Modifier.fillMaxWidth()) {
                                Text("Use backup version")
                            }
                        }
                    }
                    if (selected.canKeepBoth) item {
                        OutlinedButton(onClick = { choose(selected, BackupLogChoice.BOTH, null); selectedKey = null }, modifier = Modifier.fillMaxWidth()) {
                            Text("Keep both entries")
                        }
                    }
                    if (!selected.canKeepBoth) item { Text("Resolve the film before choosing a viewing.") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(if (selected == null) "Close" else "Decide later") } },
        dismissButton = { if (selected != null) TextButton(onClick = { selectedKey = null }) { Text("Back") } }
    )
}

@Composable
private fun itemCard(item: BackupLogReviewItem, select: () -> Unit) {
    androidx.compose.material3.OutlinedCard(onClick = select, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(item.title, style = MaterialTheme.typography.titleSmall)
            Text(item.reason, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun backupVersion(label: String, log: MovieLogBackupRow?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            if (log == null) Text("No matching local entry") else {
                val ratingOnly = log.watchedDate == null && log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")
                Text(if (ratingOnly) "Rating only" else log.watchedDate ?: "Viewing date unknown")
                Text(log.rating?.let { "$it stars" } ?: "Unrated", style = MaterialTheme.typography.bodySmall)
                log.ratedDate?.let { Text("Rated $it", style = MaterialTheme.typography.bodySmall) }
                if (log.isRewatch == 1L) Text("Rewatch", style = MaterialTheme.typography.bodySmall)
                log.review?.takeUnless { it.isBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
