package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupLogDecisions(private val database: CineGraphDatabase) {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private fun snapshot(log: MovieLogBackupRow) = json.encodeToString(log.copy(id = 0, movieId = 0))

    fun wasHandled(log: MovieLogBackupRow, movieId: Long): Boolean {
        val stable = log.stableId ?: return false
        val decision = database.backupMergeQueries.logDecision(stable, snapshot(log)).executeAsOneOrNull() ?: return false
        val local = database.viewingSyncQueries.log(decision.localStableId).executeAsOneOrNull() ?: return false
        return local.movieId == movieId
    }

    fun save(log: MovieLogBackupRow, localStableId: String, choice: String) {
        database.backupMergeQueries.saveLogDecision(requireNotNull(log.stableId), snapshot(log), localStableId, choice)
    }
}
