package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class FilmIdentityChoice(
    val key: String,
    val operationId: String,
    val localMovieId: String,
    val source: WatchlistMovie?,
    val target: WatchlistMovie?,
    val separateMovieId: String?,
    val queued: Boolean = false,
    val issue: String? = null,
    val attempted: Boolean = false
)

@Serializable
data class FrozenFilmIdentityUpload(val relinked: RelinkedViewingRequest? = null, val separate: SeparateFilmViewingRequest? = null)

@Serializable
private data class LocalFilmState(val watched: Boolean, val log: RemoteViewing?)

class FilmIdentityDecisionStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val decisions get() = db.filmIdentityDecisionQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun currentConflict(key: String): OutgoingViewingConflict? =
        if (key.startsWith("rating:")) store.selectedRatings.conflict(key) else store.resolution.outgoingConflict(key)

    private fun original(conflict: OutgoingViewingConflict): Pair<String, String> {
        if (conflict.key.startsWith("rating:")) {
            val row = db.ratingOnlySyncQueries.record(stableKey(requireNotNull(conflict.addition.logId))).executeAsOne()
            return row.operationId to requireNotNull(row.payload)
        }
        val row = db.viewingSyncQueries.record(conflict.key).executeAsOne()
        return row.operationId to requireNotNull(row.payload)
    }

    private fun localSnapshot(conflict: OutgoingViewingConflict): String {
        val film = identities.localMovie(conflict.localMovieId).executeAsOne()
        val watched = db.movieEntityQueries.getMovieById(film.id).executeAsOneOrNull()?.isWatched == 1L
        val log = conflict.addition.logId?.let { db.viewingSyncQueries.log(stableKey(it)).executeAsOneOrNull() }
        if (conflict.addition.logId != null) require(log != null && log.movieId == film.id)
        val viewing = log?.let { RemoteViewing(it.stableId, store.ownerId, conflict.localMovieId, it.watchedDate,
            it.loggedDate, it.isRewatch == 1L, it.sourceType, rating = it.rating, review = it.review,
            ratedDate = it.ratedDate, createdAt = it.createdAt) }
        return json.encodeToString(LocalFilmState(watched, viewing))
    }

    fun get(key: String): FilmIdentityChoice? = decisions.item(key).executeAsOneOrNull()?.let { row ->
        FilmIdentityChoice(row.recordKey, row.operationId, row.localMovieId,
            row.sourceMovie?.let { json.decodeFromString<WatchlistMovie>(it) },
            row.targetMovie?.let { json.decodeFromString<WatchlistMovie>(it) }, row.separateMovieId,
            row.frozenRequest != null && row.issue == null, row.issue, row.attempted == 1L)
    }

    fun save(conflict: OutgoingViewingConflict, source: WatchlistMovie?, target: WatchlistMovie?, separateMovieId: String?) = db.transaction {
        require(currentConflict(conflict.key) == conflict) { "This upload changed; reopen review." }
        require(decisions.item(conflict.key).executeAsOneOrNull() == null) { "A film choice is already saved." }
        require(db.selectedViewingUploadQueries.item(conflict.key).executeAsOneOrNull() == null) { "Another upload is already queued for this entry." }
        require((target != null) != (separateMovieId != null))
        val linked = identities.remoteIdentity(conflict.localMovieId).executeAsOneOrNull()?.let(::stableKey)
        require(linked == conflict.currentRemoteId?.let(::stableKey))
        require((source == null && linked == null) ||
            (source != null && linked != null && stableKey(source.id) == linked))
        source?.let { validateMovie(it) }
        target?.let {
            validateMovie(it)
            require(source != null && stableKey(source.id) != stableKey(it.id))
            require(identities.localIdentity(stableKey(it.id)).executeAsOneOrNull().let { local -> local == null || local == conflict.localMovieId })
        }
        separateMovieId?.let {
            val id = stableKey(it)
            require(id != linked && identities.localIdentity(id).executeAsOneOrNull() == null &&
                identities.localMovie(id).executeAsOneOrNull() == null)
        }
        require(identities.localMovie(conflict.localMovieId).executeAsOneOrNull() != null)
        val (operationId, payload) = original(conflict)
        require(operationId == conflict.addition.operationId)
        decisions.save(conflict.key, operationId, payload, conflict.localMovieId, localSnapshot(conflict),
            source?.let { json.encodeToString(it) }, target?.let { json.encodeToString(it) }, separateMovieId?.let(::stableKey))
    }

    fun isCurrent(key: String): Boolean {
        val row = decisions.item(key).executeAsOneOrNull() ?: return false
        val current = currentConflict(key) ?: return false
        if (current.localMovieId != row.localMovieId) return false
        val (operation, payload) = original(current)
        val source = row.sourceMovie?.let { json.decodeFromString<WatchlistMovie>(it) }
        val target = row.targetMovie?.let { json.decodeFromString<WatchlistMovie>(it) }
        val linked = identities.remoteIdentity(row.localMovieId).executeAsOneOrNull()?.let(::stableKey)
        return operation == row.originalOperationId && payload == row.originalRequest &&
            identities.localMovie(row.localMovieId).executeAsOneOrNull() != null &&
            runCatching { localSnapshot(current) == row.localSnapshot }.getOrDefault(false) &&
            linked == source?.id?.let(::stableKey) &&
            (target == null || identities.localIdentity(stableKey(target.id)).executeAsOneOrNull().let { it == null || it == row.localMovieId }) &&
            (row.separateMovieId == null || identities.localIdentity(row.separateMovieId).executeAsOneOrNull() == null &&
                identities.localMovie(row.separateMovieId).executeAsOneOrNull() == null)
    }

    fun newMovieId(): String = decisions.newMovieId().executeAsOne()

    fun prepare(key: String) = db.transaction {
        val row = decisions.item(key).executeAsOne()
        require(row.frozenRequest == null && isCurrent(key)) { "The entry changed; review the film choice again." }
        val conflict = requireNotNull(currentConflict(key))
        val local = json.decodeFromString<LocalFilmState>(row.localSnapshot)
        val log = requireNotNull(local.log) { "A viewing or rating is required." }
        val entry = IdentityViewingEntry(log.id, log.watchedDate, log.loggedDate, log.ratedDate, log.rating,
            log.review, log.createdAt, log.rewatch, log.source)
        val source = row.sourceMovie?.let { json.decodeFromString<WatchlistMovie>(it) }
        val target = row.targetMovie?.let { json.decodeFromString<WatchlistMovie>(it) }
        val addition = conflict.addition
        val kind = if (key.startsWith("rating:")) "rating" else "viewing"
        val request = if (target != null) FrozenFilmIdentityUpload(relinked = RelinkedViewingRequest(
            row.operationId, requireNotNull(source).id, source.version, target.id, target.version,
            addition.title, addition.year, kind, entry))
        else FrozenFilmIdentityUpload(separate = SeparateFilmViewingRequest(row.operationId, source?.id, source?.version,
            requireNotNull(row.separateMovieId), addition.title, addition.year, addition.tmdbId, addition.imdbId,
            addition.letterboxdUri, kind, entry))
        decisions.freeze(json.encodeToString(request), key)
    }

    fun next(): Pair<String, FrozenFilmIdentityUpload>? = next(false)

    fun nextUnlinked(): Pair<String, FrozenFilmIdentityUpload>? = next(true)

    private fun next(unlinkedOnly: Boolean): Pair<String, FrozenFilmIdentityUpload>? = db.transactionWithResult {
        while (true) {
            val key = (if (unlinkedOnly) decisions.nextUnlinked() else decisions.nextPending()).executeAsOneOrNull() ?: return@transactionWithResult null
            val row = decisions.item(key).executeAsOne()
            if (row.attempted == 0L && !isCurrent(row.recordKey)) {
                decisions.block("The entry changed before upload; review the film choice again.", row.recordKey)
                continue
            }
            val request = json.decodeFromString<FrozenFilmIdentityUpload>(requireNotNull(row.frozenRequest))
            require((request.relinked != null) != (request.separate != null))
            decisions.markAttempted(row.recordKey)
            return@transactionWithResult row.recordKey to request
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    fun acknowledgeUnlinked(key: String, request: FrozenFilmIdentityUpload, reply: IdentityViewingReply) = db.transaction {
        val row = decisions.item(key).executeAsOne()
        require(row.sourceMovie == null && row.attempted == 1L && row.issue == null &&
            json.decodeFromString<FrozenFilmIdentityUpload>(requireNotNull(row.frozenRequest)) == request)
        val sent = requireNotNull(request.separate)
        require(sent.sourceMovieId == null && sent.sourceVersion == null && sent.operationId == row.operationId)
        require(reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status != "applied") {
            reply.sourceMovie?.let { require(stableKey(it.ownerId) == stableKey(store.ownerId)) }
            reply.targetMovie?.let { require(stableKey(it.ownerId) == stableKey(store.ownerId)) }
            decisions.conflict("The account film or viewing changed; search again before choosing.", key)
            return@transaction
        }
        require(reply.sourceMovie == null)
        val movie = requireNotNull(reply.targetMovie)
        val log = requireNotNull(reply.log)
        val entry = sent.entry
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(movie.id) == stableKey(sent.newMovieId) &&
            movie.version > 0 && movie.deletedAt == null && movie.tmdbId == sent.tmdbId &&
            movie.imdbId == sent.imdbId && movie.letterboxdUri == sent.letterboxdUri &&
            stableKey(log.ownerId) == stableKey(store.ownerId) && stableKey(log.movieId) == stableKey(movie.id) &&
            stableKey(log.id) == stableKey(entry.logId) && log.version > 0 && log.deletedAt == null &&
            log.watchedDate == entry.watchedDate && log.loggedDate == entry.loggedDate && log.ratedDate == entry.ratedDate &&
            log.rating == entry.rating && log.review == entry.review && log.rewatch == entry.rewatch && log.source == entry.source &&
            sameViewingTimestamp(log.createdAt, entry.createdAt))
        val local = row.localMovieId
        val originalMatches = if (key.startsWith("rating:")) {
            val original = db.ratingOnlySyncQueries.record(stableKey(entry.logId)).executeAsOneOrNull()
            original != null && original.state == "blocked" && original.operationId == row.originalOperationId && original.payload == row.originalRequest
        } else {
            val original = db.viewingSyncQueries.record(key).executeAsOneOrNull()
            original != null && original.state == "blocked" && original.operationId == row.originalOperationId && original.payload == row.originalRequest
        }
        val localMovie = identities.localMovie(local).executeAsOneOrNull()
        val remote = stableKey(movie.id)
        val linked = identities.remoteIdentity(local).executeAsOneOrNull()?.let(::stableKey)
        val existing = identities.localIdentity(remote).executeAsOneOrNull()
        val localLog = db.viewingSyncQueries.log(stableKey(entry.logId)).executeAsOneOrNull()
        val dirty = db.viewingMutationQueries.dirtyOne(stableKey(entry.logId)).executeAsOneOrNull()
        val priorBaseline = db.viewingRemoteBaselineQueries.get(stableKey(entry.logId)).executeAsOneOrNull()
        val safeBaseline = priorBaseline == null || json.decodeFromString<RemoteViewing>(priorBaseline.snapshot).let { previous ->
            stableKey(previous.id) == stableKey(log.id) && stableKey(previous.ownerId) == stableKey(log.ownerId) &&
                stableKey(previous.movieId) == stableKey(log.movieId) &&
                (priorBaseline.version < log.version || priorBaseline.version == log.version && previous == log)
        }
        val safe = safeBaseline && originalMatches && localMovie != null && (linked == null || linked == remote) &&
            (existing == null || existing == local) && db.canReceiveIdentity(movie, local) &&
            (localLog?.movieId == localMovie.id || localLog == null && dirty?.deleted == 1L && dirty.movieStableId == local)
        if (!safe) {
            decisions.block("The upload reached the account, but the local film changed. Further review is required.", key)
            return@transaction
        }
        identities.linkIdentity(remote, local)
        require(identities.localIdentity(remote).executeAsOneOrNull() == local)
        store.saveBaseline(log)
        store.acknowledgeMatchingEdit(local, log)
        if (key.startsWith("rating:")) db.ratingOnlySyncQueries.finish("sent", null, stableKey(log.id))
        else db.viewingSyncQueries.finish("sent", null, key)
        val heldKey = "log:${stableKey(log.id)}"
        val held = db.viewingResolutionQueries.heldOne(heldKey).executeAsOneOrNull()
        if (held != null && json.decodeFromString<ViewingChange>(held.payload) == ViewingChange(reply.revision, movie, log)) {
            db.viewingResolutionQueries.clearHeld(heldKey)
        }
        store.personalSeed.considerNew(stableKey(log.id))
        decisions.remove(key)
    }

    fun remove(key: String) = db.transaction {
        val row = decisions.item(key).executeAsOneOrNull() ?: return@transaction
        require(row.attempted == 0L) { "This upload may have reached the server and must be reconciled before removing the choice." }
        decisions.remove(key)
    }

    private fun validateMovie(movie: WatchlistMovie) {
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && movie.version > 0 && movie.deletedAt == null)
    }
}
