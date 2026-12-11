package com.martonegyed.presentation.account

import app.cash.sqldelight.db.SqlDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.database.DatabaseDriverFactory
import com.martonegyed.data.local.transfer.export.BackupMergeReviewPreparation
import com.martonegyed.data.local.transfer.export.BackupMergeStaging
import com.martonegyed.data.local.transfer.export.BackupStagedPreview
import com.martonegyed.data.local.transfer.export.BackupStagedPreviewer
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

internal data class BackupCheckpointProgress(val phase: String, val moviesRemaining: Long?, val logsRemaining: Long?)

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
    private var currentWorker: WatchlistSyncWorker? = null
    private var currentAllowsSync = true
    private var closed = false
    val accountFlow = AccountFlow(this, accounts, driverFactory)

    internal suspend fun <T> withBackupSyncHandoff(owner: LibraryOwner, action: (CineGraphDatabase) -> T): T =
        withContext(Dispatchers.Main.immediate) {
            mutex.withLock {
                val runtime = checkNotNull(current) { "No library is open." }
                check(!closed && runtime.owner == owner) { "The active library has changed." }
                val worker = currentWorker
                val database = runtime.application.koin.get<CineGraphDatabase>()
                withContext(Dispatchers.Default) {
                    if (worker == null) action(database) else worker.exclusiveForBackup { action(database) }
                }
            }
        }

    internal suspend fun <T> withBackupSyncHandoffAndDriver(owner: LibraryOwner, action: (CineGraphDatabase, SqlDriver) -> T): T =
        withBackupSyncHandoff(owner) { database ->
            val runtime = checkNotNull(current) { "No library is open." }
            action(database, runtime.application.koin.get<SqlDriver>())
        }

    internal suspend fun stageSavedLibraryIntoGuest(source: LibraryOwner.LocalCopy): BackupStagedPreview {
        val context = currentCoroutineContext()
        return withBackupSyncHandoffAndDriver(LibraryOwner.Guest) { guest, guestDriver ->
            val savedDriver = driverFactory.createDriver(source)
            try {
                guest.transactionWithResult {
                    BackupMergeStaging(guest, guestDriver).stageLibrary(CineGraphDatabase(savedDriver), context::ensureActive)
                    BackupMergeReviewPreparation(guest).prepare(context::ensureActive)
                    BackupStagedPreviewer(guest).preview().also { context.ensureActive() }
                }
            } finally { savedDriver.close() }
        }
    }

    internal suspend fun runCheckpointedBackup(owner: LibraryOwner,
        onProgress: ((BackupCheckpointProgress) -> Unit)? = null, onBatch: (String, Int) -> Unit = { _, _ -> }) {
        val context = currentCoroutineContext()
        suspend fun batch(phase: String): Int {
            context.ensureActive()
            val completed = withBackupSyncHandoffAndDriver(owner) { database, driver ->
                val worker = currentWorker
                val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
                val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
                check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
                check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
                val handoff = com.martonegyed.data.local.account.BackupMergeHandoff(database, driver)
                val userId = (owner as? LibraryOwner.Account)?.userId
                val supported = worker?.viewings?.supportsBackupMutations == true
                var wakeSync = false
                val count = when (phase) {
                    "movies" -> handoff.applyNextMovieBatch(50, userId, supported) { context.ensureActive() }.let { wakeSync = it.applied > 0; it.examined }
                    "logs" -> handoff.applyNextLogBatch(50, userId, supported) { context.ensureActive() }.let { wakeSync = it.applied > 0; it.examined }
                    "people" -> handoff.applyNextCreditBatch(1000, userId, supported) { context.ensureActive() }.applied
                    else -> handoff.applyNextAuxiliaryBatch(phase, 50, userId, supported) { context.ensureActive() }.examined
                }
                if (wakeSync && worker != null && currentWorker === worker) {
                    worker.retry()
                    worker.viewings?.retry()
                }
                if (onProgress != null && count > 0 && (phase == "movies" || phase == "logs")) {
                    val q = database.backupMergeQueries
                    onProgress(BackupCheckpointProgress(phase, q.countUnreviewedKind("movies").executeAsOne(),
                        q.countUnreviewedKind("logs").executeAsOne()))
                }
                count
            }
            if (completed > 0) onBatch(phase, completed)
            return completed
        }
        for (phase in listOf("movies", "logs", "csvFilmReviews", "csvRatingReviews", "people", "customLists", "listEntries", "ignoredMovies")) {
            onProgress?.invoke(BackupCheckpointProgress(phase, null, null))
            while (batch(phase) > 0) kotlinx.coroutines.yield()
        }
    }

    internal suspend fun applyStagedBackup(owner: LibraryOwner, onProgress: (com.martonegyed.data.local.transfer.export.BackupMergeProgress) -> Unit = {}) {
        val context = currentCoroutineContext()
        val completedWorker = withBackupSyncHandoff(owner) { database ->
            val worker = currentWorker
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
            check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
            com.martonegyed.data.local.account.BackupMergeHandoff(database).apply(
                (owner as? LibraryOwner.Account)?.userId, worker?.viewings?.supportsBackupMutations == true, onProgress
            ) { context.ensureActive() }
            worker
        }
        if (completedWorker != null && currentWorker === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun resolveBackupLog(owner: LibraryOwner,
        item: com.martonegyed.data.local.transfer.export.BackupLogReviewItem,
        choice: com.martonegyed.data.local.transfer.export.BackupLogChoice, candidateId: String?) {
        val context = currentCoroutineContext()
        val completedWorker = withBackupSyncHandoff(owner) { database ->
            val worker = currentWorker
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
        if (completedWorker != null && currentWorker === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun retryBackupSyncReview(owner: LibraryOwner, kind: String, key: String, snapshot: Any): Boolean {
        val context = currentCoroutineContext()
        return withBackupSyncHandoff(owner) { database ->
            checkBackupSyncReviewSnapshot(database, kind, key, snapshot)
            val worker = currentWorker
            val watchlistEnabled = database.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
            val viewingEnabled = database.viewingSyncQueries.control().executeAsOne().enabled == 1L
            check(!watchlistEnabled || worker != null) { "Watchlist synchronization is unavailable for this account." }
            check(!viewingEnabled || worker?.viewings != null) { "Viewing synchronization is unavailable for this account." }
            val applied = com.martonegyed.data.local.account.BackupMergeHandoff(database).retrySyncReview(
                kind, key, (owner as? LibraryOwner.Account)?.userId, worker?.viewings?.supportsBackupMutations == true
            ) { context.ensureActive() }
            if (applied && worker != null && currentWorker === worker) {
                worker.retry()
                worker.viewings?.retry()
            }
            applied
        }
    }

    internal suspend fun skipBackupSyncReview(owner: LibraryOwner, kind: String, key: String, snapshot: Any) {
        val context = currentCoroutineContext()
        withBackupSyncHandoff(owner) { database ->
            checkBackupSyncReviewSnapshot(database, kind, key, snapshot)
            com.martonegyed.data.local.account.BackupMergeHandoff(database).skipSyncReview(kind, key) { context.ensureActive() }
        }
    }

    private fun checkBackupSyncReviewSnapshot(database: CineGraphDatabase, kind: String, key: String, snapshot: Any) {
        val current = when (kind) {
            "movies" -> com.martonegyed.data.local.transfer.export.BackupMovieReviews(database).items().singleOrNull { it.key == key }
            "logs" -> com.martonegyed.data.local.transfer.export.BackupLogReviews(database).items().singleOrNull { it.key == key }
            else -> null
        }
        check(current == snapshot) { "This backup entry changed. Please review it again." }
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
            val worker = currentWorker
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
        if (completedWorker != null && currentWorker === completedWorker) {
            completedWorker.retry()
            completedWorker.viewings?.retry()
        }
    }

    internal suspend fun suspendLibrary() = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            mutableState.value = LibrarySessionState.Changing
            val previous = current
            current = null
            currentWorker = null
            mutableSync.value = null
            previous?.close()
        }
    }

    internal suspend fun switchTo(owner: LibraryOwner, allowSync: Boolean = true) {
        cleanupScope.async { changeLibrary(owner, allowSync) }.await()
    }

    private suspend fun changeLibrary(owner: LibraryOwner, allowSync: Boolean) = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            check(!closed) { "Library session is closed" }
            if (current?.owner == owner && (owner !is LibraryOwner.Account || currentAllowsSync == allowSync)) return@withLock
            withContext(NonCancellable) {
                mutableState.value = LibrarySessionState.Changing
                try {
                    val previous = current
                    current = null
                    currentWorker = null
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
                    currentAllowsSync = allowSync
                    if (owner is LibraryOwner.Account && accounts.isConfigured) {
                        val syncPause = SyncPause(application.koin.get(), lifetime.job, network = createSyncNetwork(lifetime.job), profileSetupRequired = !allowSync)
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
                                syncPause = syncPause,
                                identityEvidence = com.martonegyed.data.remote.account.FilmIdentityEvidenceService(
                                    application.koin.get<com.martonegyed.data.remote.TmdbApiService>()),
                                identityDetails = com.martonegyed.data.remote.account.FilmIdentityDetailsService(
                                    application.koin.get<com.martonegyed.data.remote.TmdbApiService>())),
                            syncPause = syncPause)
                        currentWorker = worker
                        if (allowSync) {
                            mutableSync.value = worker
                            worker.start()
                            AccountRealtimeSubscription(accounts.client, owner.userId, lifetime, worker::notifyRemoteChange, worker::notifyRealtimeConnected, syncPause).start()
                        }
                    }
                    mutableState.value = LibrarySessionState.Active(requireNotNull(current))
                } catch (_: Exception) {
                    mutableState.value = LibrarySessionState.Failed
                }
            }
        }
    }

    suspend fun openGuest() = switchTo(LibraryOwner.Guest)

    internal suspend fun openGuestAfterAccountDeletion() {
        openGuest()
        check((state.value as? LibrarySessionState.Active)?.runtime?.owner == LibraryOwner.Guest)
    }

    internal suspend fun discardAccountLibrary(owner: LibraryOwner.Account) {
        suspendLibrary()
        withContext(Dispatchers.Default) { driverFactory.discardAccountLibrary(owner) }
    }

    internal suspend fun removeInactiveSavedLibrary(owner: LibraryOwner.LocalCopy) = withContext(Dispatchers.Main.immediate) {
        mutex.withLock {
            check(current?.owner != owner && current?.owner !is LibraryOwner.Account)
            withContext(Dispatchers.Default) { driverFactory.discardAccountLibrary(LibraryOwner.Account(owner.formerUserId)) }
        }
    }

    internal suspend fun openDeletedAccountCopy(formerUserId: String) {
        val owner = LibraryOwner.LocalCopy(formerUserId)
        suspendLibrary()
        withContext(Dispatchers.Default) {
            val driver = driverFactory.createDriver(owner)
            try {
                val database = CineGraphDatabase(driver)
                database.transaction {
                    database.watchlistSyncQueries.disableTrackingForLocalCopy()
                    database.viewingSyncQueries.disableTrackingForLocalCopy()
                }
            } finally {
                driver.close()
            }
        }
        switchTo(owner)
        check((state.value as? LibrarySessionState.Active)?.runtime?.owner == owner)
    }

    suspend fun close() = withContext(Dispatchers.Main.immediate + NonCancellable) {
        mutex.withLock {
            if (closed) return@withLock
            closed = true
            accountFlow.dispose()
            mutableState.value = LibrarySessionState.Changing
            try { current?.close() } finally {
                current = null
                currentWorker = null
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
