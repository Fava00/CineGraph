package com.martonegyed.data.local.transfer

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity

internal fun mergeImportedReviews(existing: String?, incoming: String?): String? {
    if (existing.isNullOrBlank()) return incoming?.takeIf { it.isNotBlank() }
    if (incoming.isNullOrBlank() || existing.contains(incoming)) return existing
    if (incoming.contains(existing)) return incoming
    return listOf(existing, incoming).sorted().joinToString("\n\n---\n\n")
}

internal fun reconcileImportedLogs(database: CineGraphDatabase, movieId: Long) {
    reconcileImportedLogs(database, database.movieEntityQueries.getLogsForMovie(movieId).executeAsList().toMutableList())
}

internal val importedLogOrder = compareBy<MovieLogEntity>({ it.watchedDate == null }, { it.watchedDate }, { it.stableId })

internal fun reconcileImportedLogs(database: CineGraphDatabase, logs: MutableList<MovieLogEntity>) {
    val queries = database.movieEntityQueries
    fun remove(log: MovieLogEntity) {
        queries.deleteImportedLog(log.id)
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
        require(sameDay.mapNotNull { it.rating }.distinct().size <= 1) {
            "Different ratings for the same movie on ${sameDay.first().watchedDate}. Resolve the conflicting source rows before importing."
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
    logs.filter { it.sourceType == "RATINGS" && it.watchedDate == null && it.ratedDate != null }.forEach { rating ->
        val viewing = logs.singleOrNull {
            it.watchedDate == rating.ratedDate && (it.rating == null || rating.rating == null || it.rating == rating.rating)
        } ?: return@forEach
        queries.updateMovieLog(viewing.watchedDate, viewing.loggedDate, viewing.rating ?: rating.rating,
            mergeImportedReviews(viewing.review, rating.review), viewing.isRewatch, viewing.sourceType, viewing.id)
        queries.setLogRatingDate(rating.ratedDate, viewing.id)
        replace(viewing.copy(rating = viewing.rating ?: rating.rating,
            review = mergeImportedReviews(viewing.review, rating.review), ratedDate = rating.ratedDate))
        remove(rating)
    }
    logs.filter { it.sourceType == "RATINGS" && it.watchedDate == null && it.rating != null }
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
