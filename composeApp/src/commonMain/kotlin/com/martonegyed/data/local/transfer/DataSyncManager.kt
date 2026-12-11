@file:Suppress("DestructuringDeclaration")

package com.martonegyed.data.local.transfer

import com.martonegyed.data.local.catalog.MovieMetadataWriter
import com.martonegyed.data.local.catalog.selectTmdbSearchMatch
import com.martonegyed.data.local.catalog.searchTmdbMatchCandidates
import com.martonegyed.data.local.catalog.TmdbSuggestionSearchCache

import com.martonegyed.domain.model.StagedMovie
import com.martonegyed.domain.model.MovieLogRules

import com.martonegyed.core.AppLogger
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.FindCsvFilmCandidates
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.remote.TmdbApiService
import com.martonegyed.domain.repository.ImportPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.dsl.module
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.ExperimentalTime

class DataSyncManager(
    private val database: CineGraphDatabase,
    private val api: TmdbApiService,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val metadataWriter: MovieMetadataWriter = MovieMetadataWriter(database),
    private val onUnmatched: () -> Unit = {},
    parentJob: kotlinx.coroutines.Job? = null
) {
    private val job = SupervisorJob(parentJob)
    private val suggestionSearchCache = TmdbSuggestionSearchCache(database)
    internal val filmReviews = CsvFilmReviewStore(database, dispatcher)
    private val scope = CoroutineScope(job + dispatcher + com.martonegyed.data.remote.TmdbBulkRequest)

    val phase = MutableStateFlow(ImportPhase.IDLE)
    val importedCount = MutableStateFlow(0)
    val importedTotal = MutableStateFlow(0)
    val enrichedCount = MutableStateFlow(0)
    val enrichedTotal = MutableStateFlow(0)
    val lastMessage = MutableStateFlow<String?>(null)
    val lastError = MutableStateFlow<String?>(null)

    val hasPendingEnrichment = MutableStateFlow(false)

    private var lastRefreshMillis: Long = 0L

    val resumePromptShown = MutableStateFlow(false)

    fun startImportAndEnrich(stagedMovies: List<StagedMovie>): Boolean {

        if (!phase.compareAndSet(ImportPhase.IDLE, ImportPhase.IMPORTING)) return false

        lastError.value = null
        scope.launch {
            try {
                importedTotal.value = stagedMovies.size
                importedCount.value = 0
                lastMessage.value = $$"Importing ${stagedMovies.size} movies..."


                database.movieEntityQueries.transaction {
                    val insertedInImport = mutableSetOf<Long>()
                    for (staged in stagedMovies) {
                        importSingleMovie(staged, insertedInImport)
                        importedCount.value += 1
                    }
                }
                phase.value = ImportPhase.ENRICHING
                enrichedCount.value = 0
                lastMessage.value = "Enriching from TMDb..."
                enrichDatabaseWithTmdb()


                phase.value = ImportPhase.IDLE
                enrichedCount.value = 0
                refreshPendingEnrichment(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.exception(
                    tag = "DataSyncManager",
                    throwable = e,
                    message = "startImportAndEnrich failed"
                )
                phase.value = ImportPhase.IDLE
                lastMessage.value = "Error during import/enrich: ${e.message}"
                lastError.value = "Import could not finish. Check your files and connection, then try again."
            }
        }
        return true
    }

    fun retryUnmatchedMovies(): Boolean {
        if (!phase.compareAndSet(ImportPhase.IDLE, ImportPhase.ENRICHING)) return false
        importedCount.value = 0
        importedTotal.value = 0
        lastError.value = null
        scope.launch {
            try {
                lastMessage.value = "Retrying previously unmatched TMDb movies..."
                enrichDatabaseWithTmdb(includeUnmatched = true)
                phase.value = ImportPhase.IDLE
                refreshPendingEnrichment(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.exception("DataSyncManager", e, "retryUnmatchedMovies failed")
                phase.value = ImportPhase.IDLE
                lastMessage.value = "Unmatched retry failed: ${e.message}"
                lastError.value = "TMDB matching could not finish. Your films are still saved locally."
            }
        }
        return true
    }

    private fun importSingleMovie(staged: StagedMovie, insertedInImport: MutableSet<Long>) {
        val match = database.matchCsvFilm(staged.importKey())
        if (match.needsReview) {
            filmReviews.hold(staged)
            return
        }
        val matching = match.matching
        val uri = staged.letterboxdUri?.takeIf { it.isNotBlank() }
        val imdb = staged.imdbId?.takeIf { it.isNotBlank() }
        if (matching != null && (uri != null && matching.letterboxdUri.isNullOrBlank() ||
                imdb != null && matching.imdbId.isNullOrBlank())) {
            database.movieEntityQueries.fillMissingCsvFilmIds(
                uri = uri, imdb = imdb, id = matching.id
            )
        }
        applyMovie(staged, matching, insertedInImport)
    }

    internal suspend fun resolveFilmReview(shown: CsvFilmReview, match: CsvFilmMatch, choice: CsvFilmChoice) {
        check(phase.compareAndSet(ImportPhase.IDLE, ImportPhase.IMPORTING)) { "Wait for the current import to finish." }
        val needsEnrichment = try {
            withContext(dispatcher) {
                database.transactionWithResult {
                    check(filmReviews.get(shown.id) == shown) { "This import entry has already changed." }
                    if (choice == CsvFilmChoice.Skip) {
                        filmReviews.remove(shown)
                        return@transactionWithResult false
                    }
                    val current = database.matchCsvFilm(shown.movie.importKey())
                    val target = when (choice) {
                        is CsvFilmChoice.UseFilm -> {
                            val previous = match.candidates.singleOrNull { it.stableId == choice.stableId }
                            val selected = current.candidates.singleOrNull { it.stableId == choice.stableId }
                            check(selected != null && previous != null && selected.id == previous.id &&
                                selected.name == previous.name && selected.year == previous.year &&
                                selected.letterboxdUri == previous.letterboxdUri && selected.imdbId == previous.imdbId &&
                                selected.tmdbId == previous.tmdbId) { "The film changed. Review the current matches and try again." }
                            selected
                        }
                        CsvFilmChoice.AddSeparate -> {
                            check(match.canAddSeparate && current.canAddSeparate) { "These identifiers are now in use. Review the current matches." }
                            null
                        }
                        CsvFilmChoice.Skip -> error("A skipped entry cannot be imported.")
                    }
                    applyMovie(shown.movie, target)
                    filmReviews.remove(shown)
                    target?.tmdbId == null
                }
            }
        } finally {
            phase.value = ImportPhase.IDLE
        }
        if (needsEnrichment) startImportAndEnrich(emptyList())
    }

    private fun applyMovie(
        staged: StagedMovie,
        existingMovie: FindCsvFilmCandidates?,
        insertedInImport: MutableSet<Long> = mutableSetOf()
    ) {
        val name = staged.name
        val year = staged.year.toLong()
        val uri = staged.letterboxdUri?.takeIf { it.isNotBlank() }
        val imdb = staged.imdbId?.takeIf { it.isNotBlank() }
        val addedDate = staged.addedDate
        val logs = staged.logs
        val inWatchlist = if (staged.inWatchlist) 1L else 0L
        val hasAnyLog = logs.any {
            it.source.marksWatched || it.watchedDate != null || it.loggedDate != null || it.rating != null || it.review != null
        }
        val isWatchedFlag = if (staged.isWatched || hasAnyLog) 1L else 0L

        val movieId: Long = if (existingMovie != null) {
            val mergedWatched = if (existingMovie.isWatched == 1L || isWatchedFlag == 1L) 1L else 0L
            val mergedWatchlist = if (existingMovie.inWatchlist == 1L || inWatchlist == 1L) 1L else 0L

            if (mergedWatched != existingMovie.isWatched || mergedWatchlist != existingMovie.inWatchlist) {
                database.movieEntityQueries.updateMovieFlags(
                    isWatched = mergedWatched,
                    inWatchlist = mergedWatchlist,
                    id = existingMovie.id
                )
            }

            if (!addedDate.isNullOrBlank() && existingMovie.addedDate == null) {
                database.movieEntityQueries.updateMovieAddedDate(
                    addedDate = addedDate,
                    id = existingMovie.id
                )
            }

            existingMovie.id
        } else {
            database.movieEntityQueries.insertMovie(
                name = name,
                year = year,
                letterboxdUri = uri,
                imdbId = imdb,
                isWatched = isWatchedFlag,
                inWatchlist = inWatchlist,
                isCached = 0L,
                posterPath = null,
                backdropPath = null,
                overview = null,
                runtimeMinutes = null,
                tmdbId = null,
                tagline = null,
                originalTitle = null,
                originalLanguage = null,
                budget = null,
                revenue = null,
                genres = null,
                hungarianTitle = null,
                tmdbPopularity = null,
                tmdbVoteAverage = null,
                tmdbVoteCount = null,
                collectionName = null,
                trailerKey = null,
                mpaaRating = null,
                addedDate = addedDate,
                studios = null,
                productionCountries = null,
                spokenLanguages = null,
                similarMovies = null,
                tmdbReviews = null
            )
            database.movieEntityQueries.getLastInsertId().executeAsOne()
        }

        val movieStableId = database.accountSetupQueries.backupMovieStableId(movieId).executeAsOne()
        val protectedCopies = database.accountSetupQueries.guestMergeMappedLogsForMovie(movieStableId).executeAsList().toSet()
        val storedLogs = database.movieEntityQueries.getLogsForMovie(movieId).executeAsList()
            .filterNot { it.stableId in protectedCopies }.toMutableList()
        val ratingReviews = CsvRatingReviewStore(database)
        reconcileImportedLogs(database, storedLogs, insertedInImport, ratingReviews)
        for (rawLog in logs.sortedBy { when (it.source) {
            com.martonegyed.domain.model.CsvImportType.WATCHED -> 2
            com.martonegyed.domain.model.CsvImportType.RATINGS -> 1
            else -> 0
        } }) {
            val sourceType = rawLog.source.name
            val watchedDate = MovieLogRules.dateOrNull(rawLog.watchedDate)
            val loggedDate = MovieLogRules.dateOrNull(rawLog.loggedDate)
            val incomingRating = MovieLogRules.ratingOrNull(rawLog.rating)
            val ratedDate = MovieLogRules.dateOrNull(rawLog.ratedDate)
            val review = rawLog.review?.ifBlank { null }

            if (!rawLog.source.marksWatched && watchedDate == null && incomingRating == null && review == null) continue
            if (sourceType == "WATCHED" && storedLogs.any { it.sourceType != "WATCHED" }) continue
            val sameDay = watchedDate?.let { date -> storedLogs.firstOrNull { it.watchedDate == date } }
            val watchedFallback = if (sourceType == "WATCHED") storedLogs.firstOrNull {
                it.sourceType == "WATCHED" && it.watchedDate == null && it.rating == null && it.review.isNullOrBlank()
            } else null
            val existingLog = sameDay ?: watchedFallback ?: storedLogs.filter {
                it.sourceType == sourceType && it.watchedDate == watchedDate && it.loggedDate == loggedDate
            }.minByOrNull { it.id }

            val ratingTarget = existingLog ?: ratedDate?.takeIf { sourceType == "RATINGS" && watchedDate == null }?.let { date ->
                storedLogs.singleOrNull { it.watchedDate == date }
            }
            if (incomingRating != null && ratingTarget?.rating != null && ratingTarget.rating != incomingRating) {
                ratingReviews.hold(ratingTarget, ImportedRating(incomingRating, watchedDate, ratedDate, review))
                continue
            }

            val standaloneConflict = if (incomingRating != null && watchedDate != null && existingLog?.rating == null) {
                storedLogs.singleOrNull { it.isStandaloneImportedRating && it.ratedDate == watchedDate && it.rating != null }
                    ?.takeIf { it.rating != incomingRating || (existingLog != null && ratingReviews.hasPair(existingLog, it)) }
            } else null
            val rating = incomingRating.takeIf { standaloneConflict == null }
            val savedLog = if (existingLog != null) {
                val mergedWatchedDate = watchedDate ?: existingLog.watchedDate
                val mergedLoggedDate = loggedDate ?: existingLog.loggedDate
                val mergedRating = rating ?: existingLog.rating
                val mergedReview = mergeImportedReviews(existingLog.review, review)
                val mergedSource = if (existingLog.sourceType == "DIARY" || sourceType == "DIARY") "DIARY" else sourceType
                if (mergedWatchedDate != existingLog.watchedDate || mergedLoggedDate != existingLog.loggedDate ||
                    mergedRating != existingLog.rating || mergedReview != existingLog.review || mergedSource != existingLog.sourceType) {
                    database.movieEntityQueries.updateMovieLog(
                        watchedDate = mergedWatchedDate,
                        loggedDate = mergedLoggedDate,
                        rating = mergedRating,
                        review = mergedReview,
                        isRewatch = existingLog.isRewatch,
                        sourceType = mergedSource,
                        id = existingLog.id
                    )
                }
                val updateRatingDate = rating != null && ratedDate != null && ratedDate != existingLog.ratedDate &&
                    (existingLog.ratedDate == null || rating != existingLog.rating)
                if (updateRatingDate) {
                    database.movieEntityQueries.setLogRatingDate(ratedDate, existingLog.id)
                }
                val updated = existingLog.copy(
                    watchedDate = mergedWatchedDate, loggedDate = mergedLoggedDate, rating = mergedRating,
                    review = mergedReview, sourceType = mergedSource,
                    ratedDate = if (updateRatingDate) ratedDate else existingLog.ratedDate
                )
                storedLogs[storedLogs.indexOfFirst { it.id == existingLog.id }] = updated
                if (mergedWatchedDate != existingLog.watchedDate) storedLogs.sortWith(importedLogOrder)
                updated
            } else {
                database.movieEntityQueries.insertMovieLog(
                    movieId = movieId,
                    watchedDate = watchedDate,
                    loggedDate = loggedDate,
                    rating = rating,
                    review = review,
                    isRewatch = 0L,
                    sourceType = sourceType
                )
                val inserted = database.movieEntityQueries.getLastInsertedMovieLog().executeAsOne()
                insertedInImport.add(inserted.id)
                val savedRatedDate = ratedDate.takeIf { standaloneConflict == null }
                if (savedRatedDate != null) {
                    database.movieEntityQueries.setLogRatingDate(savedRatedDate, inserted.id)
                }
                val updated = inserted.copy(ratedDate = savedRatedDate)
                storedLogs.add(updated)
                storedLogs.sortWith(importedLogOrder)
                updated
            }
            if (standaloneConflict != null && incomingRating != null && standaloneConflict.rating != incomingRating) {
                ratingReviews.holdStandalone(savedLog, standaloneConflict, ImportedRating(incomingRating, watchedDate, ratedDate, null))
            }
        }
        reconcileImportedLogs(database, storedLogs, insertedInImport, ratingReviews)
        if (protectedCopies.isEmpty()) recomputeRewatchFlags(storedLogs) else recomputeRewatchFlags(movieId)

    }

    private fun recomputeRewatchFlags(movieId: Long) {
        recomputeRewatchFlags(database.movieEntityQueries.getLogsForMovieByWatchOrder(movieId).executeAsList())
    }

    private fun recomputeRewatchFlags(logs: List<MovieLogEntity>) {

        var seenFirstWatch = false

        for (log in logs) {
            val hasRealWatchDate = !log.watchedDate.isNullOrBlank()
            val newIsRewatch = if (hasRealWatchDate) {
                if (!seenFirstWatch) {
                    seenFirstWatch = true
                    0L
                } else {
                    1L
                }
            } else {
                0L
            }

            if (newIsRewatch != log.isRewatch) {
                database.movieEntityQueries.updateMovieLogRewatch(
                    isRewatch = newIsRewatch,
                    id = log.id
                )
            }
        }
    }

    private suspend fun enrichDatabaseWithTmdb(includeUnmatched: Boolean = false) {
        enrichedCount.value = 0

        var processed = 0
        var matched = 0
        var notFound = 0
        var retryable = 0
        var lastProblem: String? = null
        var afterId = 0L

        val allToEnrich = if (includeUnmatched) {
            database.movieEntityQueries.countUnmatchedMoviesToEnrich().executeAsOne()
        } else {
            database.movieEntityQueries.countMoviesToEnrich().executeAsOne()
        }
        enrichedTotal.value = allToEnrich.toInt()

        while (true) {
            val moviesBatch = if (includeUnmatched) {
                database.movieEntityQueries.getUnmatchedMoviesToEnrich(afterId).executeAsList()
            } else {
                database.movieEntityQueries.getMoviesToEnrich(afterId).executeAsList()
            }
            if (moviesBatch.isEmpty()) break
            afterId = moviesBatch.last().id

            val enrichmentResults = moviesBatch.map { entity ->
                scope.async {
                    try {
                        var tmdbIdToUse: Int? = null
                        if (!entity.imdbId.isNullOrEmpty()) {
                            val findResult = api.findByImdbId(entity.imdbId)
                                ?: return@async Pair(entity, null)
                            tmdbIdToUse = findResult.movieResults.firstOrNull()?.id
                        }
                        if (tmdbIdToUse == null) {
                            val year = entity.year.toInt()
                            val searchResults = searchTmdbMatchCandidates(api, entity.name, year)
                            val selected = selectTmdbSearchMatch(entity.name, year, searchResults)
                            tmdbIdToUse = selected?.id
                            if (tmdbIdToUse == null) suggestionSearchCache.record(entity.id, entity.name, year, searchResults)
                            if (tmdbIdToUse == null && searchResults.isNotEmpty()) {
                                AppLogger.exception(
                                    "DataSyncManager",
                                    IllegalStateException("No unambiguous title match within two years among ${searchResults.size} TMDb results"),
                                    "TMDb match needs review for movieId=${entity.id}, name=${entity.name}"
                                )
                            }
                        }
                        val result = if (tmdbIdToUse == null) {
                            Pair("-1", null)
                        } else {
                            api.getMovieDetails(tmdbIdToUse)?.let { details ->
                                Pair(tmdbIdToUse.toString(), details)
                            }
                        }
                        Pair(entity, result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.exception(
                            tag = "DataSyncManager",
                            throwable = e,
                            message = "TMDb enrichment failed for movieId=${entity.id}, name=${entity.name}"
                        )
                        Pair(entity, null)
                    }
                }
            }.awaitAll()

            for ((entity, tmdbData) in enrichmentResults) {
                processed++
                if (tmdbData == null) {
                    retryable++
                    lastProblem = "${entity.name}: TMDb request failed, timed out, or match needs review"
                    enrichedCount.value = processed
                    continue
                }
                try {
                    val details = tmdbData.second
                    if (details != null) {
                        require(details.id.toString() == tmdbData.first) { "TMDb returned a different movie" }
                        metadataWriter.enrichExisting(entity.id, details)
                    } else {
                        metadataWriter.markUnmatched(entity.id)
                        onUnmatched()
                    }
                    if (tmdbData.second == null) notFound++ else matched++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    retryable++
                    lastProblem = "${entity.name}: ${e.message ?: "database update failed"}"
                    AppLogger.exception("DataSyncManager", e, "TMDb database update failed for movieId=${entity.id}, name=${entity.name}")
                }
                enrichedCount.value = processed
                lastMessage.value = "Processed $processed / $allToEnrich (matched $matched, retry later $retryable)"
            }

            delay(500.milliseconds)
        }
        val remaining = if (includeUnmatched) {
            database.movieEntityQueries.countUnmatchedMoviesToEnrich().executeAsOne()
        } else {
            database.movieEntityQueries.countMoviesToEnrich().executeAsOne()
        }
        lastError.value = if (retryable > 0) "$retryable films could not load their TMDB details. Unfinished work is saved for retry." else null
        lastMessage.value = if (remaining == 0L) {
            if (includeUnmatched) "Unmatched TMDb retry finished; all movies matched" else "Import and enrichment finished"
        } else {
            (if (includeUnmatched) "Unmatched retry" else "Enrichment") +
                " processed $processed films; $remaining still need TMDb review or data. " +
                "Matched $matched, not found $notFound, retryable errors $retryable." +
                (lastProblem?.let { " Last issue: $it" } ?: "")
        }
    }

    @OptIn(ExperimentalTime::class)
    fun refreshPendingEnrichment(force: Boolean = false) {
        val now = Clock.System.now().toEpochMilliseconds()
        if (!force && now - lastRefreshMillis < 20_000L) return
        lastRefreshMillis = now
        scope.launch {
            val count = database.movieEntityQueries.countMoviesToEnrich().executeAsOne()
            hasPendingEnrichment.value = count > 0
        }
    }

    fun cancelAll() {
        job.cancelChildren()
        phase.value = ImportPhase.IDLE
        lastMessage.value = "Sync cancelled"
        scope.launch {
            refreshPendingEnrichment(force = true)
        }
    }
}

val coreModule = module {
    single { DataSyncManager(get(), get()) }
}
