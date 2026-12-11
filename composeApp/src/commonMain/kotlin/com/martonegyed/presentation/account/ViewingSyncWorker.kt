package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.ViewingSyncStore
import com.martonegyed.data.local.account.ViewingPairChoiceStore
import com.martonegyed.data.local.account.ViewingFilmMergeHeld
import com.martonegyed.data.remote.account.ViewingChange
import com.martonegyed.data.remote.account.AccountFilmSnapshotResponse
import com.martonegyed.data.local.account.ViewingBaselineBootstrap
import com.martonegyed.data.local.account.ViewingReviewItem
import com.martonegyed.data.local.account.OutgoingViewingConflict
import com.martonegyed.data.local.account.HeldViewingRecovery
import com.martonegyed.data.local.account.AccountFilmSnapshotPreview
import com.martonegyed.data.local.account.LocalFilmMergeReview
import com.martonegyed.data.local.account.AccountFilmMergeReviewStore
import com.martonegyed.data.local.account.AccountFilmMergeInbox
import com.martonegyed.data.local.account.previewAccountFilmSnapshots
import com.martonegyed.data.local.account.localLibraryChanges
import com.martonegyed.data.remote.account.ViewingRemote
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.FilmIdentifiers
import com.martonegyed.data.remote.account.FilmIdentityEvidence
import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.FilmIdentityEvidenceService
import com.martonegyed.data.remote.account.FilmIdentityDetails
import com.martonegyed.data.remote.account.FilmIdentityDetailsService
import com.martonegyed.data.remote.account.stableKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlin.time.Duration.Companion.milliseconds

data class ViewingSyncStatus(val enabled: Boolean = false, val paused: Boolean = false, val busy: Boolean = false,
    val pending: Long = 0, val blocked: Long = 0, val message: String? = null, val issues: List<String> = emptyList(),
    val reviews: List<ViewingReviewItem> = emptyList(), val missingLookupKeys: Set<String> = emptySet(),
    val supportsRatingSync: Boolean = false, val supportsFilmRestore: Boolean = false, val supportsSelectedViewing: Boolean = false,
    val outgoingFilmReviews: Map<String, OutgoingFilmReview> = emptyMap(), val failed: Boolean = false,
    val failure: SyncFailure? = null, val lastFailure: SyncFailure? = null, val userInitiated: Boolean = false,
    val retrying: Boolean = false, val phase: ViewingSyncPhase = ViewingSyncPhase.IDLE,
    val supportsSelectedRating: Boolean = false, val supportsFilmIdentityUpload: Boolean = false,
    val supportsFilmMergePreview: Boolean = false, val filmMergePreviews: Map<String, OutgoingMergePreview> = emptyMap(),
    val localMergeReviews: List<LocalFilmMergeReview> = emptyList(), val supportsViewingPairChoice: Boolean = false,
    val refreshedPairs: Map<String, ViewingPairChoiceStore.Refresh> = emptyMap(), val supportsAccountFilmMerge: Boolean = false)

data class OutgoingFilmOption(val movie: WatchlistMovie, val selectable: Boolean, val evidence: FilmIdentityEvidence? = null, val details: FilmIdentityDetails? = null)
data class OutgoingFilmReview(val conflict: OutgoingViewingConflict, val options: List<OutgoingFilmOption>, val localIdentifiers: FilmIdentifiers? = null, val localDetails: FilmIdentityDetails? = null)
data class OutgoingMergePreview(val targetId: String, val review: OutgoingFilmReview, val pendingWork: Boolean,
    val snapshot: AccountFilmSnapshotPreview, val response: AccountFilmSnapshotResponse, val evidence: FilmIdentityAssessment)

class ViewingSyncWorker(private val store: ViewingSyncStore, remote: ViewingRemote,
    lifetime: LibraryLifetime, dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val syncPause: SyncPause? = null, private val identityEvidence: FilmIdentityEvidenceService? = null,
    private val identityDetails: FilmIdentityDetailsService? = null) {
    private val scope = CoroutineScope(lifetime.job + dispatcher)
    private val retryingCount = MutableStateFlow(0)
    private val remote = DiagnosedViewingRemote(remote,
        canRetry = { !pauseRequested.value && syncPause?.allowed() != false },
        onRetry = { active ->
            retryingCount.update { (it + if (active) 1 else -1).coerceAtLeast(0) }
            mutable.update { it.copy(retrying = retryingCount.value > 0) }
        })
    private val lock = Mutex()
    private val backupGate = BackupSyncGate()
    private val baselineBootstrap = ViewingBaselineBootstrap(store)
    private val diagnostics = ViewingSyncDiagnostics()
    private val mutable = MutableStateFlow(ViewingSyncStatus())
    val state = mutable.asStateFlow()
    private var started = false
    private var waitingAfterFailure = false
    private var failureMessage: String? = null
    private var failure: SyncFailure? = null
    private var lastFailure: SyncFailure? = null
    private var userInitiated = false
    private val refreshedPairs = mutableMapOf<String, ViewingPairChoiceStore.Refresh>()
    private val missingLookups = mutableMapOf<String, ViewingReviewItem>()
    private val outgoingLookups = mutableMapOf<String, OutgoingFilmReview>()
    private val mergePreviews = mutableMapOf<String, OutgoingMergePreview>()
    private var completeViewing: Boolean? = null
    internal var supportsBackupMutations = false
        private set
    private var supportsFilmRestore = false
    private var supportsSelectedViewing = false
    private var completeSelectedViewing = false
    private var selectedRating = false
    private var filmIdentityUpload = false
    private var filmMergePreview = false
    private var viewingPairChoice = false
    private var accountFilmMerge = false
    private val pauseRequested = MutableStateFlow(false)
    private val remoteWake = Channel<Unit>(Channel.CONFLATED)
    private var currentPhase = ViewingSyncPhase.IDLE
    internal suspend fun <T> exclusiveForBackup(action: suspend () -> T): T = backupGate.checkpoint { action() }
    fun start() {
        if (started) return
        started = true
        scope.launch {
            for (signal in remoteWake) {
                delay(300.milliseconds)
                guarded {
                    if (!waitingAfterFailure && !pauseRequested.value && store.control.enabled == 1L && store.control.paused == 0L) sync()
                }
            }
        }
        scope.launch {
            store.db.localLibraryChanges().conflate().collect {
                delay(300.milliseconds)
                guarded {
                    if (!waitingAfterFailure && !pauseRequested.value && store.control.enabled == 1L &&
                        store.control.paused == 0L && store.pending > 0) sync()
                }
            }
        }
        scope.launch {
            while (isActive) {
                guarded { if (store.control.enabled == 1L && store.control.paused == 0L) sync() else publish() }
                delay(30_000.milliseconds)
            }
        }
        if (viewingSyncDiagnosticsEnabled()) scope.launch {
            while (isActive) {
                delay(15_000.milliseconds)
                val status = mutable.value
                if (status.busy && status.phase != ViewingSyncPhase.IDLE) {
                    backupGate.checkpoint {
                        val current = mutable.value
                        if (current.busy && current.phase != ViewingSyncPhase.IDLE) {
                            val counts = store.queueCounts()
                            if (current.pending != counts.pending) mutable.update {
                                if (it.busy && it.phase == current.phase) it.copy(pending = counts.pending) else it
                            }
                            diagnostics.heartbeat(current.phase, counts)
                        }
                    }
                }
            }
        }
    }
    private fun publish(busy: Boolean = false, message: String? = mutable.value.message) {
        val control = store.control
        val reviews = store.resolution.items()
        val missing = missingLookups.filter { (key, value) -> reviews.any { it.key == key && it == value } }.keys.toSet()
        val outgoing = outgoingLookups.filter { (key, value) ->
            (if (key.startsWith("rating:")) store.selectedRatings.conflict(key) else store.resolution.outgoingConflict(key)) == value.conflict &&
                (value.localIdentifiers == null || store.filmIdentifiers(value.conflict.localMovieId) == value.localIdentifiers)
        }
        val visibleMessage = if (waitingAfterFailure) failureMessage ?: message else message
        if (!busy) currentPhase = ViewingSyncPhase.IDLE
        val counts = store.queueCounts()
        val previews = mergePreviews.filter { (key, value) -> outgoing[key] == value.review &&
            runCatching { store.hasOtherMergePendingWork(value.review.conflict) == value.pendingWork }.getOrDefault(false) }
        val mergeReviews = AccountFilmMergeReviewStore(store.db).reviews()
        mutable.value = ViewingSyncStatus(control.enabled == 1L, control.paused == 1L, busy, counts.pending, counts.blocked, visibleMessage, store.issues(), reviews, missing, supportsBackupMutations, supportsFilmRestore, supportsSelectedViewing, outgoing, waitingAfterFailure, failure, lastFailure, userInitiated, retryingCount.value > 0, currentPhase, selectedRating, filmIdentityUpload, filmMergePreview, previews, mergeReviews, viewingPairChoice, refreshedPairs.filter { (key, value) ->
            store.viewingPairChoices.refreshKey(key.removePrefix("pair:"))?.let { it.first == value.operationId && it.second == value.issue } == true
        }, accountFilmMerge)
        diagnostics.phase(currentPhase, counts)
    }
    private fun setPhase(phase: ViewingSyncPhase) {
        if (currentPhase != phase) {
            currentPhase = phase
            publish(busy = true, message = null)
        }
    }
    private suspend fun guarded(enabling: Boolean = false, userAction: Boolean = false, block: suspend () -> Unit) = lock.withLock { backupGate.local(this@ViewingSyncWorker) {
        userInitiated = enabling || userAction
        try { block() }
        catch (error: CancellationException) { runCatching { diagnostics.interrupted(ViewingSyncDiagnosticEvent.CANCELLED, currentPhase, store.queueCounts()) }; throw error }
        catch (_: SyncPausedException) {
            runCatching { diagnostics.interrupted(ViewingSyncDiagnosticEvent.PAUSED, currentPhase, store.queueCounts()) }
            publish(message = if (syncPause?.state?.value?.paused == true) "Sync is paused. Resume it in Sync preferences to continue." else "Connect to Wi-Fi or change your sync preferences to continue.")
        }
        catch (_: ViewingFilmMergeHeld) {
            waitingAfterFailure = false
            failureMessage = null
            failure = null
            publish(message = "Viewing sync will continue after the pending film merge is reconciled.")
        }
        catch (error: Exception) {
            runCatching { diagnostics.interrupted(ViewingSyncDiagnosticEvent.FAILED, currentPhase, store.queueCounts()) }
            waitingAfterFailure = true
            failure = classifySyncFailure(error, duringEnable = enabling && store.control.enabled != 1L)
            lastFailure = failure
            failureMessage = failure?.message()
            publish(message = failureMessage)
        }
        finally { remote.flushUploadTimings(); userInitiated = false; mutable.value = mutable.value.copy(userInitiated = false) }
    } }
    fun enable() { scope.launch { guarded(enabling = true) {
        currentPhase = ViewingSyncPhase.CHECKING
        publish(busy = true, message = null)
        val cursor = store.control.revision
        completeViewing = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }.completeViewing
        store.enable()
        sync()
    } } }
    fun retry() { scope.launch { guarded { if (store.control.enabled == 1L && store.control.paused == 0L) sync() } } }
    fun retryFromUser() {
        if (mutable.value.enabled) scope.launch { guarded(userAction = true) { if (store.control.enabled == 1L && store.control.paused == 0L) sync() } }
        else if (mutable.value.failure?.duringEnable == true) enable()
    }
    fun saveLocalFilmMergeReview(review: LocalFilmMergeReview, metadataChoice: String, creditsChoice: String, viewingChoice: String, watchlistChoice: String?) {
        scope.launch { guarded(userAction = true) {
            AccountFilmMergeReviewStore(store.db).save(review, metadataChoice, creditsChoice, viewingChoice, watchlistChoice)
            val applied = AccountFilmMergeInbox(store.db, store.ownerId).reconcileUnchangedSource(review.operationId)
            publish(message = if (applied) "Film details reconciled on this device." else "Choices saved. Other changes still need review before the films can be combined.")
            if (applied && store.control.enabled == 1L && store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }
    internal fun notifyRemoteChange() { remoteWake.trySend(Unit) }
    fun retryBaseline() { scope.launch { guarded {
        if (store.control.enabled != 1L) return@guarded
        store.db.viewingBaselineBootstrapQueries.restart()
        if (store.control.paused == 1L || pauseRequested.value) {
            publish(message = "Resume viewing sync to search for the shared version.")
        } else {
            sync()
            if (baselineBootstrap.state.complete == 0L) publish(message = "The shared history could not be checked yet. Your changes remain on this device.")
        }
    } } }
    fun resolveSharedPair(key: String, shown: com.martonegyed.data.local.account.SharedPairReview, keepCopies: Boolean) {
        scope.launch { guarded(userAction = true) {
            store.resolution.resolveSharedPair(key, shown, keepCopies)
            publish(message = "Shared decision applied to this device.")
            if (store.control.enabled == 1L && store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }

    fun inspectViewingPair(key: String) {
        scope.launch { guarded(userAction = true) {
            val id = key.removePrefix("pair:")
            val before = store.viewingPairChoices.refreshKey(id)
            if (before == null) {
                publish(message = "This decision may already have synced. Resolve the other pending review first; no data was discarded.")
                return@guarded
            }
            publish(busy = true, message = null)
            if (store.control.enabled == 1L && store.control.paused == 0L && !pauseRequested.value) downloadHistory()
            if (store.viewingPairChoices.refreshKey(id) != before) {
                publish(message = "The account decision has already changed. Reopen the review to see what remains.")
                return@guarded
            }
            val source = backupGate.network(this@ViewingSyncWorker) { remote.findViewing(before.third.first) }
            val target = backupGate.network(this@ViewingSyncWorker) { remote.findViewing(before.third.second) }
            check(store.viewingPairChoices.refreshKey(id) == before) { "The decision changed; refresh it again." }
            val refresh = ViewingPairChoiceStore.Refresh(before.first, before.second, source, target)
            refreshedPairs[key] = refresh.copy(obsolete = store.viewingPairChoices.isObsolete(id, refresh))
            publish(message = if (refreshedPairs.getValue(key).obsolete)
                "These entries can no longer be resolved as a pair. You can close this decision without removing any viewings."
                else "Compare the current account viewings before choosing.")
        } }
    }

    fun closeObsoleteViewingPair(key: String) {
        scope.launch { guarded(userAction = true) {
            val shown = refreshedPairs[key] ?: return@guarded
            store.viewingPairChoices.closeObsolete(key.removePrefix("pair:"), shown)
            refreshedPairs.remove(key)
            publish(message = "Previous viewing decision closed.")
        } }
    }

    fun saveViewingPair(key: String, choice: String) {
        scope.launch { guarded(userAction = true) {
            val shown = refreshedPairs[key] ?: return@guarded
            val result = runCatching { store.viewingPairChoices.saveRefreshed(key.removePrefix("pair:"), shown, choice) }
            if (result.isFailure) {
                publish(message = result.exceptionOrNull()?.message ?: "The viewings changed. Refresh and review them again.")
                return@guarded
            }
            refreshedPairs.remove(key)
            publish(message = "Choice saved. It will sync after the latest versions are checked.")
            if (store.control.enabled == 1L && store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }

    fun inspectBaseline(key: String) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            val current = store.resolution.items().singleOrNull { it.key == key }
            check(current == shown && shown.canFindSharedVersion) { "This entry changed; reopen review." }
            publish(busy = true, message = null)
            val id = current?.local?.id ?: when {
                key.startsWith("baseline:") -> key.removePrefix("baseline:")
                key.startsWith("mutation:") -> key.removePrefix("mutation:")
                else -> key.removePrefix("backup:log:")
            }
            val lookup = backupGate.network(this@ViewingSyncWorker) { remote.findViewing(id) }
            currentCoroutineContext().ensureActive()
            if (lookup == null) {
                check(store.resolution.items().singleOrNull { it.key == key } == shown) { "This entry changed; reopen review." }
                missingLookups[key] = shown
                publish(message = "No shared viewing with this identity was found. The local change is still saved.")
            } else {
                missingLookups.remove(key)
                store.resolution.stageLookup(shown, lookup)
                publish(message = "Shared viewing found. Review the two versions before choosing.")
            }
        } }
    }
    fun addMissingViewing(key: String) {
        scope.launch { guarded {
            val shown = missingLookups[key] ?: return@guarded
            store.resolution.queueMissingAddition(shown, supportsBackupMutations)
            missingLookups.remove(key)
            publish(message = "The entry is queued for your account. A conflicting server entry will be held for review.")
            if (store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }
    fun discardMissingBackupReview(key: String) {
        scope.launch { guarded {
            val shown = missingLookups[key] ?: return@guarded
            store.resolution.discardMissingBackupReview(shown)
            missingLookups.remove(key)
            publish(message = "The backup review was dismissed. A viewing received later can still appear in your library.")
        } }
    }
    fun stopMissingDeletion(key: String) {
        scope.launch { guarded {
            val shown = missingLookups[key] ?: return@guarded
            store.resolution.stopMissingDeletion(shown)
            missingLookups.remove(key)
            publish(message = "The deletion is no longer queued. A later shared copy will still be held for review.")
        } }
    }
    fun checkImportedRatingDeletions() {
        scope.launch { guarded(userAction = true) {
            if (store.control.paused == 1L || pauseRequested.value) {
                publish(message = "Resume viewing sync to check the imported rating deletions.")
                return@guarded
            }
            val candidates = store.resolution.missingImportedRatingDeletions()
            if (candidates.isEmpty()) return@guarded
            publish(busy = true, message = "Checking ${candidates.size} imported rating deletions…")
            var checked = 0
            var cleared = 0
            var accountCopies = 0
            for (batch in candidates.chunked(50)) {
                if (pauseRequested.value || syncPause?.allowed() == false) throw SyncPausedException()
                val ids = batch.map { it.logStableId }
                val present = backupGate.network(this@ViewingSyncWorker) { remote.existingViewingIds(ids) }
                currentCoroutineContext().ensureActive()
                check(ids.containsAll(present)) { "The account returned unexpected viewing IDs." }
                cleared += store.resolution.clearAbsentImportedRatingDeletions(batch.filterNot { it.logStableId in present })
                accountCopies += present.size
                checked += batch.size
                mutable.update { it.copy(message = "Checked $checked of ${candidates.size} imported rating deletions…") }
            }
            publish(message = "Cleared $cleared deletion requests. $accountCopies entries have an account copy.")
        } }
    }
    fun restoreDeletedFilm(key: String) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            check(supportsFilmRestore) { "This account's server does not yet support restoring deleted films." }
            store.resolution.queueFilmRestore(shown)
            publish(message = "Film restoration is queued. The viewing will still need review afterwards.")
            if (store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }
    fun linkReviewFilm(key: String, filmId: String) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            store.resolution.linkFilm(shown, filmId)
            publish(message = "Films linked on this device. Review the viewing before choosing a version.")
        } }
    }
    fun inspectOutgoingFilm(key: String) {
        scope.launch { guarded {
            val conflict = (if (key.startsWith("rating:")) store.selectedRatings.conflict(key) else store.resolution.outgoingConflict(key))
                ?: error("This upload changed; reopen review.")
            publish(busy = true, message = null)
            val receipt = backupGate.network(this@ViewingSyncWorker) {
                if (key.startsWith("rating:")) remote.appendRating(requireNotNull(store.selectedRatings.original(key)))
                else remote.append(conflict.addition)
            }
            currentCoroutineContext().ensureActive()
            check(receipt.status == "identity_conflict") { "The recorded server result is not an identity conflict; this upload remains held." }
            val identifiers = requireNotNull(store.filmIdentifiers(conflict.localMovieId)) { "This local film is unavailable; reopen review." }
            val candidates = backupGate.network(this@ViewingSyncWorker) { remote.findFilmCandidates(conflict.addition, conflict.currentRemoteId) }
            val detailCache = mutableMapOf<Long, FilmIdentityDetails?>()
            suspend fun details(id: Long?): FilmIdentityDetails? {
                if (id == null || identityDetails == null) return null
                if (!detailCache.containsKey(id)) detailCache[id] = backupGate.network(this@ViewingSyncWorker) { identityDetails.get(id) }
                return detailCache[id]
            }
            val options = candidates.mapIndexed { index, movie ->
                val evidence = identityEvidence?.let { service ->
                    backupGate.network(this@ViewingSyncWorker) {
                        service.compare(identifiers, FilmIdentifiers(movie.tmdbId, movie.imdbId, movie.letterboxdUri))
                    }
                }
                val display = if (index < 12) details(movie.tmdbId ?: evidence?.secondTmdbId) else null
                OutgoingFilmOption(movie, if (key.startsWith("rating:")) store.selectedRatings.selectable(conflict, movie) else store.resolution.mayChooseOutgoingFilm(conflict, movie), evidence, display)
            }
            val localDetails = details(identifiers.tmdbId ?: options.firstOrNull()?.evidence?.firstTmdbId)
            check((if (key.startsWith("rating:")) store.selectedRatings.conflict(key) else store.resolution.outgoingConflict(key)) == conflict &&
                store.filmIdentifiers(conflict.localMovieId) == identifiers) { "This upload or its film identifiers changed; reopen review." }
            outgoingLookups[key] = OutgoingFilmReview(conflict, options, identifiers, localDetails)
            publish(message = if (options.isEmpty()) "No matching account films were found. This upload remains pending." else "Choose the matching account film, or decide later.")
        } }
    }
    fun previewOutgoingMerge(key: String, targetId: String) {
        scope.launch { guarded(userAction = true) {
            check(filmMergePreview) { "This account's server does not yet support film merge previews." }
            val review = outgoingLookups[key] ?: error("Find the account films again before checking them.")
            val sourceId = requireNotNull(review.conflict.currentRemoteId)
            val source = requireNotNull(review.options.singleOrNull { stableKey(it.movie.id) == stableKey(sourceId) }) { "The linked account film is unavailable; find the films again." }.movie
            val target = requireNotNull(review.options.singleOrNull { stableKey(it.movie.id) == stableKey(targetId) }) { "The selected account film is unavailable; find the films again." }.movie
            check(stableKey(source.id) != stableKey(target.id))
            publish(busy = true, message = null)
            val evidence = identityEvidence?.let { service ->
                backupGate.network(this@ViewingSyncWorker) {
                    service.compare(FilmIdentifiers(source.tmdbId, source.imdbId, source.letterboxdUri),
                        FilmIdentifiers(target.tmdbId, target.imdbId, target.letterboxdUri))
                }.assessment
            } ?: FilmIdentityAssessment.UNVERIFIED
            val response = backupGate.network(this@ViewingSyncWorker) { remote.filmMergeSnapshots(target.id, source.id) }
            currentCoroutineContext().ensureActive()
            check(outgoingLookups[key] == review && store.filmIdentifiers(review.conflict.localMovieId) == review.localIdentifiers) { "This upload changed; find the films again." }
            check(response.films.singleOrNull { stableKey(it.film.id) == stableKey(source.id) }?.film == source &&
                response.films.singleOrNull { stableKey(it.film.id) == stableKey(target.id) }?.film == target) { "An account film changed; find the films again." }
            val pending = store.hasOtherMergePendingWork(review.conflict)
            val preview = previewAccountFilmSnapshots(response, store.ownerId, target.id, source.id, evidence, pending)
            mergePreviews[key] = OutgoingMergePreview(target.id, review, pending, preview, response, evidence)
            publish(message = "Film comparison is ready. No data has been changed.")
        } }
    }
    fun queueAccountFilmMerge(shown: OutgoingMergePreview) {
        scope.launch { guarded(userAction = true) {
            check(accountFilmMerge) { "The account does not support merging films yet." }
            val key = shown.review.conflict.key
            check(key.startsWith("log:") && mergePreviews[key] == shown && outgoingLookups[key] == shown.review) {
                "The comparison changed. Refresh the film details before merging."
            }
            store.filmMergeRequests.prepare(shown.review.conflict, shown.response, shown.targetId, shown.evidence)
            mergePreviews.remove(key)
            publish(message = "Film merge saved. It will run when sync is available.")
            if (store.control.enabled == 1L && store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }

    fun chooseOutgoingFilm(key: String, filmId: String) {
        scope.launch { guarded {
            val review = outgoingLookups[key] ?: return@guarded
            check(review.localIdentifiers == null || store.filmIdentifiers(review.conflict.localMovieId) == review.localIdentifiers) { "The local film identifiers changed; search again." }
            val selected = review.options.singleOrNull { stableKey(it.movie.id) == stableKey(filmId) && it.selectable }
                ?: error("This film is no longer available for selection.")
            publish(busy = true, message = null)
            val receipt = backupGate.network(this@ViewingSyncWorker) {
                if (key.startsWith("rating:")) remote.appendRating(requireNotNull(store.selectedRatings.original(key)))
                else remote.append(review.conflict.addition)
            }
            check(receipt.status == "identity_conflict") { "The server result changed; review the upload again." }
            val fresh = backupGate.network(this@ViewingSyncWorker) { remote.findFilmCandidates(review.conflict.addition, review.conflict.currentRemoteId) }.singleOrNull { stableKey(it.id) == stableKey(filmId) }
            check(fresh == selected.movie && (review.localIdentifiers == null || store.filmIdentifiers(review.conflict.localMovieId) == review.localIdentifiers)) { "The film identifiers changed; search again before choosing." }
            if (key.startsWith("rating:")) store.selectedRatings.choose(review.conflict, selected.movie)
            else store.resolution.chooseOutgoingFilm(review.conflict, selected.movie)
            outgoingLookups.remove(key)
            publish(message = "The film choice is saved. You can queue it when the server supports the version check.")
        } }
    }
    fun saveFilmIdentityChoice(key: String, filmId: String?) {
        scope.launch { guarded {
            val review = outgoingLookups[key] ?: error("Find the account films again before choosing.")
            check(review.localIdentifiers == null || store.filmIdentifiers(review.conflict.localMovieId) == review.localIdentifiers) { "The local film identifiers changed; search again." }
            check(review.conflict.addition.logId != null) { "This choice currently requires a viewing or rating entry." }
            publish(busy = true, message = null)
            val receipt = backupGate.network(this@ViewingSyncWorker) {
                if (key.startsWith("rating:")) remote.appendRating(requireNotNull(store.selectedRatings.original(key)))
                else remote.append(review.conflict.addition)
            }
            check(receipt.status == "identity_conflict") { "The server result changed; review the upload again." }
            val fresh = backupGate.network(this@ViewingSyncWorker) {
                remote.findFilmCandidates(review.conflict.addition, review.conflict.currentRemoteId)
            }
            val sourceId = review.conflict.currentRemoteId
            val source = sourceId?.let { id -> fresh.singleOrNull { stableKey(it.id) == stableKey(id) }
                ?: error("The linked account film is unavailable; search again later.") }
            source?.let { current ->
                val shown = review.options.singleOrNull { stableKey(it.movie.id) == stableKey(current.id) }?.movie
                check(current == shown) { "The linked account film changed; search again before choosing." }
            }
            val target = filmId?.let { id ->
                val shown = review.options.singleOrNull { stableKey(it.movie.id) == stableKey(id) }?.movie
                    ?: error("This film is no longer available for selection.")
                val current = fresh.singleOrNull { stableKey(it.id) == stableKey(id) }
                check(current == shown) { "The account film changed; search again before choosing." }
                shown
            }
            check(review.localIdentifiers == null || store.filmIdentifiers(review.conflict.localMovieId) == review.localIdentifiers) { "The local film identifiers changed; search again." }
            store.filmIdentityDecisions.save(review.conflict, source, target,
                if (target == null) store.filmIdentityDecisions.newMovieId() else null)
            outgoingLookups.remove(key)
            publish(message = "Your film choice is saved. This entry remains held for review.")
        } }
    }

    fun clearFilmIdentityChoice(key: String) {
        scope.launch { guarded {
            store.filmIdentityDecisions.remove(key)
            publish(message = "The saved film choice was removed; the entry remains pending.")
        } }
    }

    fun queueFilmIdentityChoice(key: String) {
        scope.launch { guarded {
            check(filmIdentityUpload) { "This account does not yet support this upload." }
            val choice = requireNotNull(store.filmIdentityDecisions.get(key))
            check(choice.source == null && choice.separateMovieId != null) { "The existing film link needs additional reconciliation." }
            store.filmIdentityDecisions.prepare(key)
            publish(message = "The film choice is queued to sync.")
            if (store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }
    fun queueSelectedViewing(key: String) {
        scope.launch { guarded {
            if (key.startsWith("rating:")) {
                check(selectedRating) { "This account's server does not yet support version-checked rating selection." }
                store.selectedRatings.enqueue(key)
            } else {
                check(supportsSelectedViewing) { "This account's server does not yet support version-checked film selection." }
                store.selectedUploads.queue(key, completeSelectedViewing)
            }
            publish(message = "The selected-film upload is queued.")
            if (store.control.paused == 0L && !pauseRequested.value) sync()
        } }
    }
    fun applySharedWatched(key: String) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            store.resolution.applySharedWatched(shown)
            publish(message = "The account's watched status was added on this device.")
        } }
    }
    fun resolve(key: String, choice: String, candidateId: String? = null) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            val current = store.resolution.items().firstOrNull { it.key == key }
            if (current == null || current.queued) {
                publish()
            } else if (current != shown || candidateId != null && current.candidates.none { it.id == candidateId }) {
                publish(message = "This viewing changed. Reopen review to compare the latest versions.")
            } else if (!supportsBackupMutations && current.incoming?.let {
                    it.watchedDate == null && it.source.uppercase() in setOf("RATINGS", "MANUAL_RATING")
                } == true) {
                publish(message = "This account's server is not ready to resolve standalone ratings yet. The entry remains saved.")
            } else {
                store.resolution.enqueue(key, choice, candidateId)
                publish(message = null)
                if (store.control.paused == 0L) sync()
            }
        } }
    }
    fun pause(value: Boolean) {
        pauseRequested.value = value
        scope.launch { guarded { store.pause(value); publish(); if (!value && store.control.enabled == 1L) sync() } }
    }
    private suspend fun verifyOriginalAddition(candidate: HeldViewingRecovery): Boolean {
        if (candidate.before.version != 1L || candidate.before.deletedAt != null) return false
        var cursor = 0L
        repeat(20) {
            val page = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
            var previous = cursor
            for (change in page.changes) {
                require(change.revision > previous)
                previous = change.revision
                if (change.revision >= candidate.revision) return false
                if (change.log == candidate.before &&
                    stableKey(change.movie.ownerId) == stableKey(candidate.before.ownerId) &&
                    stableKey(change.movie.id) == stableKey(candidate.before.movieId)) return true
            }
            require(page.nextRevision == previous)
            if (page.changes.isEmpty() || previous <= cursor) return false
            cursor = previous
        }
        return false
    }
    private suspend fun downloadHistory(): Boolean {
        while (store.control.paused == 0L && !pauseRequested.value) {
            setPhase(ViewingSyncPhase.CHECKING)
            val cursor = store.control.revision
            val page = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
            currentCoroutineContext().ensureActive()
            completeViewing = page.completeViewing
            supportsBackupMutations = page.mutationProtocol >= 1
            supportsFilmRestore = page.mutationProtocol >= 2
            supportsSelectedViewing = page.mutationProtocol >= 3
            completeSelectedViewing = page.completeSelectedViewing
            selectedRating = page.selectedRating
            filmIdentityUpload = page.filmIdentityUpload
            filmMergePreview = page.filmMergePreview
            viewingPairChoice = page.viewingPairChoice
            accountFilmMerge = page.accountFilmMerge
            if (page.mutationProtocol >= 1) {
                baselineBootstrap.start()
                while (baselineBootstrap.state.complete == 0L && !pauseRequested.value && store.control.paused == 0L) {
                    setPhase(ViewingSyncPhase.PREPARING)
                    val cursor = baselineBootstrap.state.cursor
                    val historical = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
                    currentCoroutineContext().ensureActive()
                    baselineBootstrap.apply(historical)
                }
                if (pauseRequested.value || store.control.paused != 0L) break
                store.backupReconciliation.reconcile(store.ownerId, true)
            }
            try {
                store.apply(page)
            } catch (held: ViewingFilmMergeHeld) {
                val uploadedAdditions = finishFrozenAdditions()
                if (finishFrozenMutations() || uploadedAdditions) continue
                val row = store.db.accountFilmMergeInboxQueries.get(held.operationId).executeAsOne()
                val review = AccountFilmMergeReviewStore(store.db).review(held.operationId)
                if (row.watchlistSeen != 1L || !viewingPairChoice || review?.viewingConflicts?.isEmpty() == true ||
                    page.changes.size < 100) throw held
                val filmId = page.changes.single { it.revision == held.revision }.movie.id
                val decisions = findLaterViewingDecisions(page.nextRevision, stableKey(filmId))
                store.apply(page.copy(changes = page.changes.filter { it.revision > store.control.revision }), decisions)
            }
            if (store.control.revision < page.nextRevision) {
                finishFrozenMutations()
                return false
            }
            if (page.changes.size < 100) break
        }
        return true
    }

    private suspend fun finishFrozenAdditions(): Boolean {
        var processed = false
        while (store.control.paused == 0L && !pauseRequested.value) {
            val frozen = store.nextFrozenAddition() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.append(frozen.second) }
            currentCoroutineContext().ensureActive()
            store.acknowledge(frozen.first, frozen.second, reply)
            processed = true
        }
        while (supportsBackupMutations && store.control.paused == 0L && !pauseRequested.value) {
            val frozen = store.ratings.nextFrozenRating() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_RATINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.appendRating(frozen) }
            currentCoroutineContext().ensureActive()
            store.ratings.acknowledge(frozen, reply)
            processed = true
        }
        return processed
    }

    private suspend fun finishFrozenMutations(): Boolean {
        var processed = false
        while (store.control.paused == 0L && !pauseRequested.value) {
            val frozen = store.uploads.nextFrozen() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_CHANGES)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.mutate(frozen) }
            currentCoroutineContext().ensureActive()
            store.uploads.acknowledge(frozen, reply)
            processed = true
        }
        return processed
    }

    private suspend fun findLaterViewingDecisions(after: Long, filmId: String): List<ViewingChange> {
        val decisions = mutableListOf<ViewingChange>()
        var cursor = after
        while (store.control.paused == 0L && !pauseRequested.value) {
            val page = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
            currentCoroutineContext().ensureActive()
            var previous = cursor
            for (change in page.changes) {
                require(change.revision > previous)
                previous = change.revision
                if (change.resolution?.pairChoice == true && stableKey(change.movie.id) == filmId) decisions += change
            }
            require(page.nextRevision == previous)
            if (page.changes.size < 100) return decisions
            cursor = previous
        }
        return decisions
    }

    private suspend fun sendAccountFilmMerge(): Boolean {
        if (store.control.paused != 0L || pauseRequested.value) return false
        val request = store.filmMergeRequests.next() ?: return false
        setPhase(ViewingSyncPhase.RESOLVING_REVIEWS)
        val reply = backupGate.network(this@ViewingSyncWorker) { remote.mergeAccountFilms(request) }
        currentCoroutineContext().ensureActive()
        if (store.filmMergeRequests.acknowledge(request, reply)) return true
        publish(busy = true, message = "The account films changed. Refresh the film comparison before trying again.")
        return false
    }

    private suspend fun sync() {
        if (syncPause?.allowed() == false) { publish(); return }
        currentPhase = ViewingSyncPhase.CHECKING
        publish(busy = true, message = null)
        if (completeViewing == null && store.db.viewingSyncQueries.pendingCount().executeAsOne() > 0) {
            val cursor = store.control.revision
            val capabilities = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
            completeViewing = capabilities.completeViewing
            accountFilmMerge = capabilities.accountFilmMerge
        }
        if (accountFilmMerge) {
            sendAccountFilmMerge()
            if (!downloadHistory()) {
                publish(message = null)
                return
            }
        }
        while (store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, addition) = store.next(completeViewing == true) ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.append(addition) }
            currentCoroutineContext().ensureActive()
            store.acknowledge(key, addition, reply)
            publish(busy = true, message = null)
        }
        if (!accountFilmMerge && !downloadHistory()) {
            waitingAfterFailure = false
            failureMessage = null
            failure = null
            publish(message = null)
            return
        }
        if (accountFilmMerge && sendAccountFilmMerge() && !downloadHistory()) {
            publish(message = null)
            return
        }
        val supportsMutations = supportsBackupMutations
        for (candidate in store.resolution.recoverableMissingViewings().take(10)) {
            if (store.control.paused != 0L || pauseRequested.value) break
            try {
                val lookup = backupGate.network(this@ViewingSyncWorker) { remote.findViewing(candidate.key.removePrefix("log:")) }
                currentCoroutineContext().ensureActive()
                if (lookup != null) {
                    val verified = verifyOriginalAddition(candidate)
                    currentCoroutineContext().ensureActive()
                    store.resolution.recoverMissingViewing(candidate, lookup, verified)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
            }
        }
        if (supportsMutations && store.control.paused == 0L && !pauseRequested.value) {
            if (store.pending > 0) setPhase(ViewingSyncPhase.PREPARING)
            store.ratings.seed()
            store.personalSeed.seedExisting()
        }
        while (filmIdentityUpload && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.filmIdentityDecisions.nextUnlinked() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.appendSeparate(requireNotNull(request.separate)) }
            currentCoroutineContext().ensureActive()
            store.filmIdentityDecisions.acknowledgeUnlinked(key, request, reply)
            publish(busy = true, message = null)
        }
        while (selectedRating && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.selectedRatings.next() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.appendSelectedRating(request) }
            currentCoroutineContext().ensureActive()
            store.selectedRatings.acknowledge(key, request, reply)
            publish(busy = true, message = null)
        }
        while (supportsSelectedViewing && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.selectedUploads.next() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.appendSelected(request) }
            currentCoroutineContext().ensureActive()
            store.selectedUploads.acknowledge(key, request, reply)
            publish(busy = true, message = null)
        }
        while (supportsFilmRestore && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.resolution.nextFilmRestore() ?: break
            setPhase(ViewingSyncPhase.RESOLVING_REVIEWS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.restoreFilm(request) }
            currentCoroutineContext().ensureActive()
            store.resolution.acknowledgeFilmRestore(key, request, reply)
            publish(busy = true, message = null)
        }
        store.resolution.prepareAutomatic()
        while (store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.resolution.next() ?: break
            setPhase(ViewingSyncPhase.RESOLVING_REVIEWS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.resolve(request) }
            currentCoroutineContext().ensureActive()
            store.resolution.acknowledge(key, request, reply)
            publish(busy = true, message = null)
        }
        while (supportsMutations && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.deletedResolution.next() ?: break
            setPhase(ViewingSyncPhase.RESOLVING_REVIEWS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.resolveDeleted(request) }
            currentCoroutineContext().ensureActive()
            store.deletedResolution.acknowledge(key, request, reply)
            publish(busy = true, message = null)
        }
        while (supportsMutations && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val request = store.ratings.next() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_RATINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.appendRating(request) }
            currentCoroutineContext().ensureActive()
            store.ratings.acknowledge(request, reply)
            publish(busy = true, message = null)
        }
        while (supportsMutations && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val request = store.uploads.next() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_CHANGES)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.mutate(request) }
            currentCoroutineContext().ensureActive()
            store.uploads.acknowledge(request, reply)
            publish(busy = true, message = null)
        }
        while (viewingPairChoice && store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, request) = store.viewingPairChoices.next() ?: break
            setPhase(ViewingSyncPhase.RESOLVING_REVIEWS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.resolveViewingPair(request) }
            currentCoroutineContext().ensureActive()
            store.viewingPairChoices.acknowledge(key, request, reply)
            publish(busy = true, message = null)
        }
        if (pauseRequested.value) store.pause(true)
        if (!pauseRequested.value && store.control.paused == 0L) {
            waitingAfterFailure = false
            failureMessage = null
            failure = null
        }
        publish(message = null)
    }
}
