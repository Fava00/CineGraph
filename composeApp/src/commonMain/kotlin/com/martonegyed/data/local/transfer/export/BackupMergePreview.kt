package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.repository.BackupSource
import kotlinx.serialization.json.Json

internal data class BackupMergePreview(
    val newMovies: Int,
    val existingMovies: Int,
    val newLogs: Int,
    val matchingLogs: Int,
    val moviesNeedingReview: Int,
    val logsNeedingReview: Int
)

internal class BackupMergePreviewer(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun preview(source: BackupSource, checkActive: () -> Unit = {}): BackupMergePreview {
        val localMovies = database.accountSetupQueries.backupPreviewMovies().executeAsList()
        val localLogs = database.movieEntityQueries.selectAllMovieLogs().executeAsList()
        val identities = localMovies.map { BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year) }
        val logs = localLogs.map {
            MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating, it.review,
                it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
        }
        val matcher = BackupMergeMatcher(identities, logs)
        val localIds = localMovies.associate { it.stableId to it.id }
        val incomingMovies = mutableMapOf<Long, BackupMatch>()
        val incomingExternalIds = mutableMapOf<String, MutableList<Long>>()
        val seenMovieIdentities = mutableSetOf<String>()
        val seenLogIds = mutableSetOf<Long>()
        val seenLogIdentities = mutableSetOf<String>()
        val stablePattern = Regex("[0-9a-f]{32}")
        val logMatches = mutableListOf<Pair<MovieLogBackupRow, BackupMatch>>()

        fun scan(selected: String, row: (String) -> Unit) {
            checkActive()
            val input = source.open()
            try {
                val version = BackupRecordReader(input, checkActive).read(setOf(selected)) { _, value ->
                    checkActive()
                    row(value)
                }
                require(version in 3..BACKUP_VERSION) { "Backup preview supports CineGraph backup versions 3 and 4." }
            } finally {
                input.close()
            }
        }

        scan("movies") { value ->
            val movie = json.decodeFromString<MovieBackupRow>(value)
            val stableId = requireNotNull(movie.stableId)
            require(movie.id > 0 && incomingMovies[movie.id] == null &&
                stableId.matches(stablePattern) && seenMovieIdentities.add(stableId)) {
                "Invalid or duplicate movie identity in backup"
            }
            val match = matcher.movie(BackupMovieIdentity(stableId, movie.tmdbId, movie.imdbId, movie.letterboxdUri, movie.name, movie.year))
            incomingMovies[movie.id] = match
            listOfNotNull(movie.tmdbId?.let { "tmdb:$it" }, movie.imdbId?.let { "imdb:$it" },
                movie.letterboxdUri?.let { "letterboxd:$it" }).forEach {
                incomingExternalIds.getOrPut(it) { mutableListOf() }.add(movie.id)
            }
        }
        incomingExternalIds.values.filter { it.size > 1 }.flatten().forEach {
            incomingMovies[it] = BackupMatch.Review(emptyList())
        }
        val newMovies = incomingMovies.values.count { it == BackupMatch.Add }
        val existingMovies = incomingMovies.values.count { it is BackupMatch.Merge }
        val movieReviews = incomingMovies.values.count { it is BackupMatch.Review }
        scan("logs") { value ->
            val log = json.decodeFromString<MovieLogBackupRow>(value)
            val stableId = requireNotNull(log.stableId)
            require(log.id > 0 && seenLogIds.add(log.id) && stableId.matches(stablePattern) &&
                seenLogIdentities.add(stableId)) { "Invalid or duplicate log identity in backup" }
            val movieMatch = requireNotNull(incomingMovies[log.movieId]) { "Backup log refers to a missing film" }
            val match = when (movieMatch) {
                BackupMatch.Add -> matcher.log(log, -1)
                is BackupMatch.Review -> BackupMatch.Review(emptyList())
                is BackupMatch.Merge -> matcher.log(log, requireNotNull(localIds[movieMatch.stableId]))
            }
            logMatches.add(log to match)
        }
        val repeated = logMatches.groupBy { (log, _) ->
            val movie = incomingMovies.getValue(log.movieId)
            val filmKey = if (movie is BackupMatch.Merge) "local:${movie.stableId}" else "backup:${log.movieId}"
            filmKey to log.watchedDate
        }.values.filter { it.size > 1 }.flatten().map { it.first.id }.toSet()
        val newLogs = logMatches.count { (log, match) -> log.id !in repeated && match == BackupMatch.Add }
        val matchingLogs = logMatches.count { (log, match) -> log.id !in repeated && match is BackupMatch.Merge }
        val logReviews = logMatches.size - newLogs - matchingLogs
        return BackupMergePreview(newMovies, existingMovies, newLogs, matchingLogs, movieReviews, logReviews)
    }
}
