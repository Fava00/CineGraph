package com.martonegyed.data.local.account

import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.remote.account.*
import com.martonegyed.domain.model.MovieLogRules
import kotlinx.serialization.json.Json

class ViewingMutationReceiver(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingSyncQueries
    private val review get() = db.viewingResolutionQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val outbox = WatchlistOutbox(db)

    private fun matches(local: MovieLogEntity, remote: RemoteViewing) =
        local.watchedDate == remote.watchedDate && local.loggedDate == remote.loggedDate &&
        local.ratedDate == remote.ratedDate && local.rating == remote.rating && local.review == remote.review &&
        local.isRewatch == (if (remote.rewatch) 1L else 0L) && local.sourceType == remote.source && sameViewingTimestamp(local.createdAt, remote.createdAt)

    fun receive(change: ViewingChange) = db.transaction {
        val event = requireNotNull(change.mutation)
        val before = event.before
        val after = event.after
        val id = stableKey(after.id)
        val remoteMovie = stableKey(change.movie.id)
        require(stableKey(change.movie.ownerId) == stableKey(store.ownerId))
        require(stableKey(before.id) == id && stableKey(before.ownerId) == stableKey(store.ownerId) &&
            stableKey(after.ownerId) == stableKey(store.ownerId) && stableKey(before.movieId) == remoteMovie &&
            stableKey(after.movieId) == remoteMovie && before.version > 0 && after.version > before.version)
        listOf(before, after).forEach {
            MovieLogRules.dateOrNull(it.watchedDate)
            MovieLogRules.dateOrNull(it.loggedDate)
            MovieLogRules.dateOrNull(it.ratedDate)
            require(it.source.isNotBlank() && (it.rating == null || (it.rating in 0.5..5.0 && it.rating * 2 % 1 == 0.0)))
        }
        if (review.wasApplied(change.revision).executeAsOne() > 0) return@transaction
        val key = "log:$id"
        val held = review.heldOne(key).executeAsOneOrNull()
        if (held != null) {
            val original = json.decodeFromString<ViewingChange>(held.payload)
            val previous = original.log
            if (previous != null && original.mutation == null && original.resolution == null) {
                check(stableKey(original.movie.ownerId) == stableKey(store.ownerId) &&
                    stableKey(original.movie.id) == remoteMovie && original.revision < change.revision && previous == before) {
                    "The held viewing and its next update do not match; sync will retry without discarding either version."
                }
                q.review(key, json.encodeToString(original.copy(revision = change.revision, movie = change.movie, log = after)), held.issue)
                return@transaction
            }
        }
        fun hold(reason: String) {
            q.review(key, json.encodeToString(change), "${change.movie.title}: $reason")
            review.autoAttempt(key)
        }
        val localMovieKey = identities.localIdentity(remoteMovie).executeAsOneOrNull() ?: remoteMovie
        val movie = identities.localMovie(localMovieKey).executeAsOneOrNull()
        val local = q.log(id).executeAsOneOrNull()
        if (movie == null || !db.canReceiveIdentity(change.movie, localMovieKey) ||
            (local != null && local.movieId != movie.id)) {
            hold("film identity or local viewing needs review"); return@transaction
        }
        if (db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() != null ||
            db.backupMergeQueries.hasDeferred("log", id).executeAsOne() > 0 ||
            db.backupMergeQueries.hasDeferred("watched", localMovieKey).executeAsOne() > 0 ||
            review.heldOne(key).executeAsOneOrNull() != null) {
            hold("this viewing changed on both devices; review before applying"); return@transaction
        }
        if (local == null) {
            val baseline = db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
            val confirmedDeletion = before.deletedAt != null && baseline != null &&
                runCatching { json.decodeFromString<RemoteViewing>(baseline.snapshot) == before }.getOrDefault(false)
            if (before.deletedAt == null || q.removed("movie:$localMovieKey").executeAsOne() > 0 ||
                q.removed(key).executeAsOne() > 0 && !confirmedDeletion) {
                hold("this viewing changed on both devices; review before applying"); return@transaction
            }
            val ratingOnly = after.watchedDate == null && after.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")
            val collision = if (ratingOnly) review.ratingOnlyLogs(movie.id).executeAsList()
                .any { it.stableId != id && ratingMayMatch(it, after) }
                else store.hasViewingCollision(movie.id, after)
            if (after.deletedAt == null && collision) {
                hold("another viewing may match the restored viewing"); return@transaction
            }
            outbox.applyingRemote {
                if (after.deletedAt == null) {
                    if (confirmedDeletion) review.clearDeletion(key)
                    q.insertRemoteViewing(id, movie.id, after.watchedDate, after.loggedDate, if (after.rewatch) 1 else 0, after.source)
                    db.viewingMutationQueries.applyRemoteUpdate(after.watchedDate, after.loggedDate, after.ratedDate, after.rating,
                        after.review, after.createdAt, if (after.rewatch) 1 else 0, after.source, id)
                    if (!ratingOnly) db.movieEntityQueries.updateWatchedFromLogs(movie.id)
                }
                store.saveBaseline(after)
                review.markApplied(change.revision)
            }
            return@transaction
        }
        if (after.deletedAt == null && matches(local, after)) {
            store.saveBaseline(after)
            review.markApplied(change.revision)
            return@transaction
        }
        if (!matches(local, before)) { hold("this viewing changed on both devices; review before applying"); return@transaction }
        outbox.applyingRemote {
            if (after.deletedAt != null) {
                review.removeViewing(id)
                if (before.watchedDate != null || before.source.uppercase() !in setOf("RATINGS", "MANUAL_RATING")) {
                    db.movieEntityQueries.updateWatchedFromLogs(movie.id)
                }
            } else {
                db.viewingMutationQueries.applyRemoteUpdate(after.watchedDate, after.loggedDate, after.ratedDate, after.rating, after.review,
                    after.createdAt, if (after.rewatch) 1 else 0, after.source, id)
                if (before.watchedDate != null || after.watchedDate != null ||
                    before.source.uppercase() !in setOf("RATINGS", "MANUAL_RATING") ||
                    after.source.uppercase() !in setOf("RATINGS", "MANUAL_RATING")) {
                    db.movieEntityQueries.updateWatchedFromLogs(movie.id)
                }
            }
            store.saveBaseline(after)
            review.markApplied(change.revision)
        }
    }
}
