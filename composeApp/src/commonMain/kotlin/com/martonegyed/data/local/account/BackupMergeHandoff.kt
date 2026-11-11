package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.transfer.export.BackupMergeApply
import com.martonegyed.data.local.transfer.export.BackupLogChoice
import com.martonegyed.data.local.transfer.export.BackupLogReviewItem
import com.martonegyed.data.local.transfer.export.BackupLogReviews
import com.martonegyed.data.local.transfer.export.BackupMovieReviewItem
import com.martonegyed.data.local.transfer.export.BackupMovieReviews

internal class BackupMergeHandoff(private val database: CineGraphDatabase) {
    fun apply(ownerId: String?, supportsMutations: Boolean, checkActive: () -> Unit = {}) = database.transaction {
        BackupMergeApply(database).apply(underSyncHandoff = true, checkActive = checkActive)
        reconcile(ownerId, supportsMutations, checkActive)
    }

    fun chooseLog(item: BackupLogReviewItem, choice: BackupLogChoice, candidateId: String?, ownerId: String?,
                  supportsMutations: Boolean, checkActive: () -> Unit = {}) = database.transaction {
        BackupLogReviews(database).choose(item, choice, candidateId, underSyncHandoff = true)
        reconcile(ownerId, supportsMutations, checkActive)
    }

    fun chooseMovie(item: BackupMovieReviewItem, candidateId: String?, ownerId: String?, supportsMutations: Boolean,
                    checkActive: () -> Unit = {}) = database.transaction {
        val reviews = BackupMovieReviews(database)
        if (candidateId == null) reviews.keepSeparate(item, underSyncHandoff = true)
        else reviews.choose(item, candidateId, underSyncHandoff = true)
        BackupMergeApply(database).apply(underSyncHandoff = true, checkActive = checkActive)
        reconcile(ownerId, supportsMutations, checkActive)
    }

    private fun reconcile(ownerId: String?, supportsMutations: Boolean, checkActive: () -> Unit) {
        BackupWatchlistReconciliation(database).reconcile()
        if (ownerId != null) BackupViewingReconciliation(database).reconcile(ownerId, supportsMutations)
        check(database.backupMergeQueries.deferredChanges().executeAsList().isEmpty()) {
            if (!supportsMutations && database.viewingSyncQueries.control().executeAsOne().enabled == 1L)
                "Your account's server is not ready to sync all restored viewing changes. The backup remains staged."
            else "Some restored changes need sync review before this backup can be applied. The backup remains staged."
        }
        checkActive()
    }
}
