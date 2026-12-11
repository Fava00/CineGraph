package com.martonegyed.presentation.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import com.martonegyed.data.remote.account.FilmIdentityDetails
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.FilmIdentityUncertainty
import com.martonegyed.data.local.account.ViewingReviewItem
import com.martonegyed.data.local.account.FilmMergeBlocker
import com.martonegyed.data.local.account.SharedPairReview
import com.martonegyed.data.local.account.VIEWING_DATE_COLLISION

@Composable
fun ViewingReviewDialog(state: ViewingSyncStatus, resolve: (String, String, String?) -> Unit, retryBaseline: () -> Unit,
                        inspectBaseline: (String) -> Unit, inspectPair: (String) -> Unit, savePair: (String, String) -> Unit, closeObsoletePair: (String) -> Unit, applySharedPair: (String, SharedPairReview, Boolean) -> Unit, addMissing: (String) -> Unit, discardMissing: (String) -> Unit, stopDeletion: (String) -> Unit,
                        restoreFilm: (String) -> Unit, linkFilm: (String, String) -> Unit, applyWatched: (String) -> Unit,
                        inspectOutgoing: (String) -> Unit, previewMerge: (String, String) -> Unit, mergeFilms: (OutgoingMergePreview) -> Unit, chooseOutgoing: (String, String) -> Unit, queueSelected: (String) -> Unit,
                        saveIdentity: (String, String?) -> Unit, clearIdentity: (String) -> Unit, queueIdentity: (String) -> Unit,
                        entryKey: String? = null, close: () -> Unit) {
    var pairChoice by remember { mutableStateOf<String?>(null) }
    var pairSnapshot by remember { mutableStateOf<com.martonegyed.data.local.account.ViewingPairChoiceStore.Refresh?>(null) }
    var selectedKey by remember(entryKey) { mutableStateOf(entryKey) }
    var choice by remember { mutableStateOf<String?>(null) }
    var confirmationReview by remember { mutableStateOf<ViewingReviewItem?>(null) }
    var confirmMissing by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmFilm by remember { mutableStateOf(false) }
    var confirmDeletion by remember { mutableStateOf(false) }
    var filmId by remember { mutableStateOf<String?>(null) }
    var pendingFilmChoice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var filmChoiceSnapshot by remember { mutableStateOf<OutgoingFilmReview?>(null) }
    var candidateId by remember { mutableStateOf<String?>(null) }
    val selected = state.reviews.firstOrNull { it.key == selectedKey }
    if (entryKey != null && selected == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    fun propose(decision: String) { confirmationReview = selected; choice = decision }
    SyncReviewLayout(inline = entryKey != null, onDismissRequest = close,
        title = {
            if (selected == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Needs your review", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(state.blocked.toString(), modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else if (entryKey != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    ViewingReviewPoster(selected.posterPath, Modifier.size(width = 56.dp, height = 84.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(selected.title)
                        selected.releaseYear?.takeIf { it > 0 }?.let {
                            Text(it.toString(), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else Text(selected.title)
        },
        text = {
            LazyColumn(
                if (entryKey != null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = 480.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                state.message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
                if (selected == null) {
                    item {
                        Text("Choose an entry to compare versions and decide what to keep.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.reviews.isEmpty()) item { Text("Nothing needs review.") }
                    items(state.reviews, key = { it.key }) { review ->
                        val subtitle = viewingReviewSummary(review)
                        Card(onClick = { selectedKey = review.key; choice = null; pairChoice = null; pairSnapshot = null; confirmMissing = false; confirmDiscard = false; confirmFilm = false; confirmDeletion = false; candidateId = null; filmId = null },
                            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) {
                                    Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.padding(8.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(review.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                } else {
                    val candidate = selected.candidates.firstOrNull { it.id == candidateId }
                    val local = selected.local ?: candidate
                    val ready = selected.deletedFilm == null && (selected.canResolve || candidate != null && selected.incoming?.deletedAt == null)
                    item {
                        Text(when {
                            selected.incoming?.deletedAt != null && selected.local != null ->
                                "This viewing was deleted on another device while it was edited here. Choose what to keep."
                            selected.incoming?.watchedDate == null && selected.reason.endsWith(VIEWING_DATE_COLLISION) ->
                                "The viewing dates are unknown. If these were separate viewings, choose Keep both viewings."
                            else -> selected.reason
                        }, style = MaterialTheme.typography.bodyMedium)
                    }
                    selected.filmIdentityChoice?.let { saved -> item {
                        Text(if (saved.target != null) "Saved account film: ${saved.target.title}${saved.target.year?.let { " ($it)" } ?: ""}" else "Saved choice: create a separate account film.")
                        when {
                            saved.issue != null -> Text(saved.issue)
                            saved.queued -> Text("This choice is queued to sync.")
                            !selected.filmIdentityChoiceCurrent -> Text("The local entry or film link changed after this choice was saved. Choose again before syncing.")
                            saved.source != null -> Text("This film is already linked to another account film. The choice remains on hold while its other entries are protected.")
                            !state.supportsFilmIdentityUpload -> Text("This account's server needs an update before the choice can sync.")
                            else -> Button(onClick = { queueIdentity(selected.key) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Sync this choice") }
                        }
                        if (!saved.queued && !saved.attempted) TextButton(onClick = { clearIdentity(selected.key) }, enabled = !state.busy) { Text("Remove saved choice") }
                    } }
                    if (selected.canInspectOutgoing && selected.filmIdentityChoice == null) {
                        selected.savedOutgoingFilm?.let { saved -> item {
                            Text("Saved choice: ${saved.title}${saved.year?.let { " ($it)" } ?: ""}.")
                            when {
                                selected.selectedUploadQueued -> Text("The selected-film upload is queued.")
                                selected.selectedUploadIssue != null -> Text(selected.selectedUploadIssue)
                                !(if (selected.key.startsWith("rating:")) state.supportsSelectedRating else state.supportsSelectedViewing) -> Text("The server needs an upgrade before this choice can be uploaded safely.")
                                !selected.canQueueSelected -> Text("The film is linked elsewhere or the local entry changed. The upload stays pending.")
                                else -> Button(onClick = { queueSelected(selected.key) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Queue version-checked upload") }
                            }
                        } }
                        item {
                            OutlinedButton(onClick = { inspectOutgoing(selected.key) }, enabled = !state.busy && !selected.selectedUploadQueued, modifier = Modifier.fillMaxWidth()) {
                                Text(if (state.outgoingFilmReviews.containsKey(selected.key)) "Refresh film matches" else "Find matching account films")
                            }
                        }
                        state.outgoingFilmReviews[selected.key]?.takeUnless { selected.selectedUploadQueued }?.let { review ->
                            item { Text("Compare the device film with your account films. Your choice stays pending until it can be safely synced.") }
                            item { FilmIdentityPreview("On this device", review.localDetails, review.conflict.addition.title, review.conflict.addition.year) }
                            if (review.conflict.currentRemoteId != null) item { Text("This device already has an account film link. Saving another choice will not change that link or move its data; the conflict remains pending.") }
                            items(review.options, key = { "outgoing:${it.movie.id}" }) { option ->
                                OutlinedCard(onClick = { filmId = option.movie.id }, enabled = !state.busy && (option.selectable || review.conflict.currentRemoteId != null && review.conflict.addition.logId != null && option.movie.deletedAt == null), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(if (filmId == option.movie.id) "Selected" else if (option.selectable || review.conflict.currentRemoteId != null && review.conflict.addition.logId != null && option.movie.deletedAt == null) "Choose this film" else "Unavailable", style = MaterialTheme.typography.labelMedium)
                                        FilmIdentityPreview("Account film", option.details, option.movie.title, option.movie.year)
                                        option.movie.tmdbId?.let { Text("TMDB $it", style = MaterialTheme.typography.bodySmall) }
                                        option.movie.imdbId?.let { Text("IMDb $it", style = MaterialTheme.typography.bodySmall) }
                                        option.movie.letterboxdUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                        option.evidence?.let { evidence ->
                                            val evidenceText = when (evidence.assessment) {
                                                FilmIdentityAssessment.SAME_FILM -> "TMDB identifiers agree"
                                                FilmIdentityAssessment.DIFFERENT_TMDB_RECORDS -> "Identifiers point to different TMDB records"
                                                FilmIdentityAssessment.UNVERIFIED -> when (evidence.uncertainty) {
                                                    FilmIdentityUncertainty.LOOKUP_UNAVAILABLE -> "TMDB check unavailable; try again"
                                                    FilmIdentityUncertainty.IMDB_NOT_FOUND -> "IMDb ID was not found on TMDB"
                                                    FilmIdentityUncertainty.AMBIGUOUS_IMDB -> "IMDb ID matches multiple TMDB movies"
                                                    FilmIdentityUncertainty.INCONSISTENT_IDENTIFIERS -> "A film's TMDB and IMDb IDs disagree"
                                                    FilmIdentityUncertainty.LETTERBOXD_DISAGREEMENT -> "Letterboxd links differ; review needed"
                                                    FilmIdentityUncertainty.INVALID_IDENTIFIER -> "A film identifier is invalid"
                                                    else -> "Not enough identifiers to verify"
                                                }
                                            }
                                            Text(evidenceText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                            if (review.conflict.addition.logId != null) {
                                if (review.conflict.currentRemoteId != null) {
                                    filmId?.takeIf { id -> review.options.any { it.movie.id == id && it.movie.id != review.conflict.currentRemoteId && it.movie.deletedAt == null } }?.let { id -> item {
                                        if (state.supportsFilmMergePreview) {
                                            OutlinedButton(onClick = { previewMerge(selected.key, id) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Compare films before merging") }
                                            state.filmMergePreviews[selected.key]?.takeIf { it.targetId == id }?.let { comparison ->
                                                val preview = comparison.snapshot.preview
                                                Text("${preview.additions.size} viewings to move · ${preview.reviews.size} need review", style = MaterialTheme.typography.bodySmall)
                                                Text(if (preview.inWatchlist) "The combined film would be on your watchlist." else "Neither film is on your watchlist.", style = MaterialTheme.typography.bodySmall)
                                                if (preview.blockers.isNotEmpty()) Text(preview.blockers.joinToString("\n") { mergeBlockerMessage(it) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                                if (state.supportsAccountFilmMerge && selected.key.startsWith("log:") &&
                                                    preview.blockers.isEmpty() && preview.reviews.isEmpty()) {
                                                    Button(onClick = { mergeFilms(comparison); filmId = null }, enabled = !state.busy,
                                                        modifier = Modifier.fillMaxWidth()) { Text("Merge account films") }
                                                }
                                            }
                                        }
                                        OutlinedButton(onClick = { pendingFilmChoice = id to true; filmChoiceSnapshot = review }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Save as a different account film") }
                                    } }
                                }
                                item {
                                    OutlinedButton(onClick = { saveIdentity(selected.key, null); filmId = null }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Save choice to create a separate film") }
                                    Text("A separate film can only be created if its identifiers do not match another account film.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            filmId?.takeIf { id -> review.options.any { it.movie.id == id && it.selectable } }?.let { id -> item {
                                Button(onClick = { pendingFilmChoice = id to false; filmChoiceSnapshot = review }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Save film choice") }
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
                    selected.sharedPair?.let { shared ->
                        item { Text("This device", style = MaterialTheme.typography.titleSmall) }
                        if (shared.entries.isEmpty()) item { Text("No local viewings remain.") }
                        if (shared.deletedLocally.isNotEmpty()) item { Text("This device has an unsynced deletion.") }
                        items(shared.entries) { entry -> ViewingVersionCard("Local viewing", entry) }
                        item { Text("Account decision", style = MaterialTheme.typography.titleSmall) }
                        items(shared.account) { entry -> ViewingVersionCard("Account viewing", entry) }
                        if (!shared.canApply) item { Text("An upload or film change still needs to finish before you can apply the decision.") }
                        if (shared.canApply) items(listOf(false) + if (shared.canKeepLocalChanges) listOf(true) else emptyList()) { keepCopies ->
                            val decision = if (keepCopies) "copies" else "account"
                            OutlinedCard(onClick = { propose(decision) }, modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(if (choice == decision && confirmationReview == selected) 2.dp else 1.dp,
                                    if (choice == decision && confirmationReview == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
                                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = choice == decision && confirmationReview == selected, onClick = null)
                                    val label = when {
                                        !keepCopies -> "Apply the account decision"
                                        shared.deletedLocally.isNotEmpty() -> "Keep local changes"
                                        else -> "Save local edits as separate entries"
                                    }
                                    Text(label)
                                }
                            }
                        }
                    }
                    if (selected.key.startsWith("pair:")) {
                        item {
                            OutlinedButton(onClick = { pairChoice = null; pairSnapshot = null; inspectPair(selected.key) }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) { Text("Refresh account viewings") }
                        }
                        state.refreshedPairs[selected.key]?.let { pair ->
                            val selectable = !pair.obsolete && pair.source != null && pair.target != null && pair.source.movie == pair.target.movie
                            item { Text("Current account viewings", style = MaterialTheme.typography.titleSmall) }
                            item { ViewingVersionCard("First viewing", pair.source?.log, selectable = selectable,
                                selected = pairChoice == "source" && pairSnapshot == pair, onSelect = { pairChoice = "source"; pairSnapshot = pair }) }
                            item { ViewingVersionCard("Second viewing", pair.target?.log, selectable = selectable,
                                selected = pairChoice == "target" && pairSnapshot == pair, onSelect = { pairChoice = "target"; pairSnapshot = pair }) }
                            if (selectable && pair.source != null && pair.target != null) {
                                items(listOf("both" to "Keep both viewings") + if (com.martonegyed.data.local.account.canCombineViewingPair(pair.source.log, pair.target.log)) listOf("combine" to "Combine their details") else emptyList()) { (value, label) ->
                                    OutlinedCard(onClick = { pairChoice = value; pairSnapshot = pair }, modifier = Modifier.fillMaxWidth(),
                                        border = BorderStroke(if (pairChoice == value && pairSnapshot == pair) 2.dp else 1.dp,
                                            if (pairChoice == value && pairSnapshot == pair) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
                                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(selected = pairChoice == value && pairSnapshot == pair, onClick = null)
                                            Text(label)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (selected.sharedPair == null && !selected.key.startsWith("pair:")) item {
                        val localDecision = if (selected.localDeleted) "delete" else "local"
                        ViewingVersionCard("On this device", local, selected.localDeleted,
                            selectable = ready && !selected.queued && (local != null || selected.localDeleted),
                            selected = choice == localDecision && confirmationReview == selected,
                            onSelect = { propose(localDecision) })
                    }
                    if (selected.sharedPair == null && !selected.key.startsWith("pair:")) item {
                        ViewingVersionCard(if (selected.incoming?.deletedAt != null) "Deleted on another device" else "From your account",
                            selected.incoming, selectable = ready && !selected.queued && selected.incoming != null,
                            selected = choice == "incoming" && confirmationReview == selected, onSelect = { propose("incoming") })
                    }
                    if (ready && !selected.queued && local != null && selected.incoming?.deletedAt == null) item {
                        val ratingOnly = selected.incoming?.let { it.watchedDate == null && it.source.uppercase() in setOf("RATINGS", "MANUAL_RATING") } == true
                        OutlinedCard(onClick = { propose("both") }, modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(if (choice == "both" && confirmationReview == selected) 2.dp else 1.dp,
                                if (choice == "both" && confirmationReview == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = choice == "both" && confirmationReview == selected, onClick = null)
                                Text(if (ratingOnly) "Keep both ratings" else "Keep both viewings", style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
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
                    else if (!ready && !selected.canFindSharedVersion && selected.filmIdentityChoice == null && selected.sharedPair == null && !selected.key.startsWith("pair:")) item {
                        Text("This entry needs additional review support. It will stay pending; no data has been discarded.")
                    } else if (ready) {
                        item { Text("Your choice will sync to your other devices.", style = MaterialTheme.typography.bodySmall) }
                    }
                    if (selected.canFindSharedVersion) item {
                        OutlinedButton(onClick = { inspectBaseline(selected.key) }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Find shared version") }
                        if (!selected.unavailableMutation) OutlinedButton(onClick = retryBaseline, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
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
                    if (selected.key in state.missingLookupKeys && selected.canStopMissingDeletion) item {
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
        confirmButton = {
            val candidate = selected?.candidates?.firstOrNull { it.id == candidateId }
            val local = selected?.local ?: candidate
            val ready = selected != null && !selected.queued && selected.deletedFilm == null &&
                (selected.canResolve || candidate != null && selected.incoming?.deletedAt == null)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                selected?.sharedPair?.let { shared ->
                    Button(onClick = { applySharedPair(selected.key, shared, choice == "copies") },
                        enabled = !state.busy && shared.canApply && confirmationReview == selected &&
                            choice in setOf("copies", "account"), modifier = Modifier.fillMaxWidth()) { Text("Use selected choice") }
                }
                if (selected?.key?.startsWith("pair:") == true) {
                    val pair = state.refreshedPairs[selected.key]
                    if (pair?.obsolete == true) {
                        Button(onClick = { closeObsoletePair(selected.key) }, enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth()) { Text("Close previous decision") }
                    } else Button(onClick = { pairChoice?.let { savePair(selected.key, it) } },
                        enabled = pairChoice != null && pairSnapshot != null && pairSnapshot == pair && !state.busy,
                        modifier = Modifier.fillMaxWidth()) { Text("Use selected choice") }
                }
                if (ready && selected != null) {
                    if (choice != null && confirmationReview != selected) {
                        Text("This entry changed. Review and select a version again.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    val decisionLabel = when (choice) {
                        "local" -> if (selected.incoming?.deletedAt != null) "Restore edited viewing" else "Use this device's version"
                        "delete" -> "Keep deletion"
                        "incoming" -> if (selected.incoming?.deletedAt != null) "Keep it deleted" else "Use account version"
                        "both" -> "Keep both"
                        else -> "Use selected version"
                    }
                    Button(onClick = {
                        val decision = choice
                        if (decision != null && confirmationReview == selected) {
                            resolve(selected.key, decision, candidate?.id)
                            choice = null
                            selectedKey = null
                        }
                    }, enabled = choice != null && confirmationReview == selected && !state.busy, modifier = Modifier.fillMaxWidth()) {
                        Text(decisionLabel)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (selected != null && entryKey == null) TextButton(onClick = { selectedKey = null; choice = null }) { Text("Back") }
                    TextButton(onClick = close) { Text(if (selected != null) "Decide later" else "Close") }
                }
            }
        })

    val pending = pendingFilmChoice
    if (pending != null && selected != null) {
        val review = state.outgoingFilmReviews[selected.key]
        val option = review?.options?.firstOrNull { it.movie.id == pending.first }
        val changed = review == null || review != filmChoiceSnapshot || option == null
        val uncertain = option?.evidence?.assessment != FilmIdentityAssessment.SAME_FILM
        AlertDialog(onDismissRequest = { pendingFilmChoice = null },
            title = { Text("Confirm film choice") },
            text = { Text(when {
                changed -> "The film information changed. Search again before choosing."
                uncertain -> "The identifiers do not establish a clear match. Confirm only if you recognize this as the intended film. The entry remains protected while it is reviewed and synced."
                else -> "Use this account film? The app will check its current version before syncing."
            }) },
            confirmButton = { TextButton(onClick = {
                if (pending.second) saveIdentity(selected.key, pending.first) else chooseOutgoing(selected.key, pending.first)
                filmId = null; pendingFilmChoice = null
            }, enabled = !changed && !state.busy) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { pendingFilmChoice = null }) { Text("Cancel") } })
    }
}

internal fun viewingReviewSummary(review: ViewingReviewItem): String = when {
    review.queued || review.selectedUploadQueued || review.filmIdentityChoice?.queued == true -> "Decision waiting to sync"
    review.incoming?.deletedAt != null && review.local != null -> "Edited here · deleted on another device"
    review.localDeleted -> "Deleted here · account version changed"
    review.deletedFilm != null -> "Film deleted from your account"
    review.canInspectOutgoing || review.filmCandidates.isNotEmpty() -> "Film match needs review"
    else -> review.reason.removePrefix("${review.title}: ").replaceFirstChar { it.uppercase() }
}

@Composable
internal fun ViewingReviewPoster(posterPath: String?, modifier: Modifier) {
    Surface(modifier.clip(RoundedCornerShape(8.dp)), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        if (posterPath.isNullOrBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            AsyncImage(model = "https://image.tmdb.org/t/p/w185$posterPath", contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private fun mergeBlockerMessage(blocker: FilmMergeBlocker): String = when (blocker) {
    FilmMergeBlocker.IDENTITY_UNVERIFIED -> "The films could not be verified as the same film."
    FilmMergeBlocker.INCOMPLETE_SNAPSHOT -> "There are too many viewings to compare safely."
    FilmMergeBlocker.DELETED_FILM -> "One of the account films was deleted."
    FilmMergeBlocker.DELETED_VIEWINGS -> "Deleted viewings need additional checking."
    FilmMergeBlocker.WATCHLIST_DATE_CONFLICT -> "The watchlist dates differ."
    FilmMergeBlocker.DUPLICATE_LOG_ID -> "A viewing identity is duplicated."
    FilmMergeBlocker.MULTIPLE_MATCHES -> "Some viewings have multiple possible matches."
    FilmMergeBlocker.WATCHED_STATUS_UNAVAILABLE -> "Watched status could not be checked."
    FilmMergeBlocker.PENDING_WORK_UNCHECKED -> "Pending work could not be checked."
    FilmMergeBlocker.PENDING_WORK -> "Other sync or backup work is pending on this device."
}

@Composable
private fun FilmIdentityPreview(label: String, details: FilmIdentityDetails?, fallbackTitle: String, fallbackYear: Int?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Surface(modifier = Modifier.width(48.dp).height(72.dp), shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant) {
            val poster = details?.posterPath?.takeIf { it.startsWith("/") }
            if (poster != null) AsyncImage(model = "https://image.tmdb.org/t/p/w200$poster", contentDescription = null,
                modifier = Modifier.fillMaxSize().clipToBounds(), contentScale = ContentScale.Crop)
            else Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(details?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle, style = MaterialTheme.typography.titleSmall)
            (details?.year ?: fallbackYear)?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall) }
            details?.directors?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun ViewingVersionCard(label: String, log: RemoteViewing?, localDeleted: Boolean = false,
                               selectable: Boolean = false, selected: Boolean = false, onSelect: () -> Unit = {}) {
    OutlinedCard(onClick = onSelect, enabled = selectable, modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(if (selected) 2.dp else 1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
            if (selectable) RadioButton(selected = selected, onClick = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            if (localDeleted) Text("Deleted on this device", style = MaterialTheme.typography.bodySmall)
            else if (log == null) Text("No entry available", style = MaterialTheme.typography.bodySmall)
            else {
                if (log.deletedAt != null) Text("Details before deletion", style = MaterialTheme.typography.bodySmall)
                val date = if (log.watchedDate == null && log.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")) "Rating only" else log.watchedDate ?: "Viewing date unknown"
                Text(listOf(date, log.rating?.let { "$it stars" } ?: "Unrated").joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                log.ratedDate?.takeIf { it != log.watchedDate }?.let { Text("Rated $it", style = MaterialTheme.typography.bodySmall) }
                if (log.rewatch) Text("Rewatch", style = MaterialTheme.typography.bodySmall)
                if (!log.review.isNullOrBlank()) Text(log.review, style = MaterialTheme.typography.bodySmall)
            }
            }
        }
    }
}
