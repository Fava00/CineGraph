package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.account.WatchlistOutbox
import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.json.Json

internal data class BackupMergeProgress(val moviesRemaining: Long, val logsRemaining: Long)
internal data class BackupMovieBatchResult(val examined: Int, val applied: Int, val held: Int, val remainingReady: Long)
internal data class BackupLogBatchResult(val examined: Int, val applied: Int, val held: Int, val remainingReady: Long)
internal data class BackupCreditBatchResult(val applied: Int, val hasMore: Boolean)
internal data class BackupAuxiliaryBatchResult(val examined: Int, val applied: Int, val held: Int, val hasMore: Boolean)

internal class BackupMergeApply(private val database: CineGraphDatabase, private val driver: SqlDriver? = null) {
    private val json = Json { explicitNulls = false }

    fun apply(underSyncHandoff: Boolean = false, onProgress: (BackupMergeProgress) -> Unit = {}, checkActive: () -> Unit = {}) = database.transaction {
        val q = database.backupMergeQueries
        check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
        var progress = BackupMergeProgress(q.countPendingKind("movies").executeAsOne(), q.countPendingKind("logs").executeAsOne())
        onProgress(progress)
        val restore = BackupExportService(database)
        val setup = database.accountSetupQueries
        val movieQueries = database.movieEntityQueries
        val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
        val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
        check(underSyncHandoff || (!watchlistEnabled && !viewingEnabled)) {
            "Backup merging is unavailable while account synchronization is enabled."
        }
        val movieMerger = BackupMovieMerge(database, watchlistEnabled, viewingEnabled)
        val logMerger = BackupLogMerge(database, viewingEnabled)
        var nextList = setup.nextListId().executeAsOne()

        fun pending(kind: String, afterBatch: ((Long, Long) -> Unit)? = null, consume: (String, String) -> Unit) {
            var after = 0L
            while (true) {
                checkActive()
                val batch = q.pendingWithReviewAfter(kind, after).executeAsList()
                if (batch.isEmpty()) return
                batch.forEach {
                    checkActive()
                    if (it.alreadyReviewed == 0L) consume(it.recordKey, it.payload)
                    progress = when (kind) {
                        "movies" -> progress.copy(moviesRemaining = progress.moviesRemaining - 1)
                        "logs" -> progress.copy(logsRemaining = progress.logsRemaining - 1)
                        else -> progress
                    }
                    if (kind == "movies" || kind == "logs") onProgress(progress)
                }
                val last = batch.last().rowId
                checkActive()
                afterBatch?.invoke(after, last)
                after = last
            }
        }

        fun movieFor(key: String) = q.movieMap(key).executeAsOneOrNull()?.let { mapping ->
            setup.movieForBackupMerge(mapping.movieStableId).executeAsOneOrNull()
        }

        WatchlistOutbox(database).applyingRemote {
            pending("movies") { key, payload ->
                movieMerger.apply(key, payload)
            }
            pending("logs") { key, payload ->
                logMerger.apply(key, payload)
            }
            for (kind in backupCsvReviewKinds) {
                while (applyNextAuxiliaryBatch(kind, 50, underSyncHandoff, checkActive).examined > 0) Unit
            }
            val creditMovies = mutableMapOf<String, Pair<Long, Boolean>?>()
            pending("people", afterBatch = { after, last -> q.markAppliedPeopleRange(after, last) }) { _, payload ->
                val person = json.decodeFromString<MoviePersonBackupRow>(payload)
                val movieKey = person.movieId.toString()
                if (!creditMovies.containsKey(movieKey)) {
                    val mapping = q.movieMap(movieKey).executeAsOneOrNull()
                    val movie = mapping?.let { setup.movieForBackupMerge(it.movieStableId).executeAsOneOrNull() }
                    creditMovies[movieKey] = if (mapping != null && movie != null) movie.id to (mapping.added == 1L) else null
                }
                val movie = creditMovies[movieKey]
                if (movie != null) {
                    if (movie.second) movieQueries.insertMoviePerson(movie.first, person.name, person.job, person.character, person.profilePath)
                }
            }
            pending("customLists") { key, payload ->
                val list = json.decodeFromString<CustomListBackupRow>(payload)
                val stable = requireNotNull(list.stableId)
                val decision = q.listDecision(stable, list.name).executeAsOneOrNull()
                if (decision != null) {
                    val chosen = setup.listByStableId(decision.localStableId).executeAsOneOrNull()
                    if (chosen == null) q.putReview("customLists", key, "The previously chosen list is no longer available")
                    else {
                        q.saveListMap(key, chosen.stableId)
                        q.markApplied("customLists", key)
                    }
                    return@pending
                }
                val matches = setup.matchingLists(stable, list.name).executeAsList()
                if (matches.size > 1 || matches.any { it.stableId != stable || it.name != list.name }) {
                    q.putReview("customLists", key, "List identity needs review")
                } else {
                    val existing = matches.singleOrNull()
                    if (existing == null) restore.restoreListRow(list.copy(id = nextList++))
                    q.saveListMap(key, existing?.stableId ?: stable)
                    q.markApplied("customLists", key)
                }
            }
            pending("listEntries") { key, payload ->
                val entry = json.decodeFromString<ListEntryBackupRow>(payload)
                val movie = movieFor(entry.movieId.toString())
                val mapping = q.listMap(entry.listId.toString()).executeAsOneOrNull()
                val list = mapping?.let { m -> setup.listByStableId(m.listStableId).executeAsOneOrNull() }
                if (movie != null && list != null) {
                    setup.mergeListEntry(list.id, movie.id)
                    q.markApplied("listEntries", key)
                }
            }
            pending("ignoredMovies") { key, payload ->
                val ignored = json.decodeFromString<IgnoredMovieBackupRow>(payload)
                if (setup.ignoredExists(ignored.tmdbId).executeAsOne() == 0L) {
                    movieQueries.insertOrReplaceIgnoredMovie(ignored.tmdbId, ignored.title, ignored.year,
                        ignored.posterPath, ignored.overview, ignored.runtimeMinutes, ignored.tmdbVoteAverage, ignored.createdAt)
                }
                q.markApplied("ignoredMovies", key)
            }
            checkActive()
        }
    }

    fun applyNextMovieBatch(limit: Int, underSyncHandoff: Boolean = false, checkActive: () -> Unit = {}): BackupMovieBatchResult =
        database.transactionWithResult {
            require(limit in 1..500)
            val q = database.backupMergeQueries
            check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(underSyncHandoff || (!watchlistEnabled && !viewingEnabled)) {
                "Backup merging is unavailable while account synchronization is enabled."
            }
            checkActive()
            val rows = q.readyMovieBatch(limit.toLong()).executeAsList()
            val merger = BackupMovieMerge(database, watchlistEnabled, viewingEnabled, protectDeferred = true)
            var applied = 0
            WatchlistOutbox(database).applyingRemote {
                rows.forEach { row ->
                    checkActive()
                    if (merger.apply(row.recordKey, row.payload)) applied++
                }
                checkActive()
            }
            BackupMovieBatchResult(rows.size, applied, rows.size - applied, q.countReadyMovies().executeAsOne())
        }

    fun applyNextLogBatch(limit: Int, underSyncHandoff: Boolean = false, checkActive: () -> Unit = {}): BackupLogBatchResult =
        database.transactionWithResult {
            require(limit in 1..500)
            val q = database.backupMergeQueries
            check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(underSyncHandoff || (!watchlistEnabled && !viewingEnabled)) {
                "Backup merging is unavailable while account synchronization is enabled."
            }
            checkActive()
            val rows = q.readyLogBatch(limit.toLong()).executeAsList()
            val merger = BackupLogMerge(database, viewingEnabled, protectDeferred = true)
            var applied = 0
            WatchlistOutbox(database).applyingRemote {
                rows.forEach { row ->
                    checkActive()
                    if (merger.apply(row.recordKey, row.payload)) applied++
                }
                checkActive()
            }
            BackupLogBatchResult(rows.size, applied, rows.size - applied, q.countReadyLogs().executeAsOne())
        }

    fun applyNextCreditBatch(limit: Int, underSyncHandoff: Boolean = false, checkActive: () -> Unit = {}): BackupCreditBatchResult =
        database.transactionWithResult {
            require(limit in 1..1000)
            val q = database.backupMergeQueries
            check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(underSyncHandoff || (!watchlistEnabled && !viewingEnabled)) {
                "Backup merging is unavailable while account synchronization is enabled."
            }
            checkActive()
            val rows = q.readyCreditBatch(limit.toLong()).executeAsList()
            WatchlistOutbox(database).applyingRemote {
                val batch = driver?.let { BackupCreditInsertBatch(it, checkActive) }
                rows.forEach { row ->
                    checkActive()
                    if (row.added == 1L) {
                        val person = json.decodeFromString<MoviePersonBackupRow>(row.payload)
                        if (batch == null) database.movieEntityQueries.insertMoviePerson(row.movieId, person.name, person.job, person.character, person.profilePath)
                        else batch.add(row.movieId, person)
                    }
                }
                checkActive()
                batch?.flush()
                if (batch?.wroteRecords == true) database.movieEntityQueries.notifyRestoredMoviePersons()
                checkActive()
                if (rows.isNotEmpty()) q.markAppliedPeopleRange(rows.first().rowId - 1, rows.last().rowId)
                checkActive()
            }
            BackupCreditBatchResult(rows.size, q.readyCreditBatch(1).executeAsOneOrNull() != null)
        }

    fun applyNextAuxiliaryBatch(kind: String, limit: Int, underSyncHandoff: Boolean = false, checkActive: () -> Unit = {}): BackupAuxiliaryBatchResult =
        database.transactionWithResult {
            require(kind in backupAuxiliaryKinds && limit in 1..500)
            val q = database.backupMergeQueries
            val setup = database.accountSetupQueries
            val movies = database.movieEntityQueries
            check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
            check(underSyncHandoff || (database.watchlistSyncQueries.tracking().executeAsOne().enabled == 0L &&
                database.viewingSyncQueries.control().executeAsOne().enabled == 0L)) {
                "Backup merging is unavailable while account synchronization is enabled."
            }
            checkActive()
            val rows = q.readyAuxiliaryBatch(kind, limit.toLong()).executeAsList()
            val restore = BackupExportService(database)
            val csv = BackupCsvReviews(database)
            var nextList = setup.nextListId().executeAsOne()
            var applied = 0
            WatchlistOutbox(database).applyingRemote {
                rows.forEach { row ->
                    checkActive()
                    var accepted = true
                    when (kind) {
                        "customLists" -> {
                            val list = json.decodeFromString<CustomListBackupRow>(row.payload)
                            val stable = requireNotNull(list.stableId)
                            val decision = q.listDecision(stable, list.name).executeAsOneOrNull()
                            if (decision != null) {
                                val chosen = setup.listByStableId(decision.localStableId).executeAsOneOrNull()
                                if (chosen == null) {
                                    q.putReview(kind, row.recordKey, "The previously chosen list is no longer available")
                                    accepted = false
                                } else q.saveListMap(row.recordKey, chosen.stableId)
                            } else {
                                val matches = setup.matchingLists(stable, list.name).executeAsList()
                                if (matches.size > 1 || matches.any { it.stableId != stable || it.name != list.name }) {
                                    q.putReview(kind, row.recordKey, "List identity needs review")
                                    accepted = false
                                } else {
                                    val existing = matches.singleOrNull()
                                    if (existing == null) restore.restoreListRow(list.copy(id = nextList++))
                                    q.saveListMap(row.recordKey, existing?.stableId ?: stable)
                                }
                            }
                        }
                        "listEntries" -> {
                            val entry = json.decodeFromString<ListEntryBackupRow>(row.payload)
                            val movieMapping = requireNotNull(q.movieMap(entry.movieId.toString()).executeAsOneOrNull())
                            val movie = requireNotNull(setup.movieForBackupMerge(movieMapping.movieStableId).executeAsOneOrNull())
                            val mapping = requireNotNull(q.listMap(entry.listId.toString()).executeAsOneOrNull())
                            val list = requireNotNull(setup.listByStableId(mapping.listStableId).executeAsOneOrNull())
                            setup.mergeListEntry(list.id, movie.id)
                        }
                        "ignoredMovies" -> {
                            val ignored = json.decodeFromString<IgnoredMovieBackupRow>(row.payload)
                            if (setup.ignoredExists(ignored.tmdbId).executeAsOne() == 0L) {
                                movies.insertOrReplaceIgnoredMovie(ignored.tmdbId, ignored.title, ignored.year,
                                    ignored.posterPath, ignored.overview, ignored.runtimeMinutes, ignored.tmdbVoteAverage, ignored.createdAt)
                            }
                        }
                        "csvFilmReviews" -> csv.stageFilm(row.payload)
                        "csvRatingReviews" -> csv.applyStagedRating(row.recordKey, row.payload)
                    }
                    if (accepted) { q.markApplied(kind, row.recordKey); applied++ }
                }
                checkActive()
            }
            BackupAuxiliaryBatchResult(rows.size, applied, rows.size - applied,
                q.readyAuxiliaryBatch(kind, 1).executeAsOneOrNull() != null)
        }
}

internal val backupAuxiliaryKinds = backupCsvReviewKinds + setOf("customLists", "listEntries", "ignoredMovies")
