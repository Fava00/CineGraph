package com.martonegyed.data.local.transfer

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.transfer.export.BackupLogDecisions
import com.martonegyed.data.local.transfer.export.RestoredCsvRating
import com.martonegyed.data.local.transfer.export.csvBackupSnapshot
import com.martonegyed.data.local.transfer.export.csvRatingReviewKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ImportedRating(
    val rating: Double,
    val watchedDate: String?,
    val ratedDate: String?,
    val review: String?,
    val comparesStandaloneRating: Boolean = false
)

internal data class CsvRatingReview(
    val id: Long,
    val title: String,
    val year: Long,
    val currentLogId: Long?,
    val currentRating: Double?,
    val watchedDate: String?,
    val ratedDate: String?,
    val currentReview: String?,
    val otherLogId: Long?,
    val otherRating: Double?,
    val otherWatchedDate: String?,
    val otherRatedDate: String?,
    val otherReview: String?,
    val imported: ImportedRating,
    val comparesStoredLogs: Boolean
) {
    val comparesStandaloneRating get() = comparesStoredLogs && imported.comparesStandaloneRating
    val canApply get() = currentLogId != null && (!comparesStoredLogs ||
        otherLogId != null && watchedDate != null && otherRating != null &&
            if (comparesStandaloneRating) otherWatchedDate == null && watchedDate == otherRatedDate &&
                (currentRating == null || currentRating == imported.rating)
            else watchedDate == otherWatchedDate)
}

internal class CsvRatingReviewStore(
    private val db: CineGraphDatabase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val queries get() = db.csvRatingConflictQueries
    val reviews get() = combine(queries.observe().asFlow().mapToList(dispatcher),
        db.csvReviewHistoryQueries.detachedRatings().asFlow().mapToList(dispatcher)) { rows, detached ->
        rows.map {
            CsvRatingReview(it.id, it.title, it.releaseYear, it.currentLogId, it.currentRating, it.watchedDate,
                it.ratedDate, it.currentReview, it.otherLogId, it.otherRating, it.otherWatchedDate,
                it.otherRatedDate, it.otherReview, Json.decodeFromString(it.incomingRow), it.otherLogStableId.isNotEmpty())
        } + detached.map {
            val row = Json.decodeFromString<RestoredCsvRating>(it.payload).review
            CsvRatingReview(-it.id, row.movieTitle, row.movieYear, null, null, null, null, null,
                null, null, null, null, null, row.incoming, row.otherLogStableId != null)
        }
    }

    fun hold(target: MovieLogEntity, incoming: ImportedRating, otherLogStableId: String = "") {
        queries.hold(target.movieId, target.stableId, otherLogStableId, Json.encodeToString(incoming))
    }

    fun holdStandalone(viewing: MovieLogEntity, standalone: MovieLogEntity, incoming: ImportedRating) {
        hold(viewing, incoming.copy(comparesStandaloneRating = true), standalone.stableId)
    }

    fun hasPair(viewing: MovieLogEntity, other: MovieLogEntity): Boolean =
        queries.hasPair(viewing.stableId, other.stableId).executeAsOne() > 0

    suspend fun resolve(shown: CsvRatingReview, useImported: Boolean) = withContext(dispatcher) {
        db.transaction {
            if (shown.id < 0) {
                check(!useImported) { "The original log is unavailable. You can dismiss this review." }
                db.csvReviewHistoryQueries.completeDetachedRating(-shown.id)
                return@transaction
            }
            val row = queries.get(shown.id).executeAsOneOrNull() ?: return@transaction
            val target = db.viewingSyncQueries.log(row.targetLogStableId).executeAsOneOrNull()?.takeIf { it.movieId == row.movieId }
            val other = row.otherLogStableId.takeIf(String::isNotEmpty)?.let {
                db.viewingSyncQueries.log(it).executeAsOneOrNull()?.takeIf { log -> log.movieId == row.movieId }
            }
            check(target?.id == shown.currentLogId && target?.rating == shown.currentRating &&
                target?.watchedDate == shown.watchedDate && target?.ratedDate == shown.ratedDate && target?.review == shown.currentReview &&
                other?.id == shown.otherLogId && other?.rating == shown.otherRating && other?.watchedDate == shown.otherWatchedDate &&
                other?.ratedDate == shown.otherRatedDate && other?.review == shown.otherReview) {
                "The logs changed. Review the current values before choosing."
            }
            if (useImported) check(shown.canApply) { "The original log is no longer available for this choice." }
            val history = db.csvReviewHistoryQueries
            fun rememberChoice(id: Long, targetId: String, otherId: String, incoming: ImportedRating) {
                history.rememberDecision("rating", csvRatingReviewKey(targetId, otherId, incoming))
                history.completeAttachedRating(id)
            }
            if (shown.canApply) {
                val retained = requireNotNull(target)
                val decisions = BackupLogDecisions(db)
                val originals = history.attachedPayloads(row.id).executeAsList().flatMap {
                    Json.decodeFromString<RestoredCsvRating>(it).sourceLogs
                }
                (listOfNotNull(retained, other).map { it.csvBackupSnapshot() } + originals).distinct().forEach {
                    decisions.save(it, retained.stableId, "CSV_RATING")
                }
            }
            if (shown.canApply && (useImported || shown.comparesStoredLogs)) {
                val retained = requireNotNull(target)
                val (rating, ratedDate) = if (shown.comparesStandaloneRating) {
                    val standalone = requireNotNull(other)
                    check(standalone.sourceType == "RATINGS") { "The rating log changed. Review the current values before choosing." }
                    if (useImported) shown.imported.rating to (shown.imported.ratedDate ?: retained.ratedDate.takeIf { retained.rating == shown.imported.rating })
                    else standalone.rating to standalone.ratedDate
                } else if (useImported) {
                    (other?.rating ?: shown.imported.rating) to ((if (other != null) other.ratedDate else shown.imported.ratedDate) ?: retained.ratedDate)
                } else retained.rating to retained.ratedDate
                val review = mergeImportedReviews(
                    mergeImportedReviews(retained.review, other?.review),
                    shown.imported.review.takeIf { other == null || shown.comparesStandaloneRating }
                )
                val logs = db.movieEntityQueries
                logs.updateMovieLog(retained.watchedDate, retained.loggedDate, rating, review, retained.isRewatch, retained.sourceType, retained.id)
                if (ratedDate != retained.ratedDate) logs.setLogRatingDate(ratedDate, retained.id)
                if (other != null) {
                    if (shown.comparesStandaloneRating) {
                        for (remaining in queries.otherPairReviews(row.targetLogStableId, row.otherLogStableId, row.id).executeAsList()) {
                            val incoming = Json.decodeFromString<ImportedRating>(remaining.incomingRow)
                            if (incoming.rating != rating) {
                                val rebased = incoming.copy(comparesStandaloneRating = false)
                                hold(retained, rebased)
                                val id = queries.pendingId(retained.stableId, "", Json.encodeToString(rebased)).executeAsOne()
                                history.moveAttachedRating(newId = id, oldId = remaining.id)
                            } else rememberChoice(remaining.id, remaining.targetLogStableId, remaining.otherLogStableId, incoming)
                            queries.remove(remaining.id)
                        }
                    }
                    removeRedundantImportedLog(db, other)
                }
            }
            rememberChoice(row.id, row.targetLogStableId, row.otherLogStableId, Json.decodeFromString(row.incomingRow))
            queries.remove(shown.id)
        }
    }
}
