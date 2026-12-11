package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.account.LocalFilmMergeReview

@Composable
fun LocalFilmMergeReviewDialog(reviews: List<LocalFilmMergeReview>, busy: Boolean, sharedChoicesAvailable: Boolean,
    save: (LocalFilmMergeReview, String, String, String, String?) -> Unit, entryId: String? = null, close: () -> Unit) {
    var selectedId by remember(entryId) { mutableStateOf(entryId) }
    var metadata by remember(selectedId) { mutableStateOf<String?>(null) }
    var credits by remember(selectedId) { mutableStateOf<String?>(null) }
    var viewingChoice by remember(selectedId) { mutableStateOf<String?>(null) }
    var watchlistChoice by remember(selectedId) { mutableStateOf<String?>(null) }
    val selected = reviews.firstOrNull { it.operationId == selectedId }
    if (entryId != null && selected == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    SyncReviewLayout(inline = entryId != null, onDismissRequest = close, title = { Text(selected?.title ?: "Film details to review") },
        text = {
            LazyColumn(
                if (entryId != null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (selected == null) {
                    item { Text("Choose a film to compare its cached details on this device.", style = MaterialTheme.typography.bodySmall) }
                    if (reviews.isEmpty()) item { Text("No film details need review.") }
                    items(reviews, key = { it.operationId }) { review ->
                        OutlinedCard(onClick = { selectedId = review.operationId }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(review.title, style = MaterialTheme.typography.titleSmall)
                                Text(filmMergeReviewSummary(review), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    item { Text("Source is the film being combined; target is the film being kept. Choose which cached details to keep on this device and review any viewings that may match.", style = MaterialTheme.typography.bodySmall) }
                    if (selected.choiceCurrent) item { Text("Your previous choices are saved. Other changes may still need review.", style = MaterialTheme.typography.bodySmall) }
                    if (selected.differences.isNotEmpty()) {
                        item { Text("Different film details", style = MaterialTheme.typography.titleSmall) }
                        items(selected.differences, key = { it.label }) { difference ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(difference.label, style = MaterialTheme.typography.labelLarge)
                                Text("Source: ${difference.source}", style = MaterialTheme.typography.bodySmall)
                                Text("Target: ${difference.target}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        item { MergeChoiceRow(metadata, { metadata = it }) }
                    }
                    if (selected.creditsDiffer) {
                        item { Text("Different cast and crew", style = MaterialTheme.typography.titleSmall) }
                        item { Text("Source: " + selected.snapshot.source.credits.joinToString { mergeCreditLabel(it) }, style = MaterialTheme.typography.bodySmall) }
                        item { Text("Target: " + selected.snapshot.target.credits.joinToString { mergeCreditLabel(it) }, style = MaterialTheme.typography.bodySmall) }
                        item { MergeChoiceRow(credits, { credits = it }) }
                    }
                    if (selected.watchlistConflict) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Different watchlist changes", style = MaterialTheme.typography.titleSmall)
                                fun label(snapshot: com.martonegyed.data.local.account.MergeWatchlistSnapshot?): String =
                                    if (snapshot?.inWatchlist == true) listOfNotNull("On watchlist", snapshot.addedDate).joinToString(" · ")
                                    else "Off watchlist"
                                Text("Source: ${label(selected.snapshot.source.watchlist)}")
                                Text("Target: ${label(selected.snapshot.target.watchlist)}")
                                MergeChoiceRow(watchlistChoice) { watchlistChoice = it }
                            }
                        }
                    }
                    if (selected.viewingConflicts.isNotEmpty()) {
                        item { Text("Viewings that may match", style = MaterialTheme.typography.titleSmall) }
                        items(selected.viewingConflicts, key = { it.sourceId }) { conflict ->
                            val source = selected.snapshot.source.viewings.firstOrNull { it.id.replace("-", "").lowercase() == conflict.sourceId }
                            val targets = selected.snapshot.target.viewings.filter { it.id.replace("-", "").lowercase() in conflict.candidateIds }
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                source?.let { Text(mergeViewingLabel("Source", it), style = MaterialTheme.typography.bodySmall) }
                                targets.forEach { Text(mergeViewingLabel("Target", it), style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                        item {
                            Column {
                                FilterChip(selected = viewingChoice == "keep_both", onClick = { viewingChoice = "keep_both" }, label = { Text("Keep both viewings") })
                                val singlePair = selected.canChooseSharedViewing
                                if (singlePair && sharedChoicesAvailable) {
                                    val pair = selected.viewingConflicts.single()
                                    val source = selected.snapshot.source.viewings.single { it.id.replace("-", "").lowercase() == pair.sourceId }
                                    val target = selected.snapshot.target.viewings.single { it.id.replace("-", "").lowercase() == pair.candidateIds.single() }
                                    FilterChip(selected = viewingChoice == "source", onClick = { viewingChoice = "source" }, label = { Text("Keep source viewing") })
                                    FilterChip(selected = viewingChoice == "target", onClick = { viewingChoice = "target" }, label = { Text("Keep target viewing") })
                                    FilterChip(selected = viewingChoice == "combine", onClick = { viewingChoice = "combine" }, enabled = canCombineViewings(source, target), label = { Text("Combine compatible details") })
                                    Text("Shared choices are checked against both account versions before they apply.", style = MaterialTheme.typography.bodySmall)
                                    if (viewingChoice in setOf("source", "target", "combine")) Text("The other entry will be combined or removed from your shared history.", style = MaterialTheme.typography.bodySmall)
                                } else if (!sharedChoicesAvailable) {
                                    Text("The account needs an update before choosing one shared viewing.", style = MaterialTheme.typography.bodySmall)
                                } else Text("Choose one matching pair at a time to combine viewings.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (selected != null) TextButton(onClick = {
                val choice = if (viewingChoice == "keep_both" && sharedChoicesAvailable && selected.canChooseSharedViewing) "both" else viewingChoice ?: "none"
                save(selected, metadata ?: "target", credits ?: "target", choice, watchlistChoice.takeIf { selected.watchlistConflict })
                selectedId = null
            }, enabled = !busy && (selected.differences.isEmpty() || metadata != null) && (!selected.creditsDiffer || credits != null) &&
                (selected.viewingConflicts.isEmpty() || viewingChoice != null) && (!selected.watchlistConflict || watchlistChoice != null)) { Text("Save choices") }
            else TextButton(onClick = close) { Text("Close") }
        },
        dismissButton = { if (selected != null && entryId == null) TextButton(onClick = { selectedId = null }) { Text("Back") } })
}

internal fun filmMergeReviewSummary(review: LocalFilmMergeReview): String = listOfNotNull(
    "Details differ".takeIf { review.differences.isNotEmpty() },
    "Cast and crew differ".takeIf { review.creditsDiffer },
    "Viewings may match".takeIf { review.viewingConflicts.isNotEmpty() },
    "Watchlist changes differ".takeIf { review.watchlistConflict }
).joinToString(" · ")

private fun mergeViewingLabel(prefix: String, viewing: com.martonegyed.data.remote.account.RemoteViewing): String =
    listOfNotNull("$prefix: ${viewing.watchedDate ?: viewing.ratedDate ?: "Date unknown"}",
        viewing.rating?.let { "$it stars" }, viewing.review?.takeIf { it.isNotBlank() }).joinToString(" · ")

private fun mergeCreditLabel(credit: com.martonegyed.data.local.account.MergeCreditSnapshot): String =
    listOfNotNull(credit.name, credit.job, credit.character?.takeIf { it.isNotBlank() }).joinToString(" / ")

private fun canCombineViewings(a: com.martonegyed.data.remote.account.RemoteViewing, b: com.martonegyed.data.remote.account.RemoteViewing): Boolean {
    fun compatible(first: Any?, second: Any?) = first == null || second == null || first == second
    return compatible(a.watchedDate, b.watchedDate) && compatible(a.loggedDate, b.loggedDate) && compatible(a.ratedDate, b.ratedDate) &&
        compatible(a.rating, b.rating) && compatible(a.review?.takeIf { it.isNotEmpty() }, b.review?.takeIf { it.isNotEmpty() }) &&
        compatible(a.createdAt, b.createdAt) && a.source == b.source
}

@Composable
private fun MergeChoiceRow(selected: String?, choose: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = selected == "source", onClick = { choose("source") }, label = { Text("Use source") })
        FilterChip(selected = selected == "target", onClick = { choose("target") }, label = { Text("Use target") })
    }
}
