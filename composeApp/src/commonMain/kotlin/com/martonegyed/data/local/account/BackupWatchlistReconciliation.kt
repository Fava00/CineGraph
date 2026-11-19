package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase

internal class BackupWatchlistReconciliation(private val database: CineGraphDatabase) {
    fun reconcile(excluded: Set<Pair<String, String>> = emptySet()): Int = database.transactionWithResult {
        if (database.watchlistSyncQueries.tracking().executeAsOne().enabled != 1L) return@transactionWithResult 0
        val staged = database.backupMergeQueries
        var moved = 0
        staged.deferredByKind("watchlist").executeAsList().forEach { stableId ->
            if ("watchlist" to stableId in excluded) return@forEach
            if (database.watchlistDownloadQueries.localMovie(stableId).executeAsOneOrNull() != null) {
                database.watchlistDownloadQueries.queueBackupState(stableId)
                staged.removeDeferred("watchlist", stableId)
                moved++
            }
        }
        moved
    }
}
