package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.remote.account.AccountFilmMergeEvent
import com.martonegyed.data.remote.account.AccountFilmMergeRequest
import com.martonegyed.data.remote.account.AccountFilmMergeExpectedLog
import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.ViewingChange
import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.WatchlistReply
import com.martonegyed.data.remote.account.stableKey
import com.martonegyed.data.remote.account.validateAccountFilmMergeEvent
import kotlinx.serialization.json.Json

class AccountFilmMergeInbox(private val db: CineGraphDatabase, private val ownerId: String) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun isApplied(event: AccountFilmMergeEvent): Boolean {
        val operationId = stableKey(requireNotNull(event.operationId))
        val row = db.accountFilmMergeInboxQueries.get(operationId).executeAsOneOrNull() ?: return false
        return row.applied == 1L && json.decodeFromString<AccountFilmMergeEvent>(row.payload) == event
    }

    fun stage(event: AccountFilmMergeEvent, viewing: Boolean) = db.transaction {
        validateAccountFilmMergeEvent(event, ownerId)
        val operationId = stableKey(requireNotNull(event.operationId))
        val payload = json.encodeToString(event)
        val queries = db.accountFilmMergeInboxQueries
        queries.insert(operationId, payload)
        val existing = queries.get(operationId).executeAsOne()
        require(json.decodeFromString<AccountFilmMergeEvent>(existing.payload) == event) { "The two film merge events differ." }
        if (viewing) queries.seenViewing(operationId) else queries.seenWatchlist(operationId)
    }

    fun reconcileUnchangedSource(operationId: String, laterDecisions: List<ViewingChange> = emptyList()): Boolean = db.transactionWithResult {
        val id = stableKey(operationId)
        val q = db.accountFilmMergeInboxQueries
        val held = q.get(id).executeAsOneOrNull() ?: return@transactionWithResult false
        if (held.applied == 1L) return@transactionWithResult true
        if (held.viewingSeen != 1L || held.watchlistSeen != 1L) return@transactionWithResult false
        val event = json.decodeFromString<AccountFilmMergeEvent>(held.payload)
        validateAccountFilmMergeEvent(event, ownerId)
        val sourceWatched = event.sourceWatchedBefore ?: return@transactionWithResult false
        val targetWatched = event.targetWatchedAfter ?: return@transactionWithResult false
        if (event.targetWatchedBefore == null || event.targetViewingsBefore == null) return@transactionWithResult false
        val source = stableKey(event.sourceBefore.id)
        val target = stableKey(event.targetAfter.id)
        val identities = db.watchlistDownloadQueries
        val sourceLocalId = identities.localIdentity(source).executeAsOneOrNull()
        val targetLocalId = identities.localIdentity(target).executeAsOneOrNull()
        if (sourceLocalId != null) clearSupersededWatchlistRequest(sourceLocalId, event.sourceAfter)
        val origin = sourceLocalId?.let { mergeOrigin(id, event, it) }
        if (sourceLocalId != null && targetLocalId != null) {
            return@transactionWithResult reconcileLocalPair(id, event, sourceLocalId, targetLocalId, laterDecisions, origin)
        }
        val localId = sourceLocalId ?: targetLocalId ?: return@transactionWithResult false
        val linkedSource = sourceLocalId != null
        val missing = if (linkedSource) target else source
        val linkedBefore = if (linkedSource) event.sourceBefore else event.targetBefore
        val missingBefore = if (linkedSource) event.targetBefore else event.sourceBefore
        val linkedWatched = if (linkedSource) sourceWatched else event.targetWatchedBefore
        val missingWatched = if (linkedSource) event.targetWatchedBefore else sourceWatched
        val linkedLogs = if (linkedSource) event.viewingsBefore else event.targetViewingsBefore
        val missingLogsBefore = if (linkedSource) event.targetViewingsBefore else event.viewingsBefore
        val missingLogsAfter = if (linkedSource) event.targetViewingsBefore else event.viewingsAfter
        if (identities.localMovie(missing).executeAsOneOrNull()?.stableId?.let { it != localId } == true) return@transactionWithResult false
        val absorbed = mutableListOf<String>()
        for (log in missingLogsBefore) {
            val logId = stableKey(log.id)
            if (db.viewingSyncQueries.log(logId).executeAsOneOrNull() != null ||
                db.viewingSyncQueries.removed("log:$logId").executeAsOne() > 0 ||
                db.viewingResolutionQueries.isRetired(logId).executeAsOne() > 0) return@transactionWithResult false
            val key = "log:$logId"
            val heldLog = db.viewingResolutionQueries.heldOne(key).executeAsOneOrNull() ?: continue
            val change = json.decodeFromString<ViewingChange>(heldLog.payload)
            if (change.resolution != null || stableKey(change.movie.id) != missing ||
                stableKey(change.movie.ownerId) != stableKey(ownerId) || (change.log ?: change.mutation?.after) != log) return@transactionWithResult false
            absorbed += key
        }
        val watchedKey = "movie:$missing"
        db.viewingResolutionQueries.heldOne(watchedKey).executeAsOneOrNull()?.let {
            val change = json.decodeFromString<ViewingChange>(it.payload)
            if (change.log != null || change.resolution != null || change.mutation != null ||
                stableKey(change.movie.id) != missing || stableKey(change.movie.ownerId) != stableKey(ownerId) ||
                change.movie.deletedAt != null || change.movie.version > missingBefore.version ||
                !missingWatched) return@transactionWithResult false
            absorbed += watchedKey
        }
        val heldWatchlist = identities.conflicts().executeAsList().firstOrNull { it.remoteId == missing }
        val absorbWatchlist = heldWatchlist != null && (heldWatchlist.movieStableId == null || heldWatchlist.movieStableId == localId) &&
            json.decodeFromString<WatchlistMovie>(heldWatchlist.payload) == missingBefore
        if (q.otherWork(localId = localId, otherLocalId = localId, operationId = id,
                absorbedWatchlistId = if (absorbWatchlist) missing else "", absorbedViewingKeys = absorbed.ifEmpty { listOf("") }, mergeUploadKey = origin.orEmpty())
                .executeAsOne() != 0L) return@transactionWithResult false
        val film = identities.localMovie(localId).executeAsOneOrNull() ?: return@transactionWithResult false
        val state = db.movieEntityQueries.getMovieById(film.id).executeAsOneOrNull() ?: return@transactionWithResult false
        val watchlistDirty = identities.dirty(localId).executeAsOneOrNull()
        if ((state.isWatched == 1L) != linkedWatched ||
            (watchlistDirty == null && ((state.inWatchlist == 1L) != linkedBefore.inWatchlist ||
                linkedBefore.inWatchlist && state.addedDate != linkedBefore.addedDate)) ||
            (watchlistDirty != null && ((watchlistDirty.inWatchlist == 1L) != (state.inWatchlist == 1L) ||
                watchlistDirty.addedDate != state.addedDate ||
                watchlistDirty.inWatchlist == 0L && missingBefore.inWatchlist ||
                watchlistDirty.inWatchlist == 1L && missingBefore.inWatchlist && missingBefore.addedDate != state.addedDate)) ||
            !db.canReceiveIdentity(event.targetAfter, localId) ||
            db.viewingSyncQueries.removed("movie:$localId").executeAsOne() > 0) return@transactionWithResult false
        val localLogs = db.movieEntityQueries.getLogsForMovie(film.id).executeAsList()
        val locals = localLogs.associateBy { stableKey(it.stableId) }
        val before = linkedLogs.associateBy { stableKey(it.id) }
        val extraIds = locals.keys - before.keys
        if (extraIds.any { !queuedNewViewing(it, localId, origin) }) return@transactionWithResult false
        if (db.viewingMutationQueries.dirty().executeAsList().any {
            it.movieStableId == localId && stableKey(it.logStableId) !in before && stableKey(it.logStableId) !in extraIds
        }) return@transactionWithResult false
        for ((logId, old) in before) {
            val local = locals[logId]
            val baseline = db.viewingRemoteBaselineQueries.get(logId).executeAsOneOrNull() ?: return@transactionWithResult false
            val saved = runCatching { json.decodeFromString<RemoteViewing>(baseline.snapshot) }.getOrNull()
                ?: return@transactionWithResult false
            val dirty = db.viewingMutationQueries.dirtyOne(logId).executeAsOneOrNull()
            if (baseline.version != old.version || stableKey(saved.id) != logId || stableKey(saved.ownerId) != stableKey(ownerId) ||
                stableKey(saved.movieId) != stableKey(linkedBefore.id) || saved.copy(id = old.id, ownerId = old.ownerId, movieId = old.movieId) != old ||
                (dirty?.deleted == 1L && (dirty.movieStableId != localId || local != null ||
                    db.viewingSyncQueries.removed("log:$logId").executeAsOne() == 0L)) ||
                (dirty?.deleted != 1L && local == null) ||
                (dirty == null && local != null && (local.watchedDate != old.watchedDate || local.loggedDate != old.loggedDate || local.ratedDate != old.ratedDate ||
                    local.rating != old.rating || local.review != old.review || (local.isRewatch == 1L) != old.rewatch ||
                    local.sourceType != old.source || !sameViewingTimestamp(local.createdAt, old.createdAt))) ||
                (dirty != null && dirty.deleted != 1L && local != null && (dirty.movieStableId != localId || dirty.deleted != 0L || dirty.watchedDate != local.watchedDate ||
                    dirty.loggedDate != local.loggedDate || dirty.ratedDate != local.ratedDate || dirty.rating != local.rating ||
                    dirty.review != local.review || dirty.isRewatch != local.isRewatch || dirty.sourceType != local.sourceType ||
                    !sameViewingTimestamp(dirty.createdAt, local.createdAt))) ||
                (dirty?.deleted != 1L && db.viewingSyncQueries.removed("log:$logId").executeAsOne() > 0)) return@transactionWithResult false
        }
        val localSnapshots = localLogs.map { snapshot(it, linkedBefore) }
        val comparison = AccountFilmMergePreviewer.preview(
            AccountFilmSnapshot(event.targetBefore, if (linkedSource) missingLogsBefore else localSnapshots, true, event.targetWatchedBefore, false),
            AccountFilmSnapshot(event.sourceBefore, if (linkedSource) localSnapshots else missingLogsBefore, true, sourceWatched, false),
            FilmIdentityAssessment.SAME_FILM)
        if (comparison.blockers.isNotEmpty() || comparison.reviews.any { overlap ->
                val targetId = overlap.candidateIds.singleOrNull() ?: return@any true
                !sharedChoiceCovers(event, overlap.sourceId, targetId, laterDecisions)
            }) return@transactionWithResult false
        WatchlistOutbox(db).applyingRemote {
            if (linkedSource) q.relink(target, source, localId)
            check(identities.remoteIdentity(localId).executeAsOneOrNull() == target)
            db.receiveMissingIdentity(event.targetAfter, localId)
            q.applyState(if (targetWatched) 1 else 0,
                if (watchlistDirty != null) state.inWatchlist else if (event.targetAfter.inWatchlist) 1 else 0,
                if (watchlistDirty != null) state.addedDate else event.targetAfter.addedDate, film.id)
            db.watchlistSyncQueries.saveRemoteVersion(localId, event.targetAfter.version)
            val viewingStore = ViewingSyncStore(db, ownerId)
            event.viewingsAfter.forEach(viewingStore::saveBaseline)
            for (log in missingLogsAfter) {
                val logId = stableKey(log.id)
                db.viewingSyncQueries.insertRemoteViewing(logId, film.id, log.watchedDate, log.loggedDate,
                    if (log.rewatch) 1L else 0L, log.source)
                db.viewingResolutionQueries.updateViewing(log.watchedDate, log.loggedDate, log.ratedDate, log.rating, log.review,
                    log.createdAt, if (log.rewatch) 1L else 0L, log.source, logId)
                viewingStore.saveBaseline(log)
                if (log.watchedDate == null && log.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")) {
                    db.ratingOnlySyncQueries.markReceived(logId, localId)
                    db.ratingOnlySyncQueries.finish("sent", null, logId)
                }
            }
            absorbed.forEach(db.viewingResolutionQueries::clearHeld)
            if (absorbWatchlist) identities.removeConflict(missing)
            finishOrigin(id, origin)
            q.markApplied(id)
        }
        true
    }

    private fun queuedNewViewing(id: String, localMovie: String, origin: String?): Boolean {
        if (db.viewingRemoteBaselineQueries.get(id).executeAsOneOrNull() != null) return false
        val viewing = db.viewingSyncQueries.record("log:$id").executeAsOneOrNull()
        val rating = db.ratingOnlySyncQueries.record(id).executeAsOneOrNull()
        return origin != null && viewing?.recordKey == origin && viewing.state == "blocked" || viewing?.let { it.movieStableId == localMovie && it.state == "queued" && it.payload == null } == true ||
                rating?.let { it.movieStableId == localMovie && it.state == "queued" && it.payload == null } == true
    }

    private fun snapshot(local: com.martonegyed.data.database.MovieLogEntity, movie: WatchlistMovie) =
        RemoteViewing(local.stableId, movie.ownerId, movie.id, local.watchedDate, local.loggedDate, local.isRewatch == 1L,
            local.sourceType, rating = local.rating, review = local.review, ratedDate = local.ratedDate, createdAt = local.createdAt)

    private fun reconcileLocalPair(operationId: String, event: AccountFilmMergeEvent, sourceLocal: String, targetLocal: String,
                                   laterDecisions: List<ViewingChange>, origin: String?): Boolean {
        val q = db.accountFilmMergeInboxQueries
        val identities = db.watchlistDownloadQueries
        if (sourceLocal == targetLocal || q.otherWork(localId = sourceLocal, otherLocalId = targetLocal, operationId = operationId,
            absorbedWatchlistId = "", absorbedViewingKeys = listOf(""), mergeUploadKey = origin.orEmpty()).executeAsOne() != 0L) return false
        val reviewStore = AccountFilmMergeReviewStore(db)
        val review = reviewStore.review(operationId)
        val choice = reviewStore.choice(operationId)
        val plan = AccountFilmMergePreviewer.preview(
            AccountFilmSnapshot(event.targetBefore, requireNotNull(event.targetViewingsBefore), true, event.targetWatchedBefore, false),
            AccountFilmSnapshot(event.sourceBefore, event.viewingsBefore, true, event.sourceWatchedBefore, false),
            FilmIdentityAssessment.SAME_FILM)
        if (plan.blockers.isNotEmpty()) return false
        val source = identities.localMovie(sourceLocal).executeAsOneOrNull() ?: return false
        val target = identities.localMovie(targetLocal).executeAsOneOrNull() ?: return false
        if (source.id == target.id ||
            source.tmdbId.isNullOrBlank() || source.tmdbId != target.tmdbId || target.tmdbId.toLongOrNull() != event.targetAfter.tmdbId ||
            source.imdbId != null && source.imdbId != event.targetAfter.imdbId ||
            source.letterboxdUri != null && source.letterboxdUri != event.targetAfter.letterboxdUri ||
            target.imdbId != null && event.targetAfter.imdbId != null && target.imdbId != event.targetAfter.imdbId ||
            target.letterboxdUri != null && event.targetAfter.letterboxdUri != null && target.letterboxdUri != event.targetAfter.letterboxdUri ||
            q.pairApprovals(sourceLocal, targetLocal, stableKey(event.sourceBefore.id), stableKey(event.targetBefore.id)).executeAsOne() != 0L ||
            q.mergeableReferences(target.id, source.id).executeAsOne() != 1L ||
            choice == null && (q.mergeableSource(target.id, source.id).executeAsOne() != 1L ||
                review?.differences?.isNotEmpty() == true || review?.creditsDiffer == true)) return false
        val sourceState = db.movieEntityQueries.getMovieById(source.id).executeAsOneOrNull() ?: return false
        val targetState = db.movieEntityQueries.getMovieById(target.id).executeAsOneOrNull() ?: return false
        val watchlistDirty = identities.dirty(sourceLocal).executeAsOneOrNull()
        val targetWatchlistDirty = identities.dirty(targetLocal).executeAsOneOrNull()
        val watchlistChoice = if (choice != null)
            db.accountFilmMergeDecisionQueries.get(operationId).executeAsOneOrNull()?.watchlistChoice else null
        if (review?.watchlistConflict == true && watchlistChoice !in setOf("source", "target")) return false
        val chosenWatchlist = if (watchlistChoice == "source") watchlistDirty else targetWatchlistDirty ?: watchlistDirty
        if ((sourceState.isWatched == 1L) != event.sourceWatchedBefore || (targetState.isWatched == 1L) != event.targetWatchedBefore ||
            (watchlistDirty == null && ((sourceState.inWatchlist == 1L) != event.sourceBefore.inWatchlist ||
                event.sourceBefore.inWatchlist && sourceState.addedDate != event.sourceBefore.addedDate)) ||
            (watchlistDirty != null && ((watchlistDirty.inWatchlist == 1L) != (sourceState.inWatchlist == 1L) ||
                watchlistDirty.addedDate != sourceState.addedDate ||
                targetWatchlistDirty == null && watchlistDirty.inWatchlist == 0L && event.targetBefore.inWatchlist ||
                targetWatchlistDirty == null && watchlistDirty.inWatchlist == 1L && event.targetBefore.inWatchlist && event.targetBefore.addedDate != sourceState.addedDate)) ||
            (targetWatchlistDirty == null && ((targetState.inWatchlist == 1L) != event.targetBefore.inWatchlist ||
                event.targetBefore.inWatchlist && targetState.addedDate != event.targetBefore.addedDate)) ||
            (targetWatchlistDirty != null && (targetWatchlistDirty.inWatchlist != targetState.inWatchlist ||
                targetWatchlistDirty.addedDate != targetState.addedDate ||
                watchlistDirty == null && targetWatchlistDirty.inWatchlist == 0L && event.sourceBefore.inWatchlist ||
                watchlistDirty == null && targetWatchlistDirty.inWatchlist == 1L && event.sourceBefore.inWatchlist &&
                    event.sourceBefore.addedDate != targetState.addedDate)) ||
            db.viewingSyncQueries.removed("movie:$sourceLocal").executeAsOne() > 0 ||
            db.viewingSyncQueries.removed("movie:$targetLocal").executeAsOne() > 0) return false
        val candidates = identities.identityCandidates(event.targetAfter.tmdbId?.toString(), event.targetAfter.imdbId, event.targetAfter.letterboxdUri).executeAsList()
        if (candidates.any { it.stableId != sourceLocal && it.stableId != targetLocal }) return false
        fun matches(movieId: Long, localMovie: String, remoteMovie: String, expected: List<RemoteViewing>, allowDirty: Boolean): Boolean {
            val logs = db.movieEntityQueries.getLogsForMovie(movieId).executeAsList()
            val localById = logs.associateBy { stableKey(it.stableId) }
            val byId = expected.associateBy { stableKey(it.id) }
            val extraIds = localById.keys - byId.keys
            return !(extraIds.any { !queuedNewViewing(it, localMovie, origin) } || db.viewingMutationQueries.dirty().executeAsList().any {
                it.movieStableId == localMovie && (!allowDirty || stableKey(it.logStableId) !in byId && stableKey(it.logStableId) !in extraIds)
            }) && byId.all { (logId, old) ->
                val local = localById[logId]
                val baseline = db.viewingRemoteBaselineQueries.get(logId).executeAsOneOrNull() ?: return@all false
                val saved = runCatching { json.decodeFromString<RemoteViewing>(baseline.snapshot) }.getOrNull() ?: return@all false
                val dirty = db.viewingMutationQueries.dirtyOne(logId).executeAsOneOrNull()
                baseline.version == old.version && stableKey(saved.id) == logId && stableKey(saved.ownerId) == stableKey(ownerId) &&
                        stableKey(saved.movieId) == remoteMovie && saved.copy(id = old.id, ownerId = old.ownerId, movieId = old.movieId) == old &&
                        when {
                            dirty?.deleted == 1L -> allowDirty && dirty.movieStableId == localMovie && local == null &&
                                    db.viewingSyncQueries.removed("log:$logId").executeAsOne() > 0

                            local == null -> false
                            dirty == null -> local.watchedDate == old.watchedDate && local.loggedDate == old.loggedDate &&
                                    local.ratedDate == old.ratedDate && local.rating == old.rating && local.review == old.review &&
                                    (local.isRewatch == 1L) == old.rewatch && local.sourceType == old.source &&
                                    sameViewingTimestamp(local.createdAt, old.createdAt) && db.viewingSyncQueries.removed("log:$logId").executeAsOne() == 0L

                            else -> allowDirty && dirty.deleted == 0L && dirty.movieStableId == localMovie &&
                                    dirty.watchedDate == local.watchedDate && dirty.loggedDate == local.loggedDate && dirty.ratedDate == local.ratedDate &&
                                    dirty.rating == local.rating && dirty.review == local.review && dirty.isRewatch == local.isRewatch &&
                                    dirty.sourceType == local.sourceType && sameViewingTimestamp(dirty.createdAt, local.createdAt) &&
                                    db.viewingSyncQueries.removed("log:$logId").executeAsOne() == 0L
                        }
            }
        }
        if (!matches(source.id, sourceLocal, stableKey(event.sourceBefore.id), event.viewingsBefore, true) ||
            !matches(target.id, targetLocal, stableKey(event.targetBefore.id), requireNotNull(event.targetViewingsBefore), true)) return false
        val targetLogs = db.movieEntityQueries.getLogsForMovie(target.id).executeAsList().map { snapshot(it, event.targetBefore) }
        val sourceLogs = db.movieEntityQueries.getLogsForMovie(source.id).executeAsList().map { snapshot(it, event.sourceBefore) }
        val localPlan = AccountFilmMergePreviewer.preview(
            AccountFilmSnapshot(event.targetBefore, targetLogs, true, event.targetWatchedBefore, false),
            AccountFilmSnapshot(event.sourceBefore, sourceLogs, true, event.sourceWatchedBefore, false),
            FilmIdentityAssessment.SAME_FILM)
        if (localPlan.blockers.isNotEmpty()) return false
        val viewingChoice = choice?.third in setOf("keep_both", "source", "target", "combine", "both")
        val overlaps = (plan.reviews + localPlan.reviews).distinct()
        if (!viewingChoice && overlaps.any { overlap ->
                val targetId = overlap.candidateIds.singleOrNull() ?: return@any true
                !sharedChoiceCovers(event, overlap.sourceId, targetId, laterDecisions)
            }) return false
        val sourceListCount = q.listMembershipCount(source.id).executeAsOne()
        val targetCreditCount = q.creditCount(target.id).executeAsOne()
        WatchlistOutbox(db).applyingRemote {
            q.mergeMetadata(source.id, target.id)
            if (choice?.first == "source") q.preferSourceMetadata(source.id, target.id)
            if (review?.creditsDiffer == true && choice?.second == "source") q.clearTargetCredits(target.id)
            if (targetCreditCount == 0L || review?.creditsDiffer == true && choice?.second == "source") q.moveCredits(target.id, source.id)
            q.mergeLists(target.id, source.id)
            check(q.listMembershipCount(target.id).executeAsOne() >= sourceListCount)
            q.moveEnrichment(targetLocal, sourceLocal)
            q.moveSuggestions(target.id, source.id)
            q.moveBackupMaps(targetLocal, sourceLocal)
            q.moveLogs(target.id, source.id)
            q.moveViewingRecords(targetLocal, sourceLocal)
            q.moveRatingRecords(targetLocal, sourceLocal)
            q.moveViewingChanges(targetLocal, sourceLocal)
            if (watchlistChoice == "source" && targetWatchlistDirty != null) identities.clearDirty(targetLocal)
            if (targetWatchlistDirty == null || watchlistChoice == "source") q.moveWatchlistChange(targetLocal, sourceLocal)
            else if (watchlistDirty != null) identities.clearDirty(sourceLocal)
            q.removeSourceIdentity(stableKey(event.sourceBefore.id), sourceLocal)
            q.removeSourceVersion(sourceLocal)
            q.removeSourceMovie(source.id)
            check(identities.localIdentity(stableKey(event.targetAfter.id)).executeAsOneOrNull() == targetLocal)
            db.receiveMissingIdentity(event.targetAfter, targetLocal)
            q.applyState(if (event.targetWatchedAfter == true) 1 else 0,
                chosenWatchlist?.inWatchlist ?: if (event.targetAfter.inWatchlist) 1 else 0,
                if (chosenWatchlist != null) chosenWatchlist.addedDate else event.targetAfter.addedDate, target.id)
            db.watchlistSyncQueries.saveRemoteVersion(targetLocal, event.targetAfter.version)
            val viewingStore = ViewingSyncStore(db, ownerId)
            event.viewingsAfter.forEach(viewingStore::saveBaseline)
            db.accountFilmMergeDecisionQueries.remove(operationId)
            finishOrigin(operationId, origin)
            q.markApplied(operationId)
        }
        return true
    }

    private fun mergeOrigin(operationId: String, event: AccountFilmMergeEvent, sourceLocalId: String): String? {
        val row = db.accountFilmMergeRequestQueries.byOperation(operationId).executeAsOneOrNull() ?: return null
        val request = json.decodeFromString<AccountFilmMergeRequest>(requireNotNull(row.request))
        val logs = (event.viewingsBefore + event.targetViewingsBefore.orEmpty()).map {
            AccountFilmMergeExpectedLog(stableKey(it.id), it.version)
        }.sortedBy { it.id }
        require(stableKey(request.sourceId) == stableKey(event.sourceBefore.id) &&
            stableKey(request.targetId) == stableKey(event.targetBefore.id) &&
            request.sourceVersion == event.sourceBefore.version && request.targetVersion == event.targetBefore.version &&
            request.expectedLogs == logs)
        val original = db.viewingSyncQueries.record(row.recordKey).executeAsOneOrNull()
        return row.recordKey.takeIf { original?.state == "blocked" && original.movieStableId == sourceLocalId && original.logStableId != null }
    }

    private fun finishOrigin(operationId: String, origin: String?) {
        if (origin != null) db.viewingSyncQueries.releaseMergedViewing(origin)
        db.accountFilmMergeRequestQueries.finish(operationId)
    }

    private fun clearSupersededWatchlistRequest(localId: String, retired: WatchlistMovie) {
        val pending = db.watchlistSyncQueries.pendingForMovie(localId).executeAsOneOrNull() ?: return
        val receipt = pending.conflict?.let { json.decodeFromString<WatchlistReply>(it) } ?: return
        if (receipt.status == "conflict" && receipt.movie == retired &&
            db.watchlistDownloadQueries.dirty(localId).executeAsOneOrNull() != null) {
            db.watchlistDownloadQueries.clearPending(localId)
        }
    }

    internal fun mayUploadToSurvivingFilm(remoteId: String, localId: String): Boolean {
        val remote = stableKey(remoteId)
        return db.watchlistDownloadQueries.remoteIdentity(localId).executeAsOneOrNull() == remote && db.accountFilmMergeInboxQueries.appliedPayloads().executeAsList().any { payload ->
            val film = json.decodeFromString<AccountFilmMergeEvent>(payload).targetAfter
            stableKey(film.id) == remote && stableKey(film.ownerId) == stableKey(ownerId) && db.canReceiveIdentity(film, localId)
        }
    }

    internal fun isRetiredFilm(movie: WatchlistMovie): Boolean =
        movie.deletedAt != null && db.accountFilmMergeInboxQueries.held().executeAsList().any {
            json.decodeFromString<AccountFilmMergeEvent>(it.payload).sourceAfter == movie
        }

    internal fun isExpectedViewingMove(before: RemoteViewing,
                                       after: RemoteViewing): Boolean =
        db.accountFilmMergeInboxQueries.held().executeAsList().any { row ->
            val event = json.decodeFromString<AccountFilmMergeEvent>(row.payload)
            event.viewingsBefore.any { it == before } && event.viewingsAfter.any { it == after }
        }

    private fun sharedChoiceCovers(event: AccountFilmMergeEvent, sourceId: String, targetId: String,
                                   laterDecisions: List<ViewingChange>): Boolean {
        val ids = setOf(sourceId, targetId)
        val source = event.viewingsAfter.singleOrNull { stableKey(it.id) == sourceId } ?: return false
        val target = event.targetViewingsBefore?.singleOrNull { stableKey(it.id) == targetId } ?: return false
        if (ids.any { db.viewingMutationQueries.dirtyOne(it).executeAsOneOrNull() != null }) return false
        val movieId = stableKey(event.targetAfter.id)
        val owner = stableKey(ownerId)
        return laterDecisions.any { change ->
            val decision = change.resolution ?: return@any false
            if (!decision.pairChoice || stableKey(change.movie.id) != movieId || stableKey(change.movie.ownerId) != owner) return@any false
            val before = decision.before.associateBy { stableKey(it.id) }
            val resultIds = decision.logs.map { stableKey(it.id) } + decision.retired.map(::stableKey)
            decision.before.size == 2 && before.keys == ids && resultIds.size == 2 && resultIds.toSet() == ids &&
                before.getValue(sourceId).version >= source.version && before.getValue(targetId).version >= target.version &&
                (decision.before + decision.logs).all { stableKey(it.ownerId) == owner && stableKey(it.movieId) == movieId && it.deletedAt == null }
        }
    }

}
