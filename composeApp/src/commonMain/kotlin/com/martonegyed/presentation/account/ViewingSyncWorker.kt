package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.ViewingSyncStore
import com.martonegyed.data.local.account.ViewingBaselineBootstrap
import com.martonegyed.data.local.account.ViewingReviewItem
import com.martonegyed.data.local.account.OutgoingViewingConflict
import com.martonegyed.data.local.account.HeldViewingRecovery
import com.martonegyed.data.local.account.localLibraryChanges
import com.martonegyed.data.remote.account.ViewingRemote
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.stableKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel

data class ViewingSyncStatus(val enabled: Boolean = false, val paused: Boolean = false, val busy: Boolean = false,
    val pending: Long = 0, val blocked: Long = 0, val message: String? = null, val issues: List<String> = emptyList(),
    val reviews: List<ViewingReviewItem> = emptyList(), val missingLookupKeys: Set<String> = emptySet(),
    val supportsRatingSync: Boolean = false, val supportsFilmRestore: Boolean = false, val supportsSelectedViewing: Boolean = false,
    val outgoingFilmReviews: Map<String, OutgoingFilmReview> = emptyMap(), val failed: Boolean = false,
    val failure: SyncFailure? = null, val lastFailure: SyncFailure? = null, val userInitiated: Boolean = false,
    val retrying: Boolean = false, val phase: ViewingSyncPhase = ViewingSyncPhase.IDLE)

data class OutgoingFilmOption(val movie: WatchlistMovie, val selectable: Boolean)
data class OutgoingFilmReview(val conflict: OutgoingViewingConflict, val options: List<OutgoingFilmOption>)

class ViewingSyncWorker(private val store: ViewingSyncStore, remote: ViewingRemote,
    lifetime: LibraryLifetime, dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val syncPause: SyncPause? = null) {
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
    private val missingLookups = mutableMapOf<String, ViewingReviewItem>()
    private val outgoingLookups = mutableMapOf<String, OutgoingFilmReview>()
    internal var supportsBackupMutations = false
        private set
    private var supportsFilmRestore = false
    private var supportsSelectedViewing = false
    private val pauseRequested = MutableStateFlow(false)
    private val remoteWake = Channel<Unit>(Channel.CONFLATED)
    private var currentPhase = ViewingSyncPhase.IDLE
    internal suspend fun <T> exclusiveForBackup(action: suspend () -> T): T = backupGate.checkpoint { action() }
    fun start() {
        if (started) return
        started = true
        scope.launch {
            for (signal in remoteWake) {
                delay(300)
                guarded {
                    if (!waitingAfterFailure && !pauseRequested.value && store.control.enabled == 1L && store.control.paused == 0L) sync()
                }
            }
        }
        scope.launch {
            store.db.localLibraryChanges().conflate().collect {
                delay(300)
                guarded {
                    if (!waitingAfterFailure && !pauseRequested.value && store.control.enabled == 1L &&
                        store.control.paused == 0L && store.pending > 0) sync()
                }
            }
        }
        scope.launch {
            while (isActive) {
                guarded { if (store.control.enabled == 1L && store.control.paused == 0L) sync() else publish() }
                delay(30_000)
            }
        }
        if (viewingSyncDiagnosticsEnabled()) scope.launch {
            while (isActive) {
                delay(15_000)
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
        val outgoing = outgoingLookups.filter { (key, value) -> store.resolution.outgoingConflict(key) == value.conflict }
        val visibleMessage = if (waitingAfterFailure) failureMessage ?: message else message
        if (!busy) currentPhase = ViewingSyncPhase.IDLE
        val counts = store.queueCounts()
        mutable.value = ViewingSyncStatus(control.enabled == 1L, control.paused == 1L, busy, counts.pending, counts.blocked, visibleMessage, store.issues(), reviews, missing, supportsBackupMutations, supportsFilmRestore, supportsSelectedViewing, outgoing, waitingAfterFailure, failure, lastFailure, userInitiated, retryingCount.value > 0, currentPhase)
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
        catch (error: Exception) {
            runCatching { diagnostics.interrupted(ViewingSyncDiagnosticEvent.FAILED, currentPhase, store.queueCounts()) }
            waitingAfterFailure = true
            failure = classifySyncFailure(error, duringEnable = enabling && store.control.enabled != 1L)
            lastFailure = failure
            failureMessage = failure?.message()
            publish(message = failureMessage)
        }
        finally { userInitiated = false; mutable.value = mutable.value.copy(userInitiated = false) }
    } }
    fun enable() { scope.launch { guarded(enabling = true) {
        currentPhase = ViewingSyncPhase.CHECKING
        publish(busy = true, message = null)
        val cursor = store.control.revision
        backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
        store.enable()
        sync()
    } } }
    fun retry() { scope.launch { guarded { if (store.control.enabled == 1L && store.control.paused == 0L) sync() } } }
    fun retryFromUser() {
        if (mutable.value.enabled) scope.launch { guarded(userAction = true) { if (store.control.enabled == 1L && store.control.paused == 0L) sync() } }
        else if (mutable.value.failure?.duringEnable == true) enable()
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
    fun inspectBaseline(key: String) {
        val shown = mutable.value.reviews.firstOrNull { it.key == key } ?: return
        scope.launch { guarded {
            val current = store.resolution.items().singleOrNull { it.key == key }
            check(current == shown && (current?.local != null || current?.localDeleted == true || key.startsWith("backup:log:"))) { "This entry changed; reopen review." }
            publish(busy = true, message = null)
            val id = current?.local?.id ?: if (key.startsWith("baseline:")) key.removePrefix("baseline:") else key.removePrefix("backup:log:")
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
            val conflict = store.resolution.outgoingConflict(key) ?: error("This upload changed; reopen review.")
            publish(busy = true, message = null)
            val receipt = backupGate.network(this@ViewingSyncWorker) { remote.append(conflict.addition) }
            currentCoroutineContext().ensureActive()
            check(receipt.status == "identity_conflict") { "The recorded server result is not an identity conflict; this upload remains held." }
            val options = backupGate.network(this@ViewingSyncWorker) { remote.findFilmCandidates(conflict.addition, conflict.currentRemoteId) }.map { OutgoingFilmOption(it, store.resolution.mayChooseOutgoingFilm(conflict, it)) }
            check(store.resolution.outgoingConflict(key) == conflict) { "This upload changed; reopen review." }
            outgoingLookups[key] = OutgoingFilmReview(conflict, options)
            publish(message = if (options.isEmpty()) "No matching account films were found. This upload remains pending." else "Choose the matching account film, or decide later.")
        } }
    }
    fun chooseOutgoingFilm(key: String, filmId: String) {
        scope.launch { guarded {
            val review = outgoingLookups[key] ?: return@guarded
            val selected = review.options.singleOrNull { stableKey(it.movie.id) == stableKey(filmId) && it.selectable }
                ?: error("This film is no longer available for selection.")
            publish(busy = true, message = null)
            check(backupGate.network(this@ViewingSyncWorker) { remote.append(review.conflict.addition) }.status == "identity_conflict") { "The server result changed; review the upload again." }
            val fresh = backupGate.network(this@ViewingSyncWorker) { remote.findFilmCandidates(review.conflict.addition, review.conflict.currentRemoteId) }.singleOrNull { stableKey(it.id) == stableKey(filmId) }
            check(fresh == selected.movie) { "The account film changed; search again before choosing." }
            store.resolution.chooseOutgoingFilm(review.conflict, selected.movie)
            outgoingLookups.remove(key)
            publish(message = "The film choice is saved. You can queue it when the server supports the version check.")
        } }
    }
    fun queueSelectedViewing(key: String) {
        scope.launch { guarded {
            check(supportsSelectedViewing) { "This account's server does not yet support version-checked film selection." }
            store.selectedUploads.queue(key)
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
    private suspend fun sync() {
        if (syncPause?.allowed() == false) { publish(); return }
        currentPhase = ViewingSyncPhase.CHECKING
        publish(busy = true, message = null)
        var supportsMutations = false
        while (store.control.paused == 0L && !pauseRequested.value) {
            currentCoroutineContext().ensureActive()
            val (key, addition) = store.next() ?: break
            setPhase(ViewingSyncPhase.UPLOADING_VIEWINGS)
            val reply = backupGate.network(this@ViewingSyncWorker) { remote.append(addition) }
            currentCoroutineContext().ensureActive()
            store.acknowledge(key, addition, reply)
            publish(busy = true, message = null)
        }
        while (store.control.paused == 0L && !pauseRequested.value) {
            setPhase(ViewingSyncPhase.CHECKING)
            val cursor = store.control.revision
            val page = backupGate.network(this@ViewingSyncWorker) { remote.pull(cursor) }
            currentCoroutineContext().ensureActive()
            supportsMutations = page.mutationProtocol >= 1
            supportsBackupMutations = supportsMutations
            supportsFilmRestore = page.mutationProtocol >= 2
            supportsSelectedViewing = page.mutationProtocol >= 3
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
            store.apply(page)
            if (page.changes.size < 100) break
        }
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
        if (pauseRequested.value) store.pause(true)
        if (!pauseRequested.value && store.control.paused == 0L) {
            waitingAfterFailure = false
            failureMessage = null
            failure = null
        }
        publish(message = null)
    }
}
