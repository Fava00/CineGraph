package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.account.LocalFilmMergeReviewDialog
import com.martonegyed.presentation.account.ViewingSyncReview
import com.martonegyed.presentation.account.ViewingReviewPoster
import com.martonegyed.presentation.account.WatchlistSyncReview
import com.martonegyed.presentation.account.filmMergeReviewSummary
import com.martonegyed.presentation.account.viewingReviewSummary
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppTopBar
import org.koin.compose.koinInject

private enum class ReviewSection(val title: String) {
    VIEWING("Viewing history"), WATCHLIST("Watchlist"), FILM("Film merges")
}

@Composable
internal fun PendingReviews(account: AccountFlow, modifier: Modifier = Modifier) {
    val navigator = LocalNavigator.currentOrThrow
    val accountState by account.state.collectAsState()
    val worker by account.watchlistSync.collectAsState()
    val watchlist = worker?.state?.collectAsState()?.value?.conflicts.orEmpty()
    val viewingWorker = worker?.viewings
    val viewingState = viewingWorker?.state?.collectAsState()?.value
    val viewings = viewingState?.reviews.orEmpty()
    val ratingDeletions = viewings.count { it.canCheckImportedRatingDeletion }
    val films = viewingState?.localMergeReviews.orEmpty()

    LazyColumn(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        viewingState?.message?.let { message ->
            item(key = "viewing-message") { Text(message, style = MaterialTheme.typography.bodyMedium) }
        }
        if (ratingDeletions > 0 && viewingWorker != null) {
            item(key = "check-rating-deletions") {
                OutlinedButton(onClick = viewingWorker::checkImportedRatingDeletions,
                    enabled = viewingState?.busy == false, modifier = Modifier.fillMaxWidth()) {
                    Text("Check $ratingDeletions imported rating deletions")
                }
            }
        }
        if (accountState.pendingGuestIdentity) {
            item(key = "guest") {
                ReviewRow("Guest library", "Choose how to match Guest films",
                    enabled = !accountState.busy, onClick = account::reviewPendingGuestIdentities)
            }
        }
        if (viewings.isNotEmpty()) {
            item(key = "viewing-heading") { ReviewHeading(ReviewSection.VIEWING, viewings.size) }
            items(viewings, key = { "viewing:${it.key}" }) { review ->
                val title = review.releaseYear?.takeIf { it > 0 }?.let { "${review.title} ($it)" } ?: review.title
                ReviewRow(title, viewingReviewSummary(review), posterPath = review.posterPath) {
                    navigator.push(PendingReviewDetail(ReviewSection.VIEWING, review.key))
                }
            }
        }
        if (watchlist.isNotEmpty()) {
            item(key = "watchlist-heading") { ReviewHeading(ReviewSection.WATCHLIST, watchlist.size) }
            items(watchlist, key = { "watchlist:${it.key}" }) { review ->
                val summary = when {
                    review.needsFilmChoice -> "Film match needs review"
                    review.pendingUpload -> "Watchlist change waiting to sync"
                    else -> "Watchlist versions differ"
                }
                ReviewRow(review.title, summary) {
                    navigator.push(PendingReviewDetail(ReviewSection.WATCHLIST, review.key))
                }
            }
        }
        if (films.isNotEmpty()) {
            item(key = "film-heading") { ReviewHeading(ReviewSection.FILM, films.size) }
            items(films, key = { "film:${it.operationId}" }) { review ->
                ReviewRow(review.title, filmMergeReviewSummary(review)) {
                    navigator.push(PendingReviewDetail(ReviewSection.FILM, review.operationId))
                }
            }
        }
        if (watchlist.isEmpty() && viewings.isEmpty() && films.isEmpty() && !accountState.pendingGuestIdentity) {
            item { Text("You’re all caught up.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ReviewHeading(section: ReviewSection, count: Int) {
    Text("${section.title} · $count", modifier = Modifier.padding(vertical = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ReviewRow(title: String, subtitle: String, enabled: Boolean = true, posterPath: String? = null, onClick: () -> Unit) {
    Card(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            posterPath?.let { ViewingReviewPoster(it, Modifier.size(width = 36.dp, height = 54.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

private data class PendingReviewDetail(private val section: ReviewSection, private val entryKey: String) : Screen {
    override val key: String = uniqueScreenKey

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val account = koinInject<AccountFlow>()
        val worker by account.watchlistSync.collectAsState()
        val viewingWorker = worker?.viewings
        val close: () -> Unit = { if (navigator.lastItem === this) navigator.pop() }
        Scaffold(topBar = {
            AppTopBar(title = { Text(section.title) }, navigationIcon = { AppBackButton(navigator) })
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 12.dp)) {
                when (section) {
                    ReviewSection.VIEWING -> viewingWorker?.let { ViewingSyncReview(it, entryKey, close) }
                    ReviewSection.WATCHLIST -> worker?.let { WatchlistSyncReview(it, entryKey, close) }
                    ReviewSection.FILM -> viewingWorker?.let {
                        val state by it.state.collectAsState()
                        LocalFilmMergeReviewDialog(state.localMergeReviews, state.busy, state.supportsViewingPairChoice,
                            it::saveLocalFilmMergeReview, entryId = entryKey, close = close)
                    }
                }
            }
        }
    }
}
