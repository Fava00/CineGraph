package com.martonegyed.data.local.transfer.export

internal const val BACKUP_SYNC_REVIEW = "sync_blocked"

internal fun isBackupSyncReview(decision: String?, reason: String) = decision == BACKUP_SYNC_REVIEW ||
    reason == "This movie has an unresolved sync change" || reason == "This log has an unresolved sync change" ||
    reason.startsWith("This film cannot be synchronized safely yet.") ||
    reason.startsWith("This viewing cannot be synchronized safely yet.")
