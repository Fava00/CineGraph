package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import com.martonegyed.core.util.roundToDecimals
import com.martonegyed.domain.model.ComparedFilm
import com.martonegyed.domain.model.FriendFilmComparison
import com.martonegyed.domain.model.compareWatchedFilms
import com.martonegyed.domain.repository.FriendCollection
import com.martonegyed.domain.repository.FriendMovie
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.MovieCollectionRepository
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.SyncFailureKind
import com.martonegyed.presentation.account.classifySyncFailure
import com.martonegyed.presentation.components.common.AppSearchField
import com.martonegyed.presentation.screens.details.MovieDetailScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

internal data class FriendComparisonScreen(val ownerId: String, val username: String) : Screen {
    @Composable
    override fun Content() = PeopleLayout("Compare films") {
        val navigator = LocalNavigator.currentOrThrow
        FriendComparisonContent(ownerId, username, visible = navigator.lastItem === this@FriendComparisonScreen)
    }
}

private enum class ComparisonSort(val label: String) {
    TITLE("Title A–Z"), DIFFERENCE("Biggest rating difference"), YOUR_RATING("Your rating"), FRIEND_RATING("Friend’s rating")
}

@Composable
internal fun ColumnScope.FriendComparisonContent(ownerId: String, username: String, visible: Boolean) {
    val navigator = LocalNavigator.currentOrThrow
    val people = koinInject<PeopleRepository>()
    val library = koinInject<MovieCollectionRepository>()
    val online = peopleNetworkAvailable()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active = visible && online && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val controls = rememberSaveableStateHolder()
    val watched by remember(library) { library.observeWatchedMovies() }.collectAsState(initial = null)
    var refresh by remember(ownerId) { mutableIntStateOf(0) }
    var friendFilms by remember(people, ownerId, active, refresh) { mutableStateOf<List<FriendMovie>?>(null) }
    var error by remember(people, ownerId, active, refresh) { mutableStateOf<String?>(null) }

    LaunchedEffect(people, ownerId, active, refresh) {
        if (!active) return@LaunchedEffect
        try {
            val films = people.loadWatchedForComparison(ownerId)
            while (true) {
                val friendship = people.connection(ownerId)
                coroutineContext.ensureActive()
                if (friendship?.state != FriendshipState.FRIENDS) {
                    friendFilms = null
                    error = "Only current friends can compare films."
                    break
                }
                friendFilms = films
                delay(peopleRefreshInterval.milliseconds)
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            coroutineContext.ensureActive()
            friendFilms = null
            error = if (classifySyncFailure(failure).kind == SyncFailureKind.ACCESS) {
                "Only current friends can compare films."
            } else peopleErrorMessage(failure)
        }
    }

    val localRows = watched
    val friendRows = friendFilms
    val comparison by produceState<FriendFilmComparison?>(null, localRows, friendRows) {
        value = if (localRows != null && friendRows != null) {
            withContext(Dispatchers.Default) { compareWatchedFilms(localRows, friendRows) }
        } else null
    }
    val result = comparison
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("You and @$username", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = { refresh++ }, enabled = active && friendRows != null) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh comparison")
        }
    }
    val problem = error
    when {
        !online -> Text("Reconnect to compare films.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        !active -> Unit
        problem != null -> {
            Text(problem, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { refresh++ }) { Text("Retry") }
        }
        friendRows == null || result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> controls.SaveableStateProvider(ownerId) {
            ComparisonResults(result, ownerId) { movie ->
                navigator.push(MovieDetailScreen(movie.local.toMovie()))
            }
        }
    }
}

private suspend fun PeopleRepository.loadWatchedForComparison(ownerId: String): List<FriendMovie> {
    val movies = mutableListOf<FriendMovie>()
    do {
        val after = movies.lastOrNull()?.movieId
        val page = friendLibrary(ownerId, FriendCollection.WATCHED, after)
        check(page.isEmpty() || page.last().movieId != after)
        movies.addAll(page)
    } while (page.size == friendLibraryPageSize)
    return movies
}

@Composable
private fun ColumnScope.ComparisonResults(
    comparison: FriendFilmComparison,
    ownerId: String,
    onOpen: (ComparedFilm) -> Unit
) {
    if (comparison.films.isEmpty()) {
        Text("No shared watched films found.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    var query by rememberSaveable(ownerId) { mutableStateOf("") }
    var bothRated by rememberSaveable(ownerId) { mutableStateOf(false) }
    var sort by rememberSaveable(ownerId) { mutableStateOf(ComparisonSort.TITLE) }
    var sortMenu by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val films = remember(comparison, query, bothRated, sort) {
        val search = query.trim()
        val matches = comparison.films.filter {
            (!bothRated || it.ratingDifference != null) &&
                (it.local.name.contains(search, ignoreCase = true) || it.friend.title.contains(search, ignoreCase = true))
        }
        when (sort) {
            ComparisonSort.TITLE -> matches
            ComparisonSort.DIFFERENCE -> matches.sortedByDescending { it.ratingDifference }
            ComparisonSort.YOUR_RATING -> matches.sortedByDescending { it.local.userRating }
            ComparisonSort.FRIEND_RATING -> matches.sortedByDescending { it.friend.rating }
        }
    }

    LazyColumn(
        Modifier.fillMaxWidth().weight(1f).imePadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${comparison.films.size} shared watched films", style = MaterialTheme.typography.titleMedium)
                    Text("${comparison.bothRatedCount} rated by both", style = MaterialTheme.typography.bodyMedium)
                    comparison.averageRatingDifference?.let {
                        Text("Average rating difference · ${it.roundToDecimals(2)} stars",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        item {
            AppSearchField(query, { query = it }, "Search shared films", Modifier.fillMaxWidth(), onSubmit = { focus.clearFocus() })
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(bothRated, { bothRated = !bothRated }, label = { Text("Both rated") })
                Box {
                    FilterChip(
                        selected = sort != ComparisonSort.TITLE,
                        onClick = { sortMenu = true },
                        label = { Text(sort.label) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort films") }
                    )
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        ComparisonSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                sort = option
                                sortMenu = false
                            })
                        }
                    }
                }
            }
        }
        if (films.isEmpty()) item {
            Text(
                if (query.isBlank()) "None of your shared films have ratings from both of you." else "No films match your search.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        items(films, key = { it.local.id }) { film ->
            ComparisonFilmCard(film) { onOpen(film) }
        }
    }
}

@Composable
private fun ComparisonFilmCard(film: ComparedFilm, onOpen: () -> Unit) {
    val movie = film.local
    val poster = movie.posterPath?.takeIf { it.isNotBlank() } ?: film.friend.posterPath?.takeIf { it.isNotBlank() }
    val year = movie.year.takeIf { it > 0 } ?: film.friend.year
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(48.dp, 72.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Movie, contentDescription = null, modifier = Modifier.size(20.dp))
                poster?.let {
                    AsyncImage(friendPosterUrl(it), contentDescription = null, modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(movie.name, style = MaterialTheme.typography.titleMedium)
                year?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ComparisonRating("You", movie.userRating)
                    ComparisonRating("Friend", film.friend.rating)
                }
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ComparisonRating(label: String, rating: Double?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(rating?.let { "$it / 5" } ?: "Unrated", style = MaterialTheme.typography.labelMedium)
    }
}
