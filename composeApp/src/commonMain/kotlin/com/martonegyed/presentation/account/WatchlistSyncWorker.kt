package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.WatchlistConflict
import com.martonegyed.data.local.account.WatchlistSyncStore
import com.martonegyed.data.local.account.WatchlistFilmMergeHeld
import com.martonegyed.data.local.account.localLibraryChanges
import com.martonegyed.data.remote.account.WatchlistRemote
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.Channel
import kotlin.time.Duration.Companion.milliseconds

data class WatchlistSyncStatus(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val busy: Boolean = false,
    val pending: Long = 0,
    val conflicts: List<WatchlistConflict> = emptyList(),
    val checked: Boolean = false,
    val message: String? = null,
    val completed: Long = 0,
    val total: Long = 0,
    val downloading: Boolean = false,
    val pauseRequested: Boolean = false,
    val backupPending: Long = 0,
    val failure: SyncFailure? = null,
    val lastFailure: SyncFailure? = null,
    val userInitiated: Boolean = false,
    val retrying: Boolean = false
)

class WatchlistSyncWorker(
    private val store: WatchlistSyncStore,
    remote: WatchlistRemote,
    lifetime: LibraryLifetime,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    val metadata: com.martonegyed.data.local.account.DownloadedMovieEnrichment? = null,
    val viewings: ViewingSyncWorker? = null,
    val syncPause: SyncPause? = null
) {
    private val scope = CoroutineScope(lifetime.job + dispatcher)
    private val retryingCount = MutableStateFlow(0)
    private val remote = DiagnosedWatchlistRemote(
        remote,
        canRetry = { !pauseRequested.value && syncPause?.allowed() != false },
        onRetry = { active ->
            retryingCount.update { (it + if (active) 1 else -1).coerceAtLeast(0) }
            mutable.update { it.copy(retrying = retryingCount.value > 0) }
        })
    private val lock = Mutex()
    private val backupGate = BackupSyncGate()
    private val mutable = MutableStateFlow(WatchlistSyncStatus())
    val state = mutable.asStateFlow()
    private var started = false
    private var waitingAfterFailure = false
    private var failureMessage: String? = null
    private var failure: SyncFailure? = null
    private var lastFailure: SyncFailure? = null
    private var checked = false
    private var completed = 0L
    private var downloading = false
    private var userInitiated = false
    private val pauseRequested = MutableStateFlow(false)
    private val remoteWake = Channel<Unit>(Channel.CONFLATED)

    internal suspend fun <T> exclusiveForBackup(action: suspend () -> T): T = backupGate.checkpoint {
        val viewingWorker = viewings
        if (viewingWorker == null) action() else viewingWorker.exclusiveForBackup(action)
    }

    fun start() {
        if (started) return
        started = true
        metadata?.start()
        viewings?.start()
        syncPause?.let { pause ->
            scope.launch {
                var previous = pause.state.value
                pause.state.drop(1).collect { current ->
                    val resumed = previous.blocked && !current.blocked
                    val networkRestored =
                        previous.network != current.network && current.network != SyncNetworkType.UNKNOWN
                    previous = current
                    if (!current.blocked && (resumed || networkRestored)) {
                        retry(); viewings?.retry()
                    }
                }
            }
        }
        scope.launch {
            for (signal in remoteWake) {
                delay(300.milliseconds)
                guarded { if (!waitingAfterFailure && !pauseRequested.value && store.enabled && !store.paused) sync() }
            }
        }
        scope.launch {
            store.db.localLibraryChanges().conflate().collect {
                delay(300.milliseconds)
                guarded {
                    if (!waitingAfterFailure && !pauseRequested.value && store.enabled && !store.paused && store.outbox.readyCount > 0) sync()
                }
            }
        }
        scope.launch {
            var ticks = 0
            while (isActive) {
                guarded {
                    publish()
                    if (store.enabled && !store.paused && (ticks % 10 == 0 || store.outbox.readyCount > 0)) sync()
                }
                ticks++
                delay((if (mutable.value.message != null) 30_000 else 3_000).milliseconds)
            }
        }
    }

    private fun publish(busy: Boolean = false, message: String? = mutable.value.message) {
        val visibleMessage = if (waitingAfterFailure) failureMessage ?: message else message
        mutable.value = WatchlistSyncStatus(
            store.enabled,
            store.paused,
            busy,
            store.pending,
            store.conflicts(),
            checked,
            visibleMessage,
            completed,
            completed + store.outbox.readyCount,
            downloading,
            pauseRequested.value,
            store.backupPending,
            failure,
            lastFailure,
            userInitiated,
            retryingCount.value > 0
        )
    }

    private suspend fun guarded(enabling: Boolean = false, userAction: Boolean = false, block: suspend () -> Unit) =
        lock.withLock {
            backupGate.local(this@WatchlistSyncWorker) {
                userInitiated = enabling || userAction
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: SyncPausedException) {
                    publish()
                } catch (_: WatchlistFilmMergeHeld) {
                    waitingAfterFailure = false
                    failureMessage = null
                    failure = null
                    publish(message = "Waiting for the film merge in Viewing history.")
                    viewings?.retry()
                } catch (error: Exception) {
                    waitingAfterFailure = true
                    failure = classifySyncFailure(error, duringEnable = enabling && !store.enabled)
                    lastFailure = failure
                    failureMessage = failure?.message()
                    publish(message = failureMessage)
                } finally {
                    userInitiated = false; mutable.value = mutable.value.copy(userInitiated = false)
                }
            }
        }

    fun enable() {
        scope.launch {
            guarded(enabling = true) {
                publish(busy = true, message = null)
                val cursor = store.cursor
                val first = backupGate.network(this@WatchlistSyncWorker) { remote.pull(cursor) }
                store.outbox.enable()
                store.pause(false)
                store.applyPage(first)
                sync()
            }
        }
    }

    fun retry() {
        scope.launch { guarded { if (store.enabled && !store.paused) sync() } }
    }

    fun retryFromUser() {
        if (mutable.value.enabled) scope.launch { guarded(userAction = true) { if (store.enabled && !store.paused) sync() } }
        else if (mutable.value.failure?.duringEnable == true) enable()
    }

    internal fun notifyRemoteChange() {
        remoteWake.trySend(Unit); viewings?.notifyRemoteChange()
    }

    internal fun notifyRealtimeConnected() {
        retry(); viewings?.retry()
    }

    fun pause(value: Boolean) {
        pauseRequested.value = value
        mutable.value = mutable.value.copy(pauseRequested = value)
        scope.launch {
            guarded {
                store.pause(value)
                publish(message = null)
                if (!value && store.enabled) sync()
            }
        }
    }

    fun resolve(shown: WatchlistConflict, keepLocal: Boolean) {
        scope.launch {
            guarded {
                store.resolve(shown, keepLocal)
                publish(message = null)
                if (!store.paused) sync()
            }
        }
    }

    fun chooseFilm(shown: WatchlistConflict, localId: String) {
        scope.launch {
            guarded {
                store.chooseFilm(shown, localId)
                publish(message = null)
            }
        }
    }

    private suspend fun sync() {
        if (syncPause?.allowed() == false) {
            publish(); return
        }
        store.reconcileBackup()
        completed = 0
        downloading = false
        publish(busy = true, message = null)
        while (true) {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (pauseRequested.value) {
                    store.pause(true)
                    publish(message = null)
                    return
                }
                val batch = store.outbox.batch(4)
                if (batch.isEmpty()) break
                val requests = batch.map { it to store.remoteId(it) }
                val results = backupGate.network(this@WatchlistSyncWorker) {
                    coroutineScope {
                        requests.map { (operation, remoteId) ->
                            async {
                                try {
                                    Result.success(remote.push(operation, remoteId))
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    Result.failure(error)
                                }
                            }
                        }.awaitAll()
                    }
                }
                currentCoroutineContext().ensureActive()
                var failure: Throwable? = null
                batch.zip(results).forEach { (operation, result) ->
                    result.fold(
                        onSuccess = {
                            store.acceptReply(operation, it)
                            completed++
                        },
                        onFailure = {
                            if (failure == null || (failure is SyncPausedException && it !is SyncPausedException)) failure =
                                it
                        })
                }
                publish(busy = true, message = null)
                failure?.let { throw it }
                yield()
            }
            downloading = true
            publish(busy = true, message = null)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (pauseRequested.value) {
                    store.pause(true)
                    publish(message = null)
                    return
                }
                val cursor = store.cursor
                val page = backupGate.network(this@WatchlistSyncWorker) { remote.pull(cursor) }
                currentCoroutineContext().ensureActive()
                store.applyPage(page)
                if (page.changes.size < 100) break
                yield()
            }
            if (store.outbox.readyCount == 0L) break
            downloading = false
        }
        checked = true
        downloading = false
        waitingAfterFailure = false
        failureMessage = null
        failure = null
        publish(message = null)
    }
}
