package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import com.martonegyed.domain.model.Movie
import com.martonegyed.domain.repository.FriendCollection
import com.martonegyed.domain.repository.FriendMovie
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.MovieCardMetadata
import com.martonegyed.domain.repository.MovieDetailsRepository
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.SyncFailureKind
import com.martonegyed.presentation.account.classifySyncFailure
import com.martonegyed.presentation.components.common.LocalOpenGlobalSearch
import com.martonegyed.presentation.components.common.rememberPosterPrefetcher
import com.martonegyed.presentation.screens.details.MovieDetailScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

internal const val friendLibraryPageSize = 30
private const val friendLibraryPrefetchDistance = 5

internal fun friendPosterUrl(path: String): String = "https://image.tmdb.org/t/p/w154$path"

internal data class FriendLibraryScreen(val ownerId: String, val username: String) : Screen {
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() = PeopleLayout(username) {
        val navigator = LocalNavigator.currentOrThrow
        val openSearch = LocalOpenGlobalSearch.current
        val repository = koinInject<PeopleRepository>()
        val catalog = koinInject<MovieDetailsRepository>()
        val posterPrefetcher = rememberPosterPrefetcher()
        val cardMetadata = remember(catalog, ownerId) { mutableStateMapOf<Int, MovieCardMetadata>() }
        var index by rememberSaveable(ownerId) { mutableIntStateOf(0) }
        var retry by remember(ownerId) { mutableIntStateOf(0) }
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val online = peopleNetworkAvailable()
        val active =
            online && lifecycle.isAtLeast(Lifecycle.State.STARTED) && navigator.lastItem === this@FriendLibraryScreen
        val collection = FriendCollection.entries[index]
        val listState = key(ownerId, collection) { rememberLazyListState() }
        var movies by remember(collection, retry) { mutableStateOf(emptyList<FriendMovie>()) }
        var moreAvailable by remember(collection, retry) { mutableStateOf(false) }
        var refresh by remember(collection, retry, active) { mutableStateOf(true) }
        var loading by remember(collection, retry, active) { mutableStateOf(false) }
        var error by remember(collection, retry, active) { mutableStateOf<String?>(null) }
        var accessIssue by remember(ownerId, retry, active) { mutableStateOf<String?>(null) }
        var opening by remember(collection, retry, active) { mutableStateOf<FriendMovie?>(null) }

        LaunchedEffect(repository, ownerId, collection, retry, active, refresh, loading, accessIssue) {
            if (!active || (!refresh && !loading) || accessIssue != null) return@LaunchedEffect
            try {
                val refreshing = refresh
                val loaded = if (refreshing) mutableListOf() else movies.toMutableList()
                val depth = if (refreshing) {
                    maxOf(
                        friendLibraryPageSize, listState.firstVisibleItemIndex +
                                listState.layoutInfo.visibleItemsInfo.size + friendLibraryPrefetchDistance
                    )
                } else loaded.size + 1
                var page: List<FriendMovie>
                do {
                    page = repository.friendLibrary(ownerId, collection, loaded.lastOrNull()?.movieId)
                    loaded.addAll(page)
                } while (page.size == friendLibraryPageSize && loaded.size < depth)
                coroutineContext.ensureActive()
                movies = loaded
                moreAvailable = page.size == friendLibraryPageSize
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                coroutineContext.ensureActive()
                if (refresh) movies = emptyList()
                when (classifySyncFailure(failure).kind) {
                    SyncFailureKind.ACCESS -> accessIssue = "This library is only available to current friends."
                    SyncFailureKind.SESSION -> accessIssue = peopleErrorMessage(failure)
                    else -> error = peopleErrorMessage(failure)
                }
            } finally {
                loading = false
                refresh = false
            }
        }
        LaunchedEffect(listState, retry, active, accessIssue) {
            if (!active || accessIssue != null) return@LaunchedEffect
            snapshotFlow {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                moreAvailable && !refresh && !loading && error == null &&
                        lastVisible >= movies.lastIndex - friendLibraryPrefetchDistance
            }.collect { shouldLoad ->
                if (shouldLoad) loading = true
            }
        }
        LaunchedEffect(listState, catalog, posterPrefetcher, retry, active, accessIssue) {
            if (!active || accessIssue != null) return@LaunchedEffect
            val prefetchScope = this
            val prepared = mutableSetOf<String>()
            snapshotFlow { if (refresh) emptyList() else movies }.collect { loaded ->
                for (movie in loaded) {
                    if (!prepared.add(movie.movieId)) continue
                    prefetchScope.launch {
                        val known = MovieCardMetadata(movie.posterPath, movie.runtimeMinutes)
                        val tmdbId = movie.tmdbId
                        val metadata = if (tmdbId == null) known else cardMetadata[tmdbId] ?: try {
                            catalog.getCardMetadata(tmdbId, known).also { cardMetadata[tmdbId] = it }
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (_: Exception) {
                            known
                        }
                        val poster = metadata.posterPath ?: movie.posterPath
                        val visible = listState.layoutInfo.visibleItemsInfo.any { it.key == movie.movieId }
                        if (poster != null && !visible) posterPrefetcher.prefetch(friendPosterUrl(poster))
                    }
                }
            }
        }
        LaunchedEffect(repository, ownerId, retry, active) {
            if (!active) return@LaunchedEffect
            while (true) {
                delay(peopleRefreshInterval.milliseconds)
                try {
                    val friendship = repository.connection(ownerId)
                    coroutineContext.ensureActive()
                    if (friendship?.state != FriendshipState.FRIENDS) {
                        movies = emptyList()
                        accessIssue = "This library is only available to current friends."
                        break
                    }
                    if (accessIssue != null || (error != null && movies.isEmpty())) {
                        error = null
                        accessIssue = null
                        refresh = true
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    coroutineContext.ensureActive()
                    movies = emptyList()
                    accessIssue = peopleErrorMessage(failure)
                    val kind = classifySyncFailure(failure).kind
                    if (kind == SyncFailureKind.ACCESS || kind == SyncFailureKind.SESSION) break
                }
            }
        }

        PrimaryTabRow(selectedTabIndex = index) {
            FriendCollection.entries.forEachIndexed { tab, item ->
                Tab(selected = index == tab, onClick = { index = tab }, text = { Text(item.label) })
            }
        }
        LaunchedEffect(opening, accessIssue) {
            val movie = opening ?: return@LaunchedEffect
            if (accessIssue != null) {
                opening = null
                return@LaunchedEffect
            }
            val tmdbId = movie.tmdbId ?: try {
                movie.imdbId?.let { catalog.findTmdbIdByImdbId(it) }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                null
            }
            if (navigator.lastItem === this@FriendLibraryScreen) {
                if (tmdbId != null) {
                    val metadata = cardMetadata[tmdbId]
                    navigator.push(
                        MovieDetailScreen(
                            Movie(
                                tmdbId = tmdbId, name = movie.title, year = movie.year ?: 0,
                                posterPath = metadata?.posterPath ?: movie.posterPath,
                                runtimeMinutes = metadata?.runtimeMinutes ?: movie.runtimeMinutes,
                                letterboxdUri = null
                            )
                        )
                    )
                } else {
                    openSearch?.invoke(movie.title)
                }
            }
            opening = null
        }
        val message = accessIssue ?: error?.takeIf { movies.isEmpty() }
        when {
            !online -> Text("Reconnect to view this library.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            !active -> Unit
            message != null -> {
                Text(message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { retry++ }) { Text("Retry") }
            }

            refresh -> LinearProgressIndicator(Modifier.fillMaxWidth())
            movies.isEmpty() -> Text(
                "No synced films in this collection.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(movies, key = { it.movieId }) { movie ->
                    val metadata = movie.tmdbId?.let { cardMetadata[it] }
                    FriendMovieCard(movie, metadata, opening?.movieId == movie.movieId) {
                        if (opening == null) opening = movie
                    }
                }
                if (loading) item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                }
                error?.let { pageError ->
                    item {
                        Text(pageError, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { error = null; loading = true }) { Text("Retry") }
                    }
                }
            }
        }
    }
}

@Composable
private fun FriendMovieCard(movie: FriendMovie, metadata: MovieCardMetadata?, opening: Boolean, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val posterPath = metadata?.posterPath ?: movie.posterPath
    val runtime = metadata?.runtimeMinutes ?: movie.runtimeMinutes
    val subtitle = listOfNotNull(movie.year?.takeIf { it > 0 }?.toString(), runtime?.let { "$it min" })
        .joinToString(" · ")
    Card(onClick = onOpen, enabled = !opening, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(width = 48.dp, height = 72.dp).clip(RoundedCornerShape(6.dp))
                    .background(colors.surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Movie,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                posterPath?.let {
                    AsyncImage(
                        model = friendPosterUrl(it),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    movie.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
                movie.rating?.let {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text("$it / 5", style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    }
                }
            }
            if (opening) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Default.ChevronRight, contentDescription = null, tint = colors.onSurfaceVariant)
        }
    }
}
