package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json

class ViewingMutationUpload(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val pending get() = db.viewingMutationPendingQueries
    private val dirty get() = db.viewingMutationQueries
    private val review get() = db.viewingResolutionQueries
    private val sync get() = db.viewingSyncQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun next(): ViewingMutationRequest? = db.transactionWithResult {
        pending.next().executeAsOneOrNull()?.let { return@transactionWithResult json.decodeFromString(requireNotNull(it.payload)) }
        val candidate = pending.candidate().executeAsOneOrNull() ?: return@transactionWithResult null
        val baseline = db.viewingRemoteBaselineQueries.get(candidate.logStableId).executeAsOne()
        val previous = json.decodeFromString<RemoteViewing>(baseline.snapshot)
        require(stableKey(previous.id) == candidate.logStableId && stableKey(previous.ownerId) == stableKey(store.ownerId) &&
            previous.version == baseline.version && previous.deletedAt == null)
        val fields = if (candidate.deleted == 1L) null else ViewingMutationFields(candidate.watchedDate, candidate.loggedDate,
            candidate.ratedDate, candidate.rating, candidate.review, candidate.createdAt, candidate.isRewatch == 1L, candidate.sourceType)
        pending.stage(candidate.logStableId, candidate.sequence)
        val staged = pending.pending(candidate.logStableId).executeAsOne()
        val request = ViewingMutationRequest(staged.operationId, candidate.logStableId, baseline.version, candidate.deleted == 1L, fields)
        pending.freeze(json.encodeToString(request), candidate.logStableId)
        request
    }

    private fun sameTimestamp(a: String?, b: String?): Boolean = a == b || (a != null && b != null &&
        runCatching { Instant.parse(a) == Instant.parse(b) }.getOrDefault(false))

    fun acknowledge(request: ViewingMutationRequest, reply: ViewingMutationReply) = db.transaction {
        val id = stableKey(request.logId)
        val staged = pending.pending(id).executeAsOne()
        require(json.decodeFromString<ViewingMutationRequest>(requireNotNull(staged.payload)) == request)
        require(reply.status in setOf("applied", "conflict", "unavailable"))
        if (reply.status == "unavailable") {
            pending.block("The shared viewing is unavailable; this change remains on this device.", id)
            return@transaction
        }
        val movie = requireNotNull(reply.movie)
        require(stableKey(movie.ownerId) == stableKey(store.ownerId))
        if (reply.status == "conflict") {
            val current = requireNotNull(reply.log)
            val baseline = json.decodeFromString<RemoteViewing>(db.viewingRemoteBaselineQueries.get(id).executeAsOne().snapshot)
            require(stableKey(current.id) == id && stableKey(current.ownerId) == stableKey(store.ownerId) &&
                stableKey(current.movieId) == stableKey(movie.id) && current.version > 0)
            val change = ViewingChange(requireNotNull(reply.revision), movie, mutation = ViewingMutationEvent(baseline, current))
            sync.review("log:$id", json.encodeToString(change), "${movie.title}: this viewing changed on another device")
            review.autoAttempt("log:$id")
            pending.finish(id)
            return@transaction
        }
        val event = requireNotNull(reply.mutation)
        val before = event.before
        val after = event.after
        require(stableKey(before.id) == id && stableKey(after.id) == id && stableKey(before.ownerId) == stableKey(store.ownerId) &&
            stableKey(after.ownerId) == stableKey(store.ownerId) && stableKey(before.movieId) == stableKey(movie.id) &&
            stableKey(after.movieId) == stableKey(movie.id) && before.version == request.expectedVersion && after.version > before.version)
        if (request.delete) require(after.deletedAt != null) else {
            val fields = requireNotNull(request.fields)
            require(after.deletedAt == null && after.watchedDate == fields.watchedDate && after.loggedDate == fields.loggedDate &&
                after.ratedDate == fields.ratedDate && after.rating == fields.rating && after.review == fields.review &&
                after.rewatch == fields.rewatch && after.source == fields.source && sameTimestamp(after.createdAt, fields.createdAt))
        }
        requireNotNull(reply.revision).let { require(it > 0); review.markApplied(it) }
        store.saveBaseline(after)
        dirty.acknowledge(id, staged.sequence)
        pending.finish(id)
    }
}
