@file:OptIn(ExperimentalTime::class)

package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

class RatingOnlySyncStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.ratingOnlySyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun seed() = db.transaction {
        if (q.control().executeAsOne().seeded == 0L) {
            q.seed()
            q.finishSeed()
        }
    }

    internal fun nextFrozenRating(): RatingOnlyAddition? =
        q.nextFrozenRating().executeAsOneOrNull()?.let { json.decodeFromString(requireNotNull(it.payload)) }

    fun next(): RatingOnlyAddition? = db.transactionWithResult {
        while (true) {
            val row = q.next().executeAsOneOrNull() ?: return@transactionWithResult null
            val remoteId = identities.remoteIdentity(row.movieStableId).executeAsOneOrNull() ?: row.movieStableId
            if (db.hasStaleIdentityApproval(remoteId, row.movieStableId)) {
                q.finish("blocked", "Film identifiers changed; review the film before syncing.", row.logStableId)
                continue
            }
            row.payload?.let { return@transactionWithResult json.decodeFromString<RatingOnlyAddition>(it) }
            if (db.viewingResolutionQueries.isRetired(row.logStableId).executeAsOne() > 0) {
                q.finish("skipped", null, row.logStableId)
                continue
            }
            val log = db.viewingSyncQueries.log(row.logStableId).executeAsOneOrNull()
            val movie = identities.localMovie(row.movieStableId).executeAsOneOrNull()
            if (log == null || movie == null) {
                q.finish("skipped", null, row.logStableId)
                continue
            }
            if (log.watchedDate != null || log.sourceType.uppercase() !in setOf("RATINGS", "MANUAL_RATING")) {
                q.ensureViewing(row.logStableId)
                q.finish("skipped", null, row.logStableId)
                continue
            }
            if (log.isRewatch != 0L) {
                q.finish("blocked", "${movie.name}: this rating's rewatch flag needs review.", row.logStableId)
                continue
            }
            if (db.viewingResolutionQueries.heldOne("log:${row.logStableId}").executeAsOneOrNull() != null) {
                q.finish("blocked", "This rating needs review before it can sync.", row.logStableId)
                continue
            }
            val omitIdentifiers = db.hasApprovedIdentityConflict(remoteId, row.movieStableId) ||
                store.filmMergeInbox.mayUploadToSurvivingFilm(remoteId, row.movieStableId)
            val request = RatingOnlyAddition(row.operationId, remoteId,
                movie.name, movie.year.toInt(), if (omitIdentifiers) null else movie.tmdbId?.toLongOrNull()?.takeIf { it > 0 },
                if (omitIdentifiers) null else movie.imdbId, if (omitIdentifiers) null else movie.letterboxdUri,
                log.stableId, log.loggedDate, log.ratedDate, log.rating, log.review, log.sourceType, log.createdAt)
            q.freeze(json.encodeToString(request), row.logStableId)
            return@transactionWithResult request
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    fun acknowledge(request: RatingOnlyAddition, reply: ViewingReply) = db.transaction {
        val id = stableKey(request.logId)
        val row = q.record(id).executeAsOne()
        require(row.operationId == request.operationId && row.payload == json.encodeToString(request))
        require(reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status != "applied") {
            val retired = reply.movie
            if (retired != null && reply.log == null && stableKey(request.movieId) == stableKey(retired.id) &&
                AccountFilmMergeInbox(db, store.ownerId).isRetiredFilm(retired)) {
                q.rebaseFrozenRating(id, request.operationId)
                return@transaction
            }
            val issue = if (reply.status == "identity_conflict") "${request.title}: film identity needs review." else "${request.title}: this rating needs review; local data is preserved."
            q.finish("blocked", issue, id)
            if (reply.movie != null && reply.log != null && reply.log.deletedAt == null) {
                require(stableKey(reply.movie.ownerId) == stableKey(store.ownerId) && stableKey(reply.log.ownerId) == stableKey(store.ownerId) &&
                    stableKey(reply.log.movieId) == stableKey(reply.movie.id) && reply.log.version > 0)
                db.viewingSyncQueries.review("log:$id", json.encodeToString(ViewingChange(reply.revision, reply.movie, reply.log)),
                    "${request.title}: local and shared rating details differ")
                db.viewingResolutionQueries.autoAttempt("log:$id")
            }
            return@transaction
        }
        val movie = requireNotNull(reply.movie)
        val log = requireNotNull(reply.log)
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(log.ownerId) == stableKey(store.ownerId) &&
            stableKey(log.id) == id && stableKey(log.movieId) == stableKey(movie.id) && log.version > 0 && log.deletedAt == null &&
            log.watchedDate == null && log.loggedDate == request.loggedDate && log.ratedDate == request.ratedDate &&
            log.rating == request.rating && log.review == request.review && log.source == request.source && !log.rewatch)
        val sameTime = log.createdAt == request.createdAt || (log.createdAt != null && request.createdAt != null &&
            runCatching { Instant.parse(log.createdAt) == Instant.parse(request.createdAt) }.getOrDefault(false))
        require(sameTime)
        val remote = stableKey(movie.id)
        val local = row.movieStableId
        val linkedLocal = identities.localIdentity(remote).executeAsOneOrNull()
        val linkedRemote = identities.remoteIdentity(local).executeAsOneOrNull()
        require(linkedLocal == null || linkedLocal == local)
        require(linkedRemote == null || stableKey(linkedRemote) == remote)
        if (!db.canReceiveIdentity(movie, local)) {
            q.finish("blocked", "${movie.title}: film identifiers changed; review the shared result.", id)
            db.viewingSyncQueries.review("log:$id", json.encodeToString(ViewingChange(reply.revision, movie, log)),
                "${movie.title}: film identifiers changed while syncing")
            db.viewingResolutionQueries.autoAttempt("log:$id")
            return@transaction
        }
        if (identities.localMovie(local).executeAsOneOrNull() != null) identities.linkIdentity(remote, local)
        store.saveBaseline(log)
        q.finish("sent", null, id)
    }
}
