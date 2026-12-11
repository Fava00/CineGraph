package com.martonegyed.data.local.account

import app.cash.sqldelight.db.SqlDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.transfer.export.BackupMergeApply
import com.martonegyed.data.local.transfer.export.BackupMergeProgress
import com.martonegyed.data.local.transfer.export.BackupMergeReviewPreparation
import com.martonegyed.data.local.transfer.export.BackupLogChoice
import com.martonegyed.data.local.transfer.export.BackupLogReviewItem
import com.martonegyed.data.local.transfer.export.BackupLogReviews
import com.martonegyed.data.local.transfer.export.BackupMovieReviewItem
import com.martonegyed.data.local.transfer.export.BackupMovieReviews
import com.martonegyed.data.local.transfer.export.BackupMovieBatchResult
import com.martonegyed.data.local.transfer.export.BackupLogBatchResult
import com.martonegyed.data.local.transfer.export.BackupMovieMerge
import com.martonegyed.data.local.transfer.export.BackupLogMerge
import com.martonegyed.data.local.transfer.export.BACKUP_SYNC_REVIEW
import com.martonegyed.data.local.transfer.export.isBackupSyncReview
import com.martonegyed.domain.model.MovieLogRules

private class BackupCheckpointAmbiguity : IllegalStateException()

internal class BackupMergeHandoff(private val database: CineGraphDatabase, private val driver: SqlDriver? = null) {
    fun apply(
        ownerId: String?,
        supportsMutations: Boolean,
        onProgress: (BackupMergeProgress) -> Unit = {},
        checkActive: () -> Unit = {}
    ) = database.transaction {
        BackupMergeApply(database).apply(underSyncHandoff = true, onProgress = onProgress, checkActive = checkActive)
        reconcile(ownerId, supportsMutations, checkActive)
    }

    fun applyNextMovieBatch(
        limit: Int,
        ownerId: String?,
        supportsMutations: Boolean,
        checkActive: () -> Unit = {}
    ): BackupMovieBatchResult {
        var size = limit
        while (true) {
            checkActive()
            try {
                return database.transactionWithResult {
                    val previous = deferredKeys()
                    val result = BackupMergeApply(database).applyNextMovieBatch(
                        size,
                        underSyncHandoff = true,
                        checkActive = checkActive
                    )
                    reconcile(ownerId, supportsMutations, checkActive, previous, checkpoint = true)
                    result
                }
            } catch (e: BackupCheckpointAmbiguity) {
                if (size > 1) {
                    size = maxOf(1, size / 2); continue
                }
                return database.transactionWithResult {
                    checkActive()
                    val q = database.backupMergeQueries
                    val row = checkNotNull(q.readyMovieBatch(1).executeAsOneOrNull())
                    q.putReview(
                        "movies",
                        row.recordKey,
                        "This film cannot be synchronized safely yet. Review its account sync state before restoring it."
                    )
                    q.decideReview(BACKUP_SYNC_REVIEW, "movies", row.recordKey)
                    checkActive()
                    BackupMovieBatchResult(1, 0, 1, q.countReadyMovies().executeAsOne())
                }
            }
        }
    }

    fun applyNextLogBatch(
        limit: Int,
        ownerId: String?,
        supportsMutations: Boolean,
        checkActive: () -> Unit = {}
    ): BackupLogBatchResult {
        var size = limit
        while (true) {
            checkActive()
            try {
                return database.transactionWithResult {
                    val previous = deferredKeys()
                    val result = BackupMergeApply(database).applyNextLogBatch(
                        size,
                        underSyncHandoff = true,
                        checkActive = checkActive
                    )
                    reconcile(ownerId, supportsMutations, checkActive, previous, checkpoint = true)
                    result
                }
            } catch (e: BackupCheckpointAmbiguity) {
                if (size > 1) {
                    size = maxOf(1, size / 2); continue
                }
                return database.transactionWithResult {
                    checkActive()
                    val q = database.backupMergeQueries
                    val row = checkNotNull(q.readyLogBatch(1).executeAsOneOrNull())
                    q.putReview(
                        "logs",
                        row.recordKey,
                        "This viewing cannot be synchronized safely yet. Review its account sync state before restoring it."
                    )
                    q.decideReview(BACKUP_SYNC_REVIEW, "logs", row.recordKey)
                    checkActive()
                    BackupLogBatchResult(1, 0, 1, q.countReadyLogs().executeAsOne())
                }
            }
        }
    }

    fun applyNextCreditBatch(limit: Int, ownerId: String?, supportsMutations: Boolean, checkActive: () -> Unit = {}) =
        database.transactionWithResult {
            val previous = deferredKeys()
            val result = BackupMergeApply(database, driver).applyNextCreditBatch(
                limit,
                underSyncHandoff = true,
                checkActive = checkActive
            )
            reconcile(ownerId, supportsMutations, checkActive, previous)
            result
        }

    fun applyNextAuxiliaryBatch(
        kind: String,
        limit: Int,
        ownerId: String?,
        supportsMutations: Boolean,
        checkActive: () -> Unit = {}
    ) =
        database.transactionWithResult {
            val previous = deferredKeys()
            val result = BackupMergeApply(database).applyNextAuxiliaryBatch(
                kind,
                limit,
                underSyncHandoff = true,
                checkActive = checkActive
            )
            reconcile(ownerId, supportsMutations, checkActive, previous)
            result
        }

    fun chooseLog(
        item: BackupLogReviewItem, choice: BackupLogChoice, candidateId: String?, ownerId: String?,
        supportsMutations: Boolean, checkActive: () -> Unit = {}
    ) = database.transaction {
        val previous = deferredKeys()
        BackupLogReviews(database).choose(item, choice, candidateId, underSyncHandoff = true)
        reconcile(ownerId, supportsMutations, checkActive, previous, allowUnready = true)
    }

    fun retrySyncReview(
        kind: String, key: String, ownerId: String?, supportsMutations: Boolean,
        checkActive: () -> Unit = {}
    ): Boolean {
        require(kind == "movies" || kind == "logs")
        try {
            return database.transactionWithResult {
                checkActive()
                val q = database.backupMergeQueries
                val entry =
                    requireNotNull(q.reviews().executeAsList().singleOrNull { it.kind == kind && it.recordKey == key })
                check(isBackupSyncReview(entry.decision, entry.reason)) { "This entry needs a different review." }
                val previous = deferredKeys()
                q.removeReview(kind, key)
                val viewing = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
                val watchlist = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
                val applied = WatchlistOutbox(database).applyingRemote {
                    if (kind == "movies") BackupMovieMerge(database, watchlist, viewing, protectDeferred = true).apply(
                        key,
                        entry.payload
                    )
                    else BackupLogMerge(database, viewing, protectDeferred = true).apply(key, entry.payload)
                }
                if (!applied && q.hasReview(kind, key).executeAsOne() == 0L) {
                    q.putReview(kind, key, entry.reason)
                    q.decideReview(BACKUP_SYNC_REVIEW, kind, key)
                }
                if (applied) reconcile(ownerId, supportsMutations, checkActive, previous, checkpoint = true)
                checkActive()
                applied
            }
        } catch (_: BackupCheckpointAmbiguity) {
            return false
        }
    }

    fun skipSyncReview(kind: String, key: String, checkActive: () -> Unit = {}) = database.transaction {
        require(kind == "movies" || kind == "logs")
        checkActive()
        val q = database.backupMergeQueries
        val entry = requireNotNull(q.reviews().executeAsList().singleOrNull { it.kind == kind && it.recordKey == key })
        check(isBackupSyncReview(entry.decision, entry.reason)) { "This entry needs a different review." }
        if (kind == "movies") {
            check(q.movieMap(key).executeAsOneOrNull() == null) { "This film has already been restored." }
            q.skipMovieReviews(key)
            q.skipMovieRecords(key)
        } else {
            q.markApplied(kind, key)
            q.removeReview(kind, key)
        }
        checkActive()
    }

    fun chooseMovie(
        item: BackupMovieReviewItem, candidateId: String?, ownerId: String?, supportsMutations: Boolean,
        checkActive: () -> Unit = {}
    ) = database.transaction {
        val previous = deferredKeys()
        val reviews = BackupMovieReviews(database)
        if (candidateId == null) reviews.keepSeparate(item, underSyncHandoff = true, clearDependentReviews = false)
        else reviews.choose(item, candidateId, underSyncHandoff = true, clearDependentReviews = false)
        BackupMergeReviewPreparation(database).recheckMovieLogs(item.key, checkActive)
        reconcile(ownerId, supportsMutations, checkActive, previous, allowUnready = true)
    }

    private fun deferredKeys() =
        database.backupMergeQueries.deferredChanges().executeAsList().map { it.kind to it.stableId }.toSet()

    private fun canDeferUntilBaseline(change: Pair<String, String>): Boolean {
        val (kind, id) = change
        val viewing = database.viewingSyncQueries
        val review = database.viewingResolutionQueries
        val key = if (kind == "watched") "movie:$id" else "log:$id"
        if (viewing.removed(key).executeAsOne() != 0L || review.heldOne(key).executeAsOneOrNull() != null ||
            viewing.record(key).executeAsOneOrNull()?.state == "blocked"
        ) return false
        if (kind == "watched") {
            val record = viewing.record(key).executeAsOneOrNull()
            return database.accountSetupQueries.movieForBackupMerge(id).executeAsOneOrNull() != null &&
                    (record == null || record.movieStableId == id && record.logStableId == null)
        }
        if (kind != "log" || review.isRetired(id).executeAsOne() != 0L || review.queued(key)
                .executeAsOneOrNull() != null ||
            database.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()?.deleted == 1L ||
            database.viewingMutationPendingQueries.pending(id).executeAsOneOrNull()?.issue != null ||
            database.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state == "blocked"
        ) return false
        val log = viewing.log(id).executeAsOneOrNull() ?: return false
        val movie = database.accountSetupQueries.backupMovieStableId(log.movieId).executeAsOneOrNull() ?: return false
        if (viewing.removed("movie:$movie").executeAsOne() != 0L) return false
        if (!runCatching {
                MovieLogRules.dateOrNull(log.watchedDate)
                MovieLogRules.dateOrNull(log.loggedDate)
                MovieLogRules.dateOrNull(log.ratedDate)
                require(log.rating == null || log.rating in 0.5..5.0 && log.rating * 2 % 1 == 0.0)
            }.isSuccess) return false
        val ratingOnly = log.watchedDate == null && log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")
        if (ratingOnly && log.isRewatch != 0L) return false
        val queuedViewing = viewing.record(key).executeAsOneOrNull()?.takeIf { it.state == "queued" }
        val queuedRating =
            database.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.takeIf { it.state == "queued" }
        return (queuedViewing == null || queuedViewing.movieStableId == movie) &&
                (queuedRating == null || queuedRating.movieStableId == movie) &&
                (queuedViewing == null || !ratingOnly) && (queuedRating == null || ratingOnly)
    }

    private fun reconcile(
        ownerId: String?,
        supportsMutations: Boolean,
        checkActive: () -> Unit,
        allowed: Set<Pair<String, String>> = emptySet(),
        checkpoint: Boolean = false,
        allowUnready: Boolean = checkpoint
    ) {
        run {
            BackupWatchlistReconciliation(database).reconcile(allowed)
            if (ownerId != null) BackupViewingReconciliation(database).reconcile(ownerId, supportsMutations, allowed)
            val unresolved = deferredKeys() - allowed
            if (unresolved.isNotEmpty()) {
                val viewingNotReady = unresolved.any { it.first == "watched" || it.first == "log" } &&
                        database.viewingSyncQueries.control().executeAsOne().enabled == 1L &&
                        (!supportsMutations || database.viewingBaselineBootstrapQueries.state()
                            .executeAsOne().complete != 1L)
                if (allowUnready && viewingNotReady && unresolved.all(::canDeferUntilBaseline)) {
                    unresolved.forEach { (kind, id) ->
                        database.backupMergeQueries.deferChange("pending_$kind", id)
                        database.backupMergeQueries.removeDeferred(kind, id)
                    }
                    checkActive()
                    return
                }
                if (checkpoint && viewingNotReady && unresolved.any { !canDeferUntilBaseline(it) }) throw BackupCheckpointAmbiguity()
                check(!viewingNotReady) { "Your account's server is not ready to sync all restored viewing changes. The backup remains staged." }
                if (checkpoint) throw BackupCheckpointAmbiguity()
                error("Some restored changes need sync review before this backup can be applied. The backup remains staged.")
            }
        }
        checkActive()
    }
}
