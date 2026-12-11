package com.martonegyed.presentation.screens.movies

import com.martonegyed.domain.model.MovieCollectionRow
import com.martonegyed.domain.model.MovieFilterType
import com.martonegyed.domain.model.MovieListType
import com.martonegyed.domain.repository.MovieCollectionRepository
import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.components.common.CollectionEntityType
import com.martonegyed.presentation.screens.movies.CollectionType.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.collections.emptyList
import kotlin.math.abs

enum class CollectionType(val title: String) {
    LIBRARY("My Movies"),
    WATCHLIST("Watchlist"),
    CUSTOM_LIST("List"),
    BY_ENTITY("Movies"),
    BY_DECADE("Movies in this decade"),
    BY_RATING("Movies with this rating"),
    BY_DUO("Movies with this Duo"),
    CACHED("Cached Movies")
}

class MovieCollectionScreenModel(
    private val repository: MovieCollectionRepository,
    parentJob: kotlinx.coroutines.Job? = null
) : LibraryScreenModel(parentJob) {
    private sealed interface CollectionRequest {
        object Library : CollectionRequest
        object Watchlist : CollectionRequest
        object Cached : CollectionRequest
        data class CustomList(val id: Long, val ranked: Boolean) : CollectionRequest

        data class ByEntity(
            val entityType: CollectionEntityType,
            val entityName: String,
            val range: StatRange,
            val year: Int?,
            val month: Int?
        ) : CollectionRequest

        data class ByDecade(
            val decadeStart: Int,
            val range: StatRange = StatRange.ALL_TIME,
            val year: Int? = null,
            val month: Int? = null
        ) : CollectionRequest

        data class ByRating(
            val rating: Double,
            val range: StatRange = StatRange.ALL_TIME,
            val year: Int? = null,
            val month: Int? = null
        ) : CollectionRequest

        data class ByDuo(
            val firstName: String,
            val secondName: String,
            val firstJob: String? = null,
            val secondJob: String? = null,
            val range: StatRange = StatRange.ALL_TIME,
            val year: Int? = null,
            val month: Int? = null
        ) : CollectionRequest
    }

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _displayedMovies = MutableStateFlow<List<MovieCollectionRow>>(emptyList())
    val displayedMovies = _displayedMovies.asStateFlow()

    private val _isCollectionEmpty = MutableStateFlow<Boolean?>(null)
    val isCollectionEmpty = _isCollectionEmpty.asStateFlow()

    private val _isGrid = MutableStateFlow(true)
    val isGrid = _isGrid.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()


    private val _sort = MutableStateFlow(CollectionSort())
    internal val sort = _sort.asStateFlow()

    private val _filters = MutableStateFlow(CollectionFilters())
    internal val filters = _filters.asStateFlow()

    private val _currentListType = MutableStateFlow(MovieListType.WATCHED)
    val currentListType = _currentListType.asStateFlow()

    private var currentRequest: CollectionRequest = CollectionRequest.Library
    private val allMovies = MutableStateFlow<List<MovieCollectionRow>>(emptyList())
    internal val collectionMovies = allMovies.asStateFlow()
    private var dbJob: Job? = null


    init {
        println("🐛 DEBUG MODEL: ✨ ÚJ ScreenModel példány jött létre a memóriában!")
    }

    override fun onDispose() {
        super.onDispose()
        println("🐛 DEBUG MODEL: 🗑️ ScreenModel megsemmisítve (Kuka)!")
        super.onDispose()
    }

    fun initCollection(type: CollectionType) {
        val request = when (type) {
            LIBRARY -> CollectionRequest.Library
            WATCHLIST -> CollectionRequest.Watchlist
            CACHED -> CollectionRequest.Cached
            BY_DECADE, BY_ENTITY, BY_RATING, BY_DUO, CUSTOM_LIST ->
                error("Use the typed init function for $type")
        }
        setRequest(request)
    }

    fun initCustomList(id: Long, ranked: Boolean) = setRequest(CollectionRequest.CustomList(id, ranked))

    fun initCollectionForDecade(
        decadeStart: Int,
        range: StatRange = StatRange.ALL_TIME,
        year: Int? = null,
        month: Int? = null
    ) {
        setRequest(
            CollectionRequest.ByDecade(
                decadeStart = decadeStart,
                range = range,
                year = year,
                month = month
            ),
            forceReload = true
        )
    }

    fun initCollectionForEntity(
        entityType: CollectionEntityType,
        entityName: String,
        range: StatRange,
        year: Int?,
        month: Int?
    ) {
        setRequest(
            CollectionRequest.ByEntity(
                entityType = entityType,
                entityName = entityName,
                range = range,
                year = year,
                month = month
            ),
            forceReload = true
        )
    }

    fun initCollectionForRating(
        rating: Double,
        range: StatRange = StatRange.ALL_TIME,
        year: Int? = null,
        month: Int? = null
    ) {
        setRequest(
            CollectionRequest.ByRating(
                rating = rating,
                range = range,
                year = year,
                month = month
            ),
            forceReload = true
        )
    }

    fun initCollectionForDuo(
        firstName: String,
        secondName: String,
        firstJob: String? = null,
        secondJob: String? = null,
        range: StatRange = StatRange.ALL_TIME,
        year: Int? = null,
        month: Int? = null
    ) {
        setRequest(
            CollectionRequest.ByDuo(
                firstName = firstName,
                secondName = secondName,
                firstJob = firstJob,
                secondJob = secondJob,
                range = range,
                year = year,
                month = month
            ),
            forceReload = true
        )
    }

    fun switchListType(listType: MovieListType) {
        if (_currentListType.value == listType) return
        val previousListType = _currentListType.value
        _currentListType.value = listType

        if (supportsListToggle(currentRequest)) {
            _filters.value = when (listType) {
                MovieListType.WATCHED -> _filters.value.copy(watched = FilterChoice.ANY)
                MovieListType.WATCHLIST -> _filters.value.copy(watchlist = FilterChoice.ANY)
            }
            if (_sort.value.option == defaultSortFor(previousListType == MovieListType.WATCHLIST)) {
                _sort.value = CollectionSort(defaultSortFor(listType == MovieListType.WATCHLIST))
            }
            reloadMovies()
        }
    }

    fun toggleGrid() {
        _isGrid.value = !_isGrid.value
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        applyFiltersAndSort()
    }

    fun updateSort(option: SortOption) {
        applyControls(CollectionSort(option), _filters.value)
    }

    internal fun applyControls(sort: CollectionSort, filters: CollectionFilters) {
        _sort.value = sort
        _filters.value = filters
        applyFiltersAndSort()
    }

    private fun setRequest(request: CollectionRequest, forceReload: Boolean = false) {
        if (!forceReload && currentRequest == request && dbJob?.isActive == true) return
        if (currentRequest != request) {
            _isCollectionEmpty.value = null
            if (request is CollectionRequest.CustomList && (currentRequest as? CollectionRequest.CustomList)?.id != request.id) {
                allMovies.value = emptyList()
                _displayedMovies.value = emptyList()
                _filters.value = CollectionFilters()
                _searchQuery.value = ""
            }
            val isWatchlist = request == CollectionRequest.Watchlist
            _currentListType.value = if (isWatchlist) MovieListType.WATCHLIST else MovieListType.WATCHED
            val option = if (request is CollectionRequest.CustomList) {
                if (request.ranked) SortOption.LIST_RANK else SortOption.LIST_ORDER
            } else defaultSortFor(isWatchlist)
            _sort.value = CollectionSort(option)
        }
        currentRequest = request
        reloadMovies()
    }

    private fun reloadMovies() {
        dbJob?.cancel()

        dbJob = screenModelScope.launch {
            when (val request = currentRequest) {
                CollectionRequest.Library,
                CollectionRequest.Cached,
                CollectionRequest.Watchlist,
                is CollectionRequest.CustomList -> observeReactiveCollection(request)


                is CollectionRequest.ByEntity,
                is CollectionRequest.ByDecade,
                is CollectionRequest.ByRating,
                is CollectionRequest.ByDuo -> loadSnapshotCollection(request)
            }
        }
    }

    private suspend fun observeReactiveCollection(request: CollectionRequest) {
        val movies = when (request) {
            CollectionRequest.Library -> repository.observeWatchedMovies()
            CollectionRequest.Watchlist -> repository.observeWatchlistMovies()
            CollectionRequest.Cached -> repository.observeCachedMovies()
            is CollectionRequest.CustomList -> repository.observeCustomList(request.id)
            else -> error("Reactive loader called with non-reactive request: $request")
        }

        movies
            .collect { rows ->
                allMovies.value = rows
                applyFiltersAndSort()
                _isCollectionEmpty.value = rows.isEmpty()
            }
    }

    private suspend fun loadSnapshotCollection(request: CollectionRequest) {
        _isLoading.value = true
        try {
            val rows = when (request) {
                is CollectionRequest.ByEntity -> loadRowsForEntity(request)
                is CollectionRequest.ByDecade -> loadRowsForDecade(request)
                is CollectionRequest.ByRating -> loadRowsForRating(request)
                is CollectionRequest.ByDuo -> loadRowsForDuo(request)
                else -> emptyList()
            }
            allMovies.value = rows
            applyFiltersAndSort()
            _isCollectionEmpty.value = rows.isEmpty()
        } finally {
            _isLoading.value = false
        }
    }

    private suspend fun loadRowsForEntity(request: CollectionRequest.ByEntity): List<MovieCollectionRow> {
        val (startDate, endDate) = computeDateRange(request.range, request.year, request.month)
        val listTypeParam = _currentListType.value

        return when (request.entityType) {
            CollectionEntityType.DIRECTORS -> loadRowsByPerson(
                listType = listTypeParam,
                personName = request.entityName,
                job = "Director",
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.ACTORS -> loadRowsByPerson(
                listType = listTypeParam,
                personName = request.entityName,
                job = "Actor",
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.GENRES -> loadRowsByFilter(
                listType = listTypeParam,
                filterType = MovieFilterType.GENRE,
                filterName = request.entityName,
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.STUDIOS -> loadRowsByFilter(
                listType = listTypeParam,
                filterType = MovieFilterType.STUDIO,
                filterName = request.entityName,
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.COUNTRIES -> loadRowsByFilter(
                listType = listTypeParam,
                filterType = MovieFilterType.COUNTRY,
                filterName = request.entityName,
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.SCREENWRITERS -> loadRowsByPerson(
                listType = listTypeParam,
                personName = request.entityName,
                jobs = listOf("Screenplay", "Writer", "Story"),
                startDate = startDate,
                endDate = endDate
            )

            CollectionEntityType.CINEMATOGRAPHERS -> loadRowsByPerson(
                listType = listTypeParam,
                personName = request.entityName,
                job = "Director of Photography",
                startDate = startDate,
                endDate = endDate
            )
        }
    }

    private suspend fun loadRowsForDecade(request: CollectionRequest.ByDecade): List<MovieCollectionRow> {
        val start = request.decadeStart
        val endExclusive = start + 10

        return loadRowsForCurrentList(
            range = request.range,
            year = request.year,
            month = request.month
        ).filter { row ->
            row.year in start until endExclusive
        }
    }

    private suspend fun loadRowsForRating(request: CollectionRequest.ByRating): List<MovieCollectionRow> {
        val rows = loadRowsForCurrentList(request.range, request.year, request.month)
        return rows.filter { row ->
            row.userRating?.let { abs(it - request.rating) < 0.001 } == true
        }
    }

    private suspend fun loadRowsForDuo(request: CollectionRequest.ByDuo): List<MovieCollectionRow> {
        val (startDate, endDate) = computeDateRange(request.range, request.year, request.month)

        return repository.getMoviesByDuo(
            listType = _currentListType.value,
            firstName = request.firstName,
            secondName = request.secondName,
            firstJob = request.firstJob,
            secondJob = request.secondJob,
            startDate = startDate,
            endDate = endDate
        )
    }

    private suspend fun loadRowsForCurrentList(
        range: StatRange = StatRange.ALL_TIME,
        year: Int? = null,
        month: Int? = null
    ): List<MovieCollectionRow> {
        val rows = repository.getMovies(_currentListType.value)
        if (_currentListType.value == MovieListType.WATCHLIST) return rows

        val (startDate, endDate) = computeDateRange(range, year, month)
        return if (startDate == null || endDate == null) rows
        else rows.filter { row ->
            val date = row.watchedDate
            date != null && date in startDate..endDate
        }
    }

    private suspend fun loadRowsByPerson(
        listType: MovieListType,
        personName: String,
        job: String?,
        startDate: String?,
        endDate: String?
    ): List<MovieCollectionRow> =
        repository.getMoviesByPerson(listType, personName, job, startDate, endDate)

    private suspend fun loadRowsByPerson(
        listType: MovieListType,
        personName: String,
        jobs: List<String>,
        startDate: String?,
        endDate: String?
    ): List<MovieCollectionRow> =
        jobs.flatMap { job ->
            repository.getMoviesByPerson(listType, personName, job, startDate, endDate)
        }.distinctBy { it.id }

    private suspend fun loadRowsByFilter(
        listType: MovieListType,
        filterType: MovieFilterType,
        filterName: String,
        startDate: String?,
        endDate: String?
    ): List<MovieCollectionRow> =
        repository.getMoviesByFilter(listType, filterType, filterName, startDate, endDate)

    private fun computeDateRange(
        range: StatRange,
        year: Int?,
        month: Int?
    ): Pair<String?, String?> =
        when (range) {
            StatRange.ALL_TIME -> null to null
            StatRange.YEAR -> {
                val y = year ?: return null to null
                "$y-01-01" to "$y-12-31"
            }

            StatRange.MONTH -> {
                val y = year ?: return null to null
                val m = month ?: return null to null
                val mStr = m.toString().padStart(2, '0')
                "$y-$mStr-01" to "$y-$mStr-31"
            }
        }

    private fun supportsListToggle(request: CollectionRequest): Boolean =
        request is CollectionRequest.ByEntity ||
                request is CollectionRequest.ByDecade ||
                request is CollectionRequest.ByRating ||
                request is CollectionRequest.ByDuo

    private fun defaultSortFor(watchlist: Boolean): SortOption =
        if (watchlist) SortOption.DATE_ADDED else SortOption.DATE_WATCHED

    private fun applyFiltersAndSort() {
        val query = _searchQuery.value
        val filters = _filters.value
        val matching = allMovies.value.filter {
            it.name.contains(query, ignoreCase = true) && filters.matches(it)
        }
        _displayedMovies.value = _sort.value.applyTo(matching)
    }
}
