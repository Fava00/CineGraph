package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.account.WatchlistOutbox
import kotlinx.serialization.json.Json

internal data class BackupLogReviewItem(
    val key: String,
    val title: String,
    val reason: String,
    val movieStableId: String?,
    val local: MovieLogBackupRow?,
    val incoming: MovieLogBackupRow,
    val canChooseVersion: Boolean,
    val candidates: List<MovieLogBackupRow>,
    val canKeepBoth: Boolean,
    val syncBlocked: Boolean = false
)

internal enum class BackupLogChoice { LOCAL, BACKUP, BOTH }

internal class BackupLogReviews(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun items(): List<BackupLogReviewItem> = database.transactionWithResult {
        val q = database.backupMergeQueries
        q.reviews().executeAsList().filter { it.kind == "logs" }.map { entry ->
            val incoming = json.decodeFromString<MovieLogBackupRow>(entry.payload)
            val mapping = q.movieMap(incoming.movieId.toString()).executeAsOneOrNull()
            val movie =
                mapping?.let { database.accountSetupQueries.movieForBackupMerge(it.movieStableId).executeAsOneOrNull() }
            val identity =
                incoming.stableId?.let { database.accountSetupQueries.logByIdentity(it).executeAsOneOrNull() }
            val localLogs = movie?.let { database.movieEntityQueries.getLogsForMovie(it.id).executeAsList() }.orEmpty()
            val candidates = if (identity != null) listOf(identity) else localLogs.filter {
                if (incoming.watchedDate == null) it.watchedDate == null else it.watchedDate == incoming.watchedDate
            }
            val eligible = candidates.filter { it.movieId == movie?.id }.map { it.toBackupRow() }
            val local = eligible.singleOrNull()
            BackupLogReviewItem(
                entry.recordKey, movie?.name ?: "Film awaiting review", entry.reason,
                movie?.stableId, local, incoming,
                local != null && ratingOnly(local) == ratingOnly(incoming), eligible, movie != null,
                isBackupSyncReview(entry.decision, entry.reason)
            )
        }
    }

    fun choose(item: BackupLogReviewItem, useBackup: Boolean) =
        choose(item, if (useBackup) BackupLogChoice.BACKUP else BackupLogChoice.LOCAL, item.local?.stableId)

    fun choose(
        item: BackupLogReviewItem, choice: BackupLogChoice, candidateId: String? = null,
        underSyncHandoff: Boolean = false
    ) = database.transaction {
        val watchlist = database.watchlistSyncQueries.tracking().executeAsOne().enabled
        val viewing = database.viewingSyncQueries.control().executeAsOne().enabled
        check(underSyncHandoff || (watchlist == 0L && viewing == 0L)) { "Backup review requires a sync handoff." }
        val current = items().singleOrNull { it.key == item.key }
        check(current == item) { "This conflict changed; review the latest versions." }
        check(!current.syncBlocked) { "Retry this viewing after resolving its synchronization issue." }
        val local = current.candidates.singleOrNull { it.stableId == candidateId }
        if (choice == BackupLogChoice.BACKUP && local?.stableId != null) {
            check(
                database.backupMergeQueries.hasDeferred("log", local.stableId).executeAsOne() == 0L &&
                        database.backupMergeQueries.hasDeferred("pending_log", local.stableId).executeAsOne() == 0L
            ) {
                "This viewing has a pending sync change. Resolve it before choosing a backup version."
            }
        }
        if (choice == BackupLogChoice.BOTH && current.incoming.stableId != null) {
            check(
                database.backupMergeQueries.hasDeferred("log", current.incoming.stableId).executeAsOne() == 0L &&
                        database.backupMergeQueries.hasDeferred("pending_log", current.incoming.stableId)
                            .executeAsOne() == 0L
            ) {
                "This viewing has a pending sync change. Resolve it before choosing a backup version."
            }
        }
        val incoming = current.incoming
        if (choice != BackupLogChoice.BOTH) {
            check(local != null && ratingOnly(local) == ratingOnly(incoming)) { "Choose a compatible local entry." }
        }
        val movie =
            requireNotNull(
                database.accountSetupQueries.movieForBackupMerge(requireNotNull(current.movieStableId))
                    .executeAsOneOrNull()
            )
        WatchlistOutbox(database).applyingRemote {
            val chosenStable = when (choice) {
                BackupLogChoice.LOCAL -> requireNotNull(local?.stableId)
                BackupLogChoice.BACKUP -> {
                    val target = requireNotNull(local)
                    database.movieEntityQueries.updateMovieLog(
                        incoming.watchedDate, incoming.loggedDate, incoming.rating,
                        incoming.review, incoming.isRewatch, incoming.sourceType, target.id
                    )
                    database.movieEntityQueries.restoreLogDates(incoming.ratedDate, incoming.createdAt, target.id)
                    requireNotNull(target.stableId).also {
                        if (viewing == 1L) database.backupMergeQueries.deferChange(
                            "log",
                            it
                        )
                    }
                }

                BackupLogChoice.BOTH -> {
                    check(current.canKeepBoth) { "The film must be resolved first." }
                    val id = database.accountSetupQueries.nextLogId().executeAsOne()
                    val stable = requireNotNull(incoming.stableId)
                    val identityAvailable =
                        database.accountSetupQueries.logByIdentity(stable).executeAsOneOrNull() == null
                    BackupExportService(database).restoreLogRow(
                        incoming.copy(
                        id = id, movieId = movie.id,
                        stableId = stable.takeIf { identityAvailable }), 3
                    )
                    val created =
                        database.movieEntityQueries.getLogsForMovie(movie.id).executeAsList().single { it.id == id }
                    if (!ratingOnly(incoming) && movie.isWatched == 0L) {
                        database.viewingSyncQueries.markWatched(movie.id)
                        if (viewing == 1L) database.backupMergeQueries.deferChange("watched", movie.stableId)
                    }
                    created.stableId.also { if (viewing == 1L) database.backupMergeQueries.deferChange("log", it) }
                }
            }
            BackupLogDecisions(database).save(incoming, chosenStable, choice.name)
            database.backupCsvRatingLinkQueries.recordLogMatch(
                sourceId = requireNotNull(incoming.stableId),
                localId = chosenStable
            )
            database.backupMergeQueries.markApplied("logs", item.key)
            database.backupMergeQueries.removeReview("logs", item.key)
        }
    }

    private fun MovieLogEntity.toBackupRow() = MovieLogBackupRow(
        id, movieId, watchedDate, loggedDate,
        rating, review, isRewatch, sourceType, stableId, ratedDate, createdAt
    )

    private fun ratingOnly(log: MovieLogBackupRow) = log.watchedDate == null &&
            log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")
}
