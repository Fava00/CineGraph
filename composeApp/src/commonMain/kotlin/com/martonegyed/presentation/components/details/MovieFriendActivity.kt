package com.martonegyed.presentation.components.details

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.repository.FriendMovieActivity
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.account.ProfileAvatar
import com.martonegyed.presentation.account.SyncFailureKind
import com.martonegyed.presentation.account.classifySyncFailure
import com.martonegyed.presentation.screens.people.peopleNetworkAvailable
import com.martonegyed.presentation.screens.people.peopleRefreshInterval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun rememberMovieFriendActivity(tmdbId: Int?, visible: Boolean): List<FriendMovieActivity> {
    val owner = koinInject<LibraryOwner>()
    if (tmdbId == null || tmdbId <= 0 || !visible || owner !is LibraryOwner.Account) return emptyList()
    val account = koinInject<AccountFlow>().state.collectAsState().value
    if (account.owner != owner || account.profileDeferred || account.profileSessionRequired || !peopleNetworkAvailable()) {
        return emptyList()
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val repository = koinInject<PeopleRepository>()
    var activity by remember(owner, tmdbId, repository) { mutableStateOf(emptyList<FriendMovieActivity>()) }
    LaunchedEffect(lifecycle, repository, owner, tmdbId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (true) {
                    try {
                        val latest = repository.friendMovieActivity(tmdbId)
                        coroutineContext.ensureActive()
                        activity = latest
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        coroutineContext.ensureActive()
                        activity = emptyList()
                        if (classifySyncFailure(failure).kind == SyncFailureKind.COMPATIBILITY) break
                    }
                    delay(peopleRefreshInterval.milliseconds)
                }
            } finally {
                activity = emptyList()
            }
        }
    }
    return activity
}

@Composable
internal fun MovieFriendActivitySection(activity: List<FriendMovieActivity>) {
    if (activity.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionTitle("Friends’ activity", paddingHorizontal = 0.dp)
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (friend in activity) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ProfileAvatar(friend.person.avatarId, Modifier.size(36.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(friend.person.username, style = MaterialTheme.typography.titleSmall)
                            val status = when {
                                friend.watched && friend.inWatchlist -> "Watched · On watchlist"
                                friend.watched -> "Watched"
                                friend.inWatchlist -> "On watchlist"
                                else -> "Rated"
                            }
                            Text(
                                status,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        friend.rating?.let { Text("$it / 5", color = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
        }
    }
}
