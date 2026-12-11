package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.account.WatchlistOutbox
import kotlinx.serialization.json.Json

internal data class BackupMovieCandidate(val stableId: String, val title: String, val year: Long,
    val tmdbId: String?, val imdbId: String?, val letterboxdUri: String?)
internal data class BackupMovieReviewItem(val key: String, val reason: String, val incoming: MovieBackupRow,
    val candidates: List<BackupMovieCandidate>, val canAddSeparate: Boolean, val syncBlocked: Boolean = false)

internal class BackupMovieReviews(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun items(): List<BackupMovieReviewItem> = database.transactionWithResult {
        val movies = database.accountSetupQueries.backupPreviewMovies().executeAsList()
        database.backupMergeQueries.reviews().executeAsList().filter { it.kind == "movies" }.map { entry ->
            val incoming = json.decodeFromString<MovieBackupRow>(entry.payload)
            val candidates = movies.filter {
                it.stableId == incoming.stableId ||
                    (incoming.tmdbId != null && it.tmdbId == incoming.tmdbId) ||
                    (incoming.imdbId != null && it.imdbId == incoming.imdbId) ||
                    (incoming.letterboxdUri != null && it.letterboxdUri == incoming.letterboxdUri) ||
                    (it.name.trim().equals(incoming.name.trim(), ignoreCase = true) && it.year == incoming.year)
            }.map { BackupMovieCandidate(it.stableId, it.name, it.year, it.tmdbId, it.imdbId, it.letterboxdUri) }
            val collisions = database.accountSetupQueries.matchingMovies(requireNotNull(incoming.stableId), incoming.imdbId,
                incoming.letterboxdUri, incoming.tmdbId).executeAsList()
            BackupMovieReviewItem(entry.recordKey, entry.reason, incoming, candidates, collisions.isEmpty(), isBackupSyncReview(entry.decision, entry.reason))
        }
    }

    fun choose(item: BackupMovieReviewItem, candidateId: String, underSyncHandoff: Boolean = false, clearDependentReviews: Boolean = true) = database.transaction {
        val watchlist = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
        val viewing = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
        check(underSyncHandoff || (!watchlist && !viewing)) { "Backup review requires a sync handoff." }
        val current = items().singleOrNull { it.key == item.key }
        check(current == item) { "This film conflict changed; review it again." }
        check(!current.syncBlocked) { "Retry this film after resolving its synchronization issue." }
        require(current.candidates.any { it.stableId == candidateId }) { "Choose a listed film." }
        val movie = requireNotNull(database.accountSetupQueries.movieForBackupMerge(candidateId).executeAsOneOrNull())
        val incoming = current.incoming
        val deferred = database.backupMergeQueries
        check(!(watchlist && movie.inWatchlist == 0L && incoming.inWatchlist == 1L && deferred.hasDeferred("watchlist", candidateId).executeAsOne() != 0L) &&
            !(viewing && movie.isWatched == 0L && incoming.isWatched == 1L &&
                (deferred.hasDeferred("watched", candidateId).executeAsOne() != 0L || deferred.hasDeferred("pending_watched", candidateId).executeAsOne() != 0L))) {
            "This film has a pending sync change. Resolve it before choosing a backup version."
        }
        val existingIdentity = database.accountSetupQueries.movieForBackupMerge(requireNotNull(incoming.stableId)).executeAsOneOrNull()
        require(existingIdentity == null || existingIdentity.stableId == candidateId) { "The backup identity belongs to another film." }
        WatchlistOutbox(database).applyingRemote {
            if (incoming.libraryStableId != null) database.accountSetupQueries.mergeLibraryState(movie.id,
                movie.libraryStableId ?: incoming.libraryStableId, incoming.isWatched, incoming.inWatchlist, incoming.addedDate)
            if (watchlist && movie.inWatchlist == 0L && incoming.inWatchlist == 1L)
                database.backupMergeQueries.deferChange("watchlist", candidateId)
            if (viewing && movie.isWatched == 0L && incoming.isWatched == 1L)
                database.backupMergeQueries.deferChange("watched", candidateId)
            BackupMovieDecisions(database).save(incoming, candidateId)
            database.backupMergeQueries.saveMovieMap(item.key, candidateId, 0)
            database.backupMergeQueries.markApplied("movies", item.key)
            database.backupMergeQueries.removeReview("movies", item.key)
            if (clearDependentReviews) database.backupMergeQueries.clearLogReviewsForMovie(item.key)
        }
    }

    fun keepSeparate(item: BackupMovieReviewItem, underSyncHandoff: Boolean = false, clearDependentReviews: Boolean = true) = database.transaction {
        val watchlist = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
        val viewing = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
        check(underSyncHandoff || (!watchlist && !viewing)) { "Backup review requires a sync handoff." }
        val current = items().singleOrNull { it.key == item.key }
        check(current == item && current.canAddSeparate) { "Film identifiers changed; review this entry again." }
        check(!current.syncBlocked) { "Retry this film after resolving its synchronization issue." }
        val incoming = current.incoming
        val stable = requireNotNull(incoming.stableId)
        check(!(watchlist && incoming.inWatchlist == 1L && database.backupMergeQueries.hasDeferred("watchlist", stable).executeAsOne() != 0L) &&
            !(viewing && incoming.isWatched == 1L && (database.backupMergeQueries.hasDeferred("watched", stable).executeAsOne() != 0L ||
                database.backupMergeQueries.hasDeferred("pending_watched", stable).executeAsOne() != 0L))) {
            "This film has a pending sync change. Resolve it before choosing a backup version."
        }
        val id = database.accountSetupQueries.nextMovieId().executeAsOne()
        WatchlistOutbox(database).applyingRemote {
            BackupExportService(database).restoreMovieRow(incoming.copy(id = id), 3)
            if (watchlist && incoming.inWatchlist == 1L) database.backupMergeQueries.deferChange("watchlist", stable)
            if (viewing && incoming.isWatched == 1L) database.backupMergeQueries.deferChange("watched", stable)
            BackupMovieDecisions(database).save(incoming, stable)
            database.backupMergeQueries.saveMovieMap(item.key, stable, 1)
            database.backupMergeQueries.markApplied("movies", item.key)
            database.backupMergeQueries.removeReview("movies", item.key)
            if (clearDependentReviews) database.backupMergeQueries.clearLogReviewsForMovie(item.key)
        }
    }
}
