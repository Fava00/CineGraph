@file:OptIn(ExperimentalTime::class)

package com.martonegyed.data.local.account

import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

class ViewingDeletedResolutionStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingDeletedResolutionQueries
    private val review get() = db.viewingResolutionQueries
    private val logs get() = db.viewingSyncQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val outbox = WatchlistOutbox(db)

    private fun fields(log: RemoteViewing) = ViewingMutationFields(log.watchedDate, log.loggedDate, log.ratedDate,
        log.rating, log.review, log.createdAt, log.rewatch, log.source)

    private fun matches(local: MovieLogEntity, snapshot: RemoteViewing) = local.watchedDate == snapshot.watchedDate &&
        local.loggedDate == snapshot.loggedDate && local.ratedDate == snapshot.ratedDate && local.rating == snapshot.rating &&
        local.review == snapshot.review && sameViewingTimestamp(local.createdAt, snapshot.createdAt) && local.sourceType == snapshot.source &&
        local.isRewatch == (if (snapshot.rewatch) 1L else 0L)

    fun enqueue(item: ViewingReviewItem, choice: String) = db.transaction {
        require(choice in setOf("local", "incoming") && item.canResolve && !item.queued)
        val local = requireNotNull(item.local)
        val incoming = requireNotNull(item.incoming)
        require(incoming.deletedAt != null && stableKey(local.id) == stableKey(incoming.id))
        val current = store.resolution.items().single { it.key == item.key }
        require(current == item) { "This viewing changed; reopen review" }
        val id = stableKey(incoming.id)
        val sequence = db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()?.sequence
        q.queue(item.key, sequence, json.encodeToString(local), "{}")
        val row = q.item(item.key).executeAsOne()
        val request = DeletedViewingResolutionRequest(row.operationId, id, incoming.version, choice,
            if (choice == "local") fields(local) else null)
        q.setPayload(json.encodeToString(request), item.key)
    }

    fun next(): Pair<String, DeletedViewingResolutionRequest>? = q.next().executeAsOneOrNull()?.let {
        it.recordKey to json.decodeFromString(it.payload)
    }

    fun acknowledge(key: String, request: DeletedViewingResolutionRequest, reply: ViewingMutationReply) = db.transaction {
        val queued = q.item(key).executeAsOne()
        require(json.decodeFromString<DeletedViewingResolutionRequest>(queued.payload) == request)
        require(reply.status in setOf("applied", "conflict", "unavailable"))
        check(reply.status != "unavailable") { "The shared viewing is unavailable; your decision is saved for retry" }
        val movie = requireNotNull(reply.movie)
        val id = stableKey(request.logId)
        require(stableKey(movie.ownerId) == stableKey(store.ownerId))
        if (reply.status == "conflict") {
            val current = requireNotNull(reply.log)
            require(stableKey(current.id) == id && stableKey(current.ownerId) == stableKey(store.ownerId) &&
                stableKey(current.movieId) == stableKey(movie.id) && current.version > 0)
            val old = json.decodeFromString<ViewingChange>(review.heldOne(key).executeAsOne().payload)
            val baseline = old.mutation?.before ?: requireNotNull(old.log)
            logs.review(key, json.encodeToString(ViewingChange(requireNotNull(reply.revision), movie,
                mutation = ViewingMutationEvent(baseline, current))), "${movie.title}: the shared viewing changed; review it again")
            q.finish(key)
            return@transaction
        }
        val event = requireNotNull(reply.mutation)
        val before = event.before
        val after = event.after
        require(stableKey(before.id) == id && stableKey(after.id) == id && stableKey(before.ownerId) == stableKey(store.ownerId) &&
            stableKey(after.ownerId) == stableKey(store.ownerId) && stableKey(before.movieId) == stableKey(movie.id) &&
            stableKey(after.movieId) == stableKey(movie.id) && before.deletedAt != null && before.version == request.expectedVersion && after.version > before.version)
        val snapshot = json.decodeFromString<RemoteViewing>(queued.localSnapshot)
        if (request.choice == "local") {
            val expected = requireNotNull(request.fields)
            val timestampMatches = after.createdAt == expected.createdAt || (after.createdAt != null && expected.createdAt != null &&
                runCatching { Instant.parse(after.createdAt) == Instant.parse(expected.createdAt) }.getOrDefault(false))
            require(after.deletedAt == null && after.watchedDate == expected.watchedDate && after.loggedDate == expected.loggedDate &&
                after.ratedDate == expected.ratedDate && after.rating == expected.rating && after.review == expected.review &&
                after.rewatch == expected.rewatch && after.source == expected.source && timestampMatches)
        } else require(after.deletedAt != null)
        val revision = requireNotNull(reply.revision)
        require(revision > 0)
        val local = logs.log(id).executeAsOneOrNull()
        val dirty = db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()
        val unchanged = local != null && matches(local, snapshot) && dirty?.sequence == queued.dirtySequence
        review.clearHeld(key)
        store.saveBaseline(after)
        review.markApplied(revision)
        if (request.choice == "incoming") {
            if (unchanged) {
                outbox.applyingRemote {
                    review.removeViewing(id)
                    if (snapshot.watchedDate != null || snapshot.source.uppercase() !in setOf("RATINGS", "MANUAL_RATING")) {
                        db.movieEntityQueries.updateWatchedFromLogs(local!!.movieId)
                    }
                }
            } else {
                logs.review(key, json.encodeToString(ViewingChange(revision, movie, mutation = event)),
                    "${movie.title}: this device changed while the decision was syncing")
                review.autoAttempt(key)
            }
        }
        if ((request.choice == "local" || unchanged) && queued.dirtySequence != null) {
            db.viewingMutationQueries.acknowledge(id, queued.dirtySequence)
        }
        if (unchanged && review.heldOne(key).executeAsOneOrNull() == null) {
            db.backupMergeQueries.removeDeferred("log", id)
        }
        q.finish(key)
    }
}
