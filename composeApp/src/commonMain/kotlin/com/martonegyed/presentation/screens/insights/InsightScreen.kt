package com.martonegyed.presentation.screens.insights

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.core.ui.adaptive.AdaptiveLayout
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.components.common.AppSectionTabs
import cafe.adriel.voyager.navigator.Navigator
import org.koin.core.parameter.parametersOf
import com.martonegyed.presentation.components.insights.InsightModeStrip
import com.martonegyed.presentation.components.statistics.RangeFilterRow
import com.martonegyed.presentation.components.statistics.RangeFilterSkeleton
import com.martonegyed.presentation.screens.insights.sections.DecadeInsightSection
import com.martonegyed.presentation.screens.insights.sections.DecadeSectionSkeleton
import com.martonegyed.presentation.screens.insights.sections.duosInsightItems
import com.martonegyed.presentation.screens.insights.sections.HabitsInsightSection
import com.martonegyed.presentation.screens.insights.sections.HabitsSectionSkeleton
import com.martonegyed.presentation.screens.insights.sections.MapInsightSection
import com.martonegyed.presentation.screens.insights.sections.MapSectionSkeleton
import com.martonegyed.presentation.screens.insights.sections.RatingsInsightSection
import com.martonegyed.presentation.screens.insights.sections.RatingsSectionSkeleton
import com.martonegyed.presentation.components.analytics.*

enum class InsightMode(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    OVERVIEW("Overview", Icons.Default.Insights),
    RATINGS("Ratings", Icons.Default.StarOutline),
    DECADE("Decade", Icons.Default.Schedule),
    DUOS("Duos", Icons.Default.Groups),
    HABITS("Habits", Icons.Default.CalendarMonth),
    MAP("Map", Icons.Default.Map)
}

enum class InsightRange(val label: String) {
    ALL_TIME("All Time"),
    YEAR("By Year"),
    MONTH("By Month")
}

enum class DuoType(val label: String) {
    ACTOR_ACTOR("Actor × Actor"),
    ACTOR_DIRECTOR("Actor × Director")
}

data class RatingBucket(
    val label: String,
    val count: Int
)

data class DuoRow(
    val leftName: String,
    val rightName: String,
    val count: Int,
    val leftPhotoPath: String? = null,
    val rightPhotoPath: String? = null
)


class InsightsScreen(private val mode: InsightMode? = null) : Screen {
    override val key: String = uniqueScreenKey

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val sharedPeriod = LocalInsightPeriod.current
        val screenModel = koinScreenModel<InsightsScreenModel>(parameters = { parametersOf(mode, sharedPeriod?.period) })
        val requested by screenModel.state.collectAsState()
        val period = sharedPeriod?.period
        LaunchedEffect(period) {
            if (period != null) screenModel.setRange(period.range, period.year, period.month)
        }
        val onRangeChange: (StatRange, Int?, Int?) -> Unit = { range, year, month ->
            if (sharedPeriod != null) {
                sharedPeriod.setPeriod(InsightPeriod(range, year, month).normalized(requested.availableYears, requested.availableMonthsByYear))
            } else screenModel.setRange(range, year, month)
        }
        val content = rememberAnalyticsResult(requested, !requested.isInitialLoading && !requested.isSectionLoading)
            ?.takeIf { it.selectedMode == requested.selectedMode }
        val updating = content != null && requested.isSectionLoading
        val selected = requested.selectedMode

        Scaffold(topBar = { InsightsSectionTopBar(navigator) }) { padding ->
            AdaptiveLayout(Modifier.fillMaxSize().padding(padding)) { adaptive ->
                val scaffold = adaptive.tokens.scaffold
                val width = when {
                    adaptive.window.isExpanded -> 1200.dp
                    adaptive.window.isMedium -> 920.dp
                    else -> scaffold.maxCenteredContentWidth
                }
                val compact = adaptive.window.isCompact
                val range = period?.normalized(requested.availableYears, requested.availableMonthsByYear)
                    ?: InsightPeriod(requested.selectedRange, requested.selectedYear, requested.selectedMonth)

                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        modifier = Modifier.widthIn(max = width).fillMaxSize(),
                        contentPadding = PaddingValues(scaffold.horizontalPadding, scaffold.verticalPadding),
                        verticalArrangement = Arrangement.spacedBy(scaffold.sectionSpacing)
                    ) {
                        if (mode == null) {
                            item { InsightModeStrip(selected = selected, onSelect = screenModel::setMode) }
                        }
                        item(key = "viewing-period") {
                            if (requested.isRangeLoading) RangeFilterSkeleton(compact = compact)
                            else RangeFilterRow(
                                range = range.range,
                                selectedYear = range.year,
                                selectedMonth = range.month,
                                availableYears = requested.availableYears,
                                availableMonthsForSelectedYear = requested.availableMonthsByYear[range.year].orEmpty(),
                                onRangeChange = onRangeChange,
                                compact = compact
                            )
                        }
                        if (selected == InsightMode.OVERVIEW || selected == InsightMode.RATINGS) item(key = "ratings") {
                            Box(Modifier.analyticsUpdating(updating)) {
                                if (content == null) RatingsSectionSkeleton()
                                else RatingsInsightSection(content.ratingDistribution, compact, adaptive.window.isMedium,
                                    content.selectedRange, content.selectedYear, content.selectedMonth, navigator)
                            }
                        }
                        if (selected == InsightMode.OVERVIEW || selected == InsightMode.DECADE) item(key = "release-decades") {
                            Box(Modifier.analyticsUpdating(updating)) {
                                if (content == null) DecadeSectionSkeleton()
                                else DecadeInsightSection(content.decadeBuckets, content.selectedRange,
                                    content.selectedYear, content.selectedMonth, navigator)
                            }
                        }
                        if (selected == InsightMode.OVERVIEW || selected == InsightMode.HABITS) item(key = "viewing-habits") {
                            Box(Modifier.analyticsUpdating(updating)) {
                                if (content == null) HabitsSectionSkeleton()
                                else HabitsInsightSection(content.habitsSummary)
                            }
                        }
                        if (selected == InsightMode.DUOS) {
                            duosInsightItems(requested, content, navigator, screenModel::setDuoType)
                        }
                        if (selected == InsightMode.MAP) item(key = "map") {
                            Box(Modifier.analyticsUpdating(updating)) {
                                if (content == null) MapSectionSkeleton()
                                else MapInsightSection(content.mapCountries, navigator, content.selectedRange,
                                    content.selectedYear, content.selectedMonth)
                            }
                        }
                    }
                    AnalyticsRefreshIndicator(updating)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InsightsSectionTopBar(navigator: Navigator, trailing: @Composable () -> Unit = {}) {
    Column {
        AppTopBar(
            showGlobalSearch = true,
            title = { Text("Insights", fontWeight = FontWeight.SemiBold) },
            navigationIcon = { AppBackButton(navigator) }
        )
        AppSectionTabs()
        trailing()
    }
}
