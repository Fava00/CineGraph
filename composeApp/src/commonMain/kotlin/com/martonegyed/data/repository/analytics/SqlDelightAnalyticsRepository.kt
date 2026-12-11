package com.martonegyed.data.repository.analytics

import com.martonegyed.domain.model.Movie
import kotlinx.serialization.json.Json

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.GetAnalyticsMovies
import com.martonegyed.data.database.GetAnalyticsViewingLogs
import com.martonegyed.data.database.GetCalendarViewings
import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.domain.model.Person
import com.martonegyed.domain.repository.AnalyticsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.Query
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.martonegyed.domain.repository.ViewingHistoryEntry
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class, kotlinx.coroutines.FlowPreview::class)
class SqlDelightAnalyticsRepository(
    private val database: CineGraphDatabase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) : AnalyticsRepository {
    private data class CachedSnapshot(
        val snapshot: AnalyticsSnapshot,
        val timestamp: Long,
        val revision: Long,
        val changeVersion: Long
    )

    private val cache = MutableStateFlow<CachedSnapshot?>(null)
    private val revision = MutableStateFlow(0L)
    private val mutex = Mutex()

    private data class CachedCalendar(
        val movies: List<Movie>,
        val timestamp: Long,
        val revision: Long,
        val changeVersion: Long
    )

    private val calendarCache = MutableStateFlow<CachedCalendar?>(null)
    private val calendarMutex = Mutex()
    private var snapshotVersion = 0L
    private val changeQuery = database.movieEntityQueries.analyticsChangeSignal()
    private val changeListener = Query.Listener { revision.update { it + 1 } }

    init {
        changeQuery.addListener(changeListener)
    }

    fun close() {
        changeQuery.removeListener(changeListener)
        cache.value = null
        calendarCache.value = null
    }

    override fun getCachedSnapshot(): AnalyticsSnapshot? = cache.value?.let {
        if (it.revision == revision.value && nowMillis() - it.timestamp in 0..300_000L) it.snapshot else null
    }

    override suspend fun getSnapshot(forceRefresh: Boolean): AnalyticsSnapshot = mutex.withLock {
        if (!forceRefresh) getCachedSnapshot()?.let { return@withLock it }
        if (forceRefresh) revision.update { it + 1 }
        val currentRevision = revision.value
        val previous = cache.value
        val loaded = withContext(dispatcher) {
            database.transactionWithResult {
                val changeVersion = database.analyticsChangesQueries.getVersion().executeAsOne()
                val ids = changedMovieIds(
                    previous?.changeVersion, previous?.timestamp, changeVersion, forceRefresh,
                    ((previous?.snapshot?.movies?.size ?: 0) / 2).coerceIn(1, 2500)
                )
                val snapshot = if (ids == null) loadSnapshot() else refreshSnapshot(previous!!.snapshot, ids)
                Triple(snapshot, changeVersion, if (ids == null) Any() else previous!!.snapshot.cacheScope ?: Any())
            }
        }
        val snapshot = if (!forceRefresh && previous != null && loaded.first == previous.snapshot) previous.snapshot
        else loaded.first.copy(version = ++snapshotVersion).withCacheScope(loaded.third)
        cache.value = CachedSnapshot(snapshot, nowMillis(), currentRevision, loaded.second)
        snapshot
    }

    override suspend fun invalidate() {
        revision.update { it + 1 }
    }

    override suspend fun clearCache() = mutex.withLock {
        cache.value = null
        calendarCache.value = null
        revision.update { it + 1 }
    }

    override fun observeSnapshots(): Flow<AnalyticsSnapshot> = observedRevisions { getCachedSnapshot() != null }
        .map { getSnapshot() }
        .distinctUntilChanged { previous, next -> previous === next }

    override fun observeViewingHistory(): Flow<List<ViewingHistoryEntry>> = database.viewingHistoryQueries
        .viewingHistory { viewingId, id, name, year, posterPath, tmdbId, letterboxdUri, imdbId, viewedOn, rating, isRewatch ->
            ViewingHistoryEntry(
                viewingId, Movie(
                    id = id.toInt(), name = name, year = year.toInt(), posterPath = posterPath,
                    tmdbId = tmdbId?.toIntOrNull(), letterboxdUri = letterboxdUri, imdbId = imdbId,
                    watchedDate = viewedOn, rating = rating, isRewatch = isRewatch != 0L
                )
            )
        }
        .asFlow().mapToList(dispatcher).distinctUntilChanged()

    override fun observeCalendarViewings(): Flow<List<Movie>> = observedRevisions { cachedCalendar() != null }
        .map {
            calendarMutex.withLock {
                cachedCalendar() ?: run {
                    val currentRevision = revision.value
                    val previous = calendarCache.value
                    val loaded = withContext(dispatcher) {
                        database.transactionWithResult {
                            val changeVersion = database.analyticsChangesQueries.getVersion().executeAsOne()
                            val ids =
                                changedMovieIds(previous?.changeVersion, previous?.timestamp, changeVersion, false)
                            val movies = if (ids == null) loadCalendar(null) else {
                                val affected = ids.toHashSet()
                                previous!!.movies.filter { it.id.toLong() !in affected } + loadCalendar(ids)
                            }
                            movies.sortedWith(compareBy<Movie> { it.id }.thenBy { it.watchedDate }) to changeVersion
                        }
                    }
                    val movies = previous?.movies?.takeIf { it == loaded.first } ?: loaded.first
                    calendarCache.value = CachedCalendar(movies, nowMillis(), currentRevision, loaded.second)
                    movies
                }
            }
        }
        .distinctUntilChanged { previous, next -> previous === next }

    private fun observedRevisions(hasCachedValue: () -> Boolean): Flow<Long> = flow {
        var first = true
        emitAll(revision.debounce {
            val immediately = first || hasCachedValue()
            first = false
            if (immediately) 0L else 100L
        })
    }

    private fun cachedCalendar(): List<Movie>? = calendarCache.value?.let {
        if (it.revision == revision.value && nowMillis() - it.timestamp in 0..300_000L) it.movies else null
    }

    private fun changedMovieIds(
        previousVersion: Long?,
        timestamp: Long?,
        version: Long,
        force: Boolean,
        limit: Int = 500
    ): List<Long>? {
        if (force || previousVersion == null || timestamp == null || version < previousVersion ||
            nowMillis() - timestamp !in 0..300_000L
        ) return null
        val ids = database.analyticsChangesQueries.getChangedMovies(previousVersion, limit.toLong() + 1).executeAsList()
            .map { it.movieId }
        return ids.takeIf { it.size <= limit && it.all { id -> id != null } }?.filterNotNull()
    }

    private fun loadCalendar(ids: List<Long>?): List<Movie> {
        if (ids != null && ids.isEmpty()) return emptyList()
        val rows = if (ids == null) database.movieEntityQueries.getCalendarViewings().executeAsList()
        else database.movieEntityQueries.getCalendarViewingsForIds(ids, ::GetCalendarViewings).executeAsList()
        return rows.distinctBy { it.id to it.watchedDate }.map { row ->
            Movie(
                id = row.id.toInt(), name = row.name, year = row.year.toInt(),
                posterPath = row.posterPath, tmdbId = row.tmdbId?.toIntOrNull(),
                letterboxdUri = row.letterboxdUri, imdbId = row.imdbId,
                rating = row.rating, watchedDate = row.watchedDate
            )
        }
    }

    private fun refreshSnapshot(previous: AnalyticsSnapshot, ids: List<Long>): AnalyticsSnapshot {
        if (ids.isEmpty()) return previous
        val affected = ids.toHashSet()
        val replacement = loadSnapshot(ids)
        val movies = (previous.movies.filter { it.id.toLong() !in affected } + replacement.movies).sortedBy { it.id }
        val viewingsByMovie =
            (previous.viewings.filter { it.id.toLong() !in affected } + replacement.viewings).groupBy { it.id }
        return snapshotOf(movies, movies.flatMap { viewingsByMovie[it.id].orEmpty() }).copy(version = previous.version)
    }

    private fun loadSnapshot(ids: List<Long>? = null): AnalyticsSnapshot {
        val rows =
            ids?.chunked(500)?.flatMap { database.movieEntityQueries.getAnalyticsMoviesForIds(it, ::GetAnalyticsMovies).executeAsList() }
                ?: database.movieEntityQueries.getAnalyticsMovies().executeAsList()
        if (rows.isEmpty()) return AnalyticsSnapshot()
        val peopleByMovieId = loadPeople(ids)
        val movies = rows.sortedBy { it.id }.map { row ->
            val people = peopleByMovieId[row.id]
            Movie(
                id = row.id.toInt(), name = row.name, year = row.year.toInt(),
                posterPath = row.posterPath, backdropPath = row.backdropPath,
                tmdbId = row.tmdbId?.toIntOrNull(), letterboxdUri = row.letterboxdUri,
                runtimeMinutes = row.runtimeMinutes?.toInt(), originalLanguage = row.originalLanguage,
                revenue = row.revenue, tmdbVoteAverage = row.tmdbVoteAverage,
                rating = row.rating, watchedDate = row.watchedDate, isRewatch = row.isRewatch == 1L,
                genres = decodeStringList(row.genres), studios = decodeStringList(row.studios),
                productionCountries = decodeStringList(row.productionCountries),
                actors = people?.actors.orEmpty(),
                crew = people?.directors.orEmpty()
            )
        }

        val logRows = ids?.chunked(500)?.flatMap {
            database.movieEntityQueries.getAnalyticsViewingLogsForIds(it, ::GetAnalyticsViewingLogs).executeAsList()
        }
            ?: database.movieEntityQueries.getAnalyticsViewingLogs().executeAsList()
        val logsByMovie = logRows.groupBy { it.movieId }
        val viewings = movies.flatMap { movie ->
            val logs = logsByMovie[movie.id.toLong()].orEmpty().distinctBy { it.watchedDate ?: it.stableId }
            if (logs.isEmpty()) listOf(movie.copy(watchedDate = null, isRewatch = false))
            else logs.map { movie.copy(watchedDate = it.watchedDate, isRewatch = it.isRewatch == 1L) }
        }
        return snapshotOf(movies, viewings)
    }

    private class MoviePeople {
        val actors = mutableListOf<Person>()
        val directors = mutableListOf<Person>()
    }

    private fun loadPeople(ids: List<Long>?): Map<Long, MoviePeople> {
        val people = mutableMapOf<Long, MoviePeople>()
        fun read(query: Query<*>) {
            query.execute { cursor ->
                while (cursor.next().value) {
                    val movieId = cursor.getLong(0)!!
                    val name = cursor.getString(1)!!
                    val job = cursor.getString(2)!!
                    val profilePath = cursor.getString(3)
                    val movie = people.getOrPut(movieId) { MoviePeople() }
                    when (job) {
                        "Actor" -> movie.actors.add(Person(name = name, profilePath = profilePath))
                        "Director" -> movie.directors.add(Person(name = name, job = job, profilePath = profilePath))
                    }
                }
                QueryResult.Value(Unit)
            }.value
        }
        if (ids == null) read(database.movieEntityQueries.getAnalyticsPeople())
        else ids.chunked(500).forEach { read(database.movieEntityQueries.getAnalyticsPeopleForIds(it)) }
        return people
    }

    private fun snapshotOf(movies: List<Movie>, viewings: List<Movie>): AnalyticsSnapshot =
        AnalyticsSnapshot(
            movies = movies,
            viewings = viewings,
            availableYears = viewings.mapNotNull { it.watchedDate?.take(4)?.toIntOrNull() }
                .distinct().sortedDescending(),
            availableMonthsByYear = viewings.mapNotNull { movie ->
                val year = movie.watchedDate?.take(4)?.toIntOrNull() ?: return@mapNotNull null
                val month = movie.watchedDate?.drop(5)?.take(2)?.toIntOrNull() ?: return@mapNotNull null
                year to month
            }.groupBy({ it.first }, { it.second })
                .mapValues { (_, months) -> months.distinct().sorted() }
        )

    private fun decodeStringList(raw: String?): List<String>? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Json.decodeFromString<List<String>>(raw) }.getOrElse {
            raw.split(",").map { it.trim().trim('"', '[', ']') }.filter { it.isNotBlank() }
        }
    }
}
