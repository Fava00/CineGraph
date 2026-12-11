package com.martonegyed.presentation.components.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.annotation.InternalVoyagerApi
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.internal.BackHandler
import cafe.adriel.voyager.transitions.SlideTransition
import com.martonegyed.core.ui.adaptive.calculateAdaptiveWindowInfo
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.account.AccountPage
import com.martonegyed.presentation.account.AccountPanel
import com.martonegyed.presentation.screens.calendar.CalendarScreen
import com.martonegyed.presentation.screens.collabSearch.CollabSearchScreen
import com.martonegyed.presentation.screens.import.ImportScreen
import com.martonegyed.presentation.screens.insights.InsightsScreen
import com.martonegyed.presentation.screens.insights.InsightMode
import com.martonegyed.presentation.screens.insights.LocalInsightPeriod
import com.martonegyed.presentation.screens.insights.rememberInsightPeriod
import com.martonegyed.presentation.screens.moviePicker.MoviePickerScreen
import com.martonegyed.presentation.screens.movies.CollectionType
import com.martonegyed.presentation.screens.movies.MovieCollectionScreen
import com.martonegyed.presentation.screens.people.YouScreen
import com.martonegyed.presentation.screens.people.YouAccountRequest
import com.martonegyed.presentation.screens.people.LocalYouAccountRequest
import com.martonegyed.presentation.screens.randompicker.RandomPickerScreen
import com.martonegyed.presentation.screens.search.GlobalSearchOverlay
import com.martonegyed.presentation.screens.search.QuickMovieSearchScreen
import com.martonegyed.presentation.screens.statistics.StatisticsScreen
import com.martonegyed.presentation.screens.yearinreview.YearInReviewScreen

internal enum class AppDestination(val label: String, val icon: ImageVector) {
    MY_MOVIES("My Movies", Icons.Default.Movie),
    DISCOVER("Discover", Icons.Default.Explore),
    INSIGHTS("Insights", Icons.Default.Insights),
    PEOPLE("You", Icons.Default.AccountCircle)
}

private enum class AppSection(val destination: AppDestination, val label: String) {
    WATCHED(AppDestination.MY_MOVIES, "Watched"),
    WATCHLIST(AppDestination.MY_MOVIES, "Watchlist"),
    HISTORY(AppDestination.MY_MOVIES, "Viewing History"),
    LISTS(AppDestination.MY_MOVIES, "Lists"),
    MOVIE_PICKER(AppDestination.DISCOVER, "Movie Picker"),
    RANDOM_PICKER(AppDestination.DISCOVER, "Random Picker"),
    COLLABORATION(AppDestination.DISCOVER, "Collaboration Finder"),
    OVERVIEW(AppDestination.INSIGHTS, "Overview"),
    RANKINGS(AppDestination.INSIGHTS, "Rankings"),
    DUOS(AppDestination.INSIGHTS, "Duos"),
    MAP(AppDestination.INSIGHTS, "Map"),
    YEAR(AppDestination.INSIGHTS, "Year"),
    PEOPLE(AppDestination.PEOPLE, "People");

    fun root(): Screen = when (this) {
        WATCHED -> MovieCollectionScreen(CollectionType.LIBRARY)
        WATCHLIST -> MovieCollectionScreen(CollectionType.WATCHLIST)
        HISTORY -> CalendarScreen(showHistoryList = true)
        LISTS -> com.martonegyed.presentation.screens.movies.CustomListsScreen()
        RANDOM_PICKER -> RandomPickerScreen()
        MOVIE_PICKER -> MoviePickerScreen()
        COLLABORATION -> CollabSearchScreen()
        OVERVIEW -> InsightsScreen(InsightMode.OVERVIEW)
        RANKINGS -> StatisticsScreen()
        DUOS -> InsightsScreen(InsightMode.DUOS)
        MAP -> InsightsScreen(InsightMode.MAP)
        YEAR -> YearInReviewScreen()
        PEOPLE -> YouScreen()
    }
}

private val visibleSections = AppSection.entries

private class SectionNavigation(val section: AppSection, val select: (AppSection) -> Unit)
private val LocalSectionNavigation = staticCompositionLocalOf<SectionNavigation?> { null }
internal val LocalOpenGlobalSearch = staticCompositionLocalOf<((String?) -> Unit)?> { null }
internal val LocalMyMoviesGrid = staticCompositionLocalOf<MutableState<Boolean>?> { null }

private val dismissibleAccountPages = setOf(AccountPage.SIGN_IN, AccountPage.SIGN_UP,
    AccountPage.VERIFY, AccountPage.RESET, AccountPage.RESET_CONFIRM, AccountPage.PROFILE_SETTINGS, AccountPage.SAVED_LIBRARIES)

@Composable
@OptIn(InternalVoyagerApi::class)
internal fun AppNavigationShell(account: AccountFlow, modifier: Modifier = Modifier) {
    var selected by rememberSaveable { mutableStateOf(AppDestination.MY_MOVIES) }
    var moviesSection by rememberSaveable { mutableStateOf(AppSection.WATCHED) }
    val myMoviesGrid = rememberSaveable { mutableStateOf(true) }
    var discoverSection by rememberSaveable { mutableStateOf(AppSection.MOVIE_PICKER) }
    var insightsSection by rememberSaveable { mutableStateOf(AppSection.OVERVIEW) }
    var activeNavigator by remember { mutableStateOf<Navigator?>(null) }
    var activeSearchVisible by remember { mutableStateOf(false) }
    var youNavigator by remember { mutableStateOf<Navigator?>(null) }
    var youAccountRequest by remember { mutableStateOf<YouAccountRequest?>(null) }
    val insightPeriod = rememberInsightPeriod()
    val accountState by account.state.collectAsState()
    val accountOpen = accountState.page != AccountPage.CLOSED
    val canCloseAccount = accountState.page in dismissibleAccountPages && !accountState.busy && !accountState.deletionDialog
    fun closeAccount() { if (accountOpen) account.page(AccountPage.CLOSED) }
    val selectDestination: (AppDestination) -> Unit = {
        closeAccount()
        selected = it
    }
    val openQuickAction: () -> Unit = {
        closeAccount()
        activeNavigator?.let { navigator ->
            if (navigator.lastItem !is QuickMovieSearchScreen) navigator.push(QuickMovieSearchScreen())
        }
    }
    val selectSection: (AppSection) -> Unit = { section ->
        when (section.destination) {
            AppDestination.MY_MOVIES -> moviesSection = section
            AppDestination.DISCOVER -> discoverSection = section
            AppDestination.INSIGHTS -> insightsSection = section
            AppDestination.PEOPLE -> Unit
        }
    }
    val selectedSection = when (selected) {
        AppDestination.MY_MOVIES -> moviesSection
        AppDestination.DISCOVER -> discoverSection
        AppDestination.INSIGHTS -> insightsSection
        AppDestination.PEOPLE -> AppSection.PEOPLE
    }
    val firstSection = visibleSections.first { it.destination == selected }
    BackHandler(enabled = canCloseAccount) { closeAccount() }
    BackHandler(enabled = selectedSection != firstSection && !activeSearchVisible &&
        activeNavigator?.canPop == false && accountState.page == AccountPage.CLOSED) { selectSection(firstSection) }
    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = !calculateAdaptiveWindowInfo(maxWidth).isCompact
            val showNavigation = activeNavigator?.lastItem !is ImportScreen && (!accountOpen || canCloseAccount)
            Row(Modifier.fillMaxSize()) {
                if (wide && showNavigation) AppNavigationRail(selected, selectDestination, openQuickAction)
                Column(Modifier.weight(1f)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        visibleSections.forEach { section ->
                            key(section) {
                                val root = remember { section.root() }
                                val active = selectedSection == section
                                // Keep each stack and saveable screen state alive while its contents are inactive.
                                Navigator(
                                    screen = root,
                                    key = "cinegraph-section-${section.name}",
                                    onBackPressed = if (active) ({ account.state.value.page == AccountPage.CLOSED }) else null
                                ) { navigator ->
                                    var searchAnchorKey by rememberSaveable { mutableStateOf<String?>(null) }
                                    var searchInitialQuery by rememberSaveable { mutableStateOf<String?>(null) }
                                    val anchorStillPresent = searchAnchorKey != null &&
                                        navigator.items.any { it.key == searchAnchorKey }
                                    androidx.compose.runtime.LaunchedEffect(anchorStillPresent) {
                                        if (!anchorStillPresent && searchAnchorKey != null) {
                                            searchAnchorKey = null
                                            searchInitialQuery = null
                                        }
                                    }
                                    val searchVisible = active && searchAnchorKey != null &&
                                        navigator.lastItem.key == searchAnchorKey
                                    val closeSearch: () -> Unit = {
                                        searchAnchorKey = null
                                        searchInitialQuery = null
                                    }
                                    if (section == AppSection.PEOPLE) SideEffect { youNavigator = navigator }
                                    if (active) {
                                        SideEffect {
                                            activeNavigator = navigator
                                            activeSearchVisible = searchVisible
                                        }
                                        BackHandler(enabled = searchVisible && accountState.page == AccountPage.CLOSED) {
                                            closeSearch()
                                        }
                                        CompositionLocalProvider(
                                            LocalOpenGlobalSearch provides { initialQuery ->
                                                searchInitialQuery = initialQuery
                                                searchAnchorKey = navigator.lastItem.key
                                            },
                                            LocalMyMoviesGrid provides if (section == AppSection.WATCHED || section == AppSection.WATCHLIST)
                                                myMoviesGrid else null,
                                            LocalInsightPeriod provides if (section.destination == AppDestination.INSIGHTS) insightPeriod else null,
                                            LocalYouAccountRequest provides if (section == AppSection.PEOPLE) youAccountRequest else null,
                                            LocalSectionNavigation provides SectionNavigation(section, selectSection)
                                        ) {
                                            Box(
                                                if (searchVisible) Modifier.fillMaxSize().clearAndSetSemantics {}
                                                else Modifier.fillMaxSize()
                                            ) {
                                                SlideTransition(navigator)
                                            }
                                        }
                                    }
                                    val anchor = searchAnchorKey
                                    if (anchor != null) {
                                        GlobalSearchOverlay(
                                            anchorKey = anchor,
                                            initialQuery = searchInitialQuery,
                                            visible = searchVisible,
                                            navigator = navigator,
                                            onClose = closeSearch
                                        )
                                    }
                                }
                            }
                        }
                        AccountPanel(account, onOpenData = {
                            activeNavigator?.let { navigator ->
                                closeAccount()
                                if (navigator.lastItem !is ImportScreen) navigator.push(ImportScreen())
                            }
                        })
                    }
                    GlobalSyncOverlay(account) { section ->
                        if (!accountOpen && !accountState.busy && !accountState.deletionDialog) {
                            youNavigator?.popAll()
                            youAccountRequest = YouAccountRequest(section) { youAccountRequest = null }
                            selected = AppDestination.PEOPLE
                        }
                    }
                    if (!wide && showNavigation) AppNavigationBar(selected, selectDestination, openQuickAction)
                }
            }
        }
    }
}

@Composable
private fun AppNavigationBar(selected: AppDestination, onSelect: (AppDestination) -> Unit,
    onAdd: () -> Unit) {
    NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
        AppDestination.entries.forEach { destination ->
            if (destination == AppDestination.INSIGHTS) {
                Box(Modifier.weight(1f).align(Alignment.CenterVertically), contentAlignment = Alignment.Center) {
                    QuickAddButton(onAdd)
                }
            }
            NavigationBarItem(
                selected = selected == destination,
                onClick = { onSelect(destination) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = { Text(destination.label, textAlign = TextAlign.Center) }
            )
        }
    }
}

@Composable
private fun AppNavigationRail(selected: AppDestination, onSelect: (AppDestination) -> Unit,
    onAdd: () -> Unit) {
    NavigationRail(windowInsets = WindowInsets(0, 0, 0, 0)) {
        AppDestination.entries.forEach { destination ->
            if (destination == AppDestination.INSIGHTS) QuickAddButton(onAdd)
            NavigationRailItem(
                selected = selected == destination,
                onClick = { onSelect(destination) },
                icon = { Icon(destination.icon, contentDescription = null) },
                label = { Text(destination.label, textAlign = TextAlign.Center) }
            )
        }
    }
}

@Composable
internal fun AppBackButton(navigator: Navigator) {
    if (navigator.canPop) {
        IconButton(onClick = { navigator.pop() }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
    }
}

@Composable
private fun QuickAddButton(onAdd: () -> Unit) {
    FilledIconButton(onClick = onAdd, modifier = Modifier.size(48.dp)) {
        Icon(Icons.Default.Add, contentDescription = "Add")
    }
}

@Composable
internal fun AppSectionTabs() {
    val navigation = LocalSectionNavigation.current ?: return
    val colors = MaterialTheme.colorScheme
    val sections = visibleSections.filter { it.destination == navigation.section.destination }
    Row(Modifier.fillMaxWidth().selectableGroup().background(colors.surface), verticalAlignment = Alignment.Bottom) {
        sections.forEach { section ->
            val selected = section == navigation.section
            val weight = when (section) {
                AppSection.OVERVIEW, AppSection.RANKINGS -> 1.65f
                AppSection.COLLABORATION -> 1.3f
                else -> 1f
            }
            Tab(
                selected = selected,
                onClick = { navigation.select(section) },
                modifier = Modifier.weight(weight)
            ) {
                Box(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 2.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center) {
                    Text(section.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
                HorizontalDivider(color = if (selected) colors.primary else colors.outlineVariant)
            }
        }
    }
}

