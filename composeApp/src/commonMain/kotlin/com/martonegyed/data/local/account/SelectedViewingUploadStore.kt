package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json

class SelectedViewingUploadStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.selectedViewingUploadQueries
    private val logs get() = db.viewingSyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun compatible(local: String, remote: String): Boolean =
        identities.localMovie(local).executeAsOneOrNull() != null &&
            identities.remoteIdentity(local).executeAsOneOrNull()?.let(::stableKey).let { it == null || it == remote } &&
            identities.localIdentity(remote).executeAsOneOrNull().let { it == null || it == local }

    private fun unchanged(addition: ViewingAddition, localMovie: String): Boolean {
        val movie = identities.localMovie(localMovie).executeAsOneOrNull() ?: return false
        if (addition.logId == null) return db.movieEntityQueries.getMovieById(movie.id).executeAsOneOrNull()?.isWatched == 1L
        val log = logs.log(stableKey(addition.logId)).executeAsOneOrNull() ?: return false
        return log.movieId == movie.id && log.watchedDate == addition.watchedDate && log.loggedDate == addition.loggedDate &&
            (log.isRewatch == 1L) == addition.rewatch && log.sourceType == addition.source &&
            logs.removed("log:${log.stableId}").executeAsOne() == 0L
    }

    private fun hasQueuedEdit(request: SelectedViewingRequest, localMovie: String): Boolean =
        request.details != null && request.logId != null &&
            db.viewingMutationQueries.dirtyOne(stableKey(request.logId)).executeAsOneOrNull()?.movieStableId == localMovie

    fun canQueue(key: String): Boolean {
        val conflict = store.resolution.outgoingConflict(key) ?: return false
        val selected = db.outgoingFilmReviewQueries.item(key).executeAsOneOrNull() ?: return false
        val record = logs.record(key).executeAsOneOrNull() ?: return false
        if (selected.operationId != record.operationId || selected.request != record.payload ||
            q.item(key).executeAsOneOrNull()?.issue == null && q.item(key).executeAsOneOrNull() != null) return false
        val candidate = json.decodeFromString<WatchlistMovie>(selected.candidate)
        return stableKey(candidate.ownerId) == stableKey(store.ownerId) && candidate.version > 0 && candidate.deletedAt == null &&
            compatible(record.movieStableId, stableKey(candidate.id)) && unchanged(conflict.addition, record.movieStableId)
    }

    fun queue(key: String, completeSelectedViewing: Boolean = false) = db.transaction {
        val conflict = requireNotNull(store.resolution.outgoingConflict(key))
        val selected = requireNotNull(db.outgoingFilmReviewQueries.item(key).executeAsOneOrNull())
        val record = logs.record(key).executeAsOne()
        require(selected.operationId == record.operationId && selected.request == record.payload)
        val candidate = json.decodeFromString<WatchlistMovie>(selected.candidate)
        val remote = stableKey(candidate.id)
        require(stableKey(candidate.ownerId) == stableKey(store.ownerId) && candidate.version > 0 && candidate.deletedAt == null &&
            compatible(record.movieStableId, remote) && unchanged(conflict.addition, record.movieStableId)) {
            "The film link or viewing changed; review this entry again."
        }
        q.item(key).executeAsOneOrNull()?.let {
            require(it.issue != null) { "This upload is already queued." }
            q.remove(key)
        }
        q.create(key, record.operationId, requireNotNull(record.payload), selected.candidate, "{}")
        val row = q.item(key).executeAsOne()
        val addition = conflict.addition
        val details = if (completeSelectedViewing && addition.logId != null) {
            val log = logs.log(stableKey(addition.logId)).executeAsOne()
            InitialViewingDetails(log.rating, log.ratedDate, log.review, log.createdAt)
        } else null
        val request = SelectedViewingRequest(row.operationId, remote, candidate.version, addition.title, addition.year,
            addition.logId, addition.watchedDate, addition.loggedDate, addition.rewatch, addition.source, details)
        q.freeze(json.encodeToString(request), key)
    }

    fun next(): Pair<String, SelectedViewingRequest>? = db.transactionWithResult {
        while (true) {
            val row = q.next().executeAsOneOrNull() ?: return@transactionWithResult null
            val original = logs.record(row.recordKey).executeAsOneOrNull()
            val request = json.decodeFromString<SelectedViewingRequest>(row.payload)
            val addition = json.decodeFromString<ViewingAddition>(row.originalRequest)
            if (row.attempted == 0L && (original == null || original.state != "blocked" || original.operationId != row.originalOperationId ||
                original.payload != row.originalRequest || !compatible(original.movieStableId, stableKey(request.movieId)) ||
                (!unchanged(addition, original.movieStableId) && !hasQueuedEdit(request, original.movieStableId)))) {
                q.block("The film link or viewing changed; review this entry again.", row.recordKey)
                continue
            }
            q.markAttempted(row.recordKey)
            return@transactionWithResult row.recordKey to request
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    fun acknowledge(key: String, request: SelectedViewingRequest, reply: ViewingReply) = db.transaction {
        val row = q.item(key).executeAsOne()
        require(json.decodeFromString<SelectedViewingRequest>(row.payload) == request && reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status != "applied") {
            reply.movie?.let { require(stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.id) == stableKey(request.movieId)) }
            q.block("The account film or viewing changed or is unavailable. Find it again before retrying.", key)
            return@transaction
        }
        val candidate = json.decodeFromString<WatchlistMovie>(row.candidate)
        val movie = requireNotNull(reply.movie)
        val log = reply.log
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(movie.id) == stableKey(request.movieId) &&
            movie.deletedAt == null && movie.version >= request.expectedMovieVersion && movie.tmdbId == candidate.tmdbId &&
            movie.imdbId == candidate.imdbId && movie.letterboxdUri == candidate.letterboxdUri &&
            request.logId?.let(::stableKey) == log?.id?.let(::stableKey))
        log?.let {
            require(stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.movieId) == stableKey(movie.id) &&
                it.deletedAt == null && it.version > 0 && it.watchedDate == request.watchedDate && it.loggedDate == request.loggedDate &&
                it.rewatch == request.rewatch && it.source == request.source)
        }
        request.details?.let { details ->
            require(log != null && log.rating == details.rating && log.review == details.review &&
                log.ratedDate == details.ratedDate && sameViewingTimestamp(log.createdAt, details.createdAt))
        }
        val original = logs.record(key).executeAsOneOrNull()
        val addition = json.decodeFromString<ViewingAddition>(row.originalRequest)
        val safe = original != null && original.state == "blocked" && original.operationId == row.originalOperationId &&
            original.payload == row.originalRequest && compatible(original.movieStableId, stableKey(movie.id)) &&
            (unchanged(addition, original.movieStableId) || hasQueuedEdit(request, original.movieStableId))
        if (!safe) {
            logs.review(key, json.encodeToString(ViewingChange(reply.revision, movie, log)),
                "${movie.title}: this device changed while the selected upload was syncing")
            db.viewingResolutionQueries.autoAttempt(key)
        } else {
            val local = original.movieStableId
            identities.linkIdentity(stableKey(movie.id), local)
            require(identities.localIdentity(stableKey(movie.id)).executeAsOneOrNull() == local)
            db.approveIdentity(movie, local)
            logs.finish("sent", null, key)
            val reviews = db.viewingResolutionQueries
            val held = reviews.heldOne(key).executeAsOneOrNull()
            if (held != null && json.decodeFromString<ViewingChange>(held.payload) == ViewingChange(reply.revision, movie, log)) {
                reviews.clearHeld(key)
            }
            log?.let {
                store.saveBaseline(it)
                if (request.details != null) store.acknowledgeMatchingEdit(local, it)
                store.personalSeed.considerNew(stableKey(it.id))
            }
        }
        q.remove(key)
    }
}
