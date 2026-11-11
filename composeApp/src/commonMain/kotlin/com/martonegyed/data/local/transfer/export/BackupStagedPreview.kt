package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal data class BackupStagedPreview(val newFilms: Int, val existingFilms: Int, val newLogs: Int,
    val existingLogs: Int, val watchlistEntries: Int)

internal class BackupStagedPreviewer(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun preview(): BackupStagedPreview {
        val q = database.backupMergeQueries
        val movies = database.accountSetupQueries.backupPreviewMovies().executeAsList()
        val logs = database.movieEntityQueries.selectAllMovieLogs().executeAsList().map {
            MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating, it.review,
                it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
        }
        val matcher = BackupMergeMatcher(movies.map {
            BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year)
        }, logs)
        val movieIds = movies.associate { it.stableId to it.id }
        val matches = mutableMapOf<Long, BackupMatch>()
        var newFilms = 0
        var existingFilms = 0
        var newLogs = 0
        var existingLogs = 0
        var watchlist = 0
        fun records(kind: String, consume: (String, String) -> Unit) {
            var after = 0L
            while (true) {
                val rows = q.recordsAfter(kind, after).executeAsList()
                if (rows.isEmpty()) return
                rows.forEach { consume(it.recordKey, it.payload) }
                after = rows.last().rowId
            }
        }
        records("movies") { key, payload ->
            val movie = json.decodeFromString<MovieBackupRow>(payload)
            if (movie.inWatchlist == 1L) watchlist++
            val mapping = q.movieMap(key).executeAsOneOrNull()
            val match = when {
                mapping != null -> BackupMatch.Merge(mapping.movieStableId)
                q.hasReview("movies", key).executeAsOne() > 0 -> BackupMatch.Review(emptyList())
                else -> BackupMovieDecisions(database).match(movie) ?: matcher.movie(BackupMovieIdentity(
                    requireNotNull(movie.stableId), movie.tmdbId, movie.imdbId, movie.letterboxdUri, movie.name, movie.year))
            }
            matches[movie.id] = match
            when (match) {
                BackupMatch.Add -> newFilms++
                is BackupMatch.Merge -> existingFilms++
                is BackupMatch.Review -> Unit
            }
        }
        records("logs") { key, payload ->
            val log = json.decodeFromString<MovieLogBackupRow>(payload)
            if (q.hasReview("logs", key).executeAsOne() == 0L) {
                val movie = matches[log.movieId]
                val match = when (movie) {
                    BackupMatch.Add -> matcher.log(log, -1)
                    is BackupMatch.Merge -> movieIds[movie.stableId]?.let { id ->
                        if (BackupLogDecisions(database).wasHandled(log, id)) BackupMatch.Merge(requireNotNull(log.stableId))
                        else matcher.log(log, id)
                    }
                    else -> null
                }
                when (match) {
                    BackupMatch.Add -> newLogs++
                    is BackupMatch.Merge -> existingLogs++
                    else -> Unit
                }
            }
        }
        return BackupStagedPreview(newFilms, existingFilms, newLogs, existingLogs, watchlist)
    }
}
