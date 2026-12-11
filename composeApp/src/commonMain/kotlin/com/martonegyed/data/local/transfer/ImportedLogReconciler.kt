package com.martonegyed.data.local.transfer

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.account.WatchlistOutbox

internal fun mergeImportedReviews(existing: String?, incoming: String?): String? {
    if (existing.isNullOrBlank()) return incoming?.takeIf { it.isNotBlank() }
    if (incoming.isNullOrBlank() || existing.contains(incoming)) return existing
    if (incoming.contains(existing)) return incoming
    return listOf(existing, incoming).sorted().joinToString("\n\n---\n\n")
}

internal fun reconcileImportedLogs(database: CineGraphDatabase, movieId: Long) {
    val stableId = database.accountSetupQueries.backupMovieStableId(movieId).executeAsOne()
    val protected = database.accountSetupQueries.guestMergeMappedLogsForMovie(stableId).executeAsList().toSet()
    reconcileImportedLogs(database, database.movieEntityQueries.getLogsForMovie(movieId).executeAsList()
        .filterNot { it.stableId in protected }.toMutableList())
}

internal val importedLogOrder = compareBy<MovieLogEntity>({ it.watchedDate == null }, { it.watchedDate }, { it.stableId })

internal val MovieLogEntity.isStandaloneImportedRating get() = sourceType == "RATINGS" && watchedDate == null

internal fun reconcileImportedLogs(
    database: CineGraphDatabase, logs: MutableList<MovieLogEntity>, insertedInImport: Set<Long> = emptySet(),
    ratingReviews: CsvRatingReviewStore? = null
) {
    val queries = database.movieEntityQueries
    fun remove(log: MovieLogEntity) {
        removeRedundantImportedLog(database, log, log.id in insertedInImport)
        logs.removeAll { it.id == log.id }
    }
    fun replace(log: MovieLogEntity) {
        logs[logs.indexOfFirst { it.id == log.id }] = log
    }
    if (logs.any { it.sourceType != "WATCHED" }) {
        logs.filter { it.sourceType == "WATCHED" && it.watchedDate == null && it.rating == null && it.review.isNullOrBlank() }
            .forEach { remove(it) }
    }
    logs.filter { it.watchedDate != null }.groupBy { it.watchedDate }.values.filter { it.size > 1 }.forEach { sameDay ->
        if (sameDay.mapNotNull { it.rating }.distinct().size > 1) {
            val reviews = requireNotNull(ratingReviews) {
                "Different ratings for the same movie on ${sameDay.first().watchedDate}. Resolve the conflicting source rows first."
            }
            val rated = sameDay.filter { it.rating != null }
            val target = rated.maxBy { it.stableId }
            rated.filter { it.rating != target.rating }.forEach { other ->
                reviews.hold(target, ImportedRating(requireNotNull(other.rating), other.watchedDate, other.ratedDate, other.review),
                    other.stableId)
            }
            return@forEach
        }
        val retained = sameDay.maxBy { it.stableId }
        val source = if (sameDay.any { it.sourceType == "DIARY" }) "DIARY" else retained.sourceType
        queries.updateMovieLog(retained.watchedDate, retained.loggedDate,
            sameDay.firstNotNullOfOrNull { it.rating }, sameDay.fold(null as String?) { review, log -> mergeImportedReviews(review, log.review) },
            retained.isRewatch, source, retained.id)
        queries.setLogRatingDate(sameDay.mapNotNull { it.ratedDate }.maxOrNull(), retained.id)
        replace(retained.copy(
            rating = sameDay.firstNotNullOfOrNull { it.rating },
            review = sameDay.fold(null as String?) { review, log -> mergeImportedReviews(review, log.review) },
            sourceType = source,
            ratedDate = sameDay.mapNotNull { it.ratedDate }.maxOrNull()
        ))
        sameDay.filter { it.id != retained.id }.forEach { remove(it) }
    }
    val heldRatings = mutableSetOf<Long>()
    logs.filter { it.isStandaloneImportedRating && it.ratedDate != null }.forEach { rating ->
        val viewing = logs.singleOrNull { it.watchedDate == rating.ratedDate } ?: return@forEach
        if (ratingReviews?.hasPair(viewing, rating) == true) {
            heldRatings += rating.id
            return@forEach
        }
        if (viewing.rating != null && rating.rating != null && viewing.rating != rating.rating) {
            if (ratingReviews != null) {
                ratingReviews.holdStandalone(viewing, rating,
                    ImportedRating(viewing.rating, viewing.watchedDate, viewing.ratedDate, null))
                heldRatings += rating.id
            }
            return@forEach
        }
        queries.updateMovieLog(viewing.watchedDate, viewing.loggedDate, viewing.rating ?: rating.rating,
            mergeImportedReviews(viewing.review, rating.review), viewing.isRewatch, viewing.sourceType, viewing.id)
        queries.setLogRatingDate(rating.ratedDate, viewing.id)
        replace(viewing.copy(rating = viewing.rating ?: rating.rating,
            review = mergeImportedReviews(viewing.review, rating.review), ratedDate = rating.ratedDate))
        remove(rating)
    }
    logs.filter { it.isStandaloneImportedRating && it.rating != null && it.id !in heldRatings }
        .forEach { rating ->
            val viewing = logs
                .filter { (it.sourceType == "DIARY" || it.sourceType == "REVIEWS") && it.rating == rating.rating }
                .maxWithOrNull(compareBy({ it.watchedDate }, { it.stableId })) ?: return@forEach
            queries.updateMovieLog(viewing.watchedDate, viewing.loggedDate, viewing.rating,
                mergeImportedReviews(viewing.review, rating.review), viewing.isRewatch, viewing.sourceType, viewing.id)
            replace(viewing.copy(review = mergeImportedReviews(viewing.review, rating.review)))
            remove(rating)
        }
}

internal fun removeRedundantImportedLog(database: CineGraphDatabase, log: MovieLogEntity, insertedInImport: Boolean = false) {
    val queries = database.movieEntityQueries
    val mutations = database.viewingMutationQueries
    if (insertedInImport) {
        WatchlistOutbox(database).applyingRemote {
            queries.deleteImportedLog(log.id)
            mutations.discardUnsentImportWork(log.stableId)
        }
    } else {
        val unsentRating = log.sourceType == "RATINGS" && mutations.unsentImportRating(log.stableId).executeAsOne() > 0
        queries.deleteImportedLog(log.id)
        if (unsentRating) mutations.discardUnsentImportWork(log.stableId)
    }
}
