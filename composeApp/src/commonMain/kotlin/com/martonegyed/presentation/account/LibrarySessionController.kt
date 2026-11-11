package com.martonegyed.presentation.account

import app.cash.sqldelight.db.SqlDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.database.DatabaseDriverFactory
import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.di.accountModule
import com.martonegyed.di.appModule
import com.martonegyed.domain.model.LibraryOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module

sealed interface LibrarySessionState {
    data object Changing : LibrarySessionState
    data class Active(val runtime: LibraryRuntime) : LibrarySessionState
    data object Failed : LibrarySessionState
}

class LibraryRuntime internal constructor(
    val owner: LibraryOwner,
    val application: KoinApplication,
    private val driver: SqlDriver,
    val lifetime: LibraryLifetime
) {
    private var attached = false
    private val detached = CompletableDeferred<Unit>()

    fun attachUi() { attached = true }
    fun detachUi() { detached.complete(Unit) }

    internal suspend fun close() {
        lifetime.stop()
        if (attached) detached.await()
        withContext(Dispatchers.Default) {
            try { application.close() } finally { driver.close() }
        }
    }
}

class LibrarySessionController(
    private val driverFactory: DatabaseDriverFactory,
    private val accounts: AccountServices
) {
    private val mutex = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<LibrarySessionState>(LibrarySessionState.Changing)
    val state = mutableState.asStateFlow()
    private val mutableSync = MutableStateFlow<WatchlistSyncWorker?>(null)
    val watchlistSync = mutableSync.asStateFlow()
    private var current: LibraryRuntime? = null
    private var closed = false
    val accountFlow = AccountFlow(this, accounts, driverFactory)

    internal suspend fun <T> withBackupSyncHandoff(owner: LibraryOwner, action: (CineGraphDatabase) -> T): T =
        withContext(Dispatchers.Main.immediate) {
            mutex.withLock {
                val runtime = checkNotNull(current) { "No library is open." }
                check(!closed && runtime.owner == owner) { "The active library has changed." }
                val worker = mutableSync.value
                val database = runtime.application.koin.get<CineGraphDatabase>()
                withContext(Dispatchers.Default) {
                    if (worker == null) action(database) else worker.exclusiveForBackup { action(database) }
                }
            }
        }

    internal suspend fun applyStagedBackup(owner: LibraryOwner) {
        val context = currentCoroutineContext()
        val completedWorker = withBackupSyncHandoff(owner) { database ->
            val worker = mutableSync.value
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
            check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
            com.martonegyed.data.local.account.BackupMergeHandoff(database).apply(
                (owner as? LibraryOwner.Account)?.userId, worker?.viewings?.supportsBackupMutations == true
            ) { context.ensureActive() }
            worker
        }
        if (completedWorker != null && mutableSync.value === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun resolveBackupLog(owner: LibraryOwner,
        item: com.martonegyed.data.local.transfer.export.BackupLogReviewItem,
        choice: com.martonegyed.data.local.transfer.export.BackupLogChoice, candidateId: String?) {
        val context = currentCoroutineContext()
        val completedWorker = withBackupSyncHandoff(owner) { database ->
            val worker = mutableSync.value
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
            check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
            com.martonegyed.data.local.account.BackupMergeHandoff(database).chooseLog(
                item, choice, candidateId, (owner as? LibraryOwner.Account)?.userId,
                worker?.viewings?.supportsBackupMutations == true
            ) { context.ensureActive() }
            worker
        }
        if (completedWorker != null && mutableSync.value === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun resolveBackupList(owner: LibraryOwner,
        item: com.martonegyed.data.local.transfer.export.BackupListReviewItem,
        candidateId: String?, newName: String?) = withBackupSyncHandoff(owner) { database ->
        val reviews = com.martonegyed.data.local.transfer.export.BackupListReviews(database)
        if (newName == null) reviews.merge(item, requireNotNull(candidateId)) else reviews.keepBoth(item, newName)
    }

    internal suspend fun resolveBackupMovie(owner: LibraryOwner,
        item: com.martonegyed.data.local.transfer.export.BackupMovieReviewItem, candidateId: String?) {
        val context = currentCoroutineContext()
        val completedWorker = withBackupSyncHandoff(owner) { database ->
            val worker = mutableSync.value
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
            check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
            com.martonegyed.data.local.account.BackupMergeHandoff(database).chooseMovie(
                item, candidateId, (owner as? LibraryOwner.Account)?.userId,
                worker?.viewings?.supportsBackupMutations == true
            ) { context.ensureActive() }
            worker
        }
        if (completedWorker != null && mutableSync.value === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun suspendLibrary() = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            mutableState.value = LibrarySessionState.Changing
            val previous = current
            current = null
            mutableSync.value = null
            previous?.close()
        }
    }

    internal suspend fun switchTo(owner: LibraryOwner) {
        cleanupScope.async { changeLibrary(owner) }.await()
    }

    private suspend fun changeLibrary(owner: LibraryOwner) = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            check(!closed) { "Library session is closed" }
            if (current?.owner == owner) return@withLock
            withContext(NonCancellable) {
                mutableState.value = LibrarySessionState.Changing
                try {
                    val previous = current
                    current = null
                    mutableSync.value = null
                    previous?.close()
                    val lifetime = LibraryLifetime()
                    val driver = withContext(Dispatchers.Default) { driverFactory.createDriver(owner) }
                    val application = try {
                        koinApplication {
                            modules(appModule, accountModule(accounts), module {
                                single { lifetime }
                                single<LibraryOwner> { owner }
                                single { this@LibrarySessionController }
                                single { accountFlow }
                                single<SqlDriver> { driver }
                            })
                        }
                    } catch (error: Throwable) {
                        driver.close()
                        throw error
                    }
                    current = LibraryRuntime(owner, application, driver, lifetime)
                    if (owner is LibraryOwner.Account && accounts.isConfigured) {
                        val syncPause = SyncPause(application.koin.get(), lifetime.job, network = createSyncNetwork(lifetime.job))
                        val worker = WatchlistSyncWorker(
                            com.martonegyed.data.local.account.WatchlistSyncStore(application.koin.get(), owner.userId),
                            PausedWatchlistRemote(com.martonegyed.data.remote.account.SupabaseWatchlistRemote(accounts.client, owner.userId), syncPause), lifetime,
                            metadata = com.martonegyed.data.local.account.DownloadedMovieEnrichment(
                                application.koin.get(), application.koin.get(),
                                application.koin.get<com.martonegyed.data.remote.TmdbApiService>()::getMovieDetails,
                                lifetime.job, syncAllowed = syncPause::allowed,
                                syncAvailability = syncPause.state.map { !it.blocked }),
                            viewings = ViewingSyncWorker(
                                com.martonegyed.data.local.account.ViewingSyncStore(application.koin.get(), owner.userId),
                                PausedViewingRemote(com.martonegyed.data.remote.account.SupabaseViewingRemote(accounts.client, owner.userId), syncPause), lifetime,
                                syncPause = syncPause),
                            syncPause = syncPause)
                        mutableSync.value = worker
                        worker.start()
                        AccountRealtimeSubscription(accounts.client, owner.userId, lifetime, worker::notifyRemoteChange, worker::notifyRealtimeConnected, syncPause).start()
                    }
                    mutableState.value = LibrarySessionState.Active(requireNotNull(current))
                } catch (_: Exception) {
                    mutableState.value = LibrarySessionState.Failed
                }
            }
        }
    }

    suspend fun openGuest() = switchTo(LibraryOwner.Guest)

    suspend fun close() = withContext(Dispatchers.Main.immediate + NonCancellable) {
        mutex.withLock {
            if (closed) return@withLock
            closed = true
            accountFlow.dispose()
            mutableState.value = LibrarySessionState.Changing
            try { current?.close() } finally {
                current = null
                accounts.close()
            }
        }
    }

    fun dispose() {
        cleanupScope.launch {
            try { close() } finally { cleanupScope.cancel() }
        }
    }
}
