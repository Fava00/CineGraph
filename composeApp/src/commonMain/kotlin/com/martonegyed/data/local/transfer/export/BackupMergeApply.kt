package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.account.WatchlistOutbox
import kotlinx.serialization.json.Json

internal class BackupMergeApply(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun apply(underSyncHandoff: Boolean = false, checkActive: () -> Unit = {}) = database.transaction {
        val q = database.backupMergeQueries
        check(q.session().executeAsOneOrNull()?.state == "prepared") { "Prepare the backup before applying it." }
        val movies = database.accountSetupQueries.backupPreviewMovies().executeAsList()
        val matcher = BackupMergeMatcher(movies.map {
            BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year)
        }, emptyList())
        val restore = BackupExportService(database)
        val setup = database.accountSetupQueries
        val movieQueries = database.movieEntityQueries
        val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
        val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
        check(underSyncHandoff || (!watchlistEnabled && !viewingEnabled)) {
            "Backup merging is unavailable while account synchronization is enabled."
        }
        var nextMovie = setup.nextMovieId().executeAsOne()
        var nextLog = setup.nextLogId().executeAsOne()
        var nextList = setup.nextListId().executeAsOne()

        fun pending(kind: String, consume: (String, String) -> Unit) {
            var after = 0L
            while (true) {
                checkActive()
                val batch = q.pendingAfter(kind, after).executeAsList()
                if (batch.isEmpty()) return
                batch.forEach {
                    checkActive()
                    if (q.hasReview(kind, it.recordKey).executeAsOne() == 0L) consume(it.recordKey, it.payload)
                }
                after = batch.last().rowId
            }
        }

        fun defer(kind: String, id: String) = q.deferChange(kind, id)
        fun movieFor(key: String) = q.movieMap(key).executeAsOneOrNull()?.let { mapping ->
            setup.movieForBackupMerge(mapping.movieStableId).executeAsOneOrNull()
        }

        WatchlistOutbox(database).applyingRemote {
            pending("movies") { key, payload ->
                val movie = json.decodeFromString<MovieBackupRow>(payload)
                val stable = requireNotNull(movie.stableId)
                when (val match = BackupMovieDecisions(database).match(movie) ?:
                    matcher.movie(BackupMovieIdentity(stable, movie.tmdbId, movie.imdbId,
                        movie.letterboxdUri, movie.name, movie.year))) {
                    is BackupMatch.Review -> q.putReview("movies", key, "Film identity changed and needs review")
                    else -> {
                        val existing = (match as? BackupMatch.Merge)?.let {
                            setup.movieForBackupMerge(it.stableId).executeAsOneOrNull()
                        }
                        check(match !is BackupMatch.Merge || existing != null) { "Matched film is unavailable." }
                        val localStable: String
                        if (existing == null) {
                            val id = nextMovie++
                            restore.restoreMovieRow(movie.copy(id = id), 3)
                            localStable = stable
                            if (watchlistEnabled && movie.inWatchlist == 1L) defer("watchlist", localStable)
                            if (viewingEnabled && movie.isWatched == 1L) defer("watched", localStable)
                        } else {
                            localStable = existing.stableId
                            if (movie.libraryStableId != null) {
                                setup.mergeLibraryState(existing.id, existing.libraryStableId ?: movie.libraryStableId,
                                    movie.isWatched, movie.inWatchlist, movie.addedDate)
                            }
                            if (watchlistEnabled && existing.inWatchlist == 0L && movie.inWatchlist == 1L) defer("watchlist", localStable)
                            if (viewingEnabled && existing.isWatched == 0L && movie.isWatched == 1L) defer("watched", localStable)
                        }
                        q.saveMovieMap(key, localStable, if (existing == null) 1 else 0)
                        q.markApplied("movies", key)
                    }
                }
            }
            pending("logs") { key, payload ->
                val log = json.decodeFromString<MovieLogBackupRow>(payload)
                val movie = movieFor(log.movieId.toString())
                if (movie != null) {
                    if (BackupLogDecisions(database).wasHandled(log, movie.id)) {
                        q.markApplied("logs", key)
                        return@pending
                    }
                    val identity = setup.logByIdentity(requireNotNull(log.stableId)).executeAsOneOrNull()
                    val localLogs = movieQueries.getLogsForMovie(movie.id).executeAsList()
                    val rows = localLogs.map {
                        MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating,
                            it.review, it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
                    }.toMutableList()
                    if (identity != null && identity.movieId != movie.id) rows.add(MovieLogBackupRow(identity.id,
                        identity.movieId, identity.watchedDate, identity.loggedDate, identity.rating, identity.review,
                        identity.isRewatch, identity.sourceType, identity.stableId, identity.ratedDate, identity.createdAt))
                    when (val match = BackupMergeMatcher(emptyList(), rows).log(log, movie.id)) {
                        is BackupMatch.Review -> q.putReview("logs", key, "Viewing changed and needs review")
                        BackupMatch.Add -> {
                            restore.restoreLogRow(log.copy(id = nextLog++, movieId = movie.id), 3)
                            if (viewingEnabled) defer("log", requireNotNull(log.stableId))
                            q.markApplied("logs", key)
                        }
                        is BackupMatch.Merge -> {
                            val current = localLogs.single { it.stableId == match.stableId }
                            val watched = current.watchedDate ?: log.watchedDate
                            val logged = current.loggedDate ?: log.loggedDate
                            val rating = current.rating ?: log.rating
                            val review = current.review?.takeUnless { it.isBlank() } ?: log.review
                            val rated = current.ratedDate ?: log.ratedDate
                            val created = current.createdAt ?: log.createdAt
                            val changed = watched != current.watchedDate || logged != current.loggedDate ||
                                rating != current.rating || review != current.review || rated != current.ratedDate || created != current.createdAt
                            if (changed) {
                                movieQueries.updateMovieLog(watched, logged, rating, review, current.isRewatch, current.sourceType, current.id)
                                movieQueries.restoreLogDates(rated, created, current.id)
                                if (viewingEnabled) defer("log", current.stableId)
                            }
                            q.markApplied("logs", key)
                        }
                    }
                }
            }
            pending("people") { key, payload ->
                val person = json.decodeFromString<MoviePersonBackupRow>(payload)
                val mapping = q.movieMap(person.movieId.toString()).executeAsOneOrNull()
                val movie = movieFor(person.movieId.toString())
                if (movie != null && mapping != null) {
                    if (mapping.added == 1L) movieQueries.insertMoviePerson(movie.id, person.name, person.job, person.character, person.profilePath)
                    q.markApplied("people", key)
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
}
