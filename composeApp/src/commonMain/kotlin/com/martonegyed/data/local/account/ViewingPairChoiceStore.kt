@file:Suppress("DestructuringDeclaration")

package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json

class ViewingPairChoiceStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingPairChoiceQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val staleChoice = "The account film or viewings changed; review them again."
    private val retiredChoice = "A viewing was already linked by another account decision."

    private fun sameContent(a: RemoteViewing, b: RemoteViewing): Boolean =
        stableKey(a.id) == stableKey(b.id) && a.watchedDate == b.watchedDate && a.loggedDate == b.loggedDate &&
                a.ratedDate == b.ratedDate && a.rating == b.rating && a.review == b.review && a.rewatch == b.rewatch &&
                a.source == b.source && sameViewingTimestamp(a.createdAt, b.createdAt)

    data class Refresh(
        val operationId: String,
        val issue: String,
        val source: ViewingLookup?,
        val target: ViewingLookup?,
        val obsolete: Boolean = false
    )

    fun refreshKey(key: String): Triple<String, String, Pair<String, String>>? {
        val row = q.get(key).executeAsOneOrNull() ?: return null
        val issue = row.issue ?: return null
        if (row.attempted == 1L && issue != staleChoice && issue != retiredChoice) return null
        return Triple(row.operationId, issue, row.sourceId to row.targetId)
    }

    fun isObsolete(key: String, shown: Refresh): Boolean {
        val held = db.accountFilmMergeInboxQueries.get(key).executeAsOneOrNull() ?: return false
        val film = stableKey(json.decodeFromString<AccountFilmMergeEvent>(held.payload).targetAfter.id)
        return shown.issue == retiredChoice || listOf(shown.source, shown.target).any {
            it == null || it.log.deletedAt != null || it.movie.deletedAt != null || stableKey(it.movie.id) != film
        }
    }

    fun closeObsolete(key: String, shown: Refresh) = db.transaction {
        val current = requireNotNull(refreshKey(key))
        require(current.first == shown.operationId && current.second == shown.issue && isObsolete(key, shown))
        q.remove(key)
    }

    fun saveRefreshed(key: String, shown: Refresh, choice: String) = db.transaction {
        require(choice in setOf("source", "target", "combine", "both"))
        val row = requireNotNull(q.get(key).executeAsOneOrNull())
        require(row.operationId == shown.operationId && row.issue == shown.issue && refreshKey(key) != null)
        val source = requireNotNull(shown.source)
        val target = requireNotNull(shown.target)
        require(stableKey(source.log.id) == row.sourceId && stableKey(target.log.id) == row.targetId)
        require(
            choice != "combine" || canCombineViewingPair(
                source.log,
                target.log
            )
        ) { "The viewing details differ and cannot be combined automatically." }
        val film = source.movie
        require(film == target.movie && stableKey(film.ownerId) == stableKey(store.ownerId) && film.deletedAt == null)
        require(listOf(source.log, target.log).all {
            stableKey(it.ownerId) == stableKey(store.ownerId) &&
                    stableKey(it.movieId) == stableKey(film.id) && it.deletedAt == null && it.version > 0
        })
        val held = requireNotNull(db.accountFilmMergeInboxQueries.get(key).executeAsOneOrNull())
        val event = json.decodeFromString<AccountFilmMergeEvent>(held.payload)
        require(held.applied == 1L && stableKey(event.targetAfter.id) == stableKey(film.id))
        val localMovie =
            requireNotNull(db.watchlistDownloadQueries.localIdentity(stableKey(film.id)).executeAsOneOrNull())
        require(
            (db.watchlistDownloadQueries.version(localMovie).executeAsOneOrNull() ?: 0) <= film.version &&
                    db.canReceiveIdentity(film, localMovie) &&
                    db.watchlistDownloadQueries.dirty(localMovie).executeAsOneOrNull() == null &&
                    db.watchlistSyncQueries.pendingForMovie(localMovie).executeAsOneOrNull() == null
        ) {
            "The film has changed locally. Sync its changes before reviewing this choice."
        }
        val movie = requireNotNull(db.watchlistDownloadQueries.localMovie(localMovie).executeAsOneOrNull())
        for (log in listOf(source.log, target.log)) {
            val id = stableKey(log.id)
            val local = db.viewingSyncQueries.log(id).executeAsOneOrNull()
            val base = db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
            val baseline = base?.let { json.decodeFromString<RemoteViewing>(it.snapshot) }
            require(
                db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() == null &&
                        db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null &&
                        db.viewingSyncQueries.record("log:$id").executeAsOneOrNull()?.state !in setOf(
                    "queued",
                    "blocked"
                ) &&
                        db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state !in setOf(
                    "queued",
                    "blocked"
                ) &&
                        local != null && local.movieId == movie.id && baseline != null && base.version == log.version && baseline.version == log.version &&
                        stableKey(baseline.ownerId) == stableKey(store.ownerId) && stableKey(baseline.movieId) == stableKey(
                    film.id
                ) &&
                        baseline.deletedAt == null && sameContent(
                    baseline,
                    log
                ) && local.watchedDate == log.watchedDate &&
                        local.loggedDate == log.loggedDate && local.ratedDate == log.ratedDate && local.rating == log.rating &&
                        local.review == log.review && (local.isRewatch == 1L) == log.rewatch && local.sourceType == log.source &&
                        sameViewingTimestamp(local.createdAt, log.createdAt)
            ) {
                "A viewing has unsynced or newer changes. Sync and review those changes first."
            }
        }
        q.replaceReview(choice, json.encodeToString(source.log), json.encodeToString(target.log), film.version, key)
    }

    fun next(): Pair<String, ViewingPairChoiceRequest>? = db.transactionWithResult {
        for (row in q.pending().executeAsList()) {
            row.payload?.let {
                return@transactionWithResult row.mergeOperationId to json.decodeFromString<ViewingPairChoiceRequest>(
                    it
                )
            }
            val held = db.accountFilmMergeInboxQueries.get(row.mergeOperationId).executeAsOneOrNull() ?: continue
            if (held.applied != 1L) continue
            val event = json.decodeFromString<AccountFilmMergeEvent>(held.payload)
            validateAccountFilmMergeEvent(event, store.ownerId)
            val targetRemote = stableKey(event.targetAfter.id)
            val localMovie = db.watchlistDownloadQueries.localIdentity(targetRemote).executeAsOneOrNull() ?: continue
            val movie = db.watchlistDownloadQueries.localMovie(localMovie).executeAsOneOrNull() ?: continue
            if (db.watchlistDownloadQueries.dirty(localMovie).executeAsOneOrNull() != null ||
                db.watchlistSyncQueries.pendingForMovie(localMovie).executeAsOneOrNull() != null
            ) continue
            val version = db.watchlistDownloadQueries.version(localMovie).executeAsOneOrNull() ?: continue
            val reviewedVersion = row.reviewedMovieVersion
            if (reviewedVersion == null && version != event.targetAfter.version ||
                reviewedVersion != null && version > reviewedVersion
            ) {
                q.block("The account film changed; review the viewings again.", row.mergeOperationId)
                continue
            }
            val reviewed = listOf(
                json.decodeFromString<RemoteViewing>(row.sourceSnapshot),
                json.decodeFromString<RemoteViewing>(row.targetSnapshot)
            )
            val baselines = mutableListOf<RemoteViewing>()
            var waiting = false
            var changed = false
            for (expected in reviewed) {
                val id = stableKey(expected.id)
                if (db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() != null ||
                    db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() != null ||
                    db.viewingSyncQueries.record("log:$id").executeAsOneOrNull()?.state in setOf("queued", "blocked") ||
                    db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state in setOf("queued", "blocked")
                ) {
                    waiting = true
                    break
                }
                val local = db.viewingSyncQueries.log(id).executeAsOneOrNull()
                val baselineRow = db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
                val baseline = baselineRow?.let { json.decodeFromString<RemoteViewing>(it.snapshot) }
                if (local == null || local.movieId != movie.id || baseline == null || stableKey(baseline.ownerId) != stableKey(
                        store.ownerId
                    ) ||
                    stableKey(baseline.movieId) != targetRemote || baseline.version != baselineRow.version || baseline.deletedAt != null ||
                    !sameContent(
                        expected,
                        baseline
                    ) || local.watchedDate != expected.watchedDate || local.loggedDate != expected.loggedDate ||
                    local.ratedDate != expected.ratedDate || local.rating != expected.rating || local.review != expected.review ||
                    (local.isRewatch == 1L) != expected.rewatch || local.sourceType != expected.source ||
                    !sameViewingTimestamp(local.createdAt, expected.createdAt)
                ) {
                    changed = true
                    break
                }
                baselines += baseline
            }
            if (waiting) continue
            if (changed) {
                q.block("A viewing changed; review the shared versions again.", row.mergeOperationId)
                continue
            }
            require(baselines.size == 2 && stableKey(baselines[0].id) == row.sourceId && stableKey(baselines[1].id) == row.targetId)
            val request = ViewingPairChoiceRequest(
                row.operationId, targetRemote, reviewedVersion ?: version, row.sourceId, baselines[0].version,
                row.targetId, baselines[1].version, row.choice
            )
            q.freeze(json.encodeToString(request), row.mergeOperationId)
            q.markAttempted(row.mergeOperationId)
            return@transactionWithResult row.mergeOperationId to request
        }
        null
    }

    fun acknowledge(key: String, request: ViewingPairChoiceRequest, reply: ViewingPairChoiceReply) = db.transaction {
        val row = q.get(key).executeAsOne()
        require(
            row.attempted == 1L && row.issue == null && json.decodeFromString<ViewingPairChoiceRequest>(
                requireNotNull(row.payload)
            ) == request
        )
        require(reply.status in setOf("applied", "conflict"))
        if (reply.status == "conflict") {
            q.block(if (reply.reason == "identity_review") retiredChoice else staleChoice, key)
            return@transaction
        }
        val change = requireNotNull(reply.change)
        val resolution = requireNotNull(change.resolution)
        require(resolution.pairChoice)
        require(
            change.revision > 0 && stableKey(change.movie.ownerId) == stableKey(store.ownerId) &&
                    stableKey(change.movie.id) == stableKey(request.movieId) && change.movie.version == request.movieVersion
        )
        val before = resolution.before.associateBy { stableKey(it.id) }
        val sourceBefore = requireNotNull(before[stableKey(request.sourceId)])
        val targetBefore = requireNotNull(before[stableKey(request.targetId)])
        require(
            before.size == 2 && before[stableKey(request.sourceId)]?.version == request.sourceVersion &&
                before[stableKey(request.targetId)]?.version == request.targetVersion &&
                before.values.all {
                    stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.movieId) == stableKey(
                        request.movieId
                    ) && it.deletedAt == null
                } &&
                sameContent(sourceBefore, json.decodeFromString(row.sourceSnapshot)) && sameContent(
            targetBefore,
            json.decodeFromString(row.targetSnapshot)
        ))
        val winner =
            if (request.choice == "source" || request.choice == "both") stableKey(request.sourceId) else stableKey(
                request.targetId
            )
        if (request.choice == "both") {
            val results = resolution.logs.associateBy { stableKey(it.id) }
            require(
                resolution.logs.size == 2 && results.size == 2 && resolution.retired.isEmpty() &&
                        results[stableKey(request.sourceId)] == sourceBefore && results[stableKey(request.targetId)] == targetBefore
            )
        } else {
            val loser = if (request.choice == "source") stableKey(request.targetId) else stableKey(request.sourceId)
            require(
                request.choice in setOf("source", "target", "combine") && resolution.logs.size == 1 &&
                        stableKey(resolution.logs.single().id) == winner && resolution.retired.map(::stableKey) == listOf(
                    loser
                )
            )
            val result = resolution.logs.single()
            val previousWinner = if (request.choice == "source") sourceBefore else targetBefore
            require(
                stableKey(result.ownerId) == stableKey(store.ownerId) && stableKey(result.movieId) == stableKey(request.movieId) &&
                        result.deletedAt == null && result.version == previousWinner.version + 1
            )
            if (request.choice == "combine") {
                require(
                    result.watchedDate == (targetBefore.watchedDate ?: sourceBefore.watchedDate) &&
                        result.loggedDate == (targetBefore.loggedDate ?: sourceBefore.loggedDate) &&
                        result.ratedDate == (targetBefore.ratedDate ?: sourceBefore.ratedDate) &&
                        result.rating == (targetBefore.rating ?: sourceBefore.rating) &&
                        result.review == (targetBefore.review?.takeIf { it.isNotEmpty() }
                    ?: sourceBefore.review?.takeIf { it.isNotEmpty() }) &&
                        result.rewatch == (targetBefore.rewatch || sourceBefore.rewatch) && result.source == targetBefore.source &&
                        sameViewingTimestamp(result.createdAt, targetBefore.createdAt ?: sourceBefore.createdAt)
                )
            } else require(sameContent(result, previousWinner))
        }
        if (listOf(request.sourceId, request.targetId).any { id ->
                db.viewingMutationQueries.dirtyOne(stableKey(id)).executeAsOneOrNull() != null ||
                        db.viewingMutationPendingQueries.pending(stableKey(id)).executeAsOneOrNull() != null
            }) {
            db.viewingSyncQueries.review(
                "log:$winner",
                json.encodeToString(change),
                "${change.movie.title}: this device changed while the shared decision was syncing"
            )
            q.block("The shared choice was saved, but this device changed. Review the viewing before applying it.", key)
            return@transaction
        }
        store.resolution.receive(change)
        if (db.viewingResolutionQueries.wasApplied(change.revision).executeAsOne() == 0L) {
            q.block("The shared choice was saved but needs review on this device.", key)
        } else q.remove(key)
    }
}

fun canCombineViewingPair(source: RemoteViewing, target: RemoteViewing): Boolean {
    fun compatible(a: Any?, b: Any?) = a == null || b == null || a == b
    return compatible(source.watchedDate, target.watchedDate) && compatible(source.loggedDate, target.loggedDate) &&
            compatible(source.ratedDate, target.ratedDate) && compatible(source.rating, target.rating) &&
            compatible(source.review?.takeIf { it.isNotEmpty() }, target.review?.takeIf { it.isNotEmpty() }) &&
            (source.createdAt == null || target.createdAt == null || sameViewingTimestamp(
                source.createdAt,
                target.createdAt
            )) &&
            source.source == target.source
}

