package com.martonegyed.presentation.screens.import

import com.martonegyed.core.util.backupFileSource
import com.martonegyed.data.local.transfer.export.BackupListReviewItem
import com.martonegyed.data.local.transfer.export.BackupListReviews
import com.martonegyed.data.local.transfer.export.BackupLogChoice
import com.martonegyed.data.local.transfer.export.BackupLogReviewItem
import com.martonegyed.data.local.transfer.export.BackupLogReviews
import com.martonegyed.data.local.transfer.export.BackupMergeReviewPreparation
import com.martonegyed.data.local.transfer.export.BackupMergeStaging
import com.martonegyed.data.local.transfer.export.BackupMovieReviewItem
import com.martonegyed.data.local.transfer.export.BackupMovieReviews
import com.martonegyed.data.local.transfer.export.backupAuxiliaryKinds
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.presentation.account.LibrarySessionController
import io.github.vinceglb.filekit.core.PlatformFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class BackupRestoreStatus(
    val staged: Boolean = false,
    val busy: Boolean = false,
    val cancellable: Boolean = false,
    val reading: Boolean = false,
    val readMovies: Int = 0,
    val readLogs: Int = 0,
    val merging: Boolean = false,
    val stopping: Boolean = false,
    val phase: String? = null,
    val moviesRemaining: Long? = null,
    val logsRemaining: Long? = null,
    val films: Long = 0,
    val logs: Long = 0,
    val lists: Long = 0,
    val pending: Long = 0,
    val pendingMovies: Long = 0,
    val pendingLogs: Long = 0,
    val hasStarted: Boolean = false,
    val hasReadyWork: Boolean = false,
    val moviesToReview: List<BackupMovieReviewItem> = emptyList(),
    val logsToReview: List<BackupLogReviewItem> = emptyList(),
    val listsToReview: List<BackupListReviewItem> = emptyList(),
    val message: String? = null,
    val messageIsError: Boolean = false
) {
    val reviews get() = moviesToReview.size + logsToReview.size + listsToReview.size
}

internal class BackupRestoreModel(
    private val controller: LibrarySessionController,
    private val owner: LibraryOwner,
    parentJob: Job? = null
) : LibraryScreenModel(parentJob) {
    private val mutable = MutableStateFlow(BackupRestoreStatus())
    val state = mutable.asStateFlow()
    private var actionJob: Job? = null

    init { refresh() }

    private suspend fun readStatus(message: String? = null, messageIsError: Boolean = false): BackupRestoreStatus = controller.withBackupSyncHandoff(owner) { db ->
        val q = db.backupMergeQueries
        if (q.session().executeAsOneOrNull() == null) BackupRestoreStatus(message = message, messageIsError = messageIsError)
        else {
            BackupRestoreStatus(staged = true, films = q.countRecords("movies").executeAsOne(),
            logs = q.countRecords("logs").executeAsOne(), lists = q.countRecords("customLists").executeAsOne(),
            pending = q.countPendingRecords().executeAsOne(), pendingMovies = q.countPendingKind("movies").executeAsOne(),
            pendingLogs = q.countPendingKind("logs").executeAsOne(), hasStarted = q.countAppliedRecords().executeAsOne() > 0,
            hasReadyWork = q.readyMovieBatch(1).executeAsOneOrNull() != null || q.readyLogBatch(1).executeAsOneOrNull() != null ||
                q.readyCreditBatch(1).executeAsOneOrNull() != null || backupAuxiliaryKinds.any {
                    q.readyAuxiliaryBatch(it, 1).executeAsOneOrNull() != null
                }, moviesToReview = BackupMovieReviews(db).items(),
            logsToReview = BackupLogReviews(db).items(), listsToReview = BackupListReviews(db).items(), message = message, messageIsError = messageIsError)
        }
    }

    fun refresh() = runAction { }

    fun stage(file: PlatformFile) = runAction(cancellable = true, reading = true) {
        val context = currentCoroutineContext()
        controller.withBackupSyncHandoffAndDriver(owner) { db, driver ->
            db.transaction {
                BackupMergeStaging(db, driver).stage(backupFileSource(file), { context.ensureActive() }) { progress ->
                    mutable.update { it.copy(readMovies = progress.movies, readLogs = progress.logs) }
                }
                mutable.update { it.copy(reading = false) }
                BackupMergeReviewPreparation(db).prepare { context.ensureActive() }
                context.ensureActive()
            }
        }
    }

    fun apply() = runAction(cancellable = true, merging = true) {
        controller.runCheckpointedBackup(owner, onProgress = { progress ->
            mutable.update { it.copy(phase = progress.phase,
                moviesRemaining = progress.moviesRemaining ?: it.moviesRemaining,
                logsRemaining = progress.logsRemaining ?: it.logsRemaining) }
        })
    }

    fun cancel() {
        if (mutable.value.cancellable && !mutable.value.stopping) {
            mutable.update { it.copy(stopping = true, cancellable = false) }
            actionJob?.cancel()
        }
    }

    fun chooseMovie(item: BackupMovieReviewItem, candidateId: String?) = runAction {
        controller.resolveBackupMovie(owner, item, candidateId)
    }

    fun chooseLog(item: BackupLogReviewItem, choice: BackupLogChoice, candidateId: String?) = runAction {
        controller.resolveBackupLog(owner, item, choice, candidateId)
    }

    fun retrySyncReview(kind: String, key: String, snapshot: Any) = runAction {
        check(controller.retryBackupSyncReview(owner, kind, key, snapshot)) {
            "This entry was not restored. Reopen its review or check account sync, then try again."
        }
    }

    fun skipSyncReview(kind: String, key: String, snapshot: Any) = runAction {
        controller.skipBackupSyncReview(owner, kind, key, snapshot)
    }

    fun chooseList(item: BackupListReviewItem, candidateId: String?, newName: String?) = runAction {
        controller.resolveBackupList(owner, item, candidateId, newName)
    }

    fun discard() = runAction { controller.withBackupSyncHandoff(owner) { BackupMergeStaging(it).discard() } }

    fun finish() = runAction {
        controller.withBackupSyncHandoff(owner) { db ->
            check(db.backupMergeQueries.countPendingRecords().executeAsOne() == 0L &&
                db.backupMergeQueries.countReviews().executeAsOne() == 0L) { "Some backup entries are still pending." }
            BackupMergeStaging(db).discard()
        }
    }

    private fun runAction(cancellable: Boolean = false, reading: Boolean = false, merging: Boolean = false, action: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, cancellable = cancellable, reading = reading, merging = merging, stopping = false, phase = null,
            readMovies = 0, readLogs = 0, moviesRemaining = null, logsRemaining = null, message = null, messageIsError = false) }
        actionJob = screenModelScope.launch {
            try {
                action()
                mutable.value = readStatus()
            } catch (error: CancellationException) {
                mutable.update { it.copy(cancellable = false, reading = false, merging = false) }
                if (screenModelScope.isActive) screenModelScope.launch {
                    val message = if (merging) "Restore stopped. Completed changes remain in your library and may sync. Resume whenever you are ready."
                    else "Backup preparation cancelled. Select the file again to try again."
                    mutable.value = try { readStatus(message) } catch (_: Exception) { mutable.value.copy(busy = false, message = message) }
                }
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "The backup operation could not be completed."
                mutable.value = try { readStatus(message, messageIsError = true) } catch (_: Exception) { mutable.value.copy(busy = false, message = message, messageIsError = true) }
            }
        }
    }
}
