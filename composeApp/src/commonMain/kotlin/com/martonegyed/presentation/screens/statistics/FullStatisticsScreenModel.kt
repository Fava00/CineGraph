package com.martonegyed.presentation.screens.statistics

import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.domain.model.Movie
import com.martonegyed.domain.repository.AnalyticsRepository
import com.martonegyed.presentation.analytics.AnalyticsEntityAggregator
import com.martonegyed.presentation.analytics.AnalyticsFilters
import com.martonegyed.presentation.analytics.AnalyticsSharedModels.AnalyticsEntityMetric
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

data class FullStatisticsState(
    val isLoading: Boolean = true,
    val isUpdating: Boolean = false,
    val isSearching: Boolean = false,
    val query: String = "",
    val ranking: AnalyticsEntityAggregator.FullRanking? = null,
    val matches: IntArray? = null,
    val error: String? = null
)

class FullStatisticsScreenModel(
    private val repository: AnalyticsRepository,
    private val calculationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    parentJob: kotlinx.coroutines.Job? = null
) : LibraryScreenModel(parentJob) {
    private val _state = MutableStateFlow(FullStatisticsState())
    val state = _state.asStateFlow()
    private var observationJob: Job? = null
    private var searchJob: Job? = null
    private var selection: FullStatisticsScreen? = null

    fun init(screen: FullStatisticsScreen) {
        if (selection == screen && observationJob?.isActive == true) return
        selection = screen
        observationJob?.cancel()
        searchJob?.cancel()
        _state.value = FullStatisticsState(query = _state.value.query)
        observationJob = screenModelScope.launch {
            repository.observeSnapshots().collectLatest { source ->
                val previous = _state.value
                _state.value = previous.copy(
                    isLoading = previous.ranking == null,
                    isUpdating = previous.ranking != null, error = null
                )
                try {
                    val ranking = withContext(calculationDispatcher) {
                        val viewings = AnalyticsFilters.filterMoviesByRange(
                            source.viewings,
                            screen.range, screen.year, screen.month
                        )
                        buildRanking(viewings, screen)
                    }
                    searchJob?.cancel()
                    val query = _state.value.query
                    val matches = if (query.isBlank()) null else withContext(calculationDispatcher) {
                        ranking.search(query)
                    }
                    _state.value = _state.value.copy(
                        isLoading = false, isUpdating = false,
                        isSearching = false, ranking = ranking, matches = matches, error = null
                    )
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    _state.value = _state.value.copy(
                        isLoading = false, isUpdating = false,
                        isSearching = false, error = exception.message ?: "Could not load ranking"
                    )
                }
            }
        }
    }

    fun setQuery(query: String) {
        val ranking = _state.value.ranking
        searchJob?.cancel()
        if (query.isBlank()) {
            _state.value = _state.value.copy(query = query, matches = null, isSearching = false)
            return
        }
        _state.value = _state.value.copy(query = query, matches = IntArray(0), isSearching = ranking != null)
        if (ranking == null) return
        searchJob = screenModelScope.launch {
            delay(180.milliseconds)
            val matches = withContext(calculationDispatcher) { ranking.search(query) }
            if (_state.value.ranking === ranking && _state.value.query == query) {
                _state.value = _state.value.copy(matches = matches, isSearching = false)
            }
        }
    }

    override fun onDispose() {
        super.onDispose()
        observationJob?.cancel()
        observationJob = null
        searchJob?.cancel()
        searchJob = null
        _state.value = FullStatisticsState()
        selection = null
    }

    private suspend fun buildRanking(
        movies: List<Movie>,
        screen: FullStatisticsScreen
    ): AnalyticsEntityAggregator.FullRanking {
        val metric = AnalyticsEntityMetric.valueOf(screen.metric.name)
        return when (screen.entityType) {
            StatEntityType.DIRECTORS -> AnalyticsEntityAggregator.fullRanking(
                movies, { it.directors },
                { it.name }, metric, { it.profilePath })

            StatEntityType.ACTORS -> AnalyticsEntityAggregator.fullRanking(
                movies, { it.actors.orEmpty() },
                { it.name }, metric, { it.profilePath })

            StatEntityType.GENRES -> AnalyticsEntityAggregator.fullRanking(
                movies, { it.genres.orEmpty() },
                { it }, metric
            )

            StatEntityType.STUDIOS -> AnalyticsEntityAggregator.fullRanking(
                movies, { it.studios.orEmpty() },
                { it }, metric
            )

            StatEntityType.COUNTRIES -> AnalyticsEntityAggregator.fullRanking(
                movies,
                { it.productionCountries.orEmpty() }, { it }, metric
            )
        }
    }
}
