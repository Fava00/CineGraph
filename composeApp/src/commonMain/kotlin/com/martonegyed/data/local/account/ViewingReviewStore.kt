@file:Suppress("DestructuringDeclaration")

package com.martonegyed.data.local.account

import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.database.ViewingMutationDirty
import com.martonegyed.data.remote.account.*
import com.martonegyed.domain.model.MovieLogRules
import kotlinx.serialization.json.Json

internal fun ratingMayMatch(local: MovieLogEntity, incoming: RemoteViewing): Boolean =
    local.ratedDate == null || incoming.ratedDate == null || local.ratedDate == incoming.ratedDate

data class SharedPairReview(
    val revision: Long,
    val entries: List<RemoteViewing>,
    val account: List<RemoteViewing>,
    val pendingSequences: List<Long?>,
    val deletedLocally: Set<String>,
    val canKeepLocalChanges: Boolean,
    val canApply: Boolean
)

data class ViewingReviewItem(
    val key: String, val title: String, val reason: String,
    val local: RemoteViewing?, val incoming: RemoteViewing?, val queued: Boolean, val canResolve: Boolean,
    val localDeleted: Boolean = false, val candidates: List<RemoteViewing> = emptyList(),
    val deletedFilm: WatchlistMovie? = null, val canRestoreFilm: Boolean = false,
    val filmCandidates: List<ViewingFilmCandidate> = emptyList(), val filmForReview: WatchlistMovie? = null,
    val canApplyWatched: Boolean = false, val canInspectOutgoing: Boolean = false,
    val savedOutgoingFilm: WatchlistMovie? = null, val canQueueSelected: Boolean = false,
    val selectedUploadIssue: String? = null, val selectedUploadQueued: Boolean = false,
    val filmIdentityChoice: FilmIdentityChoice? = null, val filmIdentityChoiceCurrent: Boolean = false,
    val sharedPair: SharedPairReview? = null,
    val releaseYear: Int? = null, val posterPath: String? = null,
    val canCheckImportedRatingDeletion: Boolean = false,
    val unavailableMutation: Boolean = false
) {
    val canFindSharedVersion: Boolean
        get() = !canResolve && (key.startsWith("backup:log:") ||
                (key.startsWith("baseline:") || unavailableMutation) && (local != null || localDeleted))
    val canStopMissingDeletion: Boolean
        get() = localDeleted && local == null && (key.startsWith("baseline:") || unavailableMutation)
}

data class ViewingFilmCandidate(
    val id: String, val title: String, val year: Long,
    val tmdbId: String?, val imdbId: String?, val letterboxdUri: String?,
    val logCount: Int, val recentLogs: List<RemoteViewing>
)

data class OutgoingViewingConflict(
    val key: String, val addition: ViewingAddition, val localMovieId: String,
    val currentRemoteId: String?
)

data class HeldViewingRecovery(val key: String, val payload: String, val revision: Long, val before: RemoteViewing)

class ViewingReviewStore(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingResolutionQueries
    private val logs get() = db.viewingSyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val outbox = WatchlistOutbox(db)

    private fun localMovie(change: ViewingChange): String? =
        identities.localIdentity(stableKey(change.movie.id)).executeAsOneOrNull()
            ?: identities.localMovie(stableKey(change.movie.id)).executeAsOneOrNull()?.stableId
            ?: identities.identityCandidates(
                change.movie.tmdbId?.toString(),
                change.movie.imdbId,
                change.movie.letterboxdUri
            )
                .executeAsList().singleOrNull()?.stableId

    private fun snapshot(log: MovieLogEntity, remoteMovie: String) = RemoteViewing(
        log.stableId, store.ownerId, remoteMovie,
        log.watchedDate, log.loggedDate, log.isRewatch == 1L, log.sourceType,
        rating = log.rating, review = log.review, ratedDate = log.ratedDate, createdAt = log.createdAt
    )

    private fun item(
        key: String,
        reason: String,
        change: ViewingChange,
        candidateId: String? = null
    ): ViewingReviewItem {
        if (change.resolution?.pairChoice == true) {
            return ViewingReviewItem(
                key, change.movie.title, reason, null, null, queued = false, canResolve = false,
                sharedPair = sharedPairReview(change), releaseYear = change.movie.year
            )
        }
        val incoming = change.log ?: change.resolution?.logs?.firstOrNull() ?: change.mutation?.after
        val localKey = localMovie(change)
        val movie = localKey?.let { identities.localMovie(it).executeAsOneOrNull() }
        val record = logs.record(key).executeAsOneOrNull()
        val byId = (record?.logStableId ?: incoming?.id?.let(::stableKey))?.let { logs.log(it).executeAsOneOrNull() }
        val localDeleted = incoming != null && byId == null &&
                db.viewingMutationQueries.dirtyOne(stableKey(incoming.id)).executeAsOneOrNull()?.deleted == 1L
        val ratingOnly = incoming?.let {
            it.watchedDate == null && it.source.uppercase() in setOf(
                "RATINGS",
                "MANUAL_RATING"
            )
        } == true
        val candidates = if (movie == null || incoming == null) emptyList() else if (ratingOnly)
            q.ratingOnlyLogs(movie.id).executeAsList().filter { ratingMayMatch(it, incoming) }
        else store.possibleViewingMatches(movie.id, incoming)
        val selected = byId ?: if (change.mutation == null && !localDeleted) {
            if (candidateId == null) candidates.singleOrNull() else candidates.singleOrNull {
                stableKey(it.stableId) == stableKey(
                    candidateId
                )
            }
        } else null
        val safeMovie = movie != null && db.canReceiveIdentity(change.movie, movie.stableId) &&
                (identities.remoteIdentity(movie.stableId).executeAsOneOrNull()?.let(::stableKey)
                    ?: stableKey(change.movie.id)) == stableKey(change.movie.id)
        val remoteId = stableKey(change.movie.id)
        val linked = identities.localIdentity(remoteId).executeAsOneOrNull()
        val localFromLog = byId?.movieId?.let { db.accountSetupQueries.backupMovieStableId(it).executeAsOneOrNull() }
        val filmCandidates = if (safeMovie) emptyList() else
            (identities.identityCandidates(
                change.movie.tmdbId?.toString(),
                change.movie.imdbId,
                change.movie.letterboxdUri
            ).executeAsList() +
                    listOfNotNull(
                        localFromLog?.let { identities.localMovie(it).executeAsOneOrNull() },
                        linked?.let { identities.localMovie(it).executeAsOneOrNull() }))
                .distinctBy { it.stableId }.filter { local ->
                    (localFromLog == null || local.stableId == localFromLog) && (linked == null || linked == local.stableId) &&
                            identities.remoteIdentity(local.stableId).executeAsOneOrNull()?.let(::stableKey)
                                .let { it == null || it == remoteId }
                }.map { local ->
                    val localLogs = db.movieEntityQueries.getLogsForMovie(local.id).executeAsList()
                    ViewingFilmCandidate(
                        local.stableId, local.name, local.year, local.tmdbId, local.imdbId, local.letterboxdUri,
                        localLogs.size, localLogs.take(3).map { snapshot(it, change.movie.id) })
                }
        val canResolve =
            change.movie.deletedAt == null && (change.mutation == null || byId != null || localDeleted) && incoming != null &&
                    (incoming.deletedAt == null || (byId != null || localDeleted) && (change.mutation != null || change.log != null)) && safeMovie &&
                    (selected == null || (selected.watchedDate == null && selected.sourceType.uppercase() in setOf(
                        "RATINGS",
                        "MANUAL_RATING"
                    )) == ratingOnly) &&
                    (selected == null || selected.movieId == movie.id) && (byId != null || localDeleted || candidates.size <= 1 || candidateId != null && selected != null)
        return ViewingReviewItem(
            key,
            change.movie.title,
            reason,
            selected?.let { snapshot(it, change.movie.id) },
            incoming,
            q.queued(key).executeAsOneOrNull() != null || db.viewingDeletedResolutionQueries.item(key)
                .executeAsOneOrNull() != null ||
                    db.viewingFilmRestoreQueries.item(key).executeAsOneOrNull() != null,
            canResolve,
            localDeleted,
            if (safeMovie && byId == null && !localDeleted && change.mutation == null && candidates.size > 1)
                candidates.map { snapshot(it, change.movie.id) } else emptyList(),
            change.movie.takeIf { it.deletedAt != null },
            safeMovie && change.movie.deletedAt != null,
            filmCandidates,
            change.movie.takeIf { filmCandidates.isNotEmpty() },
            key.startsWith("movie:") && safeMovie && change.movie.deletedAt == null &&
                    change.log == null && change.resolution == null && change.mutation == null && logs.removed("movie:$localKey")
                .executeAsOne() == 0L,
            releaseYear = movie?.year?.toInt()?.takeIf { it > 0 } ?: change.movie.year,
            posterPath = movie?.posterPath)
    }

    fun items(): List<ViewingReviewItem> {
        val held = q.held().executeAsList().map { item(it.recordKey, it.issue, json.decodeFromString(it.payload)) }
        val keys = held.mapTo(mutableSetOf()) { it.key }
        return held + db.viewingPairChoiceQueries.blocked().executeAsList().map { row ->
            val source = runCatching { json.decodeFromString<RemoteViewing>(row.sourceSnapshot) }.getOrNull()
            val target = runCatching { json.decodeFromString<RemoteViewing>(row.targetSnapshot) }.getOrNull()
            ViewingReviewItem(
                "pair:${row.mergeOperationId}", "Viewing choice", row.issue, source, target,
                queued = false,
                canResolve = false
            )
        } + q.blockedRecords().executeAsList().filter { it.recordKey !in keys }.map {
            ViewingReviewItem(
                it.recordKey,
                it.payload?.let { p -> json.decodeFromString<ViewingAddition>(p).title } ?: "Viewing",
                it.issue ?: "Needs review",
                null,
                null,
                queued = false,
                canResolve = false,
                canInspectOutgoing = outgoingConflict(it.recordKey) != null,
                savedOutgoingFilm = savedOutgoingFilm(it.recordKey),
                canQueueSelected = store.selectedUploads.canQueue(it.recordKey),
                selectedUploadIssue = db.selectedViewingUploadQueries.item(it.recordKey).executeAsOneOrNull()?.issue,
                selectedUploadQueued = db.selectedViewingUploadQueries.item(it.recordKey)
                    .executeAsOneOrNull()?.issue == null &&
                        db.selectedViewingUploadQueries.item(it.recordKey).executeAsOneOrNull() != null,
                filmIdentityChoice = store.filmIdentityDecisions.get(it.recordKey),
                filmIdentityChoiceCurrent = store.filmIdentityDecisions.isCurrent(it.recordKey))
        } + db.viewingMutationPendingQueries.blocked().executeAsList().map {
            val dirty = db.viewingMutationQueries.dirtyOne(it.logStableId).executeAsOneOrNull()
            val movie = dirty?.movieStableId?.let { id -> identities.localMovie(id).executeAsOneOrNull() }
            val local = logs.log(it.logStableId).executeAsOneOrNull()?.let { log ->
                snapshot(
                    log,
                    movie?.stableId?.let { id -> identities.remoteIdentity(id).executeAsOneOrNull() ?: id }
                        ?: return@let null)
            }
            ViewingReviewItem(
                "mutation:${it.logStableId}", movie?.name ?: "Viewing", it.issue,
                local, null, false,
                canResolve = false,
                localDeleted = dirty?.deleted == 1L,
                releaseYear = movie?.year?.toInt(),
                posterPath = movie?.posterPath,
                unavailableMutation = it.issue == SHARED_VIEWING_UNAVAILABLE
            )
        } + db.ratingOnlySyncQueries.blocked().executeAsList().filter { "log:${it.logStableId}" !in keys }.map {
            val key = "rating:${it.logStableId}"
            val pending = db.selectedViewingUploadQueries.item(key).executeAsOneOrNull()
            ViewingReviewItem(
                key, identities.localMovie(it.movieStableId).executeAsOneOrNull()?.name ?: "Rating",
                it.issue ?: "Needs review", null, null,
                queued = false,
                canResolve = false,
                canInspectOutgoing = store.selectedRatings.conflict(key) != null,
                savedOutgoingFilm = store.selectedRatings.saved(key),
                canQueueSelected = store.selectedRatings.canQueue(key),
                selectedUploadIssue = pending?.issue,
                selectedUploadQueued = pending != null && pending.issue == null,
                filmIdentityChoice = store.filmIdentityDecisions.get(key),
                filmIdentityChoiceCurrent = store.filmIdentityDecisions.isCurrent(key)
            )
        } + listOf("watched", "log").flatMap { kind ->
            db.backupMergeQueries.deferredByKind(kind).executeAsList().filterNot { kind == "log" && "log:$it" in keys }
                .map { id ->
                    val movieId = if (kind == "watched") id else logs.log(id).executeAsOneOrNull()?.movieId?.let {
                        db.accountSetupQueries.backupMovieStableId(it).executeAsOneOrNull()
                    }
                    val title = movieId?.let { identities.localMovie(it).executeAsOneOrNull()?.name } ?: "Backup entry"
                    val local = if (kind == "log" && movieId != null) logs.log(id).executeAsOneOrNull()?.let {
                        snapshot(it, identities.remoteIdentity(movieId).executeAsOneOrNull() ?: movieId)
                    } else null
                    ViewingReviewItem(
                        "backup:$kind:$id", title,
                        "This restored change is saved locally and awaits sync reconciliation.", local, null,
                        queued = false,
                        canResolve = false
                    )
                }
        } + db.viewingMutationPendingQueries.withoutBaseline().executeAsList().map {
            val movie = identities.localMovie(it.movieStableId).executeAsOneOrNull()
            val local = logs.log(it.logStableId).executeAsOneOrNull()?.let { log ->
                snapshot(log, identities.remoteIdentity(it.movieStableId).executeAsOneOrNull() ?: it.movieStableId)
            }
            ViewingReviewItem(
                "baseline:${it.logStableId}", movie?.name ?: "Viewing",
                "The shared version could not be established; local changes are saved.", local, null, false,
                canResolve = false,
                localDeleted = it.deleted == 1L,
                releaseYear = movie?.year?.toInt(),
                posterPath = movie?.posterPath,
                canCheckImportedRatingDeletion = it.deleted == 1L && it.sourceType == "RATINGS" && local == null
            )
        }
    }

    private fun hasPendingReviewDecision(key: String) = q.queued(key).executeAsOneOrNull() != null ||
            db.viewingDeletedResolutionQueries.item(key).executeAsOneOrNull() != null ||
            db.viewingFilmRestoreQueries.item(key).executeAsOneOrNull() != null

    fun recoverableMissingViewings(): List<HeldViewingRecovery> = q.held().executeAsList().mapNotNull { held ->
        if (!held.issue.endsWith("this viewing changed on both devices; review before applying") ||
            !held.recordKey.startsWith("log:") || hasPendingReviewDecision(held.recordKey)
        ) return@mapNotNull null
        val change = json.decodeFromString<ViewingChange>(held.payload)
        val mutation = change.mutation ?: return@mapNotNull null
        val id = stableKey(mutation.after.id)
        if (held.recordKey != "log:$id" || mutation.after.deletedAt != null ||
            logs.log(id).executeAsOneOrNull() != null
        ) return@mapNotNull null
        HeldViewingRecovery(held.recordKey, held.payload, change.revision, mutation.before)
    }

    fun recoverMissingViewing(
        candidate: HeldViewingRecovery,
        lookup: ViewingLookup,
        verifiedAddition: Boolean
    ): Boolean = db.transactionWithResult {
        val held = q.heldOne(candidate.key).executeAsOneOrNull() ?: return@transactionWithResult false
        if (held.payload != candidate.payload || hasPendingReviewDecision(candidate.key)) return@transactionWithResult false
        val original = json.decodeFromString<ViewingChange>(candidate.payload)
        val previous = original.mutation?.after ?: return@transactionWithResult false
        val movie = lookup.movie
        val log = lookup.log
        val id = stableKey(previous.id)
        if (candidate.key != "log:$id" || stableKey(log.id) != id ||
            stableKey(movie.ownerId) != stableKey(store.ownerId) || stableKey(log.ownerId) != stableKey(store.ownerId) ||
            stableKey(original.movie.ownerId) != stableKey(store.ownerId) || stableKey(movie.id) != stableKey(original.movie.id) ||
            stableKey(log.movieId) != stableKey(movie.id) || movie.version <= 0 || movie.deletedAt != null ||
            log != previous || log.deletedAt != null || log.version <= 0 || logs.log(id).executeAsOneOrNull() != null
        ) return@transactionWithResult false
        MovieLogRules.dateOrNull(log.watchedDate)
        MovieLogRules.dateOrNull(log.loggedDate)
        MovieLogRules.dateOrNull(log.ratedDate)
        require(log.source.isNotBlank() && (log.rating == null || log.rating in 0.5..5.0 && log.rating * 2 % 1 == 0.0))
        val replacement = ViewingChange(original.revision, movie, log)
        val localKey = localMovie(replacement)
        val localFilm = localKey?.let { identities.localMovie(it).executeAsOneOrNull() }
        val linked = localKey?.let { identities.remoteIdentity(it).executeAsOneOrNull() }
        val reverse = identities.localIdentity(stableKey(movie.id)).executeAsOneOrNull()
        val ratingOnly = log.watchedDate == null && log.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")
        val collision = localFilm?.let {
            if (ratingOnly) q.ratingOnlyLogs(it.id).executeAsList()
                .any { local -> local.stableId != id && ratingMayMatch(local, log) }
            else store.hasViewingCollision(it.id, log)
        } ?: true
        val clean = verifiedAddition && localFilm != null && db.canReceiveIdentity(
            movie,
            localKey
        ) && (linked == null || stableKey(linked) == stableKey(movie.id)) && (reverse == null || reverse == localKey) && logs.removed(
            "movie:$localKey"
        ).executeAsOne() == 0L && logs.removed(candidate.key)
            .executeAsOne() == 0L && db.viewingMutationQueries.dirtyOne(id)
            .executeAsOneOrNull() == null && db.viewingMutationPendingQueries.pending(id)
            .executeAsOneOrNull() == null && db.viewingRemoteBaselineQueries.get(id)
            .executeAsOneOrNull() == null && db.backupMergeQueries.hasDeferred("log", id)
            .executeAsOne() == 0L && db.backupMergeQueries.hasDeferred("watched", localKey)
            .executeAsOne() == 0L && logs.record(candidate.key).executeAsOneOrNull()?.state !in setOf(
            "queued",
            "blocked"
        ) && db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state !in setOf(
            "queued",
            "blocked"
        ) && q.isRetired(id).executeAsOne() == 0L && !collision
        if (clean) {
            q.clearHeld(candidate.key)
            store.receive(replacement)
            check(q.heldOne(candidate.key).executeAsOneOrNull() == null && logs.log(id).executeAsOneOrNull() != null)
        } else {
            logs.review(
                candidate.key, json.encodeToString(replacement),
                "${movie.title}: a shared viewing was found; review it before adding it to this device"
            )
            q.autoAttempt(candidate.key)
        }
        true
    }

    fun stageLookup(shown: ViewingReviewItem, lookup: ViewingLookup) = db.transaction {
        require(shown.key.startsWith("baseline:") || shown.key.startsWith("backup:log:") || shown.key.startsWith("mutation:"))
        val current = items().singleOrNull { it.key == shown.key }
        require(current == shown && (current.local != null || current.localDeleted || shown.key.startsWith("backup:log:"))) { "This entry changed; reopen review." }
        val log = lookup.log
        val movie = lookup.movie
        val id = stableKey(log.id)
        val expectedId = when {
            shown.key.startsWith("baseline:") -> shown.key.removePrefix("baseline:")
            shown.key.startsWith("mutation:") -> shown.key.removePrefix("mutation:")
            else -> shown.key.removePrefix("backup:log:")
        }
        val dirty = db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()
        val localRemoteMovie = current.local?.movieId ?: dirty?.takeIf { it.deleted == 1L }?.movieStableId?.let {
            identities.remoteIdentity(it).executeAsOneOrNull() ?: it
        }
        val matchedMovie = localMovie(ViewingChange(store.control.revision, movie, log))
        val unlinkedLocal = localRemoteMovie?.let { identities.localMovie(stableKey(it)).executeAsOneOrNull() }
        val safeUnlinked =
            unlinkedLocal != null && identities.remoteIdentity(unlinkedLocal.stableId).executeAsOneOrNull() == null &&
                    identities.localIdentity(stableKey(movie.id)).executeAsOneOrNull() == null
        require(
            stableKey(expectedId) == id && (current.local?.id?.let(::stableKey) ?: id) == id &&
                    (localRemoteMovie != null && stableKey(localRemoteMovie) == stableKey(movie.id) || safeUnlinked || localRemoteMovie == null && matchedMovie != null && db.canReceiveIdentity(
                        movie,
                        matchedMovie
                    )) && stableKey(log.ownerId) == stableKey(store.ownerId) &&
                    stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(log.movieId) == stableKey(movie.id) &&
                    log.version > 0 && movie.version > 0
        )
        MovieLogRules.dateOrNull(log.watchedDate)
        MovieLogRules.dateOrNull(log.loggedDate)
        MovieLogRules.dateOrNull(log.ratedDate)
        require(log.source.isNotBlank() && (log.rating == null || log.rating in 0.5..5.0 && log.rating * 2 % 1 == 0.0))
        val key = "log:$id"
        require(q.heldOne(key).executeAsOneOrNull() == null) { "This viewing already has a pending review." }
        val change = ViewingChange(store.control.revision, movie, log)
        logs.review(key, json.encodeToString(change), "${movie.title}: compare this device with the shared viewing")
        if (shown.key.startsWith("mutation:")) {
            val pending = db.viewingMutationPendingQueries.pending(id).executeAsOne()
            require(pending.issue == SHARED_VIEWING_UNAVAILABLE)
            db.viewingMutationPendingQueries.finish(id)
        }
        q.autoAttempt(key)
    }

    fun linkFilm(shown: ViewingReviewItem, filmId: String) = db.transaction {
        val current = items().singleOrNull { it.key == shown.key }
        require(current == shown && !current.queued && current.filmCandidates.any { it.id == filmId }) { "This film changed; reopen review." }
        val held = q.heldOne(current.key).executeAsOne()
        val change = json.decodeFromString<ViewingChange>(held.payload)
        val remote = stableKey(change.movie.id)
        val local = stableKey(filmId)
        require(
            stableKey(change.movie.ownerId) == stableKey(store.ownerId) && identities.localIdentity(remote)
                .executeAsOneOrNull().let { it == null || it == local } &&
                    identities.localMovie(local).executeAsOneOrNull() != null &&
                    identities.remoteIdentity(local).executeAsOneOrNull()?.let(::stableKey)
                        .let { it == null || it == remote })
        val approvalRequired = db.requiresIdentityApproval(change.movie, local)
        if (approvalRequired) db.approveIdentity(change.movie, local)
        identities.linkIdentity(remote, local)
        require(
            identities.localIdentity(remote).executeAsOneOrNull() == local && identities.remoteIdentity(local)
                .executeAsOneOrNull() == remote
        )
        outbox.applyingRemote { db.receiveMissingIdentity(change.movie, local) }
        if (approvalRequired) db.approveIdentity(change.movie, local)
        logs.retryReviewedIdentity(local)
        db.ratingOnlySyncQueries.retryReviewedIdentity(local)
        q.autoAttempt(current.key)
    }

    fun outgoingConflict(key: String): OutgoingViewingConflict? {
        val row = logs.record(key).executeAsOneOrNull() ?: return null
        if (row.state != "blocked" || row.payload == null || row.issue?.contains("the server found an existing or conflicting record") != true ||
            q.heldOne(key).executeAsOneOrNull() != null
        ) return null
        val addition = json.decodeFromString<ViewingAddition>(row.payload)
        if (addition.operationId != row.operationId || addition.logId?.let(::stableKey) != row.logStableId) return null
        return OutgoingViewingConflict(
            key,
            addition,
            row.movieStableId,
            identities.remoteIdentity(row.movieStableId).executeAsOneOrNull()
        )
    }

    private fun savedOutgoingFilm(key: String): WatchlistMovie? {
        val choice = db.outgoingFilmReviewQueries.item(key).executeAsOneOrNull() ?: return null
        val row = logs.record(key).executeAsOneOrNull() ?: return null
        if (row.state != "blocked" || row.operationId != choice.operationId || row.payload != choice.request) return null
        return json.decodeFromString(choice.candidate)
    }

    fun mayChooseOutgoingFilm(shown: OutgoingViewingConflict, candidate: WatchlistMovie): Boolean {
        stableKey(candidate.id)
        val local = shown.localMovieId
        return stableKey(candidate.ownerId) == stableKey(store.ownerId) && candidate.version > 0 && candidate.deletedAt == null &&
                identities.localMovie(local).executeAsOneOrNull() != null
    }

    fun chooseOutgoingFilm(shown: OutgoingViewingConflict, candidate: WatchlistMovie) = db.transaction {
        require(outgoingConflict(shown.key) == shown) { "This upload changed; reopen review." }
        val local = shown.localMovieId
        require(mayChooseOutgoingFilm(shown, candidate)) {
            "This account film is no longer available."
        }
        val row = logs.record(shown.key).executeAsOne()
        require(
            shown.addition.logId == null || logs.log(stableKey(shown.addition.logId)).executeAsOneOrNull()?.movieId ==
                    identities.localMovie(local).executeAsOne().id
        ) { "This viewing changed; reopen review." }
        db.selectedViewingUploadQueries.item(shown.key).executeAsOneOrNull()?.let {
            require(it.issue != null) { "The selected-film upload is already queued." }
            db.selectedViewingUploadQueries.remove(shown.key)
        }
        db.outgoingFilmReviewQueries.save(
            shown.key,
            row.operationId,
            requireNotNull(row.payload),
            json.encodeToString(candidate)
        )
    }

    fun applySharedWatched(shown: ViewingReviewItem) = db.transaction {
        val current = items().singleOrNull { it.key == shown.key }
        require(current == shown && !current.queued && current.key.startsWith("movie:")) { "This entry changed; reopen review." }
        val held = q.heldOne(current.key).executeAsOne()
        val change = json.decodeFromString<ViewingChange>(held.payload)
        require(change.log == null && change.resolution == null && change.mutation == null && change.movie.deletedAt == null)
        val local = requireNotNull(localMovie(change))
        require(db.canReceiveIdentity(change.movie, local) && logs.removed("movie:$local").executeAsOne() == 0L) {
            "Resolve the film identity or local deletion first."
        }
        q.clearHeld(current.key)
        store.receive(change)
        require(q.heldOne(current.key).executeAsOneOrNull() == null) { "This entry still needs review." }
    }

    fun queueFilmRestore(shown: ViewingReviewItem) = db.transaction {
        val current = items().singleOrNull { it.key == shown.key }
        require(current == shown && current.canRestoreFilm && !current.queued) { "This film changed; reopen review." }
        val movie = requireNotNull(current.deletedFilm)
        val held = q.heldOne(current.key).executeAsOne()
        val queue = db.viewingFilmRestoreQueries
        queue.insertRequest(current.key, held.payload, "{}")
        val row = queue.item(current.key).executeAsOne()
        queue.updateRequest(
            json.encodeToString(
                FilmRestoreRequest(
                    row.operationId,
                    stableKey(movie.id),
                    movie.version
                )
            ), current.key
        )
    }

    fun nextFilmRestore(): Pair<String, FilmRestoreRequest>? =
        db.viewingFilmRestoreQueries.next().executeAsOneOrNull()?.let {
            it.recordKey to json.decodeFromString(it.request)
        }

    fun acknowledgeFilmRestore(key: String, request: FilmRestoreRequest, reply: WatchlistReply) = db.transaction {
        val queue = db.viewingFilmRestoreQueries
        val row = queue.item(key).executeAsOne()
        require(json.decodeFromString<FilmRestoreRequest>(row.request) == request)
        require(reply.status in setOf("applied", "conflict", "unavailable"))
        if (reply.status == "unavailable") error("The shared film is unavailable. Your choice remains queued.")
        val movie = requireNotNull(reply.movie)
        require(stableKey(movie.ownerId) == stableKey(store.ownerId) && stableKey(movie.id) == stableKey(request.movieId) && movie.version > 0)
        if (reply.status == "applied") require(movie.deletedAt == null && movie.version > request.expectedVersion)
        val held = q.heldOne(key).executeAsOneOrNull()
        if (held != null) {
            val change = json.decodeFromString<ViewingChange>(held.payload)
            if (stableKey(change.movie.id) == stableKey(movie.id) && change.movie.version <= movie.version) {
                logs.review(
                    key, json.encodeToString(change.copy(movie = movie)), if (movie.deletedAt == null)
                        "${movie.title}: shared film restored; review the viewing" else "${movie.title}: shared film changed; review it again"
                )
                q.autoAttempt(key)
            }
        }
        queue.finish(key)
    }

    fun queueMissingAddition(shown: ViewingReviewItem, supportsMutations: Boolean) = db.transaction {
        require(shown.key.startsWith("baseline:") || shown.key.startsWith("backup:log:") || shown.key.startsWith("mutation:"))
        val current = items().singleOrNull { it.key == shown.key }
        require(current == shown && current.local != null && !current.localDeleted) { "This entry changed; reopen review." }
        require(store.control.enabled == 1L) { "Enable viewing sync first." }
        val snapshot = requireNotNull(current.local)
        val id = stableKey(snapshot.id)
        val expectedId = when {
            shown.key.startsWith("baseline:") -> shown.key.removePrefix("baseline:")
            shown.key.startsWith("mutation:") -> shown.key.removePrefix("mutation:")
            else -> shown.key.removePrefix("backup:log:")
        }
        require(stableKey(expectedId) == id)
        val local = requireNotNull(logs.log(id).executeAsOneOrNull())
        val movie = requireNotNull(db.accountSetupQueries.backupMovieStableId(local.movieId).executeAsOneOrNull())
        if (shown.key.startsWith("mutation:")) {
            val pending = db.viewingMutationPendingQueries.pending(id).executeAsOne()
            require(pending.issue == SHARED_VIEWING_UNAVAILABLE)
            db.viewingMutationPendingQueries.finish(id)
            db.viewingRemoteBaselineQueries.remove(id)
        }
        require(
            db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull() == null &&
                    db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null &&
                    db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()?.deleted != 1L &&
                    q.heldOne("log:$id").executeAsOneOrNull() == null && q.isRetired(id).executeAsOne() == 0L &&
                    logs.removed("log:$id").executeAsOne() == 0L && logs.removed("movie:$movie").executeAsOne() == 0L
        )
        MovieLogRules.dateOrNull(local.watchedDate)
        MovieLogRules.dateOrNull(local.loggedDate)
        MovieLogRules.dateOrNull(local.ratedDate)
        require(local.sourceType.isNotBlank() && (local.rating == null || local.rating in 0.5..5.0 && local.rating * 2 % 1 == 0.0))
        val ratingOnly = local.watchedDate == null && local.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")
        val viewingRecord = logs.record("log:$id").executeAsOneOrNull()
        val ratingRecord = db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()
        require(
            viewingRecord?.state !in setOf("queued", "blocked") && ratingRecord?.state !in setOf(
                "queued",
                "blocked"
            )
        ) {
            "An upload or review already exists for this entry."
        }
        if (ratingOnly) {
            require(
                supportsMutations && db.viewingBaselineBootstrapQueries.state()
                    .executeAsOne().complete == 1L && local.isRewatch == 0L
            ) {
                "This account cannot sync standalone ratings yet."
            }
            require(ratingRecord == null || ratingRecord.movieStableId == movie)
            if (ratingRecord == null) db.ratingOnlySyncQueries.queueBackupRating(id) else db.ratingOnlySyncQueries.requeueMissingRating(
                id
            )
            require(db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state == "queued")
        } else {
            require(viewingRecord == null || viewingRecord.movieStableId == movie)
            if (viewingRecord == null) logs.queueBackupViewing(id) else logs.requeueMissingViewing(id)
            require(logs.record("log:$id").executeAsOneOrNull()?.state == "queued")
        }
        db.viewingMutationQueries.replaceBackupDirty(id)
        db.backupMergeQueries.removeDeferred("log", id)
    }

    fun discardMissingBackupReview(shown: ViewingReviewItem) = db.transaction {
        require(shown.key.startsWith("backup:log:") && shown.local == null && !shown.localDeleted)
        require(items().singleOrNull { it.key == shown.key } == shown) { "This entry changed; reopen review." }
        val id = stableKey(shown.key.removePrefix("backup:log:"))
        require(
            logs.log(id).executeAsOneOrNull() == null &&
                    db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() == null &&
                    db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null &&
                    q.heldOne("log:$id").executeAsOneOrNull() == null &&
                    q.queued("log:$id").executeAsOneOrNull() == null &&
                    logs.record("log:$id").executeAsOneOrNull()?.state !in setOf("queued", "blocked") &&
                    db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state !in setOf("queued", "blocked")
        ) {
            "This entry has pending changes and cannot be dismissed."
        }
        db.backupMergeQueries.removeDeferred("log", id)
    }

    fun stopMissingDeletion(shown: ViewingReviewItem) = db.transaction {
        require((shown.key.startsWith("baseline:") || shown.key.startsWith("mutation:")) && shown.local == null && shown.localDeleted)
        require(items().singleOrNull { it.key == shown.key } == shown) { "This entry changed; reopen review." }
        val id = stableKey(shown.key.removePrefix("baseline:").removePrefix("mutation:"))
        if (shown.key.startsWith("mutation:")) {
            val pending = db.viewingMutationPendingQueries.pending(id).executeAsOne()
            require(pending.issue == SHARED_VIEWING_UNAVAILABLE)
            db.viewingMutationPendingQueries.finish(id)
            db.viewingRemoteBaselineQueries.remove(id)
        }
        val dirty = requireNotNull(db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull())
        require(
            dirty.deleted == 1L && logs.log(id).executeAsOneOrNull() == null && logs.removed("log:$id")
                .executeAsOne() > 0 &&
                    db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull() == null &&
                    db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() == null &&
                    q.heldOne("log:$id").executeAsOneOrNull() == null && q.queued("log:$id")
                .executeAsOneOrNull() == null &&
                    logs.record("log:$id").executeAsOneOrNull()?.state !in setOf("queued", "blocked") &&
                    db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state !in setOf("queued", "blocked")
        ) {
            "This entry has other pending changes and cannot be dismissed."
        }
        db.viewingMutationQueries.acknowledge(id, dirty.sequence)
    }

    internal fun missingImportedRatingDeletions(): List<ViewingMutationDirty> =
        db.viewingMutationPendingQueries.withoutBaseline().executeAsList().filter {
            it.deleted == 1L && it.sourceType == "RATINGS" && isStillLocallyDeleted(it.logStableId)
        }

    internal fun clearAbsentImportedRatingDeletions(confirmed: List<ViewingMutationDirty>): Int =
        db.transactionWithResult {
            val current =
                db.viewingMutationPendingQueries.withoutBaseline().executeAsList().associateBy { it.logStableId }
            val unchanged = confirmed.filter {
                current[it.logStableId] == it && it.deleted == 1L && it.sourceType == "RATINGS" && isStillLocallyDeleted(
                    it.logStableId
                )
            }
            unchanged.forEach { db.viewingMutationQueries.acknowledge(it.logStableId, it.sequence) }
            unchanged.size
        }

    private fun isStillLocallyDeleted(id: String): Boolean =
        logs.log(id).executeAsOneOrNull() == null && logs.removed("log:$id").executeAsOne() > 0

    private fun compatible(a: RemoteViewing, b: RemoteViewing): Boolean =
        a.watchedDate != null && a.watchedDate == b.watchedDate &&
                (a.rating == null || b.rating == null || a.rating == b.rating) &&
                (a.review.isNullOrBlank() || b.review.isNullOrBlank() || a.review == b.review)

    fun prepareAutomatic() {
        recoverIndependentUndatedViewings()
        items().filter {
            q.wasAttempted(it.key)
                .executeAsOne() == 0L && it.canResolve && !it.queued && it.local != null && it.incoming != null &&
                    compatible(it.local, it.incoming) &&
                    logs.removed("movie:${localMovie(json.decodeFromString(q.heldOne(it.key).executeAsOne().payload))}")
                        .executeAsOne() == 0L &&
                    logs.removed("log:${stableKey(it.incoming.id)}").executeAsOne() == 0L
        }
            .forEach { enqueue(it.key, "auto") }
    }

    private fun recoverIndependentUndatedViewings() = db.transaction {
        for (held in q.heldWithReason("%: $VIEWING_DATE_COLLISION").executeAsList()) {
            if (hasPendingReviewDecision(held.recordKey)) continue
            val change = json.decodeFromString<ViewingChange>(held.payload)
            val log = change.log ?: continue
            if (log.watchedDate != null || log.deletedAt != null || change.movie.deletedAt != null ||
                change.mutation != null || change.resolution != null || logs.log(stableKey(log.id))
                    .executeAsOneOrNull() != null
            ) continue
            val local = localMovie(change)?.let { identities.localMovie(it).executeAsOneOrNull() } ?: continue
            if (store.hasViewingCollision(local.id, log)) continue
            store.receive(change)
            if (logs.log(stableKey(log.id)).executeAsOneOrNull()?.movieId == local.id) q.clearHeld(held.recordKey)
        }
    }

    fun enqueue(key: String, choice: String, candidateId: String? = null) = db.transaction {
        require(choice in setOf("auto", "local", "incoming", "both", "delete"))
        val held = q.heldOne(key).executeAsOne()
        val current = item(key, held.issue, json.decodeFromString(held.payload), candidateId)
        if (candidateId != null) require(current.local?.id?.let(::stableKey) == stableKey(candidateId)) { "This entry changed; reopen review" }
        require(current.canResolve && !current.queued) { "This entry changed; reopen review" }
        if (current.incoming?.deletedAt != null) {
            if (current.localDeleted) {
                require(choice == "delete" || choice == "incoming")
                val incoming = requireNotNull(current.incoming)
                val id = stableKey(incoming.id)
                val existing = db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
                require(existing == null || existing.version <= incoming.version) { "This viewing changed; reopen review" }
                val dirty = requireNotNull(db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull())
                require(dirty.deleted == 1L && logs.log(id).executeAsOneOrNull() == null)
                store.saveBaseline(incoming)
                db.viewingMutationQueries.acknowledge(id, dirty.sequence)
                db.backupMergeQueries.removeDeferred("log", id)
                q.clearHeld(key)
                logs.finish("sent", null, key)
                return@transaction
            }
            store.deletedResolution.enqueue(current, choice)
            return@transaction
        }
        if (choice == "delete") {
            require(current.localDeleted)
            val incoming = requireNotNull(current.incoming)
            val existing = db.viewingRemoteBaselineQueries.get(stableKey(incoming.id)).executeAsOneOrNull()
            require(existing == null || existing.version <= incoming.version) { "This viewing changed; reopen review" }
            store.saveBaseline(incoming)
            q.clearHeld(key)
            logs.finish("sent", null, key)
            return@transaction
        }
        require(choice == "incoming" || current.local != null)
        if (choice == "auto") require(compatible(requireNotNull(current.local), requireNotNull(current.incoming)))
        if (choice == "auto") q.autoAttempt(key)
        q.queue(key)
        val queued = q.queued(key).executeAsOne()
        val remote = requireNotNull(current.incoming)
        val request = ViewingResolutionRequest(
            queued.operationId,
            remote.id,
            remote.version,
            current.local,
            choice,
            queued.copyId
        )
        q.freeze(json.encodeToString(request), key)
    }

    fun next(): Pair<String, ViewingResolutionRequest>? = q.next().executeAsOneOrNull()?.let {
        it.recordKey to json.decodeFromString(requireNotNull(it.payload))
    }

    fun acknowledge(key: String, request: ViewingResolutionRequest, reply: ViewingResolutionReply) = db.transaction {
        require(
            json.decodeFromString<ViewingResolutionRequest>(
                requireNotNull(
                    q.queued(key).executeAsOne().payload
                )
            ) == request
        )
        require(reply.status in setOf("applied", "conflict"))
        val change = requireNotNull(reply.change)
        validate(change, reply.status == "conflict")
        val original = q.heldOne(key).executeAsOneOrNull()?.let { json.decodeFromString<ViewingChange>(it.payload) }
        val localId = (request.local?.id ?: request.remoteLogId).let(::stableKey)
        val localBefore = localId.let { logs.log(it).executeAsOneOrNull() }
        val dirtyBefore = localId.let { db.viewingMutationQueries.dirtyOne(it).executeAsOneOrNull() }
        val localUnchanged = if (request.local != null && localBefore != null)
            sameContent(snapshot(localBefore, request.local.movieId), request.local)
        else request.local == null && localBefore == null && (dirtyBefore == null || dirtyBefore.deleted == 1L)
        q.complete(key)
        if (reply.status == "conflict") {
            logs.review(
                key,
                json.encodeToString(change),
                "${change.movie.title}: the shared entry changed; review the latest version"
            )
        } else {
            q.clearHeld(key)
            logs.finish("sent", null, key)
            val removedWhileSending =
                request.local != null && logs.log(stableKey(request.local.id)).executeAsOneOrNull() == null
            if (removedWhileSending) {
                logs.review(
                    key,
                    json.encodeToString(change),
                    "${change.movie.title}: deleted on this device while the decision was syncing"
                )
            } else {
                receive(change, request.local == null && request.choice == "incoming")
                if ((original?.mutation != null || original?.log != null) &&
                    localUnchanged && dirtyBefore != null && q.heldOne(key).executeAsOneOrNull() == null
                ) {
                    db.viewingMutationQueries.acknowledge(localId, dirtyBefore.sequence)
                }
                if (localUnchanged && q.heldOne(key).executeAsOneOrNull() == null) {
                    db.backupMergeQueries.removeDeferred("log", localId)
                }
            }
        }
    }

    private fun validate(change: ViewingChange, allowDeleted: Boolean = false) {
        require(stableKey(change.movie.ownerId) == stableKey(store.ownerId))
        stableKey(change.movie.id)
        (change.resolution?.logs.orEmpty() + listOfNotNull(change.log)).forEach {
            require(stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.movieId) == stableKey(change.movie.id))
            stableKey(it.id)
            require(it.version > 0 && (allowDeleted || it.deletedAt == null))
            MovieLogRules.dateOrNull(it.watchedDate)
            MovieLogRules.dateOrNull(it.loggedDate)
            MovieLogRules.dateOrNull(it.ratedDate)
            require(it.rating == null || (it.rating in 0.5..5.0 && it.rating * 2 % 1 == 0.0))
        }
        change.resolution?.retired?.forEach(::stableKey)
    }

    private fun sameContent(a: RemoteViewing, b: RemoteViewing) = a.watchedDate == b.watchedDate &&
            a.loggedDate == b.loggedDate && a.rating == b.rating && a.review.orEmpty() == b.review.orEmpty() &&
            a.ratedDate == b.ratedDate && a.rewatch == b.rewatch && a.source == b.source && sameViewingTimestamp(
        a.createdAt,
        b.createdAt
    )

    internal fun hasHeldPairDecision(id: String): Boolean = q.held().executeAsList().any { row ->
        val pair = json.decodeFromString<ViewingChange>(row.payload).resolution
        pair?.pairChoice == true && pair.before.any { stableKey(it.id) == id }
    }

    private fun hasFrozenPairWork(id: String) =
        db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull()?.let { it.issue == null } == true ||
                logs.record("log:$id").executeAsOneOrNull()?.state == "queued" ||
                db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()?.state == "queued" ||
                hasPendingReviewDecision("log:$id")

    private fun sharedPairReview(change: ViewingChange): SharedPairReview {
        val event = requireNotNull(change.resolution)
        val ids = event.before.map { stableKey(it.id) }
        val remote = stableKey(change.movie.id)
        val movie = identities.localIdentity(remote).executeAsOneOrNull()
            ?.let { identities.localMovie(it).executeAsOneOrNull() }
        val entries = ids.mapNotNull { id -> logs.log(id).executeAsOneOrNull()?.let { snapshot(it, change.movie.id) } }
        val dirty = ids.map { db.viewingMutationQueries.dirtyOne(it).executeAsOneOrNull() }
        val beforeById = event.before.associateBy { stableKey(it.id) }
        val canApply = movie != null && db.canReceiveIdentity(change.movie, movie.stableId) &&
                logs.removed("movie:${movie.stableId}").executeAsOne() == 0L &&
                ids.none(::hasFrozenPairWork) && ids.all { id ->
            val local = logs.log(id).executeAsOneOrNull()
            val baseline = db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull()
            val before = beforeById.getValue(id)
            (local == null || local.movieId == movie.id) && baseline?.version == before.version &&
                    json.decodeFromString<RemoteViewing>(baseline.snapshot).let {
                        stableKey(it.movieId) == remote && stableKey(it.ownerId) == stableKey(store.ownerId) && sameContent(
                            it,
                            before
                        )
                    }
        }
        val edited = entries.any { current ->
            event.before.singleOrNull { stableKey(it.id) == stableKey(current.id) }
                ?.let { !sameContent(it, current) } == true
        }
        val deletedLocally = dirty.filterNotNull().filter { it.deleted == 1L }.mapTo(mutableSetOf()) { it.logStableId }
        return SharedPairReview(
            change.revision, entries, event.logs, dirty.map { it?.sequence }, deletedLocally,
            edited || deletedLocally.isNotEmpty(), canApply
        )
    }

    fun resolveSharedPair(key: String, shown: SharedPairReview, keepLocalChanges: Boolean) = db.transaction {
        val row = requireNotNull(q.heldOne(key).executeAsOneOrNull())
        val change = json.decodeFromString<ViewingChange>(row.payload)
        val current = sharedPairReview(change)
        require(shown == current && current.canApply && (!keepLocalChanges || current.canKeepLocalChanges)) {
            "The viewing entries changed. Review them again before applying the decision."
        }
        val event = requireNotNull(change.resolution)
        val copy = if (keepLocalChanges) current.entries.filter { local ->
            event.before.singleOrNull { stableKey(it.id) == stableKey(local.id) }
                ?.let { !sameContent(it, local) } == true
        } else emptyList()
        val movie = requireNotNull(identities.localIdentity(stableKey(change.movie.id)).executeAsOneOrNull())
        val movieId = identities.localMovie(movie).executeAsOne().id
        event.before.forEach { before ->
            val id = stableKey(before.id)
            db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()?.let {
                db.viewingMutationQueries.acknowledge(id, it.sequence)
            }
            db.viewingMutationPendingQueries.finish(id)
        }
        receive(change, allowRestore = true, reviewedPair = true)
        check(q.wasApplied(change.revision).executeAsOne() == 1L)
        copy.forEach {
            db.movieEntityQueries.insertRecoveryViewing(
                movieId, it.watchedDate, it.loggedDate, it.rating,
                it.review, if (it.rewatch) 1L else 0L, it.source, it.ratedDate, it.createdAt
            )
        }
        if (keepLocalChanges) {
            val deletions = event.logs.filter { stableKey(it.id) in current.deletedLocally }
            deletions.forEach {
                val local = logs.log(stableKey(it.id)).executeAsOne()
                db.movieEntityQueries.deletePersonalMovieLog(local.id, movieId)
            }
            if (deletions.any {
                    it.watchedDate != null || it.source.uppercase() !in setOf(
                        "RATINGS",
                        "MANUAL_RATING"
                    )
                }) {
                db.movieEntityQueries.updateWatchedFromLogs(movieId)
            }
        }
    }

    fun receive(change: ViewingChange, allowRestore: Boolean = false, reviewedPair: Boolean = false) = db.transaction {
        validate(change)
        if (q.wasApplied(change.revision).executeAsOne() > 0) {
            if (change.resolution?.pairChoice != true) change.resolution?.logs?.forEach(store::saveBaseline)
            return@transaction
        }
        val event = requireNotNull(change.resolution)
        require(event.logs.isNotEmpty())
        val canonical = event.logs.first()
        val key = "log:${stableKey(canonical.id)}"
        fun hold(reason: String) {
            logs.review(key, json.encodeToString(change), "${change.movie.title}: $reason")
        }

        val movieKey = localMovie(change)
        if (movieKey == null && identities.identityCandidates(
                change.movie.tmdbId?.toString(),
                change.movie.imdbId,
                change.movie.letterboxdUri
            ).executeAsList().isEmpty()
        ) {
            val id = stableKey(change.movie.id)
            if (logs.removed("movie:$id").executeAsOne() == 0L) outbox.applyingRemote {
                identities.createMovie(
                    id,
                    change.movie.title,
                    change.movie.year?.toLong() ?: 0,
                    change.movie.tmdbId?.toString(),
                    change.movie.imdbId,
                    change.movie.letterboxdUri
                )
                identities.linkIdentity(id, id)
            }
        }
        val movie = localMovie(change)?.let { identities.localMovie(it).executeAsOneOrNull() }
        if (movie == null || !db.canReceiveIdentity(change.movie, movie.stableId)) {
            hold("film identity needs review before applying the shared decision"); return@transaction
        }
        val ids = event.logs.map { stableKey(it.id) } + event.retired.map(::stableKey)
        if (event.pairChoice) {
            require(
                event.before.size == 2 && ids.size == 2 && ids.toSet().size == 2 &&
                    event.before.map { stableKey(it.id) }.toSet() == ids.toSet() && event.before.all {
                stableKey(it.ownerId) == stableKey(store.ownerId) && stableKey(it.movieId) == stableKey(change.movie.id)
            })
        }
        if (event.pairChoice && !reviewedPair && ids.any { id ->
                db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull() != null ||
                        db.viewingMutationPendingQueries.pending(id).executeAsOneOrNull() != null || hasFrozenPairWork(
                    id
                )
            }) {
            hold("this device has pending changes; review before applying the shared decision"); return@transaction
        }
        if (!allowRestore && (logs.removed("movie:${movie.stableId}").executeAsOne() > 0 || event.logs.any {
                logs.removed("log:${stableKey(it.id)}").executeAsOne() > 0
            })) {
            hold("deleted on this device; review the shared decision before restoring"); return@transaction
        }
        for (id in ids) {
            val existing = logs.log(id).executeAsOneOrNull() ?: continue
            if (existing.movieId != movie.id) {
                hold("viewing belongs to another film"); return@transaction
            }
            val current = snapshot(existing, change.movie.id)
            val expected = event.before.filter { stableKey(it.id) == id } + event.logs.filter { stableKey(it.id) == id }
            if (!reviewedPair && expected.none { sameContent(current, it) }) {
                hold("this device changed since the decision; choose which version to share"); return@transaction
            }
        }
        outbox.applyingRemote {
            event.retired.forEach { retired ->
                val id = stableKey(retired)
                q.alias(id, stableKey(canonical.id))
                db.viewingRemoteBaselineQueries.remove(id)
                db.ratingOnlySyncQueries.finish("sent", null, id)
                q.removeViewing(id)
                q.clearHeld("log:$id")
                logs.finish("sent", null, "log:$id")
            }
            event.logs.forEach { remote ->
                val id = stableKey(remote.id)
                if (logs.log(id).executeAsOneOrNull() == null) {
                    logs.insertRemoteViewing(
                        id,
                        movie.id,
                        remote.watchedDate,
                        remote.loggedDate,
                        if (remote.rewatch) 1 else 0,
                        remote.source
                    )
                }
                q.updateViewing(
                    remote.watchedDate,
                    remote.loggedDate,
                    remote.ratedDate,
                    remote.rating,
                    remote.review,
                    remote.createdAt,
                    if (remote.rewatch) 1 else 0,
                    remote.source,
                    id
                )
                q.clearDeletion("log:$id")
                q.clearHeld("log:$id")
                logs.finish("sent", null, "log:$id")
                if (remote.watchedDate == null && remote.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")) {
                    db.ratingOnlySyncQueries.markReceived(id, movie.stableId)
                    db.ratingOnlySyncQueries.finish("sent", null, id)
                }
                store.saveBaseline(remote)
            }
            q.clearDeletion("movie:${movie.stableId}")
            if (event.logs.any {
                    it.watchedDate != null || it.source.uppercase() !in setOf(
                        "RATINGS",
                        "MANUAL_RATING"
                    )
                }) logs.markWatched(movie.id)
            q.markApplied(change.revision)
            if (event.pairChoice) {
                db.viewingPairChoiceQueries.removeReconciledPair(ids[0], ids[1])
            }
        }
    }
}
