package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.remote.account.*
import com.martonegyed.domain.model.MovieLogRules
import kotlinx.serialization.json.Json

internal const val VIEWING_DATE_COLLISION = "a viewing already exists with this date or an unknown date; no duplicate was added"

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

internal class ViewingFilmMergeHeld(val operationId: String, val revision: Long) :
    IllegalStateException("A film merge needs to be reconciled before viewing sync can continue.")

class ViewingSyncStore(internal val db: CineGraphDatabase, internal val ownerId: String) {
    val resolution by lazy { ViewingReviewStore(this) }
    val mutations by lazy { ViewingMutationReceiver(this) }
    val uploads by lazy { ViewingMutationUpload(this) }
    val deletedResolution by lazy { ViewingDeletedResolutionStore(this) }
    val personalSeed by lazy { ViewingPersonalSeed(this) }
    val ratings by lazy { RatingOnlySyncStore(this) }
    val selectedUploads by lazy { SelectedViewingUploadStore(this) }
    val selectedRatings by lazy { SelectedRatingUploadStore(this) }
    val filmIdentityDecisions by lazy { FilmIdentityDecisionStore(this) }
    internal val filmMergeInbox by lazy { AccountFilmMergeInbox(db, ownerId) }
    val filmMergeRequests by lazy { AccountFilmMergeRequestStore(this) }
    val viewingPairChoices by lazy { ViewingPairChoiceStore(this) }
    fun filmIdentifiers(localMovieId: String): FilmIdentifiers? = identities.localMovie(localMovieId).executeAsOneOrNull()?.let {
        FilmIdentifiers(it.tmdbId?.let { id -> id.toLongOrNull() ?: -1L }, it.imdbId, it.letterboxdUri)
    }
    fun hasOtherMergePendingWork(shown: OutgoingViewingConflict): Boolean = db.transactionWithResult {
        val current = if (shown.key.startsWith("rating:")) selectedRatings.conflict(shown.key) else resolution.outgoingConflict(shown.key)
        require(current == shown) { "The upload changed; reopen review." }
        db.accountFilmMergePendingQueries.otherWork(shown.key).executeAsOne() != 0L
    }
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
            db.viewingFilmRestoreQueries.countQueued().executeAsOne() + db.selectedViewingUploadQueries.pendingCount().executeAsOne() +
            db.filmIdentityDecisionQueries.pendingCount().executeAsOne() + db.viewingPairChoiceQueries.countPending().executeAsOne() +
            db.accountFilmMergeRequestQueries.countPending().executeAsOne(),
        awaitingBaseline = db.backupMergeQueries.pendingViewingCount().executeAsOne(),
        blocked = if (includeBlocked) blocked else 0
    )
    val pending get() = queueCounts(includeBlocked = false).pending
    val blocked get() = q.blockedCount().executeAsOne() + db.viewingMutationPendingQueries.countBlocked().executeAsOne() + db.ratingOnlySyncQueries.countBlocked().executeAsOne() +
        db.backupMergeQueries.deferredViewingCount().executeAsOne() + db.viewingMutationPendingQueries.countWithoutBaseline().executeAsOne() +
        db.viewingPairChoiceQueries.countBlocked().executeAsOne()
    fun issues(): List<String> = q.reviews().executeAsList().mapNotNull { it.issue } +
        db.viewingMutationPendingQueries.blocked().executeAsList().map { it.issue } +
        db.ratingOnlySyncQueries.blocked().executeAsList().mapNotNull { it.issue } +
        db.viewingPairChoiceQueries.blocked().executeAsList().map { it.issue }
    internal fun saveBaseline(log: RemoteViewing) {
        require(stableKey(log.ownerId) == stableKey(ownerId) && log.version > 0)
        db.viewingRemoteBaselineQueries.save(stableKey(log.id), log.version, json.encodeToString(log))
    }

    internal fun possibleViewingMatches(movieId: Long, incoming: RemoteViewing): List<MovieLogEntity> =
        db.viewingResolutionQueries.logsForDate(movieId, incoming.watchedDate).executeAsList().filter { local ->
            stableKey(local.stableId) != stableKey(incoming.id) &&
                (incoming.watchedDate != null || !independentUndatedViewing(local, incoming))
        }

    private fun independentUndatedViewing(local: MovieLogEntity, incoming: RemoteViewing): Boolean {
        if (local.sourceType.equals("WATCHED", true) && local.rating == null && local.review.isNullOrBlank() ||
            incoming.source.equals("WATCHED", true) && incoming.rating == null && incoming.review.isNullOrBlank()) return false
        if (local.sourceType.equals("MANUAL", true) && incoming.source.equals("MANUAL", true) &&
            distinctViewingTimestamps(local.createdAt, incoming.createdAt)) return true
        val baseline = db.viewingRemoteBaselineQueries.get(local.stableId).executeAsOneOrNull() ?: return false
        val shared = json.decodeFromString<RemoteViewing>(baseline.snapshot)
        return shared.deletedAt == null && stableKey(shared.id) == stableKey(local.stableId) &&
            stableKey(shared.ownerId) == stableKey(ownerId) && stableKey(shared.movieId) == stableKey(incoming.movieId)
    }

    internal fun hasViewingCollision(movieId: Long, incoming: RemoteViewing): Boolean =
        if (incoming.watchedDate != null) q.sameDay(movieId, incoming.watchedDate).executeAsOne() > 0
        else possibleViewingMatches(movieId, incoming).isNotEmpty()
    fun pause(value: Boolean) = q.pause(if (value) 1 else 0)
    fun enable() = db.transaction {
        check(db.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L)
        if (control.enabled == 0L) {
            q.seedMovies()
            q.seedLogs()
            q.enable()
        }
    }

    internal fun nextFrozenAddition(): Pair<String, ViewingAddition>? =
        q.nextFrozenAddition().executeAsOneOrNull()?.let { it.recordKey to json.decodeFromString(requireNotNull(it.payload)) }

    fun next(completeViewing: Boolean = false): Pair<String, ViewingAddition>? = db.transactionWithResult {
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
            val omitIdentifiers = db.hasApprovedIdentityConflict(remoteId, row.movieStableId) ||
                filmMergeInbox.mayUploadToSurvivingFilm(remoteId, row.movieStableId)
            val payload = ViewingAddition(row.operationId, remoteId,
                movie.name, movie.year.toInt(), if (omitIdentifiers) null else movie.tmdbId?.toLongOrNull()?.takeIf { it > 0 },
                if (omitIdentifiers) null else movie.imdbId, if (omitIdentifiers) null else movie.letterboxdUri,
                log?.stableId, log?.watchedDate, log?.loggedDate, log?.isRewatch == 1L, log?.sourceType ?: "WATCHED",
                if (completeViewing && log != null) InitialViewingDetails(log.rating, log.ratedDate, log.review, log.createdAt) else null)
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
            val retired = reply.movie
            if (retired != null && reply.log == null && addition.logId != null &&
                stableKey(addition.movieId) == stableKey(retired.id) && AccountFilmMergeInbox(db, ownerId).isRetiredFilm(retired)) {
                val row = q.record(key).executeAsOne()
                require(row.operationId == addition.operationId && row.payload == json.encodeToString(addition))
                q.rebaseFrozenAddition(key, addition.operationId)
                return@transaction
            }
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
                reply.log?.source == addition.source && reply.log.rewatch == addition.rewatch)
        }
        addition.details?.let { details ->
            val saved = requireNotNull(reply.log)
            require(saved.rating == details.rating && saved.ratedDate == details.ratedDate &&
                saved.review == details.review && sameViewingTimestamp(saved.createdAt, details.createdAt))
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
        if (addition.details != null && reply.log != null) acknowledgeMatchingEdit(local, reply.log)
        q.finish("sent", null, key)
        reply.log?.let { personalSeed.considerNew(stableKey(it.id)) }
    }

    internal fun acknowledgeMatchingEdit(local: String, saved: RemoteViewing) {
        val id = stableKey(saved.id)
        val mutations = db.viewingMutationQueries
        val dirty = mutations.dirtyOne(id).executeAsOneOrNull() ?: return
        if (dirty.deleted == 0L && dirty.movieStableId == local && dirty.watchedDate == saved.watchedDate &&
            dirty.loggedDate == saved.loggedDate && (dirty.isRewatch == 1L) == saved.rewatch && dirty.sourceType == saved.source &&
            dirty.rating == saved.rating && dirty.ratedDate == saved.ratedDate && dirty.review == saved.review &&
            sameViewingTimestamp(dirty.createdAt, saved.createdAt)) mutations.acknowledge(id, dirty.sequence)
    }

    fun apply(page: ViewingPage) = apply(page, emptyList())

    internal fun apply(page: ViewingPage, laterDecisions: List<ViewingChange>) {
        val inbox = AccountFilmMergeInbox(db, ownerId)
        val mergeIndex = page.changes.indexOfFirst { it.filmMerge != null && !inbox.isApplied(it.filmMerge) }
        val pairIndex = page.changes.indexOfFirst { it.resolution?.pairChoice == true && db.viewingResolutionQueries.wasApplied(it.revision).executeAsOne() == 0L }
        if (pairIndex >= 0 && (mergeIndex !in 0..pairIndex)) {
            var previous = control.revision
            page.changes.forEach { require(it.revision > previous); previous = it.revision }
            require(page.nextRevision == previous)
            val prefix = page.changes.take(pairIndex)
            val before = prefix.lastOrNull()?.revision ?: control.revision
            if (prefix.isNotEmpty()) apply(page.copy(changes = prefix, nextRevision = before), laterDecisions)
            if (control.revision != before) return
            val change = page.changes[pairIndex]
            val applied = db.transactionWithResult {
                require(control.revision == before)
                resolution.receive(change)
                val accepted = db.viewingResolutionQueries.wasApplied(change.revision).executeAsOne() > 0L
                if (accepted) q.cursor(change.revision)
                accepted
            }
            if (applied) apply(page.copy(changes = page.changes.drop(pairIndex + 1)), laterDecisions)
            return
        }
        if (mergeIndex >= 0) {
            var previousRevision = control.revision
            page.changes.forEach { require(it.revision > previousRevision); previousRevision = it.revision }
            require(page.nextRevision == previousRevision)
            val change = page.changes[mergeIndex]
            val event = requireNotNull(change.filmMerge)
            require(change.revision > control.revision && change.movie == event.targetAfter &&
                change.log == null && change.resolution == null && change.mutation == null)
            validateAccountFilmMergeEvent(event, ownerId)
            val prefix = page.changes.take(mergeIndex)
            require(prefix.isEmpty() || change.revision > prefix.last().revision)
            if (prefix.isNotEmpty()) apply(ViewingPage(prefix, prefix.last().revision))
            inbox.stage(event, viewing = true)
            val operation = stableKey(requireNotNull(event.operationId))
            val evidence = (page.changes.drop(mergeIndex + 1) + laterDecisions).filter {
                it.revision > change.revision && it.resolution?.pairChoice == true
            }
            if (!inbox.reconcileUnchangedSource(operation, evidence)) {
                throw ViewingFilmMergeHeld(operation, change.revision)
            }
            apply(page.copy(changes = page.changes.drop(mergeIndex)), laterDecisions)
            return
        }
        db.transaction {
        var revision = control.revision
        page.changes.forEach { change ->
            require(change.revision > revision)
            if (change.filmMerge != null) {
                require(change.movie == change.filmMerge.targetAfter && change.log == null && change.resolution == null && change.mutation == null && inbox.isApplied(change.filmMerge))
                revision = change.revision
                return@forEach
            }
            validate(change.movie, change.log)
            receive(change)
            revision = change.revision
        }
        require(page.nextRevision == revision)
        q.cursor(revision)
        }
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
            if (change.log != null && logId != null) {
                val deletion = db.viewingMutationQueries.dirtyOne(logId).executeAsOneOrNull()
                val acknowledged = q.record(key).executeAsOneOrNull()?.state == "sent" ||
                    db.ratingOnlySyncQueries.record(logId).executeAsOneOrNull()?.state == "sent"
                if (deletion?.deleted == 1L && deletion.movieStableId == local && acknowledged) {
                    val baseline = db.viewingRemoteBaselineQueries.get(logId).executeAsOneOrNull()
                    if (baseline != null && json.decodeFromString<RemoteViewing>(baseline.snapshot) == change.log) return
                }
            }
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
            if (ratingOnly && (previous.watchedDate != null || previous.sourceType != change.log.source ||
                        previous.loggedDate != change.log.loggedDate || previous.ratedDate != change.log.ratedDate || previous.rating != change.log.rating ||
                        previous.review != change.log.review)
            ) {
                hold("rating details differ and need review")
                db.viewingResolutionQueries.autoAttempt(key)
                return
            }
            link(movie, local)
            outbox.applyingRemote { db.receiveMissingIdentity(movie, local) }
            change.log.let(::saveBaseline)
            if (ratingOnly) db.ratingOnlySyncQueries.markReceived(logId, local)
            change.log.let { personalSeed.considerNew(stableKey(it.id)) }
            return
        }
        if (change.log != null && existing != null) {
            val sameDay = if (ratingOnly) db.viewingResolutionQueries.ratingOnlyLogs(existing.id).executeAsList()
                .any { it.stableId != logId && ratingMayMatch(it, change.log) }
                else hasViewingCollision(existing.id, change.log)
            if (sameDay) {
                hold(if (ratingOnly) "another rating-only entry needs review; no duplicate was added" else VIEWING_DATE_COLLISION)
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
