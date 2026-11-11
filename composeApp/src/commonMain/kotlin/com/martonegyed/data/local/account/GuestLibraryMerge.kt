package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.transfer.reconcileImportedLogs

class GuestMergeConflict(val key: String, val film: String, val account: MovieLogEntity,
    val guest: MovieLogEntity) : Exception("Choose which version of this log to keep.")
class GuestIdentityConflict(val film: String) : Exception("Movie identifiers disagree. Keep the libraries separate and correct the identifiers before merging.")

class GuestLibraryMerge(private val source: CineGraphDatabase, private val target: CineGraphDatabase) {
    fun merge(resolutions: Map<String, Boolean> = emptyMap()) {
        if (target.accountSetupQueries.readGuestChoice().executeAsOneOrNull() != null) return
        source.transaction {
            target.transaction merge@{
                if (target.accountSetupQueries.readGuestChoice().executeAsOneOrNull() != null) return@merge
                val q = target.movieEntityQueries
                val setup = target.accountSetupQueries
                val movieIds = mutableMapOf<Long, Long>()
                val newMovies = mutableSetOf<Long>()
                var nextMovie = setup.nextMovieId().executeAsOne()
                var nextLog = setup.nextLogId().executeAsOne()
                var nextList = setup.nextListId().executeAsOne()
                var after = 0L
                while (true) {
                    val batch = source.movieEntityQueries.selectBackupMovies(after).executeAsList()
                    if (batch.isEmpty()) break
                    for (movie in batch) {
                        val matches = setup.matchingMovies(movie.stableId, movie.imdbId, movie.letterboxdUri, movie.tmdbId).executeAsList()
                        if (matches.size > 1) throw GuestIdentityConflict(movie.name)
                        val existing = matches.singleOrNull()
                        if (existing != null && ((existing.tmdbId != null && movie.tmdbId != null && existing.tmdbId != movie.tmdbId) ||
                            (existing.imdbId != null && movie.imdbId != null && existing.imdbId != movie.imdbId))) throw GuestIdentityConflict(movie.name)
                        val id = existing?.id ?: nextMovie
                        movieIds[movie.id] = id
                        if (existing == null) {
                            newMovies.add(movie.id)
                            target.movieEntityQueries.restoreMovie(
                                id = nextMovie++,
                                name = movie.name,
                                year = movie.year,
                                letterboxdUri = movie.letterboxdUri,
                                imdbId = movie.imdbId,
                                isWatched = movie.isWatched,
                                inWatchlist = movie.inWatchlist,
                                isCached = movie.isCached,
                                posterPath = movie.posterPath,
                                backdropPath = movie.backdropPath,
                                overview = movie.overview,
                                runtimeMinutes = movie.runtimeMinutes,
                                tmdbId = movie.tmdbId,
                                tagline = movie.tagline,
                                originalTitle = movie.originalTitle,
                                originalLanguage = movie.originalLanguage,
                                budget = movie.budget,
                                revenue = movie.revenue,
                                genres = movie.genres,
                                hungarianTitle = movie.hungarianTitle,
                                tmdbPopularity = movie.tmdbPopularity,
                                tmdbVoteAverage = movie.tmdbVoteAverage,
                                tmdbVoteCount = movie.tmdbVoteCount,
                                collectionName = movie.collectionName,
                                trailerKey = movie.trailerKey,
                                mpaaRating = movie.mpaaRating,
                                addedDate = movie.addedDate,
                                studios = movie.studios,
                                productionCountries = movie.productionCountries,
                                spokenLanguages = movie.spokenLanguages,
                                similarMovies = movie.similarMovies,
                                tmdbReviews = movie.tmdbReviews
                            )
                            q.restoreMovieIdentity(movie.stableId, id)
                            if (movie.libraryStableId == null) q.deleteLibraryState(id)
                            else q.restoreLibraryIdentity(movie.libraryStableId, id)
                        } else if (movie.libraryStableId != null) {
                            setup.mergeLibraryState(id, existing.libraryStableId ?: movie.libraryStableId,
                                movie.isWatched, movie.inWatchlist, movie.addedDate)
                        }
                        val stored = q.getLogsForMovie(id).executeAsList().toMutableList()
                        for (log in source.movieEntityQueries.getLogsForMovie(movie.id).executeAsList()) {
                            val sameIdentity = setup.logByIdentity(log.stableId).executeAsOneOrNull()
                            if (sameIdentity != null && sameIdentity.movieId != id) throw GuestIdentityConflict(movie.name)
                            val imported = !log.sourceType.startsWith("MANUAL")
                            val same = sameIdentity ?: stored.firstOrNull {
                                imported && !it.sourceType.startsWith("MANUAL") &&
                                    ((log.watchedDate != null && it.watchedDate == log.watchedDate) ||
                                    (log.watchedDate == null && it.watchedDate == null && it.sourceType == log.sourceType && it.ratedDate == log.ratedDate))
                            }
                            if (same == null) {
                                val logId = nextLog++
                                q.restoreMovieLog(logId, id, log.watchedDate, log.loggedDate, log.rating, log.review, log.isRewatch, log.sourceType)
                                q.restoreLogIdentity(log.stableId, logId)
                                q.restoreLogDates(log.ratedDate, log.createdAt, logId)
                                stored.add(log.copy(id = logId, movieId = id))
                            } else {
                                val incompatible = if (sameIdentity != null) {
                                    same.copy(id = log.id, movieId = log.movieId) != log
                                } else {
                                    (same.rating != null && log.rating != null && same.rating != log.rating) ||
                                        (!same.review.isNullOrBlank() && !log.review.isNullOrBlank() && same.review != log.review)
                                }
                                if (incompatible && log.stableId !in resolutions) throw GuestMergeConflict(log.stableId, movie.name, same, log)
                                val chosen = when {
                                    incompatible && resolutions[log.stableId] == true -> log
                                    incompatible -> same
                                    else -> same.copy(rating = same.rating ?: log.rating, review = same.review ?: log.review,
                                        ratedDate = same.ratedDate ?: log.ratedDate)
                                }
                                q.updateMovieLog(chosen.watchedDate, chosen.loggedDate, chosen.rating, chosen.review, chosen.isRewatch, chosen.sourceType, same.id)
                                q.restoreLogDates(chosen.ratedDate, chosen.createdAt, same.id)
                                stored[stored.indexOfFirst { it.id == same.id }] = chosen.copy(id = same.id, movieId = id, stableId = same.stableId)
                            }
                        }
                        reconcileImportedLogs(target, stored.filterNot { it.sourceType.startsWith("MANUAL") }.toMutableList())
                    }
                    after = batch.last().id
                }
                after = 0L
                while (true) {
                    val batch = source.movieEntityQueries.selectBackupPeople(after).executeAsList()
                    if (batch.isEmpty()) break
                    batch.filter { it.movieId in newMovies }.forEach {
                        q.insertMoviePerson(movieIds.getValue(it.movieId), it.name, it.job, it.character, it.profilePath)
                    }
                    after = batch.last().id
                }
                val lists = mutableMapOf<Long, Long>()
                source.movieEntityQueries.selectAllCustomLists().executeAsList().forEach {
                    val matches = setup.matchingLists(it.stableId, it.name).executeAsList()
                    if (matches.size > 1 || matches.any { match -> match.stableId == it.stableId && match.name != it.name }) throw GuestIdentityConflict(it.name)
                    val id = matches.singleOrNull()?.id ?: nextList++.also { id ->
                        q.restoreCustomList(id, it.name)
                        q.restoreListIdentity(it.stableId, id)
                    }
                    lists[it.id] = id
                }
                source.movieEntityQueries.selectAllListEntries().executeAsList().forEach {
                    setup.mergeListEntry(lists.getValue(it.listId), movieIds.getValue(it.movieId))
                }
                after = 0L
                while (true) {
                    val batch = source.movieEntityQueries.selectBackupIgnored(after).executeAsList()
                    if (batch.isEmpty()) break
                    batch.filter { setup.ignoredExists(it.tmdbId).executeAsOne() == 0L }.forEach {
                        q.insertOrReplaceIgnoredMovie(it.tmdbId, it.title, it.year, it.posterPath, it.overview, it.runtimeMinutes, it.tmdbVoteAverage, it.createdAt)
                    }
                    after = batch.last().tmdbId
                }
                setup.saveGuestChoice("merged")
            }
        }
    }
}
