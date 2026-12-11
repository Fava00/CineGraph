package com.martonegyed.presentation.screens.movies

import com.martonegyed.domain.model.MovieListType
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.core.util.toListDisplayModel
import com.martonegyed.core.ui.adaptive.AdaptiveLayout
import com.martonegyed.domain.model.MovieCollectionRow
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.components.common.AppSectionTabs
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppSearchField
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.components.common.LocalOpenGlobalSearch
import com.martonegyed.presentation.components.common.LocalMyMoviesGrid
import com.martonegyed.presentation.screens.import.ImportScreen
import com.martonegyed.presentation.components.common.CollectionEntityType
import com.martonegyed.presentation.components.common.cards.MovieCard
import com.martonegyed.presentation.components.common.MovieListItem
import com.martonegyed.presentation.components.common.collectionPosterUrl
import com.martonegyed.presentation.components.common.rememberPosterPrefetcher
import com.martonegyed.presentation.screens.details.MovieDetailScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.floor

private const val collectionPosterLookAhead = 16
private const val collectionPosterLookBehind = 6

data class MovieCollectionScreen(
    val type: CollectionType = CollectionType.LIBRARY,
    val entityType: CollectionEntityType? = null,
    val entityName: String? = null,
    val range: StatRange? = null,
    val year: Int? = null,
    val month: Int? = null,
    val decadeStart: Int? = null,
    val rating: Double? = null,
    val firstName: String? = null,
    val secondName: String? = null,
    val firstJob: String? = null,
    val secondJob: String? = null,
    val customListId: Long? = null,
    val customListName: String? = null,
    val customListDescription: String = "",
    val customListRanked: Boolean = false
) : Screen {
    override val key: String = uniqueScreenKey

    @Composable
    override fun Content() = CollectionContent()

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    internal fun CollectionContent(
        embedded: Boolean = false,
        onEditList: (() -> Unit)? = null,
        suppliedModel: MovieCollectionScreenModel? = null
    ) {
        val colors = MaterialTheme.colorScheme
        val isCustomList = type == CollectionType.CUSTOM_LIST
        val usesCollectionSearch = isCustomList || type == CollectionType.LIBRARY || type == CollectionType.WATCHLIST
        val screenModel = suppliedModel ?: koinScreenModel<MovieCollectionScreenModel>()
        val isLoading by screenModel.isLoading.collectAsState()
        val navigator = LocalNavigator.currentOrThrow
        val displayedMovies by screenModel.displayedMovies.collectAsState()
        val isCollectionEmpty by screenModel.isCollectionEmpty.collectAsState()
        val openSearch = LocalOpenGlobalSearch.current
        val sharedGrid = LocalMyMoviesGrid.current.takeIf {
            type == CollectionType.LIBRARY || type == CollectionType.WATCHLIST || type == CollectionType.CUSTOM_LIST
        }
        val isGrid = sharedGrid?.value ?: screenModel.isGrid.collectAsState().value
        val searchQuery by screenModel.searchQuery.collectAsState()
        val sort by screenModel.sort.collectAsState()
        val filters by screenModel.filters.collectAsState()
        val currentListType by screenModel.currentListType.collectAsState()


        LaunchedEffect(
            type, entityType, entityName, range, year, month,
            decadeStart, rating, firstName, secondName, firstJob, secondJob, customListId, customListRanked
        ) {
            when (type) {
                CollectionType.CUSTOM_LIST if customListId != null -> screenModel.initCustomList(customListId, customListRanked)
                CollectionType.BY_ENTITY if entityType != null &&
                        entityName != null &&
                        range != null -> {
                    screenModel.initCollectionForEntity(
                        entityType = entityType,
                        entityName = entityName,
                        range = range,
                        year = year,
                        month = month
                    )
                }

                CollectionType.BY_DECADE if decadeStart != null -> {
                    screenModel.initCollectionForDecade(
                        decadeStart = decadeStart,
                        range = range ?: StatRange.ALL_TIME,
                        year = year,
                        month = month
                    )
                }

                CollectionType.BY_RATING if rating != null -> {
                    screenModel.initCollectionForRating(
                        rating = rating,
                        range = range ?: StatRange.ALL_TIME,
                        year = year,
                        month = month
                    )
                }

                CollectionType.BY_DUO if firstName != null &&
                        secondName != null -> {
                    screenModel.initCollectionForDuo(
                        firstName = firstName,
                        secondName = secondName,
                        firstJob = firstJob,
                        secondJob = secondJob,
                        range = range ?: StatRange.ALL_TIME,
                        year = year,
                        month = month
                    )
                }

                else -> screenModel.initCollection(type)
            }
        }

        var showControlsSheet by remember { mutableStateOf(false) }
        var collectionSearchOpen by rememberSaveable(type, customListId) { mutableStateOf(false) }
        val collectionSearchFocus = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        var movieCountBottom by remember { mutableStateOf<Float?>(null) }


        fun rangeLabel(range: StatRange?, year: Int?, month: Int?): String {
            val monthNames = listOf(
                "January", "February", "March", "April", "May", "June",
                "July", "August", "September", "October", "November", "December"
            )
            return when (range) {
                StatRange.YEAR -> "${year ?: "Year"}."
                StatRange.MONTH -> {
                    val y = year ?: "Year"
                    val m = month?.takeIf { it in 1..12 }?.let { monthNames[it - 1] } ?: "Month"
                    "$y. $m"
                }

                else -> "All time"
            }
        }

        val titlePrefix = when (type) {
            CollectionType.BY_ENTITY
                if entityName != null ->
                entityName

            CollectionType.BY_DUO
                if firstName != null && secondName != null ->
                "$firstName & $secondName"

            CollectionType.BY_DECADE
                if decadeStart != null ->
                "${decadeStart}s"

            CollectionType.BY_RATING
                if rating != null ->
                "★ $rating"

            else -> null
        }

        val titleText = if (titlePrefix != null) {
            "$titlePrefix - ${rangeLabel(range, year, month)}"
        } else {
            if (type == CollectionType.CUSTOM_LIST) "Lists" else type.title
        }

        if (isLoading && displayedMovies.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = colors.inversePrimary)
            }
        } else {

            Scaffold(
                topBar = {
                    Column {
                        AppTopBar(
                            title = {
                                if (usesCollectionSearch && collectionSearchOpen) {
                                    AppSearchField(
                                        value = searchQuery,
                                        onValueChange = screenModel::updateSearchQuery,
                                        label = when (type) {
                                            CollectionType.LIBRARY -> "Search watched films"
                                            CollectionType.WATCHLIST -> "Search watchlist"
                                            else -> "Search this list"
                                        },
                                        modifier = Modifier.fillMaxWidth().focusRequester(collectionSearchFocus),
                                        onSubmit = { focusManager.clearFocus() }
                                    )
                                    LaunchedEffect(collectionSearchFocus) { collectionSearchFocus.requestFocus() }
                                } else {
                                    Text(titleText, maxLines = 2)
                                }
                            },
                            navigationIcon = { if (!embedded) AppBackButton(navigator) },
                            showGlobalSearch = !usesCollectionSearch,
                            actions = {
                                if (usesCollectionSearch && collectionSearchOpen) {
                                    IconButton(onClick = {
                                        focusManager.clearFocus()
                                        collectionSearchOpen = false
                                        screenModel.updateSearchQuery("")
                                    }) {
                                        Icon(Icons.Default.Close, contentDescription = "Close collection search")
                                    }
                                } else {
                                    if (usesCollectionSearch) {
                                        IconButton(onClick = { collectionSearchOpen = true }) {
                                            Icon(Icons.Default.Search, contentDescription = "Search this collection")
                                        }
                                    }
                                    if (onEditList != null) {
                                        TextButton(onClick = onEditList) { Text("Edit") }
                                    }
                                    IconButton(onClick = { showControlsSheet = true }) {
                                        Icon(Icons.Default.Tune, contentDescription = "Sort & filter")
                                    }
                                    IconButton(onClick = {
                                        if (sharedGrid != null) sharedGrid.value = !sharedGrid.value
                                        else screenModel.toggleGrid()
                                    }) {
                                        Icon(
                                            if (isGrid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                                            contentDescription = if (isGrid) "Switch to list view" else "Switch to card view"
                                        )
                                    }
                                }
                            }
                        )
                        if (type == CollectionType.LIBRARY || type == CollectionType.WATCHLIST) AppSectionTabs()
                        if (!usesCollectionSearch) AppSearchField(
                            value = searchQuery,
                            onValueChange = screenModel::updateSearchQuery,
                            label = when {
                                currentListType == MovieListType.WATCHLIST -> "Filter watchlist"
                                else -> "Filter films"
                            },
                            modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp)
                                .fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }
            ) { padding ->
                AdaptiveLayout(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .background(if (isCustomList) colors.background else Color(0xFF14181c))
                ) { adaptive ->

                    val scaffoldTokens = adaptive.tokens.scaffold
                    val collectionTokens = adaptive.tokens.movieCollection
                    val listPosterWidth = when {
                        adaptive.window.isExpanded -> 78.dp
                        adaptive.window.isMedium -> 70.dp
                        else -> 64.dp
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = scaffoldTokens.maxCenteredContentWidth)
                    ) {
                        if (type == CollectionType.BY_ENTITY) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color.Black.copy(alpha = 0.25f))
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Show",
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontSize = collectionTokens.metaFontSize
                                    )
                                )

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    FilterChip(
                                        selected = currentListType == MovieListType.WATCHED,
                                        onClick = { screenModel.switchListType(MovieListType.WATCHED) },
                                        label = { Text("Watched") }
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    FilterChip(
                                        selected = currentListType == MovieListType.WATCHLIST,
                                        onClick = { screenModel.switchListType(MovieListType.WATCHLIST) },
                                        label = { Text("Watchlist") }
                                    )
                                }
                            }
                        }

                        customListName?.let { name ->
                            Text(
                                name,
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                                style = MaterialTheme.typography.headlineSmall
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("collection-count")
                                .onGloballyPositioned { movieCountBottom = it.boundsInWindow().bottom }
                                .background(if (isCustomList) Color.Transparent else Color.Black.copy(alpha = 0.2f))
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = "${displayedMovies.size} movies",
                                color = Color.Gray,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = collectionTokens.countFontSize
                                )
                            )
                        }

                        ActiveCollectionFilters(filters) { screenModel.applyControls(sort, it) }

                        if (isCustomList && displayedMovies.isEmpty() && isCollectionEmpty != null) {
                            LazyColumn(Modifier.fillMaxSize()) {
                                if (customListDescription.isNotBlank()) {
                                    item { ListDescription(customListDescription) }
                                }
                                item {
                                    Text(
                                        if (isCollectionEmpty == true) "No films in this list yet"
                                        else "No films match your search and filters",
                                        Modifier.padding(24.dp)
                                    )
                                }
                            }
                        } else if (type == CollectionType.LIBRARY && isCollectionEmpty == true) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text("No watched movies yet", style = MaterialTheme.typography.titleMedium)
                                if (openSearch != null) {
                                    TextButton(onClick = { openSearch(null) }) { Text("Find a movie") }
                                }
                                TextButton(onClick = {
                                    if (navigator.lastItem === this@MovieCollectionScreen) navigator.push(ImportScreen())
                                }) { Text("Import data") }
                            }
                        } else if (displayedMovies.isEmpty() && isCollectionEmpty == false) {
                            Text(
                                "No films match your search and filters",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(24.dp)
                            )
                        } else if (isGrid) {
                            BoxWithConstraints(
                                modifier = Modifier.fillMaxSize()
                            ) {
                                val columns = if (adaptive.window.isCompact) 3 else floor(
                                    maxWidth / (collectionTokens.minGridItemWidth + collectionTokens.gridSpacing)
                                ).toInt().coerceAtLeast(3)

                                val totalSpacing = collectionTokens.gridSpacing * (columns - 1)
                                val availableWidth = maxWidth - totalSpacing
                                val itemWidth = availableWidth / columns
                                val gridState = rememberLazyGridState()
                                val hasDescription = customListDescription.isNotBlank()

                                PrefetchCollectionPosters(displayedMovies) {
                                    movieIndexRange(gridState.layoutInfo.visibleItemsInfo.map { it.index }, hasDescription)
                                }

                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(columns),
                                    state = gridState,
                                    contentPadding = PaddingValues(
                                        horizontal = 0.dp,
                                        vertical = collectionTokens.gridSpacing
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(
                                        collectionTokens.gridSpacing,
                                        Alignment.CenterHorizontally
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(collectionTokens.gridSpacing),
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    if (hasDescription) {
                                        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                                            ListDescription(customListDescription)
                                        }
                                    }
                                    items(displayedMovies) { row ->
                                        val item = row.toListDisplayModel(currentListType)
                                        val movie = row.toMovie(
                                            preferWatchlistDate = currentListType == MovieListType.WATCHLIST
                                        )

                                        Box(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentAlignment = Alignment.TopCenter
                                        ) {
                                            MovieCard(
                                                item = item,
                                                posterMaxWidth = itemWidth - 16.dp,
                                                titleFontSize = collectionTokens.titleFontSize,
                                                metaFontSize = collectionTokens.metaFontSize,
                                                rank = row.listPosition.takeIf { customListRanked },
                                                onTap = { navigator.push(MovieDetailScreen(movie)) }
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            val listState = rememberLazyListState()
                            val hasDescription = customListDescription.isNotBlank()
                            PrefetchCollectionPosters(displayedMovies) {
                                movieIndexRange(listState.layoutInfo.visibleItemsInfo.map { it.index }, hasDescription)
                            }
                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    horizontal = if (isCustomList) 0.dp else scaffoldTokens.horizontalPadding,
                                    vertical = collectionTokens.gridSpacing
                                ),
                                verticalArrangement = Arrangement.spacedBy(if (isCustomList) 0.dp else 12.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                if (hasDescription) {
                                    item { ListDescription(customListDescription) }
                                }
                                itemsIndexed(displayedMovies, key = { _, row -> row.id }) { index, row ->
                                    val item = row.toListDisplayModel(currentListType)
                                    val movie = row.toMovie(
                                        preferWatchlistDate = currentListType == MovieListType.WATCHLIST
                                    )
                                    Column(
                                        Modifier.fillMaxWidth().background(
                                            if (isCustomList && index % 2 == 1) colors.surfaceContainer else Color.Transparent
                                        )
                                    ) {
                                        MovieListItem(
                                        item = item,
                                        posterWidth = listPosterWidth,
                                        titleFontSize = when {
                                            adaptive.window.isExpanded -> 18.sp
                                            adaptive.window.isMedium -> 17.sp
                                            else -> 16.sp
                                        },
                                        metaFontSize = collectionTokens.metaFontSize,
                                        supportingFontSize = collectionTokens.countFontSize,
                                        rank = row.listPosition.takeIf { customListRanked },
                                        contentPadding = if (isCustomList) {
                                            PaddingValues(horizontal = scaffoldTokens.horizontalPadding + 4.dp, vertical = 12.dp)
                                        } else {
                                            PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                                        },
                                        onTap = {
                                            navigator.push(MovieDetailScreen(movie))
                                        }
                                        )
                                        row.listNote?.takeIf { it.isNotBlank() }?.let { note ->
                                            ExpandableListText(
                                                note,
                                                Modifier.padding(horizontal = scaffoldTokens.horizontalPadding + 4.dp)
                                                    .padding(bottom = 12.dp),
                                                collapsedLines = 1,
                                                label = "note"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showControlsSheet) {
                val rows by screenModel.collectionMovies.collectAsState()
                val windowSize = LocalWindowInfo.current.containerSize
                val density = LocalDensity.current
                val windowWidth = with(density) { windowSize.width.toDp() }
                val spaceBelowCount = movieCountBottom?.let { bottom ->
                    with(density) { (windowSize.height - bottom).coerceAtLeast(0f).toDp() }
                }
                MovieCollectionControlsSheet(
                    rows = rows,
                    searchQuery = searchQuery,
                    appliedSort = sort,
                    appliedFilters = filters,
                    showWatched = type == CollectionType.CACHED || type == CollectionType.CUSTOM_LIST || currentListType == MovieListType.WATCHLIST,
                    showWatchlist = type == CollectionType.CACHED || type == CollectionType.CUSTOM_LIST || currentListType == MovieListType.WATCHED,
                    showDateAdded = type == CollectionType.CUSTOM_LIST || currentListType == MovieListType.WATCHLIST,
                    listSort = if (type == CollectionType.CUSTOM_LIST) {
                        if (customListRanked) SortOption.LIST_RANK else SortOption.LIST_ORDER
                    } else null,
                    sheetHeight = spaceBelowCount?.takeIf { windowWidth < 840.dp },
                    fullScreen = spaceBelowCount?.let { it < 360.dp } == true,
                    onDismiss = { showControlsSheet = false },
                    onApply = { newSort, newFilters ->
                        screenModel.applyControls(newSort, newFilters)
                        showControlsSheet = false
                    }
                )
            }
        }
    }
}

@Composable
private fun ListDescription(description: String) {
    ExpandableListText(
        description,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        collapsedLines = 2,
        label = "description"
    )
}

@Composable
internal fun ExpandableListText(text: String, modifier: Modifier, collapsedLines: Int, label: String) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    val canToggle = overflows || expanded
    val disclosure = if (canToggle) {
        Modifier.clickable(
            role = Role.Button,
            onClickLabel = if (expanded) "Collapse $label" else "Expand $label"
        ) { expanded = !expanded }.semantics {
            stateDescription = if (expanded) "Expanded" else "Collapsed"
        }
    } else Modifier
    Column(modifier.fillMaxWidth().then(disclosure)) {
        Text(
            text,
            Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyMedium,
            overflow = TextOverflow.Ellipsis,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow }
        )
        if (canToggle) {
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.MoreHoriz,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private fun movieIndexRange(visible: List<Int>, hasDescription: Boolean): IntRange? {
    val offset = if (hasDescription) 1 else 0
    val last = visible.lastOrNull()?.minus(offset) ?: return null
    if (last < 0) return null
    return (visible.first() - offset).coerceAtLeast(0)..last
}

@Composable
private fun PrefetchCollectionPosters(movies: List<MovieCollectionRow>, visibleRange: () -> IntRange?) {
    val prefetcher = rememberPosterPrefetcher()
    val currentMovies by rememberUpdatedState(movies)
    val currentVisibleRange by rememberUpdatedState(visibleRange)

    LaunchedEffect(prefetcher) {
        val prefetchScope = this
        val requests = mutableMapOf<String, Job>()
        snapshotFlow {
            val visible = currentVisibleRange() ?: return@snapshotFlow emptyList()
            val rows = currentMovies
            val ahead = (visible.last + 1)..minOf(rows.lastIndex, visible.last + collectionPosterLookAhead)
            val behind = (visible.first - 1) downTo maxOf(0, visible.first - collectionPosterLookBehind)
            (ahead.asSequence() + behind.asSequence())
                .mapNotNull { rows.getOrNull(it)?.posterPath?.let(::collectionPosterUrl) }
                .distinct()
                .toList()
        }.collect { urls ->
            val wanted = urls.toSet()
            for (url in requests.keys - wanted) requests.remove(url)?.cancel()
            for (url in urls) {
                if (url !in requests) requests[url] = prefetchScope.launch { prefetcher.prefetch(url) }
            }
        }
    }
}
