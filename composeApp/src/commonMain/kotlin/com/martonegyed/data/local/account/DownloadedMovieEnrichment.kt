@file:OptIn(ExperimentalTime::class)

package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.catalog.MovieMetadataWriter
import com.martonegyed.data.remote.TmdbMovieDetailsResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.ExperimentalTime

data class DownloadedMetadataStatus(val running: Boolean = false, val completed: Long = 0, val remaining: Long = 0)

class DownloadedMovieEnrichment(
    private val database: CineGraphDatabase,
    private val writer: MovieMetadataWriter,
    private val fetch: suspend (Int) -> TmdbMovieDetailsResponse?,
    parentJob: Job,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val syncAllowed: () -> Boolean = { true },
    private val syncAvailability: Flow<Boolean>? = null
) {
    private val scope = CoroutineScope(parentJob + dispatcher)
    private val mutable = MutableStateFlow(DownloadedMetadataStatus())
    val state = mutable.asStateFlow()
    private var started = false

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val availability = syncAvailability
            if (availability == null) processLoop()
            else availability.distinctUntilChanged().collectLatest { allowed ->
                if (allowed) processLoop()
                else mutable.value = mutable.value.copy(running = false,
                    remaining = database.tmdbEnrichmentQueries.pendingCount().executeAsOne())
            }
        }
    }

    private suspend fun processLoop() {
        while (currentCoroutineContext().isActive) {
            try { processBatch() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { mutable.value = mutable.value.copy(running = false) }
            delay((if (mutable.value.running) 500 else 5_000).milliseconds)
        }
    }

    internal suspend fun processBatch() {
        val queries = database.tmdbEnrichmentQueries
        val remaining = queries.pendingCount().executeAsOne()
        if (!syncAllowed() || database.watchlistSyncQueries.tracking().executeAsOne().enabled == 0L ||
            database.watchlistDownloadQueries.control().executeAsOne().paused == 1L) {
            mutable.value = mutable.value.copy(running = false, remaining = remaining)
            return
        }
        val batch = queries.pending(now()).executeAsList()
        mutable.value = mutable.value.copy(running = batch.isNotEmpty(), remaining = remaining)
        if (batch.isEmpty()) return
        val results = coroutineScope {
            batch.map { row -> async(com.martonegyed.data.remote.TmdbBulkRequest) {
                if (!syncAllowed()) return@async false to null
                val details = try { fetch(requireNotNull(row.tmdbId?.toIntOrNull())) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { null }
                true to details
            } }.awaitAll()
        }
        currentCoroutineContext().ensureActive()
        if (!syncAllowed()) {
            mutable.value = mutable.value.copy(running = false)
            return
        }
        batch.zip(results).forEach { (row, result) ->
            if (!result.first) return@forEach
            val details = result.second
            try {
                val saved = database.transactionWithResult {
                    val current = database.watchlistDownloadQueries.localMovie(row.stableId).executeAsOneOrNull()
                    if (current == null || current.id != row.id || current.tmdbId != row.tmdbId) return@transactionWithResult false
                    if (queries.alreadyComplete(row.stableId, requireNotNull(row.tmdbId)).executeAsOne() > 0) return@transactionWithResult false
                    if (current.overview != null || current.runtimeMinutes != null || current.genres != null || current.originalTitle != null) return@transactionWithResult false
                    require(details != null && details.id.toString() == row.tmdbId)
                    writer.enrichExisting(row.id, details)
                    true
                }
                if (saved) mutable.value = mutable.value.copy(completed = mutable.value.completed + 1)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                database.transaction {
                    val current = database.watchlistDownloadQueries.localMovie(row.stableId).executeAsOneOrNull()
                    if (current?.tmdbId == row.tmdbId && current != null &&
                        queries.alreadyComplete(row.stableId, requireNotNull(row.tmdbId)).executeAsOne() == 0L) {
                        queries.retryLater(row.stableId, requireNotNull(row.tmdbId), now() + 300_000)
                    }
                }
            }
        }
        val left = queries.pendingCount().executeAsOne()
        mutable.value = mutable.value.copy(running = left > 0 && queries.pending(now()).executeAsList().isNotEmpty(), remaining = left)
    }
}
