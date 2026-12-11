package com.martonegyed.presentation.screens.statistics

import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.domain.model.Movie
import com.martonegyed.presentation.analytics.AnalyticsEntityAggregator
import com.martonegyed.presentation.analytics.AnalyticsFilters
import com.martonegyed.domain.repository.AnalyticsRepository
import com.martonegyed.presentation.analytics.AnalyticsSharedModels
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.screens.insights.InsightPeriod
import com.martonegyed.presentation.components.common.CollectionEntityType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.presentation.analytics.AnalyticsResultCache
import com.martonegyed.presentation.analytics.AnalyticsPeriod
import com.martonegyed.presentation.analytics.AnalyticsCacheKey
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StatEntityType { DIRECTORS, ACTORS, GENRES, STUDIOS, COUNTRIES }
enum class StatMetric { COUNT, AVG_RATING, WATCH_TIME, REVENUE }

fun StatEntityType.toCollectionEntityType(): CollectionEntityType = when (this) {
    StatEntityType.DIRECTORS -> CollectionEntityType.DIRECTORS
    StatEntityType.ACTORS -> CollectionEntityType.ACTORS
    StatEntityType.GENRES -> CollectionEntityType.GENRES
    StatEntityType.STUDIOS -> CollectionEntityType.STUDIOS
    StatEntityType.COUNTRIES -> CollectionEntityType.COUNTRIES
}

typealias EntityRow = AnalyticsSharedModels.AnalyticsEntityRow

data class StatisticsState(
    val isLoading: Boolean = true,
    val isUpdating: Boolean = false,

    val totalMovies: Int = 0,
    val totalViewings: Int = 0,
    val undatedViewings: Int = 0,
    val unknownRuntimeViewings: Int = 0,
    val totalHours: Double = 0.0,
    val averageRating: Double = 0.0,
    val totalRevenue: Long = 0L,

    val entityType: StatEntityType = StatEntityType.DIRECTORS,
    val metric: StatMetric = StatMetric.COUNT,
    val range: StatRange = StatRange.ALL_TIME,
    val selectedYear: Int? = null,
    val selectedMonth: Int? = null,
    val availableYears: List<Int> = emptyList(),
    val availableMonthsByYear: Map<Int, List<Int>> = emptyMap(),

    val rows: List<EntityRow> = emptyList()
)

class StatisticsCache {
    var lastState: StatisticsState? = null
}

private data class StatisticsPeriod(val range: StatRange, val year: Int?, val month: Int?) : AnalyticsCacheKey<StatisticsPeriodData> {
    override fun dependencies(source: AnalyticsSnapshot): Any = AnalyticsPeriod(range, year, month).movies(source)
}
private data class StatisticsPeriodData(val movies: List<Movie>, val summary: StatisticsState)
private data class StatisticsRows(val period: StatisticsPeriod, val type: StatEntityType) : AnalyticsCacheKey<AnalyticsEntityAggregator.Rankings> {
    override fun dependencies(source: AnalyticsSnapshot): Any {
        val selected = AnalyticsPeriod(period.range, period.year, period.month)
        return when (type) {
            StatEntityType.ACTORS -> selected.entities(source) { it.actors }
            StatEntityType.DIRECTORS -> selected.entities(source) { it.directors }
            StatEntityType.GENRES -> selected.entities(source) { it.genres }
            StatEntityType.STUDIOS -> selected.entities(source) { it.studios }
            StatEntityType.COUNTRIES -> selected.entities(source) { it.productionCountries }
        }
    }
}

class StatisticsScreenModel(
    private val analyticsRepository: AnalyticsRepository,
    private val calculationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val resultCache: AnalyticsResultCache = AnalyticsResultCache(),
    private val screenCache: StatisticsCache = StatisticsCache(),
    parentJob: kotlinx.coroutines.Job? = null,
    initialPeriod: InsightPeriod? = null
) : LibraryScreenModel(parentJob) {
    private val _state = MutableStateFlow(StatisticsState())
    val state = _state.asStateFlow()
    private var snapshot: AnalyticsSnapshot? = null
    private var observationJob: Job? = null
    private var calculationJob: Job? = null
    private val calculationMutex = Mutex()

    init {
        screenCache.lastState?.let { _state.value = it.copy(isLoading = true) }
        if (initialPeriod != null) {
            _state.value = _state.value.copy(range = initialPeriod.range, selectedYear = initialPeriod.year, selectedMonth = initialPeriod.month)
        }
        observationJob = screenModelScope.launch {
            analyticsRepository.observeSnapshots().collect { source ->
                snapshot = source
                _state.value = _state.value.copy(availableYears = source.availableYears,
                    availableMonthsByYear = source.availableMonthsByYear)
                recalculate()
            }
        }
    }

    override fun onDispose() {
        super.onDispose()
        observationJob?.cancel()
        observationJob = null
        calculationJob?.cancel()
        calculationJob = null
        snapshot = null
    }

    fun setEntityType(type: StatEntityType) {
        if (_state.value.entityType == type) return
        _state.value = _state.value.copy(entityType = type)
        recalculate()
    }

    fun setMetric(metric: StatMetric) {
        if (_state.value.metric == metric) return
        _state.value = _state.value.copy(metric = metric)
        recalculate()
    }

    fun setRange(range: StatRange, year: Int? = null, month: Int? = null) {
        val current = _state.value
        val next = current.copy(range = range, selectedYear = year, selectedMonth = month)
        if (next == current) return
        _state.value = next
        recalculate()
    }

    private fun recalculate() {
        val source = snapshot ?: return
        val input = _state.value
        _state.value = input.copy(isUpdating = !input.isLoading)
        calculationJob?.cancel()
        calculationJob = screenModelScope.launch {
            val result = calculationMutex.withLock {
                withContext(calculationDispatcher) { compute(source, input) }
            }
            _state.value = result
            screenCache.lastState = result
        }
    }

    private suspend fun compute(source: AnalyticsSnapshot, input: StatisticsState): StatisticsState {
        val (range, year, month) = AnalyticsFilters.normalizeRangeSelection(input.range,
            input.selectedYear, input.selectedMonth, source.availableYears, source.availableMonthsByYear)
        val period = StatisticsPeriod(range, year, if (range == StatRange.MONTH) month else null)
        val data = resultCache.getOrCompute(source, period) {
            val filtered = AnalyticsFilters.filterMoviesByRange(source.viewings, range, year, month)
            currentCoroutineContext().ensureActive()
            val uniqueMovies = filtered.distinctBy { it.id }
            val ratings = uniqueMovies.mapNotNull { it.rating }
            StatisticsPeriodData(filtered, StatisticsState(
                isLoading = false,
                totalMovies = uniqueMovies.size,
                totalViewings = filtered.size,
                undatedViewings = filtered.count { it.watchedDate == null },
                unknownRuntimeViewings = filtered.count { (it.runtimeMinutes ?: 0) <= 0 },
                totalHours = filtered.sumOf { (it.runtimeMinutes ?: 0).coerceAtLeast(0) } / 60.0,
                averageRating = if (ratings.isEmpty()) 0.0 else ratings.average(),
                totalRevenue = uniqueMovies.sumOf { it.revenue ?: 0L }
            ))
        }
        val normalized = data.summary.copy(entityType = input.entityType, metric = input.metric,
            range = range, selectedYear = year, selectedMonth = period.month,
            availableYears = source.availableYears, availableMonthsByYear = source.availableMonthsByYear)
        val baseRows = resultCache.getOrCompute(source, StatisticsRows(period, input.entityType)) {
            getBaseRows(data.movies, normalized)
        }
        currentCoroutineContext().ensureActive()
        return normalized.copy(rows = baseRows[AnalyticsSharedModels.AnalyticsEntityMetric.valueOf(input.metric.name)])
    }

    private suspend fun getBaseRows(
        filtered: List<Movie>,
        state: StatisticsState
    ): AnalyticsEntityAggregator.Rankings {
        currentCoroutineContext().ensureActive()
        val rows = when (state.entityType) {
            StatEntityType.DIRECTORS -> AnalyticsEntityAggregator.rankings(
                movies = filtered,
                minimumRatedCount = 3,
                selector = { movie -> movie.directors },
                nameOf = { person -> person.name },
                photoOf = { person -> person.profilePath }
            )

            StatEntityType.ACTORS -> AnalyticsEntityAggregator.rankings(
                movies = filtered,
                minimumRatedCount = 3,
                selector = { movie -> movie.actors ?: emptyList() },
                nameOf = { person -> person.name },
                photoOf = { person -> person.profilePath }
            )

            StatEntityType.GENRES -> AnalyticsEntityAggregator.rankings(
                movies = filtered,
                minimumRatedCount = 3,
                selector = { movie -> movie.genres ?: emptyList() },
                nameOf = { value -> value }
            )

            StatEntityType.STUDIOS -> AnalyticsEntityAggregator.rankings(
                movies = filtered,
                minimumRatedCount = 3,
                selector = { movie -> movie.studios ?: emptyList() },
                nameOf = { value -> value }
            )

            StatEntityType.COUNTRIES -> AnalyticsEntityAggregator.rankings(
                movies = filtered,
                minimumRatedCount = 3,
                selector = { movie -> movie.productionCountries ?: emptyList() },
                nameOf = { value -> value }
            )
        }

        return rows
    }

}
