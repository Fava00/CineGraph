package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupMovieMerge(
    private val database: CineGraphDatabase,
    private val watchlistEnabled: Boolean,
    private val viewingEnabled: Boolean,
    private val protectDeferred: Boolean = false
) {
    private val json = Json { explicitNulls = false }
    private val q = database.backupMergeQueries
    private val setup = database.accountSetupQueries
    private val restore = BackupExportService(database)
    private val matcher = BackupMergeMatcher(setup.backupPreviewMovies().executeAsList().map {
        BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year)
    }, emptyList())
    private var nextMovie = setup.nextMovieId().executeAsOne()

    fun apply(key: String, payload: String): Boolean {
        val movie = json.decodeFromString<MovieBackupRow>(payload)
        val stable = requireNotNull(movie.stableId)
        val match = BackupMovieDecisions(database).match(movie) ?:
            matcher.movie(BackupMovieIdentity(stable, movie.tmdbId, movie.imdbId,
                movie.letterboxdUri, movie.name, movie.year))
        if (match is BackupMatch.Review) {
            q.putReview("movies", key, "Film identity changed and needs review")
            return false
        }
        val existing = (match as? BackupMatch.Merge)?.let {
            setup.movieForBackupMerge(it.stableId).executeAsOneOrNull()
        }
        check(match !is BackupMatch.Merge || existing != null) { "Matched film is unavailable." }
        val candidate = existing?.stableId ?: stable
        if (protectDeferred) {
            val blockedWatchlist = movie.inWatchlist == 1L && existing?.inWatchlist != 1L &&
                q.hasDeferred("watchlist", candidate).executeAsOne() != 0L
            val blockedWatched = movie.isWatched == 1L && existing?.isWatched != 1L &&
                (q.hasDeferred("watched", candidate).executeAsOne() != 0L || q.hasDeferred("pending_watched", candidate).executeAsOne() != 0L)
            if (blockedWatchlist || blockedWatched) {
                q.putReview("movies", key, "This movie has an unresolved sync change")
                q.decideReview(BACKUP_SYNC_REVIEW, "movies", key)
                return false
            }
        }
        val localStable: String
        if (existing == null) {
            val id = nextMovie++
            restore.restoreMovieRow(movie.copy(id = id), 3)
            localStable = stable
            if (watchlistEnabled && movie.inWatchlist == 1L) q.deferChange("watchlist", localStable)
            if (viewingEnabled && movie.isWatched == 1L) q.deferChange("watched", localStable)
        } else {
            localStable = existing.stableId
            if (movie.libraryStableId != null) {
                setup.mergeLibraryState(existing.id, existing.libraryStableId ?: movie.libraryStableId,
                    movie.isWatched, movie.inWatchlist, movie.addedDate)
            }
            if (watchlistEnabled && existing.inWatchlist == 0L && movie.inWatchlist == 1L) q.deferChange("watchlist", localStable)
            if (viewingEnabled && existing.isWatched == 0L && movie.isWatched == 1L) q.deferChange("watched", localStable)
        }
        q.saveMovieMap(key, localStable, if (existing == null) 1 else 0)
        q.markApplied("movies", key)
        return true
    }
}
