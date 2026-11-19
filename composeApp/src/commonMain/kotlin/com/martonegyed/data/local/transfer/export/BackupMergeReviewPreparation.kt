package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupMergeReviewPreparation(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun recheckMovieLogs(movieKey: String, checkActive: () -> Unit = {}) = database.transaction {
        val q = database.backupMergeQueries
        val mapping = q.movieMap(movieKey).executeAsOneOrNull() ?: return@transaction
        val movie = database.accountSetupQueries.movieForBackupMerge(mapping.movieStableId).executeAsOneOrNull() ?: return@transaction
        val local = database.movieEntityQueries.getLogsForMovie(movie.id).executeAsList().map {
            MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating,
                it.review, it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
        }
        val matcher = BackupMergeMatcher(emptyList(), local)
        val records = q.pendingLogsForMovie(movieKey).executeAsList().map { it to json.decodeFromString<MovieLogBackupRow>(it.payload) }
        val repeated = records.groupBy { it.second.watchedDate }.filterValues { it.size > 1 }.keys
        records.forEach { (record, log) ->
            checkActive()
            if (record.reviewReason == "Viewing or rating needs review" && log.watchedDate !in repeated &&
                matcher.log(log, movie.id) !is BackupMatch.Review) q.removeReview("logs", record.recordKey)
        }
        checkActive()
    }

    fun prepare(checkActive: () -> Unit = {}) = database.transaction {
        checkActive()
        val q = database.backupMergeQueries
        check(q.session().executeAsOneOrNull() != null) { "No staged backup." }
        check(q.reviews().executeAsList().isEmpty()) { "Backup reviews have already been prepared." }
        val movies = database.accountSetupQueries.backupPreviewMovies().executeAsList()
        val logs = database.movieEntityQueries.selectAllMovieLogs().executeAsList().map {
            MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating, it.review,
                it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
        }
        val matcher = BackupMergeMatcher(movies.map {
            BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year)
        }, logs)
        val localIds = movies.associate { it.stableId to it.id }
        val movieMatches = mutableMapOf<Long, BackupMatch>()
        val decidedMovies = mutableSetOf<Long>()
        val decisionsForMovies = BackupMovieDecisions(database)
        val externalIds = mutableMapOf<String, MutableList<Long>>()
        val titles = mutableMapOf<Pair<String, Long>, MutableList<Long>>()
        q.records("movies").executeAsList().forEach { record ->
            checkActive()
            val movie = json.decodeFromString<MovieBackupRow>(record.payload)
            val previous = decisionsForMovies.match(movie)
            if (previous != null) decidedMovies.add(movie.id)
            movieMatches[movie.id] = previous ?: matcher.movie(BackupMovieIdentity(requireNotNull(movie.stableId),
                movie.tmdbId, movie.imdbId, movie.letterboxdUri, movie.name, movie.year))
            titles.getOrPut(movie.name.trim().lowercase() to movie.year) { mutableListOf() }.add(movie.id)
            listOfNotNull(movie.tmdbId?.let { "tmdb:$it" }, movie.imdbId?.let { "imdb:$it" },
                movie.letterboxdUri?.let { "letterboxd:$it" }).forEach {
                externalIds.getOrPut(it) { mutableListOf() }.add(movie.id)
            }
        }
        externalIds.values.filter { it.size > 1 }.flatten().filterNot { it in decidedMovies }.forEach { movieMatches[it] = BackupMatch.Review(emptyList()) }
        titles.values.filter { it.size > 1 }.flatten().filterNot { it in decidedMovies }.forEach { movieMatches[it] = BackupMatch.Review(emptyList()) }
        movieMatches.entries.filter { it.value is BackupMatch.Merge }
            .groupBy { (it.value as BackupMatch.Merge).stableId }.values
            .filter { it.size > 1 }.flatten().filterNot { it.key in decidedMovies }.forEach { movieMatches[it.key] = BackupMatch.Review(emptyList()) }
        movieMatches.filterValues { it is BackupMatch.Review }.keys.forEach {
            q.putReview("movies", it.toString(), "Film identity needs review")
        }
        val logRows = q.records("logs").executeAsList().map {
            checkActive()
            json.decodeFromString<MovieLogBackupRow>(it.payload)
        }
        val decisions = BackupLogDecisions(database)
        val handled = logRows.filter { log ->
            checkActive()
            val movie = movieMatches.getValue(log.movieId)
            movie is BackupMatch.Merge && decisions.wasHandled(log, requireNotNull(localIds[movie.stableId]))
        }.mapTo(mutableSetOf()) { it.id }
        val repeated = logRows.filterNot { it.id in handled }.groupBy { log ->
            checkActive()
            val movie = movieMatches.getValue(log.movieId)
            val filmKey = if (movie is BackupMatch.Merge) "local:${movie.stableId}" else "backup:${log.movieId}"
            filmKey to log.watchedDate
        }.values.filter { it.size > 1 }.flatten().map { it.id }.toSet()
        logRows.forEach { log ->
            checkActive()
            if (log.id in handled) return@forEach
            val match = when (val movie = movieMatches.getValue(log.movieId)) {
                BackupMatch.Add -> matcher.log(log, -1)
                is BackupMatch.Review -> BackupMatch.Review(emptyList())
                is BackupMatch.Merge -> matcher.log(log, requireNotNull(localIds[movie.stableId]))
            }
            if (log.id in repeated || match is BackupMatch.Review) {
                q.putReview("logs", log.id.toString(), "Viewing or rating needs review")
            }
        }
        checkActive()
        q.setState("prepared")
    }
}
