package com.martonegyed.presentation.screens.yearinreview

import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.core.ui.languageDisplayName
import com.martonegyed.presentation.analytics.AnalyticsFilters
import com.martonegyed.domain.model.Movie
import com.martonegyed.presentation.analytics.AnalyticsEntityAggregator
import com.martonegyed.domain.repository.AnalyticsRepository
import com.martonegyed.presentation.analytics.AnalyticsSharedModels
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.presentation.analytics.AnalyticsResultCache
import com.martonegyed.presentation.analytics.AnalyticsCacheKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlin.collections.emptyList

private data class WrappedYear(val year: Int?) : AnalyticsCacheKey<YearInReviewState> {
    override fun dependencies(source: AnalyticsSnapshot): Any = AnalyticsFilters.filterMoviesByYear(source.viewings, year)
}

class YearInReviewScreenModel(
    private val analyticsRepository: AnalyticsRepository,
    private val calculationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val resultCache: AnalyticsResultCache = AnalyticsResultCache(),
    parentJob: kotlinx.coroutines.Job? = null
) : LibraryScreenModel(parentJob) {
    private val _state = MutableStateFlow(YearInReviewState())
    val state = _state.asStateFlow()
    private var snapshot: AnalyticsSnapshot? = null
    private var observationJob: Job? = null
    private var calculationJob: Job? = null
    private val calculationMutex = Mutex()

    init {
        observationJob = screenModelScope.launch {
            analyticsRepository.observeSnapshots().collect { source ->
                snapshot = source
                _state.value = _state.value.copy(availableYears = source.availableYears)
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

    fun setYear(year: Int) {
        if (_state.value.selectedYear == year) return
        _state.value = _state.value.copy(selectedYear = year)
        recalculate()
    }

    private fun recalculate() {
        val source = snapshot ?: return
        val year = AnalyticsFilters.normalizeYear(_state.value.selectedYear, source.availableYears)
        _state.value = _state.value.copy(isUpdating = !_state.value.isLoading)
        calculationJob?.cancel()
        calculationJob = screenModelScope.launch {
            val result = calculationMutex.withLock {
                withContext(calculationDispatcher) {
                resultCache.getOrCompute(source, WrappedYear(year)) {
                    compute(source.viewings, YearInReviewState(isLoading = false,
                        selectedYear = year, availableYears = source.availableYears))
                }
            }
            }
            _state.value = if (result.availableYears == source.availableYears) result
                else result.copy(availableYears = source.availableYears)
        }
    }

    private suspend fun compute(
        movies: List<Movie>,
        state: YearInReviewState
    ): YearInReviewState {
        val year = state.selectedYear ?: return emptyYearState(state)

        val filtered = AnalyticsFilters.filterMoviesByYear(movies, year)
        if (filtered.isEmpty()) {
            return emptyYearState(state)
        }

        val totalMinutes = filtered.sumOf { it.runtimeMinutes ?: 0 }
        val uniqueMovies = filtered.distinctBy { it.id }
        val ratings = uniqueMovies.mapNotNull { it.rating }
        val averageRating = ratings.takeIf { it.isNotEmpty() }?.average()


        val highestRatedByUser = uniqueMovies
            .filter { (it.rating ?: 0.0) > 0.0 }
            .sortedWith(
                compareByDescending<Movie> { it.rating ?: 0.0 }
                    .thenByDescending { it.watchedDate ?: "" }
            )
            .take(10)

        val highestRatedByTmdb = uniqueMovies
            .filter { (it.tmdbVoteAverage ?: 0.0) > 0.0 }
            .sortedByDescending { it.tmdbVoteAverage ?: 0.0 }
            .take(10)

        val lowestRatedByTmdb = uniqueMovies
            .filter { (it.tmdbVoteAverage ?: 0.0) > 0.0 }
            .sortedBy { it.tmdbVoteAverage ?: Double.MAX_VALUE }
            .take(10)

        val watchedOrdered = filtered
            .filter { !it.watchedDate.isNullOrBlank() }
            .sortedBy { it.watchedDate }

        val firstMovie = watchedOrdered.firstOrNull()?.let {
            WatchedMovieRow(movie = it, watchedDate = it.watchedDate.orEmpty())
        }

        val lastMovie = watchedOrdered.lastOrNull()?.let {
            WatchedMovieRow(movie = it, watchedDate = it.watchedDate.orEmpty())
        }

        val parsedDates = filtered.mapNotNull { movie ->
            val raw = movie.watchedDate ?: return@mapNotNull null
            runCatching { LocalDate.parse(raw) }.getOrNull()
        }

        val orderedDays = listOf(
            DayOfWeek.MONDAY,
            DayOfWeek.TUESDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.THURSDAY,
            DayOfWeek.FRIDAY,
            DayOfWeek.SATURDAY,
            DayOfWeek.SUNDAY
        )

        val moviesByDay = orderedDays.map { day ->
            WeekdayCountRow(
                label = day.shortLabel(),
                count = parsedDates.count { it.dayOfWeek == day }
            )
        }

        val moviesByWeek = parsedDates
            .groupingBy { ((it.dayOfYear - 1) / 7) + 1 }
            .eachCount()
            .entries
            .sortedBy { it.key }
            .map { WeekCountRow(week = it.key, count = it.value) }

        val milestoneTargets = buildList {
            add(1)
            var value = 50
            while (value <= watchedOrdered.size) {
                add(value)
                value += 50
            }
        }

        val milestones = milestoneTargets.mapNotNull { target ->
            watchedOrdered.getOrNull(target - 1)?.let { movie ->
                MilestoneMovieRow(
                    milestone = target,
                    movie = movie,
                    watchedDate = movie.watchedDate.orEmpty()
                )
            }
        }

        currentCoroutineContext().ensureActive()
        val actorRows = AnalyticsEntityAggregator.rankings(
            limit = 20,
            metrics = setOf(AnalyticsSharedModels.AnalyticsEntityMetric.COUNT, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING),
            movies = filtered,
            selector = { it.actors.orEmpty() },
            nameOf = { it.name },
            photoOf = { it.profilePath }
        )

        val directorRows = AnalyticsEntityAggregator.rankings(
            limit = 20,
            metrics = setOf(AnalyticsSharedModels.AnalyticsEntityMetric.COUNT, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING),
            movies = filtered,
            selector = { it.crew.orEmpty().filter { person -> person.job == "Director" } },
            nameOf = { it.name },
            photoOf = { it.profilePath }
        )

        val genreRows = AnalyticsEntityAggregator.aggregate(
            movies = filtered,
            selector = { it.genres.orEmpty() },
            nameOf = { it }
        )

        val languageRows = AnalyticsEntityAggregator.aggregate(
            movies = filtered,
            selector = { listOfNotNull(it.originalLanguage) },
            nameOf = { code -> languageDisplayName(code) }
        )

        val countryRows = AnalyticsEntityAggregator.aggregate(
            movies = filtered,
            selector = { it.productionCountries.orEmpty() },
            nameOf = { it }
        )

        val releasedThisYear = uniqueMovies.count { it.year == year }
        val olderTitles = uniqueMovies.count { it.year in 1 until year }

        return state.copy(
            isLoading = false,
            hero = YearHeroSummary(
                filmCount = uniqueMovies.size,
                viewingCount = filtered.size,
                hoursWatched = totalMinutes / 60,
                averageRating = averageRating,
                totalRevenue = uniqueMovies.sumOf { it.revenue ?: 0L }
            ),
            mostWatchedDirector = directorRows[AnalyticsSharedModels.AnalyticsEntityMetric.COUNT].firstOrNull(),
            mostWatchedActor = actorRows[AnalyticsSharedModels.AnalyticsEntityMetric.COUNT].firstOrNull(),
            highestRatedByUser = highestRatedByUser,
            highestRatedByTmdb = highestRatedByTmdb,
            lowestRatedByTmdb = lowestRatedByTmdb,
            moviesByWeek = moviesByWeek,
            moviesByDay = moviesByDay,
            milestones = milestones,
            firstMovie = firstMovie,
            lastMovie = lastMovie,
            genreRankingByCount = AnalyticsEntityAggregator
                .sortCancellable(genreRows, AnalyticsSharedModels.AnalyticsEntityMetric.COUNT)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            genreRankingByAverageRating = AnalyticsEntityAggregator
                .sortCancellable(genreRows, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            /*centuryRankingByCount = AnalyticsEntityAggregator
                .sort(centuryRows, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            centuryRankingByAverageRating = AnalyticsEntityAggregator
                .sort(centuryRows, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },*/
            languageRankingByCount = AnalyticsEntityAggregator
                .sortCancellable(languageRows, AnalyticsSharedModels.AnalyticsEntityMetric.COUNT)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            languageRankingByAverageRating = AnalyticsEntityAggregator
                .sortCancellable(languageRows, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            newVsOld = listOf(
                PieSliceRow(label = "Released in $year", count = releasedThisYear),
                PieSliceRow(label = "Older titles", count = olderTitles)
            ).filter { it.count > 0 },
            rewatchesVsFirstTime = listOf(
                PieSliceRow(label = "First-time", count = filtered.count { !it.isRewatch }),
                PieSliceRow(label = "Rewatch", count = filtered.count { it.isRewatch })
            ).filter { it.count > 0 },
            actorRankingByCount = actorRows[AnalyticsSharedModels.AnalyticsEntityMetric.COUNT]
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = null) },

            actorRankingByAverageRating = actorRows[AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING]
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            directorRankingByCount = directorRows[AnalyticsSharedModels.AnalyticsEntityMetric.COUNT]
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            directorRankingByAverageRating = directorRows[AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING]
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            countryRankingByCount = AnalyticsEntityAggregator
                .sortCancellable(countryRows, AnalyticsSharedModels.AnalyticsEntityMetric.COUNT)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            countryRankingByAverageRating = AnalyticsEntityAggregator
                .sortCancellable(countryRows, AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING)
                .take(20)
                .map { RankRow(label = it.name, count = it.count, averageRating = it.avgRating) },
            mapCountries = AnalyticsFilters.computeMapCountries(filtered)
        )
    }

    private fun DayOfWeek.shortLabel(): String = when (this) {
        DayOfWeek.MONDAY -> "Mon"
        DayOfWeek.TUESDAY -> "Tue"
        DayOfWeek.WEDNESDAY -> "Wed"
        DayOfWeek.THURSDAY -> "Thu"
        DayOfWeek.FRIDAY -> "Fri"
        DayOfWeek.SATURDAY -> "Sat"
        DayOfWeek.SUNDAY -> "Sun"
    }

    private fun centuryLabel(year: Int): String {
        val century = ((year - 1) / 100) + 1
        return "${century}th century"
    }
}
