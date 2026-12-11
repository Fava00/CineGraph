package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupLogDecisions(private val database: CineGraphDatabase) {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private fun snapshot(log: MovieLogBackupRow) = json.encodeToString(log.copy(id = 0, movieId = 0))

    fun handledLogId(log: MovieLogBackupRow, movieId: Long): String? {
        val stable = log.stableId ?: return null
        val decision = database.backupMergeQueries.logDecision(stable, snapshot(log)).executeAsOneOrNull() ?: return null
        val local = database.viewingSyncQueries.log(decision.localStableId).executeAsOneOrNull() ?: return null
        return local.stableId.takeIf { local.movieId == movieId }
    }

    fun wasHandled(log: MovieLogBackupRow, movieId: Long) = handledLogId(log, movieId) != null

    fun save(log: MovieLogBackupRow, localStableId: String, choice: String) {
        database.backupMergeQueries.saveLogDecision(requireNotNull(log.stableId), snapshot(log), localStableId, choice)
    }
}
