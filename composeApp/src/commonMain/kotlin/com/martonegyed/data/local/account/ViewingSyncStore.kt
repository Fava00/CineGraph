package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.remote.account.*
import com.martonegyed.domain.model.MovieLogRules
import kotlinx.serialization.json.Json

internal data class ViewingQueueCounts(
    val additions: Long,
    val ratings: Long,
    val edits: Long,
    val decisions: Long,
    val awaitingBaseline: Long,
    val blocked: Long
) {
    val pending get() = additions + ratings + edits + decisions + awaitingBaseline
}

class ViewingSyncStore(internal val db: CineGraphDatabase, internal val ownerId: String) {
    val resolution by lazy { ViewingReviewStore(this) }
    val mutations by lazy { ViewingMutationReceiver(this) }
    val uploads by lazy { ViewingMutationUpload(this) }
    val deletedResolution by lazy { ViewingDeletedResolutionStore(this) }
    val personalSeed by lazy { ViewingPersonalSeed(this) }
    val ratings by lazy { RatingOnlySyncStore(this) }
    val selectedUploads by lazy { SelectedViewingUploadStore(this) }
    internal val backupReconciliation by lazy { BackupViewingReconciliation(db) }
    private val q get() = db.viewingSyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val outbox = WatchlistOutbox(db)
    val control get() = q.control().executeAsOne()
    internal fun queueCounts(includeBlocked: Boolean = true) = ViewingQueueCounts(
        additions = q.pendingCount().executeAsOne(),
        ratings = db.ratingOnlySyncQueries.pendingCount().executeAsOne(),
        edits = db.viewingMutationPendingQueries.countDirty().executeAsOne(),
        decisions = db.viewingResolutionQueries.countQueued().executeAsOne() + db.viewingDeletedResolutionQueries.countQueued().executeAsOne() +
            db.viewingFilmRestoreQueries.countQueued().executeAsOne() + db.selectedViewingUploadQueries.pendingCount().executeAsOne(),
        awaitingBaseline = db.backupMergeQueries.pendingViewingCount().executeAsOne(),
        blocked = if (includeBlocked) blocked else 0
    )
    val pending get() = queueCounts(includeBlocked = false).pending
    val blocked get() = q.blockedCount().executeAsOne() + db.viewingMutationPendingQueries.countBlocked().executeAsOne() + db.ratingOnlySyncQueries.countBlocked().executeAsOne() +
        db.backupMergeQueries.deferredViewingCount().executeAsOne() + db.viewingMutationPendingQueries.countWithoutBaseline().executeAsOne()
    fun issues(): List<String> = q.reviews().executeAsList().mapNotNull { it.issue } +
        db.viewingMutationPendingQueries.blocked().executeAsList().mapNotNull { it.issue } +
        db.ratingOnlySyncQueries.blocked().executeAsList().mapNotNull { it.issue }
    internal fun saveBaseline(log: RemoteViewing) {
        require(stableKey(log.ownerId) == stableKey(ownerId) && log.version > 0)
        db.viewingRemoteBaselineQueries.save(stableKey(log.id), log.version, json.encodeToString(log))
    }
    fun pause(value: Boolean) = q.pause(if (value) 1 else 0)
    fun enable() = db.transaction {
        check(db.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L)
        if (control.enabled == 0L) {
            q.seedMovies()
            q.seedLogs()
            q.enable()
        }
    }

    fun next(): Pair<String, ViewingAddition>? = db.transactionWithResult {
        while (true) {
            val row = q.next().executeAsOneOrNull() ?: return@transactionWithResult null
            val remoteId = identities.remoteIdentity(row.movieStableId).executeAsOneOrNull() ?: row.movieStableId
            if (db.hasStaleIdentityApproval(remoteId, row.movieStableId)) {
                q.finish("blocked", "Film identifiers changed; review the film before syncing.", row.recordKey)
                continue
            }
            if (row.logStableId != null && db.viewingResolutionQueries.isRetired(row.logStableId).executeAsOne() > 0) {
                q.finish("sent", null, row.recordKey)
                continue
            }
            row.payload?.let { return@transactionWithResult row.recordKey to json.decodeFromString<ViewingAddition>(it) }
            val movie = identities.localMovie(row.movieStableId).executeAsOneOrNull()
            val log = row.logStableId?.let { q.log(it).executeAsOneOrNull() }
            val isWatched = movie?.let { db.movieEntityQueries.getMovieById(it.id).executeAsOneOrNull()?.isWatched == 1L } == true
            if (movie == null || (row.logStableId != null && log == null) || (row.logStableId == null && !isWatched)) {
                q.finish("skipped", null, row.recordKey)
                continue
            }
            if (log != null && log.watchedDate == null && log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")) {
                q.finish("skipped", null, row.recordKey)
                continue
            }
            val omitIdentifiers = db.hasApprovedIdentityConflict(remoteId, row.movieStableId)
            val payload = ViewingAddition(row.operationId, remoteId,
                movie.name, movie.year.toInt(), if (omitIdentifiers) null else movie.tmdbId?.toLongOrNull()?.takeIf { it > 0 },
                if (omitIdentifiers) null else movie.imdbId, if (omitIdentifiers) null else movie.letterboxdUri,
                log?.stableId, log?.watchedDate, log?.loggedDate, log?.isRewatch == 1L, log?.sourceType ?: "WATCHED")
            q.freeze(json.encodeToString(payload), row.recordKey)
            return@transactionWithResult row.recordKey to payload
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private fun validate(movie: WatchlistMovie, log: RemoteViewing?) {
        require(stableKey(movie.ownerId) == stableKey(ownerId))
        stableKey(movie.id)
        require(movie.version > 0 && movie.title.isNotBlank() && movie.deletedAt == null)
        log?.let {
            require(stableKey(it.ownerId) == stableKey(ownerId) && stableKey(it.movieId) == stableKey(movie.id) && it.deletedAt == null)
            stableKey(it.id)
            require(it.version > 0)
            MovieLogRules.dateOrNull(it.watchedDate)
            MovieLogRules.dateOrNull(it.loggedDate)
            MovieLogRules.dateOrNull(it.ratedDate)
            require(it.rating == null || (it.rating in 0.5..5.0 && it.rating * 2 % 1 == 0.0))
            require(it.source.isNotBlank())
        }
    }

    private fun link(movie: WatchlistMovie, local: String) {
        val remote = stableKey(movie.id)
        val linkedLocal = identities.localIdentity(remote).executeAsOneOrNull()
        val linkedRemote = identities.remoteIdentity(local).executeAsOneOrNull()
        require(linkedLocal == null || linkedLocal == local)
        require(linkedRemote == null || stableKey(linkedRemote) == remote)
        identities.linkIdentity(remote, local)
    }

    fun acknowledge(key: String, addition: ViewingAddition, reply: ViewingReply) = db.transaction {
        require(reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status != "applied") {
            q.finish("blocked", "${addition.title}: the server found an existing or conflicting record. Held for review; existing data preserved.", key)
            if (reply.movie != null && reply.log != null && reply.log.deletedAt == null) {
                q.review(key, json.encodeToString(ViewingChange(reply.revision, reply.movie, reply.log)), "${addition.title}: local and shared viewing differ")
            }
            return@transaction
        }
        val movie = requireNotNull(reply.movie)
        validate(movie, reply.log)
        require(addition.logId?.let(::stableKey) == reply.log?.id?.let(::stableKey))
        if (addition.logId != null) {
            require(reply.log?.watchedDate == addition.watchedDate && reply.log?.loggedDate == addition.loggedDate &&
                reply.log?.source == addition.source && reply.log?.rewatch == addition.rewatch)
        }
        val row = q.record(key).executeAsOne()
        require(row.operationId == addition.operationId && row.payload == json.encodeToString(addition))
        val local = row.movieStableId
        if (identities.localMovie(local).executeAsOneOrNull() != null && !db.canReceiveIdentity(movie, local)) {
            q.finish("blocked", "${movie.title}: film identifiers changed; review the shared result.", key)
            q.review(key, json.encodeToString(ViewingChange(reply.revision, movie, reply.log)), "${movie.title}: film identifiers changed while syncing")
            db.viewingResolutionQueries.autoAttempt(key)
            return@transaction
        }
        if (identities.localMovie(local).executeAsOneOrNull() != null) link(movie, local)
        reply.log?.let(::saveBaseline)
        q.finish("sent", null, key)
        reply.log?.let { personalSeed.considerNew(stableKey(it.id)) }
    }

    fun apply(page: ViewingPage) = db.transaction {
        var revision = control.revision
        page.changes.forEach { change ->
            require(change.revision > revision)
            validate(change.movie, change.log)
            receive(change)
            revision = change.revision
        }
        require(page.nextRevision == revision)
        q.cursor(revision)
    }

    internal fun receive(change: ViewingChange) {
        if (change.mutation != null) { mutations.receive(change); return }
        if (change.resolution != null) { resolution.receive(change); return }
        val movie = change.movie
        val remote = stableKey(movie.id)
        val logId = change.log?.id?.let(::stableKey)
        val ratingOnly = change.log?.let { it.watchedDate == null && it.source.uppercase() in setOf("RATINGS", "MANUAL_RATING") } == true
        val key = logId?.let { "log:$it" } ?: "movie:$remote"
        if (logId != null && db.viewingResolutionQueries.isRetired(logId).executeAsOne() > 0) return
        fun hold(reason: String) { q.review(key, json.encodeToString(change), "${movie.title}: $reason") }
        val candidates = identities.identityCandidates(movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri).executeAsList()
        val local = identities.localIdentity(remote).executeAsOneOrNull()
            ?: identities.localMovie(remote).executeAsOneOrNull()?.stableId
            ?: candidates.singleOrNull()?.stableId ?: remote
        val approved = db.hasApprovedIdentity(movie, local)
        if (!approved && candidates.any { it.stableId != local }) { hold("film identifiers need review"); return }
        if (q.removed("movie:$local").executeAsOne() > 0 || q.removed(key).executeAsOne() > 0) {
            hold("deleted or unwatched on this device; download held for review"); return
        }
        val existing = identities.localMovie(local).executeAsOneOrNull()
        if (existing != null && !db.canReceiveIdentity(movie, local)) {
            hold("film identifiers disagree"); return
        }
        val linked = identities.remoteIdentity(local).executeAsOneOrNull()
        if (linked != null && stableKey(linked) != remote) { hold("film is linked to another server identity"); return }
        val previous = logId?.let { q.log(it).executeAsOneOrNull() }
        if (previous != null) {
            if (existing == null || previous.movieId != existing.id) { hold("viewing belongs to another local film"); return }
            if (ratingOnly && change.log != null && (previous.watchedDate != null || previous.sourceType != change.log.source ||
                previous.loggedDate != change.log.loggedDate || previous.ratedDate != change.log.ratedDate || previous.rating != change.log.rating ||
                previous.review != change.log.review)) {
                hold("rating details differ and need review")
                db.viewingResolutionQueries.autoAttempt(key)
                return
            }
            link(movie, local)
            outbox.applyingRemote { db.receiveMissingIdentity(movie, local) }
            change.log?.let(::saveBaseline)
            if (ratingOnly) db.ratingOnlySyncQueries.markReceived(requireNotNull(logId), local)
            change.log?.let { personalSeed.considerNew(stableKey(it.id)) }
            return
        }
        if (change.log != null && existing != null) {
            val sameDay = if (ratingOnly) db.ratingOnlySyncQueries.otherRatings(existing.id, requireNotNull(logId)).executeAsOne() > 0
                else q.sameDay(existing.id, change.log.watchedDate).executeAsOne() > 0
            if (sameDay) {
                hold(if (ratingOnly) "another rating-only entry needs review; no duplicate was added" else "a viewing already exists with this date or an unknown date; no duplicate was added")
                if (ratingOnly) db.viewingResolutionQueries.autoAttempt(key)
                return
            }
        }
        outbox.applyingRemote {
            if (existing == null) identities.createMovie(local, movie.title, movie.year?.toLong() ?: 0, movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri)
            val id = identities.localMovie(local).executeAsOne().id
            link(movie, local)
            db.receiveMissingIdentity(movie, local)
            if (!ratingOnly) q.markWatched(id)
            change.log?.let {
                q.insertRemoteViewing(requireNotNull(logId), id, it.watchedDate, it.loggedDate, if (it.rewatch) 1 else 0, it.source)
                db.viewingMutationQueries.applyRemoteUpdate(it.watchedDate, it.loggedDate, it.ratedDate, it.rating, it.review, it.createdAt,
                    if (it.rewatch) 1 else 0, it.source, logId)
                if (ratingOnly) {
                    db.ratingOnlySyncQueries.markReceived(logId, local)
                }
            }
            change.log?.let(::saveBaseline)
        }
    }
}
