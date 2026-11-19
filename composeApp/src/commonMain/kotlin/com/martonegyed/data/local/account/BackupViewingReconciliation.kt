package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.stableKey
import com.martonegyed.domain.model.MovieLogRules
import kotlinx.serialization.json.Json

internal class BackupViewingReconciliation(private val database: CineGraphDatabase) {
    private val json = Json { ignoreUnknownKeys = true }

    fun reconcile(ownerId: String, supportsMutations: Boolean, excluded: Set<Pair<String, String>> = emptySet()): Int = database.transactionWithResult {
        if (!supportsMutations || database.viewingBaselineBootstrapQueries.state().executeAsOne().complete != 1L ||
            database.viewingSyncQueries.control().executeAsOne().enabled != 1L) return@transactionWithResult 0
        val deferred = database.backupMergeQueries
        listOf("watched", "log").forEach { kind ->
            val pendingKind = "pending_$kind"
            deferred.deferredByKind(pendingKind).executeAsList().forEach { id ->
                if (pendingKind to id !in excluded) {
                    deferred.deferChange(kind, id)
                    deferred.removeDeferred(pendingKind, id)
                }
            }
        }
        var moved = reconcileKnown(ownerId, excluded)
        moved += reconcileNewAdditions(excluded)
        moved
    }

    private fun reconcileKnown(ownerId: String, excluded: Set<Pair<String, String>>): Int {
        val deferred = database.backupMergeQueries
        val viewing = database.viewingSyncQueries
        var moved = 0
        deferred.deferredByKind("watched").executeAsList().forEach { id ->
            if ("watched" to id in excluded) return@forEach
            val key = "movie:$id"
            val record = viewing.record(key).executeAsOneOrNull()
            val local = database.accountSetupQueries.movieForBackupMerge(id).executeAsOneOrNull()
            if (record?.state == "queued" && record.movieStableId == id && record.logStableId == null &&
                local?.isWatched == 1L && viewing.removed(key).executeAsOne() == 0L &&
                database.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() == null) {
                deferred.removeDeferred("watched", id)
                moved++
                return@forEach
            }
            if (record != null && record.state in setOf("sent", "skipped") &&
                viewing.removed(key).executeAsOne() == 0L &&
                database.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() == null) {
                viewing.requeueBackupMovie(id)
                if (viewing.record(key).executeAsOneOrNull()?.state == "queued") {
                    deferred.removeDeferred("watched", id)
                    moved++
                }
            }
        }
        deferred.deferredByKind("log").executeAsList().forEach { id ->
            if ("log" to id in excluded) return@forEach
            val key = "log:$id"
            val log = viewing.log(id).executeAsOneOrNull() ?: return@forEach
            val movie = database.accountSetupQueries.backupMovieStableId(log.movieId).executeAsOneOrNull() ?: return@forEach
            if (viewing.removed(key).executeAsOne() != 0L || viewing.removed("movie:$movie").executeAsOne() != 0L ||
                database.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() != null ||
                database.viewingResolutionQueries.queued(key).executeAsOneOrNull() != null ||
                database.viewingResolutionQueries.isRetired(id).executeAsOne() != 0L ||
                database.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()?.deleted == 1L ||
                database.viewingMutationPendingQueries.pending(id).executeAsOneOrNull()?.issue != null) return@forEach
            val ratingOnly = log.watchedDate == null && log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")
            val viewingRecord = viewing.record(key).executeAsOneOrNull()
            val ratingRecord = database.ratingOnlySyncQueries.record(id).executeAsOneOrNull()
            if (viewingRecord?.state == "blocked" || ratingRecord?.state == "blocked") return@forEach
            if (viewingRecord?.state == "queued" || ratingRecord?.state == "queued") {
                val validQueue = if (ratingOnly) ratingRecord?.state == "queued" && ratingRecord.movieStableId == movie &&
                    viewingRecord?.state != "queued" && log.isRewatch == 0L
                else viewingRecord?.state == "queued" && viewingRecord.movieStableId == movie && ratingRecord?.state != "queued"
                if (validQueue && validLog(log.watchedDate, log.loggedDate, log.ratedDate, log.rating)) {
                    database.viewingMutationQueries.replaceBackupDirty(id)
                    deferred.removeDeferred("log", id)
                    moved++
                }
                return@forEach
            }
            val baseline = database.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
            if (baseline == null) {
                if (ratingOnly && viewing.record(key).executeAsOneOrNull() == null &&
                    database.ratingOnlySyncQueries.record(id).executeAsOneOrNull() == null &&
                    database.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() == null &&
                    database.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null && validLog(log.watchedDate, log.loggedDate, log.ratedDate, log.rating) && log.isRewatch == 0L) {
                    database.ratingOnlySyncQueries.queueBackupRating(id)
                    if (database.ratingOnlySyncQueries.record(id).executeAsOneOrNull() != null) {
                        deferred.removeDeferred("log", id)
                        moved++
                    }
                }
                return@forEach
            }
            val remote = runCatching { json.decodeFromString<RemoteViewing>(baseline.snapshot) }.getOrNull() ?: return@forEach
            val remoteMovie = database.watchlistDownloadQueries.remoteIdentity(movie).executeAsOneOrNull() ?: movie
            val valid = runCatching {
                stableKey(remote.id) == id && stableKey(remote.ownerId) == stableKey(ownerId) &&
                    stableKey(remote.movieId) == stableKey(remoteMovie) && remote.version == baseline.version &&
                    remote.deletedAt == null && (remote.watchedDate == null && remote.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")) == ratingOnly &&
                    validLog(log.watchedDate, log.loggedDate, log.ratedDate, log.rating)
            }.getOrDefault(false)
            if (valid) {
                database.viewingMutationQueries.replaceBackupDirty(id)
                deferred.removeDeferred("log", id)
                moved++
            }
        }
        return moved
    }

    private fun validLog(watched: String?, logged: String?, rated: String?, rating: Double?): Boolean = runCatching {
        MovieLogRules.dateOrNull(watched)
        MovieLogRules.dateOrNull(logged)
        MovieLogRules.dateOrNull(rated)
        require(rating == null || rating in 0.5..5.0 && rating * 2 % 1 == 0.0)
    }.isSuccess

    fun reconcileNewAdditions(excluded: Set<Pair<String, String>> = emptySet()): Int = database.transactionWithResult {
        val viewing = database.viewingSyncQueries
        if (viewing.control().executeAsOne().enabled != 1L) return@transactionWithResult 0
        val deferred = database.backupMergeQueries
        var moved = 0
        deferred.deferredByKind("watched").executeAsList().forEach { id ->
            if ("watched" to id in excluded) return@forEach
            val key = "movie:$id"
            if (viewing.record(key).executeAsOneOrNull() == null &&
                viewing.removed(key).executeAsOne() == 0L &&
                database.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() == null) {
                viewing.queueBackupMovie(id)
                if (viewing.record(key).executeAsOneOrNull() != null) {
                    deferred.removeDeferred("watched", id)
                    moved++
                }
            }
        }
        deferred.deferredByKind("log").executeAsList().forEach { id ->
            if ("log" to id in excluded) return@forEach
            val key = "log:$id"
            val log = viewing.log(id).executeAsOneOrNull()
            val movie = log?.let { database.accountSetupQueries.backupMovieStableId(it.movieId).executeAsOneOrNull() }
            val ratingOnly = log?.let { it.watchedDate == null && it.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING") } == true
            if (log != null && movie != null && !ratingOnly &&
                viewing.record(key).executeAsOneOrNull() == null &&
                viewing.removed(key).executeAsOne() == 0L && viewing.removed("movie:$movie").executeAsOne() == 0L &&
                database.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() == null &&
                database.viewingResolutionQueries.isRetired(id).executeAsOne() == 0L &&
                database.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull() == null &&
                database.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() == null &&
                database.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null &&
                database.ratingOnlySyncQueries.record(id).executeAsOneOrNull() == null) {
                viewing.queueBackupViewing(id)
                if (viewing.record(key).executeAsOneOrNull() != null) {
                    deferred.removeDeferred("log", id)
                    moved++
                }
            }
        }
        moved
    }
}
