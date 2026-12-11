package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json

class SelectedRatingUploadStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val queue get() = db.selectedViewingUploadQueries
    private val ratings get() = db.ratingOnlySyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun conflict(key: String): OutgoingViewingConflict? = conflict(key, false)

    private fun conflict(key: String, allowHeld: Boolean): OutgoingViewingConflict? {
        if (!key.startsWith("rating:")) return null
        val id = key.removePrefix("rating:")
        val row = ratings.record(id).executeAsOneOrNull() ?: return null
        if (row.state != "blocked" || row.payload == null ||
            (row.issue?.endsWith("film identity needs review.") != true && row.issue?.endsWith("this rating needs review; local data is preserved.") != true) ||
            (!allowHeld && db.viewingResolutionQueries.heldOne("log:$id").executeAsOneOrNull() != null)) return null
        val rating = json.decodeFromString<RatingOnlyAddition>(row.payload)
        if (rating.operationId != row.operationId || stableKey(rating.logId) != id) return null
        val addition = ViewingAddition(rating.operationId, rating.movieId, rating.title, rating.year, rating.tmdbId,
            rating.imdbId, rating.letterboxdUri, rating.logId, null, rating.loggedDate, false, rating.source)
        return OutgoingViewingConflict(key, addition, row.movieStableId,
            identities.remoteIdentity(row.movieStableId).executeAsOneOrNull())
    }

    fun original(key: String): RatingOnlyAddition? {
        val conflict = conflict(key) ?: return null
        return json.decodeFromString(ratings.record(stableKey(conflict.addition.logId!!)).executeAsOne().payload!!)
    }

    fun selectable(conflict: OutgoingViewingConflict, candidate: WatchlistMovie): Boolean {
        val local = identities.localMovie(conflict.localMovieId).executeAsOneOrNull() ?: return false
        val remote = stableKey(candidate.id)
        return stableKey(candidate.ownerId) == stableKey(store.ownerId) && candidate.version > 0 && candidate.deletedAt == null &&
            identities.remoteIdentity(local.stableId).executeAsOneOrNull()?.let(::stableKey).let { it == null || it == remote } &&
            identities.localIdentity(remote).executeAsOneOrNull().let { it == null || it == local.stableId } &&
            (local.tmdbId == null || candidate.tmdbId == null || local.tmdbId.toLongOrNull() == candidate.tmdbId) &&
            (local.imdbId == null || candidate.imdbId == null || local.imdbId == candidate.imdbId) &&
            (local.letterboxdUri == null || candidate.letterboxdUri == null || local.letterboxdUri == candidate.letterboxdUri)
    }

    private fun sameLocal(request: RatingOnlyAddition, local: String): Boolean {
        val movie = identities.localMovie(local).executeAsOneOrNull() ?: return false
        val log = db.viewingSyncQueries.log(stableKey(request.logId)).executeAsOneOrNull() ?: return false
        return log.movieId == movie.id && log.watchedDate == null && log.loggedDate == request.loggedDate &&
            log.ratedDate == request.ratedDate && log.rating == request.rating && log.review == request.review &&
            log.sourceType == request.source && log.isRewatch == 0L && sameViewingTimestamp(log.createdAt, request.createdAt)
    }

    fun saved(key: String): WatchlistMovie? {
        val request = original(key) ?: return null
        val choice = db.outgoingFilmReviewQueries.item(key).executeAsOneOrNull() ?: return null
        val row = ratings.record(stableKey(request.logId)).executeAsOne()
        if (choice.operationId != row.operationId || choice.request != row.payload) return null
        return json.decodeFromString(choice.candidate)
    }

    fun choose(shown: OutgoingViewingConflict, candidate: WatchlistMovie) = db.transaction {
        require(conflict(shown.key) == shown && selectable(shown, candidate))
        val request = requireNotNull(original(shown.key))
        require(sameLocal(request, shown.localMovieId)) { "This rating changed; reopen review." }
        queue.item(shown.key).executeAsOneOrNull()?.let {
            require(it.issue != null)
            queue.remove(shown.key)
        }
        val row = ratings.record(stableKey(request.logId)).executeAsOne()
        db.outgoingFilmReviewQueries.save(shown.key, row.operationId, requireNotNull(row.payload), json.encodeToString(candidate))
    }

    fun canQueue(key: String): Boolean {
        val conflict = conflict(key) ?: return false
        val request = original(key) ?: return false
        val candidate = saved(key) ?: return false
        val queued = queue.item(key).executeAsOneOrNull()
        return (queued == null || queued.issue != null) && selectable(conflict, candidate) && sameLocal(request, conflict.localMovieId)
    }

    fun enqueue(key: String) = db.transaction {
        require(canQueue(key))
        val conflict = requireNotNull(conflict(key))
        val request = requireNotNull(original(key))
        val candidate = requireNotNull(saved(key))
        val row = ratings.record(stableKey(request.logId)).executeAsOne()
        queue.item(key).executeAsOneOrNull()?.let { queue.remove(key) }
        queue.create(key, row.operationId, requireNotNull(row.payload), json.encodeToString(candidate), "{}")
        val pending = queue.item(key).executeAsOne()
        val selected = SelectedRatingRequest(pending.operationId, candidate.id, candidate.version, request.title,
            request.year, request.logId, request.loggedDate, request.ratedDate, request.rating, request.review,
            request.source, request.createdAt)
        check(selectable(conflict, candidate))
        queue.freeze(json.encodeToString(selected), key)
    }

    fun next(): Pair<String, SelectedRatingRequest>? = db.transactionWithResult {
        while (true) {
            val row = queue.nextRating().executeAsOneOrNull() ?: return@transactionWithResult null
            val request = json.decodeFromString<SelectedRatingRequest>(row.payload)
            val original = json.decodeFromString<RatingOnlyAddition>(row.originalRequest)
            val stored = ratings.record(stableKey(original.logId)).executeAsOneOrNull()
            val dirty = db.viewingMutationQueries.dirtyOne(stableKey(original.logId)).executeAsOneOrNull()
            val current = conflict(row.recordKey)
            if (row.attempted == 0L && (stored == null || stored.operationId != row.originalOperationId ||
                    stored.payload != row.originalRequest || current == null ||
                    !selectable(current, json.decodeFromString(row.candidate)) ||
                    (!sameLocal(original, stored.movieStableId) && dirty?.movieStableId != stored.movieStableId))) {
                queue.block("The film link or rating changed; review this entry again.", row.recordKey)
                continue
            }
            queue.markAttempted(row.recordKey)
            return@transactionWithResult row.recordKey to request
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    fun acknowledge(key: String, request: SelectedRatingRequest, reply: ViewingReply) = db.transaction {
        val queued = queue.item(key).executeAsOne()
        require(json.decodeFromString<SelectedRatingRequest>(queued.payload) == request)
        require(reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status != "applied") {
            reply.movie?.let { require(stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.id) == stableKey(request.movieId)) }
            queue.block("The account film or rating changed or is unavailable. Find it again before retrying.", key)
            return@transaction
        }
        val movie = requireNotNull(reply.movie)
        val log = requireNotNull(reply.log)
        val candidate = json.decodeFromString<WatchlistMovie>(queued.candidate)
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(movie.id) == stableKey(request.movieId) &&
            movie.deletedAt == null && movie.version >= request.expectedMovieVersion &&
            movie.tmdbId == candidate.tmdbId && movie.imdbId == candidate.imdbId && movie.letterboxdUri == candidate.letterboxdUri &&
            stableKey(log.ownerId) == stableKey(store.ownerId) && stableKey(log.id) == stableKey(request.logId) &&
            stableKey(log.movieId) == stableKey(movie.id) && log.version > 0 && log.deletedAt == null && log.watchedDate == null &&
            log.loggedDate == request.loggedDate && log.ratedDate == request.ratedDate && log.rating == request.rating &&
            log.review == request.review && log.source == request.source && !log.rewatch && sameViewingTimestamp(log.createdAt, request.createdAt))
        val original = json.decodeFromString<RatingOnlyAddition>(queued.originalRequest)
        val row = ratings.record(stableKey(request.logId)).executeAsOneOrNull()
        val reviewKey = "log:${stableKey(log.id)}"
        val held = db.viewingResolutionQueries.heldOne(reviewKey).executeAsOneOrNull()
        val sameHeld = held != null && json.decodeFromString<ViewingChange>(held.payload) == ViewingChange(reply.revision, movie, log)
        val current = conflict(key, sameHeld)
        val dirty = db.viewingMutationQueries.dirtyOne(stableKey(request.logId)).executeAsOneOrNull()
        if (row == null || row.operationId != queued.originalOperationId || row.payload != queued.originalRequest ||
            current == null || !selectable(current, movie) || (!sameLocal(original, row.movieStableId) && dirty?.movieStableId != row.movieStableId)) {
            db.viewingSyncQueries.review("log:${stableKey(log.id)}", json.encodeToString(ViewingChange(reply.revision, movie, log)),
                "${movie.title}: this device changed while the selected rating was syncing")
        } else {
            identities.linkIdentity(stableKey(movie.id), row.movieStableId)
            db.approveIdentity(movie, row.movieStableId)
            ratings.finish("sent", null, stableKey(log.id))
            if (sameHeld) {
                db.viewingResolutionQueries.clearHeld(reviewKey)
            }
            store.saveBaseline(log)
            store.acknowledgeMatchingEdit(row.movieStableId, log)
        }
        queue.remove(key)
    }
}
