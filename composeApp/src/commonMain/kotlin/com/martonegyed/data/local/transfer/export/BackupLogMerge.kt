package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupLogMerge(private val database: CineGraphDatabase, private val viewingEnabled: Boolean, private val protectDeferred: Boolean = false) {
    private val json = Json { explicitNulls = false }
    private val q = database.backupMergeQueries
    private val setup = database.accountSetupQueries
    private val movies = database.movieEntityQueries
    private val restore = BackupExportService(database)
    private val mapCsvLogs = q.countRecords("csvRatingReviews").executeAsOne() > 0L
    private var nextLog = setup.nextLogId().executeAsOne()

    fun apply(key: String, payload: String): Boolean {
        val log = json.decodeFromString<MovieLogBackupRow>(payload)
        val mapping = q.movieMap(log.movieId.toString()).executeAsOneOrNull() ?: return false
        val movie = setup.movieForBackupMerge(mapping.movieStableId).executeAsOneOrNull() ?: return false
        val sourceId = requireNotNull(log.stableId)
        val handled = BackupLogDecisions(database).handledLogId(log, movie.id)
        if (handled != null) {
            if (mapCsvLogs) database.backupCsvRatingLinkQueries.recordLogMatch(sourceId = sourceId, localId = handled)
            q.markApplied("logs", key)
            return true
        }
        val identity = setup.logByIdentity(sourceId).executeAsOneOrNull()
        val localLogs = movies.getLogsForMovie(movie.id).executeAsList()
        val rows = localLogs.map {
            MovieLogBackupRow(it.id, it.movieId, it.watchedDate, it.loggedDate, it.rating,
                it.review, it.isRewatch, it.sourceType, it.stableId, it.ratedDate, it.createdAt)
        }.toMutableList()
        if (identity != null && identity.movieId != movie.id) rows.add(MovieLogBackupRow(identity.id,
            identity.movieId, identity.watchedDate, identity.loggedDate, identity.rating, identity.review,
            identity.isRewatch, identity.sourceType, identity.stableId, identity.ratedDate, identity.createdAt))
        val destination = when (val match = BackupMergeMatcher(emptyList(), rows).log(log, movie.id)) {
            is BackupMatch.Review -> {
                q.putReview("logs", key, "Viewing changed and needs review")
                return false
            }
            BackupMatch.Add -> {
                if (protectDeferred && (q.hasDeferred("log", sourceId).executeAsOne() != 0L ||
                        q.hasDeferred("pending_log", sourceId).executeAsOne() != 0L)) {
                    q.putReview("logs", key, "This log has an unresolved sync change")
                    q.decideReview(BACKUP_SYNC_REVIEW, "logs", key)
                    return false
                }
                restore.restoreLogRow(log.copy(id = nextLog++, movieId = movie.id), 3)
                if (viewingEnabled) q.deferChange("log", sourceId)
                sourceId
            }
            is BackupMatch.Merge -> {
                val current = localLogs.single { it.stableId == match.stableId }
                val watched = current.watchedDate ?: log.watchedDate
                val logged = current.loggedDate ?: log.loggedDate
                val rating = current.rating ?: log.rating
                val review = current.review?.takeUnless { it.isBlank() } ?: log.review
                val rated = current.ratedDate ?: log.ratedDate
                val created = current.createdAt ?: log.createdAt
                if (watched != current.watchedDate || logged != current.loggedDate || rating != current.rating ||
                    review != current.review || rated != current.ratedDate || created != current.createdAt) {
                    if (protectDeferred && (q.hasDeferred("log", current.stableId).executeAsOne() != 0L ||
                            q.hasDeferred("pending_log", current.stableId).executeAsOne() != 0L)) {
                        q.putReview("logs", key, "This log has an unresolved sync change")
                        q.decideReview(BACKUP_SYNC_REVIEW, "logs", key)
                        return false
                    }
                    movies.updateMovieLog(watched, logged, rating, review, current.isRewatch, current.sourceType, current.id)
                    movies.restoreLogDates(rated, created, current.id)
                    if (viewingEnabled) q.deferChange("log", current.stableId)
                }
                current.stableId
            }
        }
        if (mapCsvLogs) database.backupCsvRatingLinkQueries.recordLogMatch(sourceId = sourceId, localId = destination)
        q.markApplied("logs", key)
        return true
    }
}
