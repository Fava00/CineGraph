package com.martonegyed.presentation.screens.statistics

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import cafe.adriel.voyager.navigator.Navigator
import com.martonegyed.core.ui.adaptive.AdaptiveLayout
import com.martonegyed.core.ui.adaptive.AdaptiveScaffoldTokens
import com.martonegyed.core.ui.adaptive.StatisticsScreenTokens
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.components.common.AppDrawer
import com.martonegyed.presentation.components.statistics.StatisticsFilterPanel
import com.martonegyed.presentation.components.statistics.StatisticsHeroColumn
import com.martonegyed.presentation.components.statistics.StatisticsHeroRow
import com.martonegyed.presentation.components.statistics.StatisticsResultCard
import com.martonegyed.presentation.screens.movies.CollectionType
import com.martonegyed.presentation.screens.movies.MovieCollectionScreen
import com.martonegyed.presentation.components.analytics.*
import kotlinx.coroutines.launch
import kotlin.time.ExperimentalTime


class StatisticsScreen : Screen {

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalTime::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = koinScreenModel<StatisticsScreenModel>()
        val requestedState by screenModel.state.collectAsState()
        val state = rememberAnalyticsResult(requestedState, !requestedState.isLoading && !requestedState.isUpdating) ?: requestedState
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()

        val colors = MaterialTheme.colorScheme

        val onEntityChange: (StatEntityType) -> Unit = { type ->
            screenModel.setEntityType(type)
        }
        val onMetricChange: (StatMetric) -> Unit = { metric ->
            screenModel.setMetric(metric)
        }
        val onRangeChange: (StatRange, Int?, Int?) -> Unit = { range, year, month ->
            screenModel.setRange(range, year, month)
        }
        val onSeeAll: () -> Unit = {
            if (!requestedState.isLoading && !requestedState.isUpdating) {
                navigator.push(FullStatisticsScreen(state.entityType, state.metric,
                    state.range, state.selectedYear, state.selectedMonth))
            }
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                AppDrawer(
                    navigator = navigator,
                    currentScreen = this@StatisticsScreen,
                    closeDrawer = { scope.launch { drawerState.close() } }
                )
            }
        ) {
            Scaffold(
                containerColor = colors.background,
                topBar = {
                    TopAppBar(
                        title = { Text("Statistics", color = colors.onPrimary, fontWeight = FontWeight.Bold) },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = colors.onSurface)
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.primary)
                    )
                }
            ) { padding ->
                AdaptiveLayout(
                    modifier = Modifier.fillMaxSize().padding(padding)
                ) { adaptive ->
                    val scaffoldTokens = adaptive.tokens.scaffold
                    val statsTokens = adaptive.tokens.statisticsScreen

                    if (state.isLoading) {
                        StatisticsLoadingContent(statsTokens.useTwoPaneLayout,
                            PaddingValues(scaffoldTokens.horizontalPadding, scaffoldTokens.verticalPadding))
                        return@AdaptiveLayout
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (statsTokens.useTwoPaneLayout) {
                            StatisticsExpandedContent(
                                state = state,
                                filterState = requestedState,
                                navigator = navigator,
                                statsTokens = statsTokens,
                                scaffoldTokens = scaffoldTokens,
                                onEntityChange = onEntityChange,
                                onMetricChange = onMetricChange,
                                onRangeChange = onRangeChange,
                                onSeeAll = onSeeAll
                            )
                        } else {
                            StatisticsCompactContent(
                                state = state,
                                filterState = requestedState,
                                navigator = navigator,
                                statsTokens = statsTokens,
                                scaffoldTokens = scaffoldTokens,
                                onEntityChange = onEntityChange,
                                onMetricChange = onMetricChange,
                                onRangeChange = onRangeChange,
                                onSeeAll = onSeeAll
                            )
                        }
                        AnalyticsRefreshIndicator(requestedState.isUpdating)
                    }
                }
            }
        }
    }


    @Composable
    private fun StatisticsExpandedContent(
        state: StatisticsState,
        filterState: StatisticsState,
        navigator: Navigator,
        statsTokens: StatisticsScreenTokens,
        scaffoldTokens: AdaptiveScaffoldTokens,
        onEntityChange: (StatEntityType) -> Unit,
        onMetricChange: (StatMetric) -> Unit,
        onRangeChange: (StatRange, Int?, Int?) -> Unit,
        onSeeAll: () -> Unit
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier
                    .width(240.dp)
                    .fillMaxHeight()
                    .padding(16.dp),
            ) {
                Box(Modifier.analyticsUpdating(filterState.isUpdating)) { StatisticsHeroColumn(state = state) }
            }
            HorizontalDivider(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(1.dp),
                color = Color(0xFF2C3136)
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.TopCenter
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 1000.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(start = 20.dp, top = 16.dp, bottom = 16.dp, end = 20.dp)
                ) {
                    item {
                        StatisticsFilterPanel(
                            state = filterState,
                            onEntityChange = onEntityChange,
                            onMetricChange = onMetricChange,
                            onRangeChange = onRangeChange
                        )
                    }

                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (state.rows.size == 100) "Top 100" else "${state.rows.size} results",
                                color = Color.Gray,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.rows.isNotEmpty()) TextButton(onClick = onSeeAll,
                                enabled = !filterState.isUpdating) { Text("See all and search") }
                        }
                    }

                    itemsIndexed(state.rows, key = { _, row -> "${state.entityType}:${row.name}" }, contentType = { _, _ -> "statistic" }) { index, row ->
                        Box(Modifier.analyticsUpdating(filterState.isUpdating)) {
                            StatisticsResultCard(
                                row = row,
                                index = index,
                                metric = state.metric,
                                rows = state.rows,
                                avatarSize = 52.dp,
                                maxBarWidth = 420.dp,
                                onClick = {
                                    navigator.push(
                                        MovieCollectionScreen(
                                            type = CollectionType.BY_ENTITY,
                                            entityType = state.entityType.toCollectionEntityType(),
                                            entityName = row.name,
                                            range = state.range,
                                            year = state.selectedYear,
                                            month = state.selectedMonth
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun StatisticsCompactContent(
        state: StatisticsState,
        filterState: StatisticsState,
        navigator: Navigator,
        statsTokens: StatisticsScreenTokens,
        scaffoldTokens: AdaptiveScaffoldTokens,
        onEntityChange: (StatEntityType) -> Unit,
        onMetricChange: (StatMetric) -> Unit,
        onRangeChange: (StatRange, Int?, Int?) -> Unit,
        onSeeAll: () -> Unit
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = scaffoldTokens.horizontalPadding,
                vertical = scaffoldTokens.verticalPadding
            ),
            verticalArrangement = Arrangement.spacedBy(scaffoldTokens.sectionSpacing)
        ) {
            item {
                Box(Modifier.analyticsUpdating(filterState.isUpdating)) { StatisticsHeroRow(state = state) }
            }

            item {
                StatisticsFilterPanel(
                    state = filterState,
                    onEntityChange = onEntityChange,
                    onMetricChange = onMetricChange,
                    onRangeChange = onRangeChange
                )
            }

            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (state.rows.size == 100) "Top 100" else "${state.rows.size} results",
                        color = Color.Gray,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.rows.isNotEmpty()) TextButton(onClick = onSeeAll,
                        enabled = !filterState.isUpdating) { Text("See all and search") }
                }
            }

            itemsIndexed(state.rows, key = { _, row -> "${state.entityType}:${row.name}" }, contentType = { _, _ -> "statistic" }) { index, row ->
                Box(Modifier.analyticsUpdating(filterState.isUpdating)) {
                    StatisticsResultCard(
                        row = row,
                        index = index,
                        metric = state.metric,
                        rows = state.rows,
                        avatarSize = 40.dp,
                        maxBarWidth = 420.dp,
                        onClick = {
                            navigator.push(
                                MovieCollectionScreen(
                                    type = CollectionType.BY_ENTITY,
                                    entityType = state.entityType.toCollectionEntityType(),
                                    entityName = row.name,
                                    range = state.range,
                                    year = state.selectedYear,
                                    month = state.selectedMonth
                                )
                            )
                        }
                    )
                }
            }
        }
    }
}
