package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.remote.account.RemoteViewing

@Composable
fun ViewingReviewDialog(state: ViewingSyncStatus, resolve: (String, String, String?) -> Unit, retryBaseline: () -> Unit,
                        inspectBaseline: (String) -> Unit, addMissing: (String) -> Unit, discardMissing: (String) -> Unit, stopDeletion: (String) -> Unit,
                        restoreFilm: (String) -> Unit, linkFilm: (String, String) -> Unit, applyWatched: (String) -> Unit,
                        inspectOutgoing: (String) -> Unit, chooseOutgoing: (String, String) -> Unit, queueSelected: (String) -> Unit, close: () -> Unit) {
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var choice by remember { mutableStateOf<String?>(null) }
    var confirmMissing by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmFilm by remember { mutableStateOf(false) }
    var confirmDeletion by remember { mutableStateOf(false) }
    var filmId by remember { mutableStateOf<String?>(null) }
    var candidateId by remember { mutableStateOf<String?>(null) }
    val selected = state.reviews.firstOrNull { it.key == selectedKey }
    AlertDialog(onDismissRequest = close,
        title = { Text(if (selected == null) "Viewings to review (${state.blocked})" else selected.title) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
                if (selected == null) {
                    item { Text("Unresolved entries stay here and in Activity. Clear same-day matches are combined automatically.") }
                    if (state.reviews.isEmpty()) item { Text("Nothing needs review.") }
                    items(state.reviews, key = { it.key }) { review ->
                        OutlinedCard(onClick = { selectedKey = review.key; choice = null; confirmMissing = false; confirmDiscard = false; confirmFilm = false; confirmDeletion = false; candidateId = null; filmId = null }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(review.title, style = MaterialTheme.typography.titleSmall)
                                Text(if (review.queued) "Decision waiting to sync" else review.reason, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    val candidate = selected.candidates.firstOrNull { it.id == candidateId }
                    val local = selected.local ?: candidate
                    val ready = selected.deletedFilm == null && (selected.canResolve || candidate != null && selected.incoming?.deletedAt == null)
                    item { Text(selected.reason, style = MaterialTheme.typography.bodySmall) }
                    if (selected.canInspectOutgoing) {
                        selected.savedOutgoingFilm?.let { saved -> item {
                            Text("Saved choice: ${saved.title}${saved.year?.let { " ($it)" } ?: ""}.")
                            when {
                                selected.selectedUploadQueued -> Text("The selected-film upload is queued.")
                                selected.selectedUploadIssue != null -> Text(selected.selectedUploadIssue)
                                !state.supportsSelectedViewing -> Text("The server needs an upgrade before this choice can be uploaded safely.")
                                !selected.canQueueSelected -> Text("The film is linked elsewhere or the local entry changed. The upload stays pending.")
                                else -> Button(onClick = { queueSelected(selected.key) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Queue version-checked upload") }
                            }
                        } }
                        item {
                            OutlinedButton(onClick = { inspectOutgoing(selected.key) }, enabled = !state.busy && !selected.selectedUploadQueued, modifier = Modifier.fillMaxWidth()) {
                                Text("Find matching account films")
                            }
                        }
                        state.outgoingFilmReviews[selected.key]?.takeUnless { selected.selectedUploadQueued }?.let { review ->
                            item { Text("Choose the account film for this upload. The original failed request stays saved while the server verifies the film version.") }
                            if (review.conflict.currentRemoteId != null) item { Text("This device already has an account film link. Saving another choice will not change that link or move its data; the conflict remains pending.") }
                            items(review.options, key = { "outgoing:${it.movie.id}" }) { option ->
                                OutlinedCard(onClick = { filmId = option.movie.id }, enabled = option.selectable && !state.busy, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(if (filmId == option.movie.id) "Selected" else if (option.selectable) "Choose this film" else "Unavailable", style = MaterialTheme.typography.labelMedium)
                                        Text("${option.movie.title}${option.movie.year?.let { " ($it)" } ?: ""}")
                                        option.movie.tmdbId?.let { Text("TMDB $it", style = MaterialTheme.typography.bodySmall) }
                                        option.movie.imdbId?.let { Text("IMDb $it", style = MaterialTheme.typography.bodySmall) }
                                        option.movie.letterboxdUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                            filmId?.takeIf { id -> review.options.any { it.movie.id == id && it.selectable } }?.let { id -> item {
                                Button(onClick = { chooseOutgoing(selected.key, id); filmId = null }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Save film choice") }
                            } }
                        }
                    }
                    if (selected.filmCandidates.isNotEmpty()) {
                        item { Text("Choose which film on this device corresponds to the account film. Identifiers may disagree. This link applies only on this device; existing films, identifiers and viewings are preserved. It does not correct conflicting identifiers. Missing identifiers may be filled when compatible. Other devices may need their own review.") }
                        selected.filmForReview?.let { film -> item {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Account: ${film.title}${film.year?.let { " ($it)" } ?: ""}", style = MaterialTheme.typography.titleSmall)
                                film.tmdbId?.let { Text("TMDB $it", style = MaterialTheme.typography.bodySmall) }
                                film.imdbId?.let { Text("IMDb $it", style = MaterialTheme.typography.bodySmall) }
                                film.letterboxdUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        } }
                        items(selected.filmCandidates, key = { "film:${it.id}" }) { film ->
                            OutlinedCard(onClick = { filmId = film.id }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(if (filmId == film.id) "Selected" else "Choose this film", style = MaterialTheme.typography.labelMedium)
                                    Text("${film.title} (${film.year})")
                                    film.tmdbId?.let { Text("TMDB $it", style = MaterialTheme.typography.bodySmall) }
                                    film.imdbId?.let { Text("IMDb $it", style = MaterialTheme.typography.bodySmall) }
                                    film.letterboxdUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    Text("${film.logCount} local entries", style = MaterialTheme.typography.bodySmall)
                                    film.recentLogs.forEach { log ->
                                        Text(listOfNotNull(log.watchedDate ?: "Date unknown", log.rating?.let { "$it stars" },
                                            log.review?.takeIf { it.isNotBlank() }?.take(100)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (film.logCount > film.recentLogs.size) Text("Showing ${film.recentLogs.size} entries", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        filmId?.let { id -> item {
                            Button(onClick = { linkFilm(selected.key, id); filmId = null }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Confirm film link") }
                        } }
                    }
                    if (selected.candidates.isNotEmpty()) {
                        item { Text("Choose the entry on this device to compare with the shared version.") }
                        items(selected.candidates, key = { it.id }) { option ->
                            OutlinedCard(onClick = { candidateId = option.id; choice = null }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(if (candidateId == option.id) "Selected" else "Choose this entry", style = MaterialTheme.typography.labelMedium)
                                    Text(option.watchedDate ?: "Viewing date unknown")
                                    Text(option.rating?.let { "$it stars" } ?: "Unrated", style = MaterialTheme.typography.bodySmall)
                                    option.loggedDate?.let { Text("Logged $it", style = MaterialTheme.typography.bodySmall) }
                                    option.ratedDate?.let { Text("Rated $it", style = MaterialTheme.typography.bodySmall) }
                                    if (option.rewatch) Text("Rewatch", style = MaterialTheme.typography.bodySmall)
                                    option.review?.takeIf { it.isNotBlank() }?.let { Text(it, maxLines = 2, style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                    }
                    item { ViewingVersionCard("This device", local, selected.localDeleted) }
                    item { ViewingVersionCard("Incoming", selected.incoming) }
                    if (selected.canApplyWatched && !selected.queued) item {
                        OutlinedButton(onClick = { applyWatched(selected.key) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Add account watched status")
                        }
                    }
                    if (selected.deletedFilm != null) item {
                        Text("This film was deleted from the account. Restoring it may also restore its previous watchlist status; the viewing will still need review.")
                        if (!selected.canRestoreFilm) Text("The film identity needs review before it can be restored.")
                        else if (!state.supportsFilmRestore) Text("This account needs the server upgrade before the film can be restored.")
                        else if (!selected.queued && !confirmFilm) OutlinedButton(onClick = { confirmFilm = true }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Restore film to account") }
                        else if (!selected.queued) {
                            Button(onClick = { restoreFilm(selected.key); confirmFilm = false }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Confirm film restoration") }
                            TextButton(onClick = { confirmFilm = false }) { Text("Cancel") }
                        }
                    }
                    if (selected.queued) item { Text("Your decision is saved and waiting to sync. You can close this window.") }
                    else if (!ready) item {
                        Text("This entry needs additional review support. It will stay pending; no data has been discarded.")
                    } else {
                        item { Text("The choice will be shared with your other devices, including the selected rating and review.") }
                        if (local != null) item {
                            OutlinedButton(onClick = { choice = "local" }, modifier = Modifier.fillMaxWidth()) { Text("Use this device's version") }
                        }
                        if (selected.localDeleted) item {
                            OutlinedButton(onClick = { choice = "delete" }, modifier = Modifier.fillMaxWidth()) { Text("Keep deletion") }
                        }
                        item { OutlinedButton(onClick = { choice = "incoming" }, modifier = Modifier.fillMaxWidth()) { Text("Use incoming version") } }
                        if (local != null && selected.incoming?.deletedAt == null) item {
                            val ratingOnly = selected.incoming?.let { it.watchedDate == null && it.source.uppercase() in setOf("RATINGS", "MANUAL_RATING") } == true
                            OutlinedButton(onClick = { choice = "both" }, modifier = Modifier.fillMaxWidth()) { Text(if (ratingOnly) "Keep both ratings" else "Keep both viewings") }
                        }
                        choice?.let { decision -> item {
                            Text(when (decision) {
                                "local" -> if (selected.incoming?.deletedAt != null) "Restore this viewing on your other devices." else "Keep this device's version as the shared viewing."
                                "incoming" -> if (selected.incoming?.deletedAt != null) "Delete this viewing on this device." else "Keep the incoming version as the shared viewing."
                                "delete" -> "Delete the shared viewing on your other devices."
                                else -> "Keep both entries separately."
                            })
                            Button(onClick = { resolve(selected.key, decision, candidate?.id); choice = null; selectedKey = null }, modifier = Modifier.fillMaxWidth()) {
                                Text("Save shared decision")
                            }
                        } }
                    }
                    if (!selected.canResolve && (selected.key.startsWith("baseline:") || selected.key.startsWith("backup:log:"))) item {
                        if (selected.local != null || selected.localDeleted || selected.key.startsWith("backup:log:")) OutlinedButton(onClick = { inspectBaseline(selected.key) }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Find shared version") }
                        OutlinedButton(onClick = retryBaseline, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Retry finding shared version")
                        }
                    }
                    if (selected.key in state.missingLookupKeys && selected.local != null) item {
                        Text("No matching shared entry was found. You can queue this local entry for the account; a server conflict will be held for review.")
                        val ratingOnly = selected.local.watchedDate == null && selected.local.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")
                        if (ratingOnly && !state.supportsRatingSync) Text("Standalone ratings need the account's server upgrade before they can be added.")
                        else if (!confirmMissing) OutlinedButton(onClick = { confirmMissing = true }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Add local entry to account") }
                        else {
                            Button(onClick = { addMissing(selected.key); confirmMissing = false; selectedKey = null }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Confirm add to account") }
                            TextButton(onClick = { confirmMissing = false }) { Text("Cancel") }
                        }
                    }
                    if (selected.key in state.missingLookupKeys && selected.key.startsWith("backup:log:") && selected.local == null && !selected.localDeleted) item {
                        Text("No entry was found on this device or in the account. You can dismiss this backup review. If an entry arrives later, it can still appear in your library.")
                        if (!confirmDiscard) OutlinedButton(onClick = { confirmDiscard = true }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Dismiss backup review") }
                        else {
                            Button(onClick = { discardMissing(selected.key); confirmDiscard = false; selectedKey = null }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Confirm dismissal") }
                            TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") }
                        }
                    }
                    if (selected.key in state.missingLookupKeys && selected.key.startsWith("baseline:") && selected.localDeleted) item {
                        Text("No shared viewing was found. You can stop trying to send this deletion. If a shared copy arrives later, it will be held for review.")
                        if (!confirmDeletion) OutlinedButton(onClick = { confirmDeletion = true }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Stop trying to sync deletion") }
                        else {
                            Button(onClick = { stopDeletion(selected.key); confirmDeletion = false; selectedKey = null }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Confirm") }
                            TextButton(onClick = { confirmDeletion = false }) { Text("Cancel") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(if (selected != null) "Decide later" else "Close") } },
        dismissButton = { if (selected != null) TextButton(onClick = { selectedKey = null; choice = null }) { Text("Back") } })
}

@Composable
private fun ViewingVersionCard(label: String, log: RemoteViewing?, localDeleted: Boolean = false) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            if (localDeleted) Text("Deleted on this device", style = MaterialTheme.typography.bodySmall)
            else if (log == null) Text("No entry available", style = MaterialTheme.typography.bodySmall)
            else {
                if (log.deletedAt != null) Text("Deleted on another device", style = MaterialTheme.typography.bodySmall)
                Text(if (log.watchedDate == null && log.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")) "Rating only" else log.watchedDate ?: "Viewing date unknown")
                Text(log.rating?.let { "$it stars" } ?: "Unrated", style = MaterialTheme.typography.bodySmall)
                log.ratedDate?.let { Text("Rated $it", style = MaterialTheme.typography.bodySmall) }
                if (log.rewatch) Text("Rewatch", style = MaterialTheme.typography.bodySmall)
                if (!log.review.isNullOrBlank()) Text(log.review, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
