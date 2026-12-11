package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.AccountFilmMergeExpectedLog
import com.martonegyed.data.remote.account.AccountFilmMergeRequest
import com.martonegyed.data.remote.account.AccountFilmMergeReply
import com.martonegyed.data.remote.account.AccountFilmSnapshotResponse
import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.stableKey
import kotlinx.serialization.json.Json

class AccountFilmMergeRequestStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val queries get() = db.accountFilmMergeRequestQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun prepare(conflict: OutgoingViewingConflict, response: AccountFilmSnapshotResponse, targetId: String,
                evidence: FilmIdentityAssessment): AccountFilmMergeRequest = db.transactionWithResult {
        val sourceId = requireNotNull(conflict.currentRemoteId)
        require(!store.hasOtherMergePendingWork(conflict)) { "Other work is waiting to sync or review." }
        val checked = previewAccountFilmSnapshots(response, store.ownerId, targetId, sourceId, evidence, false)
        require(checked.preview.blockers.isEmpty() && checked.preview.reviews.isEmpty()) { "The films need further review before merging." }
        val local = requireNotNull(store.filmIdentifiers(conflict.localMovieId))
        val source = response.films.single { stableKey(it.film.id) == stableKey(sourceId) }.film
        require((local.tmdbId == null || local.tmdbId == source.tmdbId) &&
            (local.imdbId == null || source.imdbId == null || local.imdbId == source.imdbId) &&
            (local.letterboxdUri == null || source.letterboxdUri == null || local.letterboxdUri == source.letterboxdUri)) {
            "The local film identifiers changed; review the films again."
        }
        queries.insert(conflict.key)
        val row = queries.get(conflict.key).executeAsOne()
        val logs = response.films.flatMap { it.viewings }.map { AccountFilmMergeExpectedLog(stableKey(it.id), it.version) }.sortedBy { it.id }
        val request = AccountFilmMergeRequest(row.operationId, stableKey(sourceId), checked.preview.sourceVersion,
            stableKey(targetId), checked.preview.targetVersion, checked.viewingRevision, checked.watchlistRevision, logs)
        queries.freeze(json.encodeToString(request), conflict.key)
        request
    }

    fun next(): AccountFilmMergeRequest? = db.transactionWithResult {
        val row = queries.ready().executeAsOneOrNull() ?: return@transactionWithResult null
        val request = json.decodeFromString<AccountFilmMergeRequest>(requireNotNull(row.request))
        queries.attempt(request.operationId)
        request
    }

    fun acknowledge(request: AccountFilmMergeRequest, reply: AccountFilmMergeReply): Boolean = db.transactionWithResult {
        val row = queries.byOperation(request.operationId).executeAsOneOrNull() ?: return@transactionWithResult false
        require(json.decodeFromString<AccountFilmMergeRequest>(requireNotNull(row.request)) == request)
        require(reply.status in setOf("applied", "conflict"))
        if (reply.status == "conflict") {
            queries.finish(request.operationId)
            return@transactionWithResult false
        }
        val source = requireNotNull(reply.sourceMovie)
        val target = requireNotNull(reply.targetMovie)
        require(stableKey(source.id) == stableKey(request.sourceId) && stableKey(target.id) == stableKey(request.targetId) &&
            stableKey(source.ownerId) == stableKey(store.ownerId) && stableKey(target.ownerId) == stableKey(store.ownerId) &&
            source.deletedAt != null && target.deletedAt == null && source.version == request.sourceVersion + 1 &&
            target.version == request.targetVersion + 1 && reply.viewingRevision > request.viewingRevision &&
            reply.watchlistRevision > request.watchlistRevision)
        queries.accepted(request.operationId)
        true
    }

    fun get(key: String): AccountFilmMergeRequest? = queries.get(key).executeAsOneOrNull()?.request?.let {
        json.decodeFromString<AccountFilmMergeRequest>(it)
    }

    fun discardUnattempted(key: String) = queries.remove(key)
}
