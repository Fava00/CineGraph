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
import com.martonegyed.data.local.transfer.export.BackupStagedPreviewer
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
    val progress: Int = 0,
    val films: Long = 0,
    val logs: Long = 0,
    val lists: Long = 0,
    val pending: Long = 0,
    val newFilms: Int = 0,
    val existingFilms: Int = 0,
    val newLogs: Int = 0,
    val existingLogs: Int = 0,
    val watchlistEntries: Int = 0,
    val moviesToReview: List<BackupMovieReviewItem> = emptyList(),
    val logsToReview: List<BackupLogReviewItem> = emptyList(),
    val listsToReview: List<BackupListReviewItem> = emptyList(),
    val message: String? = null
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

    private suspend fun readStatus(message: String? = null): BackupRestoreStatus = controller.withBackupSyncHandoff(owner) { db ->
        val q = db.backupMergeQueries
        if (q.session().executeAsOneOrNull() == null) BackupRestoreStatus(message = message)
        else {
            val preview = BackupStagedPreviewer(db).preview()
            BackupRestoreStatus(staged = true, films = q.countRecords("movies").executeAsOne(),
            logs = q.countRecords("logs").executeAsOne(), lists = q.countRecords("customLists").executeAsOne(),
            pending = q.countPendingRecords().executeAsOne(), moviesToReview = BackupMovieReviews(db).items(),
            logsToReview = BackupLogReviews(db).items(), listsToReview = BackupListReviews(db).items(),
            newFilms = preview.newFilms, existingFilms = preview.existingFilms, newLogs = preview.newLogs,
            existingLogs = preview.existingLogs, watchlistEntries = preview.watchlistEntries, message = message)
        }
    }

    fun refresh() = runAction { }

    fun stage(file: PlatformFile) = runAction(cancellable = true) {
        val context = currentCoroutineContext()
        controller.withBackupSyncHandoff(owner) { db ->
            db.transaction {
                BackupMergeStaging(db).stage(backupFileSource(file), { context.ensureActive() }) { count ->
                    mutable.update { it.copy(progress = count) }
                }
                BackupMergeReviewPreparation(db).prepare()
                context.ensureActive()
            }
        }
    }

    fun apply() = runAction(cancellable = true) { controller.applyStagedBackup(owner) }

    fun cancel() { if (mutable.value.cancellable) actionJob?.cancel() }

    fun chooseMovie(item: BackupMovieReviewItem, candidateId: String?) = runAction {
        controller.resolveBackupMovie(owner, item, candidateId)
    }

    fun chooseLog(item: BackupLogReviewItem, choice: BackupLogChoice, candidateId: String?) = runAction {
        controller.resolveBackupLog(owner, item, choice, candidateId)
    }

    fun chooseList(item: BackupListReviewItem, candidateId: String?, newName: String?) = runAction {
        controller.resolveBackupList(owner, item, candidateId, newName)
        controller.applyStagedBackup(owner)
    }

    fun discard() = runAction { controller.withBackupSyncHandoff(owner) { BackupMergeStaging(it).discard() } }

    fun finish() = runAction {
        controller.withBackupSyncHandoff(owner) { db ->
            check(db.backupMergeQueries.countPendingRecords().executeAsOne() == 0L &&
                db.backupMergeQueries.countReviews().executeAsOne() == 0L &&
                db.backupMergeQueries.deferredChanges().executeAsList().isEmpty()) { "Some backup entries are still pending." }
            BackupMergeStaging(db).discard()
        }
    }

    private fun runAction(cancellable: Boolean = false, action: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, cancellable = cancellable, progress = 0, message = null) }
        actionJob = screenModelScope.launch {
            try {
                action()
                mutable.value = readStatus()
            } catch (error: CancellationException) {
                mutable.update { it.copy(busy = false, cancellable = false, progress = 0, message = "Backup operation canceled.") }
                if (screenModelScope.isActive) refresh()
                throw error
            } catch (error: Exception) {
                val message = error.message ?: "The backup operation could not be completed."
                mutable.value = try { readStatus(message) } catch (_: Exception) { mutable.value.copy(busy = false, message = message) }
            }
        }
    }
}
