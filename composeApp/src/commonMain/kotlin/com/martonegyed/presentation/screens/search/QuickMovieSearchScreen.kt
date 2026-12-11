package com.martonegyed.presentation.screens.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.model.MovieSearchResult
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppSearchField
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.screens.details.MovieDetailScreen
import kotlinx.coroutines.launch

internal class QuickMovieSearchScreen : Screen {
    override val key: String = uniqueScreenKey

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val model = koinScreenModel<MovieSearchScreenModel>()
        val state by model.state.collectAsState()
        val recent by model.recentQueries.collectAsState(emptyList())
        val focus = LocalFocusManager.current
        val scope = rememberCoroutineScope()
        val actionSheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var selectedKey by remember { mutableStateOf<String?>(null) }
        var openingViewing by remember { mutableStateOf(false) }
        val selected = state.results.firstOrNull { it.searchIdentity == selectedKey }

        fun changeQuery(query: String) {
            model.setQuery(query)
            model.searchBoth()
        }

        Scaffold(
            topBar = {
                AppTopBar(
                    title = { Text("Add a movie") },
                    navigationIcon = { AppBackButton(navigator) }
                )
            }
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AppSearchField(
                    value = state.query,
                    onValueChange = ::changeQuery,
                    label = "Search movies",
                    supportingText = if (state.query.trim().length == 1) {
                        { Text("Enter at least two characters") }
                    } else null,
                    onSubmit = {
                        model.recordCurrentQuery()
                        if (state.query.trim().length >= 2) model.searchBoth(immediateRemote = true)
                        focus.clearFocus()
                    },
                    modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                )
                if (state.isSearching) {
                    LinearProgressIndicator(Modifier.widthIn(max = 648.dp).fillMaxWidth().padding(horizontal = 16.dp))
                }
                LazyColumn(
                    modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.notice?.let { notice ->
                        item { Text(notice, color = MaterialTheme.colorScheme.primary) }
                    }
                    if (state.query.isBlank() && recent.isNotEmpty()) {
                        item { Text("Recent searches", style = MaterialTheme.typography.titleSmall) }
                        items(recent, key = { "recent:$it" }) { query ->
                            ListItem(
                                headlineContent = { Text(query) },
                                leadingContent = { Icon(Icons.Default.History, contentDescription = null) },
                                modifier = Modifier.clickable {
                                    changeQuery(query)
                                    model.recordCurrentQuery()
                                    focus.clearFocus()
                                }
                            )
                        }
                    }
                    items(state.results, key = { it.searchIdentity }) { movie ->
                        SearchResultCard(
                            movie = movie,
                            saving = false,
                            saveEnabled = state.savingMovieKey == null,
                            showWatchlist = false,
                            compact = true,
                            onOpen = {
                                focus.clearFocus()
                                model.recordCurrentQuery()
                                model.clearActionError()
                                selectedKey = movie.searchIdentity
                            }
                        )
                    }
                    state.error?.let { error ->
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = model::searchBoth, enabled = !state.isSearching) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                    if (state.hasSearched && state.results.isEmpty() && state.error == null) {
                        item { Text("No movies found", style = MaterialTheme.typography.titleMedium) }
                    }
                }
            }
        }

        if (selected != null) {
            QuickMovieActions(
                movie = selected,
                sheet = actionSheet,
                busy = state.savingMovieKey != null || openingViewing,
                error = state.actionError,
                onDismiss = { if (state.savingMovieKey == null && !openingViewing) selectedKey = null },
                onLog = {
                    model.prepareViewing(selected) { id ->
                        openingViewing = true
                        scope.launch {
                            try {
                                actionSheet.hide()
                                selectedKey = null
                                if (navigator.lastItem === this@QuickMovieSearchScreen) {
                                    navigator.push(MovieDetailScreen(selected.toMovie().copy(id = id.toInt()), openViewingLog = true))
                                }
                            } finally {
                                openingViewing = false
                            }
                        }
                    }
                },
                onWatchlist = { model.addToWatchlist(selected) { selectedKey = null } }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickMovieActions(
    movie: MovieSearchResult,
    sheet: SheetState,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onLog: () -> Unit,
    onWatchlist: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, sheetGesturesEnabled = !busy) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(movie.title, style = MaterialTheme.typography.titleLarge)
            val details = listOfNotNull(
                movie.year?.takeIf { it > 0 }?.toString(),
                "Watched".takeIf { movie.isWatched },
                "On watchlist".takeIf { movie.inWatchlist }
            )
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = onLog, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Log viewing")
            }
            if (!movie.inWatchlist) {
                OutlinedButton(onClick = onWatchlist, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Add to watchlist")
                }
            }
        }
    }
}
