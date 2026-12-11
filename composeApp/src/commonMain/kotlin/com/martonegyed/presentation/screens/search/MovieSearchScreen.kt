package com.martonegyed.presentation.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.Navigator
import coil3.compose.AsyncImage
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.model.Movie
import com.martonegyed.domain.model.MovieSearchResult
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.components.common.appTopBarColors
import com.martonegyed.presentation.screens.details.MovieDetailScreen
import com.martonegyed.presentation.screens.people.PeopleProfileScreen
import com.martonegyed.presentation.screens.people.PeopleSearchModel
import com.martonegyed.presentation.screens.people.PeopleSearchResults
import com.martonegyed.presentation.screens.people.peopleRefreshInterval
import kotlinx.coroutines.delay
import org.koin.compose.getKoin
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlobalSearchOverlay(
    anchorKey: String,
    initialQuery: String?,
    visible: Boolean,
    navigator: Navigator,
    onClose: () -> Unit
) {
    val koin = getKoin()
    val account = koinInject<AccountFlow>()
    val owner = koinInject<LibraryOwner>()
    val session by account.state.collectAsState()
    val peopleAvailable = owner is LibraryOwner.Account && session.owner == owner &&
        session.profile?.username != null && !session.profileDeferred && !session.profileSessionRequired

    val movieModel = remember(anchorKey) { koin.get<MovieSearchScreenModel>() }
    DisposableEffect(movieModel) {
        onDispose { movieModel.onDispose() }
    }
    val peopleModel = remember(anchorKey, peopleAvailable) {
        if (peopleAvailable) koin.get<PeopleSearchModel>() else null
    }
    DisposableEffect(peopleModel) {
        onDispose { peopleModel?.onDispose() }
    }

    val movieState by movieModel.state.collectAsState()
    val recent by movieModel.recentQueries.collectAsState(emptyList())
    val peopleState = peopleModel?.state?.collectAsState()?.value

    val uriHandler = LocalUriHandler.current
    val focus = LocalFocusManager.current
    val searchFieldFocus = remember(anchorKey) { FocusRequester() }
    var showingPeople by rememberSaveable(anchorKey) { mutableStateOf(false) }
    var query by rememberSaveable(anchorKey) { mutableStateOf(initialQuery.orEmpty()) }
    var initialized by rememberSaveable(anchorKey) { mutableStateOf(false) }
    var autoFocused by rememberSaveable(anchorKey) { mutableStateOf(false) }

    fun syncMovieSearch(newQuery: String, immediate: Boolean = false) {
        if (movieModel.state.value.query != newQuery || immediate) {
            movieModel.setQuery(newQuery)
            if (newQuery.trim().length >= 2) movieModel.searchBoth(immediateRemote = immediate)
        }
    }

    fun syncPeopleSearch(newQuery: String) {
        val target = peopleModel ?: return
        if (target.state.value.query != newQuery) {
            target.updateQuery(newQuery)
        }
    }

    fun onQueryChange(newQuery: String) {
        query = newQuery
        if (showingPeople) syncPeopleSearch(newQuery)
        else syncMovieSearch(newQuery)
    }

    fun onSelectTab(people: Boolean) {
        showingPeople = people
        if (people) syncPeopleSearch(query)
        else syncMovieSearch(query)
    }

    fun onSubmit() {
        if (showingPeople) {
            val target = peopleModel
            if (target != null && query.isNotBlank() && !target.state.value.searching) {
                focus.clearFocus()
                target.search()
            }
        } else if (query.trim().length >= 2) {
            movieModel.recordCurrentQuery()
            syncMovieSearch(query, immediate = true)
            focus.clearFocus()
        }
    }

    LaunchedEffect(anchorKey) {
        if (initialized) return@LaunchedEffect
        initialized = true
        val seed = initialQuery?.trim().orEmpty()
        if (seed.isNotEmpty()) {
            query = seed
            syncMovieSearch(seed)
        }
    }

    LaunchedEffect(visible) {
        if (visible && !autoFocused && initialQuery == null) {
            autoFocused = true
            searchFieldFocus.requestFocus()
        }
    }

    if (visible && showingPeople && peopleModel != null && peopleState != null) {
        LaunchedEffect(peopleModel, peopleState.query) {
            if (peopleState.query.isNotBlank() && peopleState.matches == null &&
                !peopleState.searching && peopleState.error == null
            ) {
                delay(300)
                peopleModel.search()
            }
        }
        LaunchedEffect(peopleModel) {
            while (true) {
                peopleModel.refreshResults()
                delay(peopleRefreshInterval)
            }
        }
    }

    if (!visible) return

    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.background
    ) {
        Column(
            Modifier.fillMaxSize().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            TopAppBar(
                colors = appTopBarColors(),
                navigationIcon = {
                    IconButton(onClick = {
                        focus.clearFocus()
                        onClose()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    BasicTextField(
                        value = query,
                        onValueChange = ::onQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = if (showingPeople) {
                            KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Search
                            )
                        } else {
                            KeyboardOptions(imeAction = ImeAction.Search)
                        },
                        keyboardActions = KeyboardActions(
                            onSearch = { onSubmit() },
                            onDone = { onSubmit() }
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFieldFocus),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (query.isEmpty()) {
                                    Text(
                                        text = if (showingPeople) "Find people by username" else "Search movies",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                },
                actions = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                }
            )
            SecondaryTabRow(
                selectedTabIndex = if (showingPeople) 1 else 0
            ) {
                Tab(
                    selected = !showingPeople,
                    onClick = { onSelectTab(false) },
                    text = { Text("Movies") }
                )
                Tab(
                    selected = showingPeople,
                    onClick = { onSelectTab(true) },
                    text = { Text("People") }
                )
            }
            if (showingPeople) {
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (peopleAvailable && peopleState != null) {
                        if (query.isBlank()) {
                            Text("Search people by username.", color = colors.onSurfaceVariant)
                        } else {
                            PeopleSearchResults(peopleState) { ownerId ->
                                focus.clearFocus()
                                navigator.push(PeopleProfileScreen(ownerId))
                            }
                        }
                    } else {
                        Text("Sign in with a completed profile to find people by username.")
                        if (account.configured) {
                            TextButton(onClick = {
                                if (session.profileSessionRequired) account.signInAgain() else account.show()
                            }) { Text("Open account") }
                        }
                    }
                }
            } else {
                Column(
                    Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f)
                ) {
                    if (query.trim().length == 1) {
                        Text(
                            "Enter at least two characters",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    if (movieState.isSearching) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    (movieState.actionError ?: movieState.error)?.let { message ->
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(message, Modifier.weight(1f), color = colors.error)
                            if (movieState.error != null) {
                                TextButton(
                                    onClick = { syncMovieSearch(query, immediate = true) },
                                    enabled = !movieState.isSearching
                                ) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                    movieState.notice?.let { notice ->
                        Text(
                            notice,
                            color = colors.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                    when {
                        movieState.isSearching && movieState.results.isEmpty() -> Unit
                        movieState.hasSearched && !movieState.isSearching &&
                            movieState.results.isEmpty() && movieState.error == null -> Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("No movies found", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { uriHandler.openUri("https://www.themoviedb.org/search") }) {
                                Text("Open TMDb website")
                            }
                        }
                        query.isBlank() && recent.isNotEmpty() -> LazyColumn(
                            Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            item { Text("Recent searches", style = MaterialTheme.typography.titleSmall) }
                            items(recent, key = { it }) { recentQuery ->
                                ListItem(
                                    headlineContent = { Text(recentQuery) },
                                    leadingContent = { Icon(Icons.Default.History, contentDescription = null) },
                                    modifier = Modifier.clickable {
                                        query = recentQuery
                                        syncMovieSearch(recentQuery, immediate = true)
                                        movieModel.recordCurrentQuery()
                                        focus.clearFocus()
                                    }
                                )
                            }
                        }
                        query.isBlank() -> Text(
                            "Search your library and TMDb for movies.",
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                        else -> LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(movieState.results, key = { it.searchIdentity }) { result ->
                                SearchResultCard(
                                    movie = result,
                                    saving = movieState.savingMovieKey == result.key,
                                    saveEnabled = movieState.savingMovieKey == null,
                                    showWatchlist = true,
                                    onOpen = {
                                        movieModel.recordCurrentQuery()
                                        focus.clearFocus()
                                        navigator.push(MovieDetailScreen(result.toMovie()))
                                    },
                                    onWatchlist = {
                                        movieModel.recordCurrentQuery()
                                        movieModel.addToWatchlist(result)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun MovieSearchResult.toMovie() = Movie(
    id = localId?.toInt() ?: 0,
    tmdbId = tmdbId?.takeIf { it > 0 },
    name = title,
    year = year ?: 0,
    posterPath = posterPath,
    overview = overview,
    inWatchlist = inWatchlist,
    letterboxdUri = null
)

@Composable
internal fun SearchResultCard(
    movie: MovieSearchResult,
    saving: Boolean,
    saveEnabled: Boolean,
    showWatchlist: Boolean,
    onOpen: () -> Unit,
    onWatchlist: () -> Unit = {},
    compact: Boolean = false
) {
    val posterSize = if (compact) Modifier.size(width = 44.dp, height = 66.dp)
        else Modifier.size(width = 72.dp, height = 108.dp)
    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = saveEnabled, onClick = onOpen).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (movie.posterPath != null) {
                AsyncImage(
                    model = "https://image.tmdb.org/t/p/w154${movie.posterPath}",
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = posterSize
                )
            } else {
                Box(posterSize, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Movie, contentDescription = null)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    movie.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    movie.year?.takeIf { it > 0 }?.toString() ?: "Year unknown",
                    style = MaterialTheme.typography.bodySmall
                )
                val status = buildList {
                    if (movie.isWatched) add("Watched")
                    if (movie.inWatchlist) add("On watchlist")
                    if (movie.isInLibrary && !movie.isWatched && !movie.inWatchlist) add("In library")
                }
                if (status.isNotEmpty()) {
                    Text(
                        status.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                movie.overview?.takeIf { !compact && it.isNotBlank() }?.let {
                    Text(
                        it,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (!showWatchlist && saving) {
                    CircularProgressIndicator(Modifier.size(20.dp))
                }
                if (showWatchlist && (movie.localId != null || movie.tmdbId?.let { it > 0 } == true) && !movie.inWatchlist) {
                    TextButton(onClick = onWatchlist, enabled = saveEnabled) {
                        Text(if (saving) "Adding..." else "Add to watchlist")
                    }
                }
            }
        }
    }
}
