package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.WatchlistPendingOperation

class WatchlistOutbox(private val database: CineGraphDatabase) {
    private val queries get() = database.watchlistSyncQueries

    fun enable() = database.transaction {
        if (queries.tracking().executeAsOne().enabled == 0L) {
            queries.seedWatchlist()
            queries.enableTracking()
        }
    }

    val readyCount get() = queries.readyCount().executeAsOne()

    fun next(): WatchlistPendingOperation? = batch(1).firstOrNull()

    fun batch(limit: Int): List<WatchlistPendingOperation> = database.transactionWithResult {
        require(limit in 1..4)
        val pending = queries.readyPending(limit.toLong()).executeAsList()
        val available = limit - pending.size
        if (available > 0) {
            queries.readyDirty(available.toLong()).executeAsList().forEach { queries.stageOperation(it.movieStableId) }
        }
        queries.readyPending(limit.toLong()).executeAsList()
    }

    fun acknowledge(operationId: String, serverVersion: Long) = database.transaction {
        val operation = queries.pendingByOperation(operationId).executeAsOneOrNull() ?: return@transaction
        require(serverVersion > operation.expectedVersion || serverVersion == operation.expectedVersion && serverVersion > 0)
        queries.saveRemoteVersion(operation.movieStableId, serverVersion)
        queries.removeAcknowledgedDirty(operation.movieStableId, operation.sequence)
        queries.removePending(operationId)
    }

    fun conflict(operationId: String, response: String) {
        require(response.isNotBlank())
        queries.markConflict(response, operationId)
    }

    fun <T> replacingLibrary(block: () -> T): T = database.transactionWithResult {
        if (queries.tracking().executeAsOne().enabled == 0L) return@transactionWithResult block()
        database.watchlistDownloadQueries.queueRemovals()
        val result = applyingRemote(block)
        database.watchlistDownloadQueries.queueCurrent()
        result
    }

    fun <T> applyingRemote(block: () -> T): T = database.transactionWithResult {
        val previous = queries.tracking().executeAsOne().suppressed
        queries.setSuppressed(1)
        try { block() } finally { queries.setSuppressed(previous) }
    }
}
