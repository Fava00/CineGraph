package com.martonegyed.presentation.screens.insights

import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.domain.model.Movie
import com.martonegyed.presentation.analytics.AnalyticsFilters
import com.martonegyed.domain.repository.AnalyticsRepository
import com.martonegyed.presentation.analytics.AnalyticsSharedModels
import com.martonegyed.presentation.analytics.StatRange
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.presentation.analytics.AnalyticsResultCache
import com.martonegyed.presentation.analytics.AnalyticsPeriod
import com.martonegyed.presentation.analytics.AnalyticsCacheKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate


data class DecadeBucket(
    val label: String,
    val count: Int
)

data class InsightsState(
    val isInitialLoading: Boolean = true,
    val isRangeLoading: Boolean = true,
    val isSectionLoading: Boolean = false,

    val selectedMode: InsightMode = InsightMode.RATINGS,
    val selectedRange: StatRange = StatRange.ALL_TIME,
    val selectedYear: Int? = null,
    val selectedMonth: Int? = null,

    val ratingDistribution: List<RatingBucket> = emptyList(),
    val selectedDuoType: DuoType = DuoType.ACTOR_DIRECTOR,
    val topDuos: List<DuoRow> = emptyList(),
    val decadeBuckets: List<DecadeBucket> = emptyList(),
    val habitsSummary: HabitsSummary = HabitsSummary(),
    val mapCountries: List<AnalyticsSharedModels.MapCountryRow> = emptyList(),

    val availableYears: List<Int> = emptyList(),
    val availableMonthsByYear: Map<Int, List<Int>> = emptyMap()
)

data class WeekdayBucket(
    val day: DayOfWeek,
    val label: String,
    val count: Int
)

data class HabitsSummary(
    val totalWatches: Int = 0,
    val datedWatches: Int = 0,
    val rewatchCount: Int = 0,
    val rewatchPercent: Int = 0,
    val favoriteWeekdayLabel: String = "—",
    val favoriteWeekdayCount: Int = 0,
    val weekendCount: Int = 0,
    val weekendPercent: Int = 0,
    val weekdayBuckets: List<WeekdayBucket> = emptyList()
)

class InsightsCache {
    var lastState: InsightsState? = null
}

data class InsightComputedData(
    val ratingDistribution: List<RatingBucket> = emptyList(),
    val decadeBuckets: List<DecadeBucket> = emptyList(),
    val habitsSummary: HabitsSummary = HabitsSummary()
)


private data class InsightsPeriod(val range: StatRange, val year: Int?, val month: Int?) : AnalyticsCacheKey<InsightComputedData> {
    override fun dependencies(source: AnalyticsSnapshot): Any = AnalyticsPeriod(range, year, month).insights(source)
}
private data class InsightsDuos(val period: InsightsPeriod, val type: DuoType) : AnalyticsCacheKey<List<DuoRow>> {
    override fun dependencies(source: AnalyticsSnapshot): Any =
        AnalyticsPeriod(period.range, period.year, period.month).duos(source, type == DuoType.ACTOR_DIRECTOR)
}
private data class InsightsMap(val period: InsightsPeriod) : AnalyticsCacheKey<List<AnalyticsSharedModels.MapCountryRow>> {
    override fun dependencies(source: AnalyticsSnapshot): Any =
        AnalyticsPeriod(period.range, period.year, period.month).movies(source)
            .distinctBy { it.id }.map { it.id to it.productionCountries }
}

class InsightsScreenModel(
    private val analyticsRepository: AnalyticsRepository,
    private val calculationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val resultCache: AnalyticsResultCache = AnalyticsResultCache(),
    private val screenCache: InsightsCache = InsightsCache(),
    parentJob: kotlinx.coroutines.Job? = null,
    private val initialMode: InsightMode? = null,
    initialPeriod: InsightPeriod? = null
) : LibraryScreenModel(parentJob) {
    private val _state = MutableStateFlow(InsightsState(
        selectedMode = initialMode ?: InsightMode.RATINGS,
        selectedRange = initialPeriod?.range ?: StatRange.ALL_TIME,
        selectedYear = initialPeriod?.year,
        selectedMonth = initialPeriod?.month
    ))
    val state = _state.asStateFlow()
    private var snapshot: AnalyticsSnapshot? = null
    private var observationJob: Job? = null
    private var calculationJob: Job? = null
    private val calculationMutex = Mutex()

    init {
        if (initialMode == null && initialPeriod == null) {
            screenCache.lastState?.let { _state.value = it.copy(isInitialLoading = true) }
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

    fun setMode(mode: InsightMode) {
        if (_state.value.selectedMode == mode) return
        _state.value = _state.value.copy(selectedMode = mode)
        recalculate()
    }

    fun setRange(range: StatRange, year: Int? = null, month: Int? = null) {
        val current = _state.value
        val next = current.copy(selectedRange = range, selectedYear = year, selectedMonth = month)
        if (next == current) return
        _state.value = next
        recalculate()
    }

    fun setDuoType(type: DuoType) {
        if (_state.value.selectedDuoType == type) return
        _state.value = _state.value.copy(selectedDuoType = type)
        recalculate()
    }

    private fun recalculate() {
        val source = snapshot ?: return
        val input = _state.value.copy(isSectionLoading = true)
        _state.value = input
        calculationJob?.cancel()
        calculationJob = screenModelScope.launch {
            val result = calculationMutex.withLock {
                withContext(calculationDispatcher) { compute(source, input) }
            }
            _state.value = result
            if (initialMode == null) screenCache.lastState = result
        }
    }

    private suspend fun compute(source: AnalyticsSnapshot, input: InsightsState): InsightsState {
        val (range, year, month) = AnalyticsFilters.normalizeRangeSelection(input.selectedRange,
            input.selectedYear, input.selectedMonth, source.availableYears, source.availableMonthsByYear)
        val period = InsightsPeriod(range, year, month)
        val mode = input.selectedMode
        val computed = if (initialMode == null || (mode != InsightMode.DUOS && mode != InsightMode.MAP)) {
            resultCache.getOrCompute(source, period) {
                val filtered = AnalyticsFilters.filterMoviesByRange(source.viewings, range, year, month)
                val uniqueMovies = filtered.distinctBy { it.id }
                currentCoroutineContext().ensureActive()
                InsightComputedData(computeRatingDistribution(uniqueMovies), computeDecadeBreakdown(uniqueMovies), computeHabits(filtered))
            }
        } else InsightComputedData()
        val mapCountries = if (initialMode == null || mode == InsightMode.MAP) {
            resultCache.getOrCompute(source, InsightsMap(period)) {
                AnalyticsFilters.computeMapCountries(AnalyticsPeriod(range, year, month).movies(source).distinctBy { it.id })
            }
        } else emptyList()
        val duos = if (mode == InsightMode.DUOS) {
            resultCache.getOrCompute(source, InsightsDuos(period, input.selectedDuoType)) {
                val filtered = AnalyticsFilters.filterMoviesByRange(source.viewings, range, year, month)
                computeDuosInMemory(filtered.distinctBy { it.id }, input.selectedDuoType)
            }
        } else emptyList()
        return input.copy(isInitialLoading = false, isRangeLoading = false, isSectionLoading = false,
            selectedRange = range, selectedYear = year, selectedMonth = month,
            availableYears = source.availableYears, availableMonthsByYear = source.availableMonthsByYear,
            ratingDistribution = computed.ratingDistribution, decadeBuckets = computed.decadeBuckets,
            habitsSummary = computed.habitsSummary, mapCountries = mapCountries, topDuos = duos)
    }

    private fun computeRatingDistribution(
        movies: List<Movie>
    ): List<RatingBucket> {
        val labels = listOf("0.5", "1.0", "1.5", "2.0", "2.5", "3.0", "3.5", "4.0", "4.5", "5.0")

        val counts = labels.associateWith { 0 }.toMutableMap()

        movies.forEach { movie ->
            val rating = movie.rating ?: return@forEach
            val normalized = (rating * 2.0).toInt() / 2.0
            val key = if (normalized % 1.0 == 0.0) "${normalized.toInt()}.0" else normalized.toString()
            if (counts.containsKey(key)) {
                counts[key] = counts.getValue(key) + 1
            }
        }

        return labels.map { label ->
            RatingBucket(label = label, count = counts[label] ?: 0)
        }
    }

    private fun computeDecadeBreakdown(
        movies: List<Movie>
    ): List<DecadeBucket> {
        return movies
            .mapNotNull { movie ->
                val year = movie.year
                if (year <= 0) null else (year / 10) * 10
            }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedBy { it.key }
            .map { (decade, count) ->
                DecadeBucket(
                    label = "${decade}s",
                    count = count
                )
            }
    }

    private fun computeHabits(
        movies: List<Movie>
    ): HabitsSummary {
        val orderedDays = listOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
            DayOfWeek.SUNDAY
        )

        val dayCounts = orderedDays.associateWith { 0 }.toMutableMap()

        val parsedDays = movies.mapNotNull { movie ->
            val raw = movie.watchedDate ?: return@mapNotNull null
            runCatching { LocalDate.parse(raw).dayOfWeek }.getOrNull()
        }

        parsedDays.forEach { day ->
            dayCounts[day] = dayCounts.getValue(day) + 1
        }

        val weekdayBuckets = orderedDays.map { day ->
            WeekdayBucket(
                day = day,
                label = day.toShortLabel(),
                count = dayCounts.getValue(day)
            )
        }

        val totalWatches = movies.size
        val datedWatches = weekdayBuckets.sumOf { it.count }
        val rewatchCount = movies.count { it.isRewatch }
        val favorite = weekdayBuckets.maxByOrNull { it.count }?.takeIf { it.count > 0 }
        val weekendCount = weekdayBuckets
            .filter { it.day == DayOfWeek.SATURDAY || it.day == DayOfWeek.SUNDAY }
            .sumOf { it.count }

        return HabitsSummary(
            totalWatches = totalWatches,
            datedWatches = datedWatches,
            rewatchCount = rewatchCount,
            rewatchPercent = if (totalWatches == 0) 0 else ((rewatchCount * 100f) / totalWatches).toInt(),
            favoriteWeekdayLabel = favorite?.label ?: "—",
            favoriteWeekdayCount = favorite?.count ?: 0,
            weekendCount = weekendCount,
            weekendPercent = if (datedWatches == 0) 0 else ((weekendCount * 100f) / datedWatches).toInt(),
            weekdayBuckets = weekdayBuckets
        )
    }

    private fun DayOfWeek.toShortLabel(): String = when (this) {
        DayOfWeek.MONDAY -> "Mon"
        DayOfWeek.TUESDAY -> "Tue"
        DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"
        DayOfWeek.FRIDAY -> "Fri"
        DayOfWeek.SATURDAY -> "Sat"
        DayOfWeek.SUNDAY -> "Sun"
    }

    private suspend fun computeDuosInMemory(
        movies: List<Movie>,
        type: DuoType
    ): List<DuoRow> {
        data class DuoAcc(
            var count: Int = 0,
            var leftPhotoPath: String? = null,
            var rightPhotoPath: String? = null
        )

        val duoMap = linkedMapOf<Pair<String, String>, DuoAcc>()
        val casts = if (type == DuoType.ACTOR_ACTOR) movies.map { movie ->
            currentCoroutineContext().ensureActive()
            movie.actors.orEmpty().mapNotNull { person ->
                person.name?.trim()?.takeIf { it.isNotEmpty() }?.let { it to person.profilePath }
            }.distinctBy { it.first }.take(60)
        } else emptyList()
        val actorFilmCounts = mutableMapOf<String, Int>()
        casts.forEach { cast ->
            currentCoroutineContext().ensureActive()
            cast.forEach { (name, _) -> actorFilmCounts[name] = (actorFilmCounts[name] ?: 0) + 1 }
        }

        movies.forEachIndexed { index, movie ->
            currentCoroutineContext().ensureActive()
            when (type) {
                DuoType.ACTOR_ACTOR -> {
                    val actors = casts[index].filter { actorFilmCounts.getValue(it.first) >= 2 }

                    for (i in actors.indices) {
                        for (j in i + 1 until actors.size) {
                            val (nameA, photoA) = actors[i]
                            val (nameB, photoB) = actors[j]
                            val key = if (nameA <= nameB) nameA to nameB else nameB to nameA

                            val acc = duoMap.getOrPut(key) { DuoAcc() }
                            acc.count++

                            if (key.first == nameA) {
                                if (acc.leftPhotoPath == null) acc.leftPhotoPath = photoA
                                if (acc.rightPhotoPath == null) acc.rightPhotoPath = photoB
                            } else {
                                if (acc.leftPhotoPath == null) acc.leftPhotoPath = photoB
                                if (acc.rightPhotoPath == null) acc.rightPhotoPath = photoA
                            }
                        }
                    }
                }

                DuoType.ACTOR_DIRECTOR -> {
                    val actors = movie.actors
                        .orEmpty()
                        .mapNotNull { person ->
                            val name = person.name?.trim()
                            name?.let { if (it.isBlank()) null else name to person.profilePath }
                        }
                        .distinctBy { it.first }

                    val directors = movie.crew
                        .orEmpty()
                        .filter { it.job == "Director" }
                        .mapNotNull { person ->
                            val name = person.name?.trim()
                            name?.let { if (it.isBlank()) null else name to person.profilePath }
                        }
                        .distinctBy { it.first }

                    for ((actorName, actorPhoto) in actors) {
                        for ((directorName, directorPhoto) in directors) {
                            if (actorName == directorName) continue

                            val key = actorName to directorName
                            val acc = duoMap.getOrPut(key) { DuoAcc() }
                            acc.count++

                            if (acc.leftPhotoPath == null) acc.leftPhotoPath = actorPhoto
                            if (acc.rightPhotoPath == null) acc.rightPhotoPath = directorPhoto
                        }
                    }
                }
            }
        }

        return duoMap
            .asSequence()
            .filter { it.value.count >= 2 }
            .map { (pair, acc) ->
                DuoRow(
                    leftName = pair.first,
                    rightName = pair.second,
                    count = acc.count,
                    leftPhotoPath = acc.leftPhotoPath,
                    rightPhotoPath = acc.rightPhotoPath
                )
            }
            .sortedWith(
                compareByDescending<DuoRow> { it.count }
                    .thenBy { it.leftName }
                    .thenBy { it.rightName }
            )
            .take(50)
            .toList()
    }

}
