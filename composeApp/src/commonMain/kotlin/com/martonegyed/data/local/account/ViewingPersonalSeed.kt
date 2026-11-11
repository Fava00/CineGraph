package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.ViewingChange
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.stableKey
import kotlinx.serialization.json.Json

class ViewingPersonalSeed(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingPersonalSeedQueries
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun seedExisting() = db.transaction {
        if (q.control().executeAsOne().completed == 1L) return@transaction
        check(db.viewingBaselineBootstrapQueries.state().executeAsOne().complete == 1L)
        q.candidates().executeAsList().forEach(::consider)
        q.finish()
    }

    fun considerNew(stableId: String) = db.transaction {
        if (q.control().executeAsOne().completed == 1L) consider(stableId)
    }

    private fun consider(stableId: String) {
        val local = db.viewingSyncQueries.log(stableId).executeAsOneOrNull() ?: return
        val baseline = db.viewingRemoteBaselineQueries.get(stableId).executeAsOneOrNull() ?: return
        val remote = json.decodeFromString<RemoteViewing>(baseline.snapshot)
        require(stableKey(remote.id) == stableId && stableKey(remote.ownerId) == stableKey(store.ownerId) && remote.version == baseline.version)
        if (remote.deletedAt != null || db.viewingMutationQueries.dirtyOne(stableId).executeAsOneOrNull() != null ||
            db.viewingResolutionQueries.heldOne("log:$stableId").executeAsOneOrNull() != null) return
        val differs = local.watchedDate != remote.watchedDate || local.loggedDate != remote.loggedDate ||
            local.sourceType != remote.source || (local.isRewatch == 1L) != remote.rewatch ||
            (remote.createdAt != null && !sameViewingTimestamp(local.createdAt, remote.createdAt)) ||
            (local.rating != null && (local.rating !in 0.5..5.0 || local.rating * 2 % 1 != 0.0)) ||
            (remote.rating != null && remote.rating != local.rating) ||
            (!remote.review.isNullOrEmpty() && remote.review != local.review) ||
            (remote.ratedDate != null && remote.ratedDate != local.ratedDate)
        if (differs) {
            val movie = db.movieEntityQueries.getMovieById(local.movieId).executeAsOneOrNull() ?: return
            val sharedMovie = WatchlistMovie(remote.movieId, store.ownerId, 1, movie.name, movie.year.toInt(),
                movie.tmdbId?.toLongOrNull()?.takeIf { it > 0 }, movie.imdbId, movie.letterboxdUri,
                movie.inWatchlist == 1L, movie.addedDate)
            db.viewingSyncQueries.review("log:$stableId", json.encodeToString(ViewingChange(store.control.revision, sharedMovie, remote)),
                "${movie.name}: local and shared viewing details differ")
            db.viewingResolutionQueries.autoAttempt("log:$stableId")
            return
        }
        val addsRating = remote.rating == null && local.rating != null
        val addsReview = remote.review.isNullOrEmpty() && !local.review.isNullOrEmpty()
        val addsRatingDate = remote.ratedDate == null && local.ratedDate != null && local.rating != null
        val addsCreationTime = remote.createdAt == null && local.createdAt != null
        if (addsRating || addsReview || addsRatingDate || addsCreationTime) q.enqueue(stableId)
    }
}
