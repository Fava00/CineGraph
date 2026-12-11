package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal data class BackupListCandidate(val stableId: String, val name: String)
internal data class BackupListReviewItem(
    val key: String,
    val reason: String,
    val incoming: CustomListBackupRow,
    val candidates: List<BackupListCandidate>
)

internal class BackupListReviews(private val database: CineGraphDatabase) {
    private val json = Json { explicitNulls = false }

    fun items(): List<BackupListReviewItem> = database.transactionWithResult {
        val candidates = database.movieEntityQueries.selectAllCustomLists().executeAsList()
            .map { BackupListCandidate(it.stableId, it.name) }
        database.backupMergeQueries.reviews().executeAsList().filter { it.kind == "customLists" }.map {
            BackupListReviewItem(it.recordKey, it.reason, json.decodeFromString(it.payload), candidates)
        }
    }

    fun merge(item: BackupListReviewItem, candidateId: String) = database.transaction {
        val current = items().singleOrNull { it.key == item.key }
        check(current == item) { "This list conflict changed; review it again." }
        val target = requireNotNull(current.candidates.singleOrNull { it.stableId == candidateId }) { "Choose an existing list." }
        finish(current, target.stableId)
    }

    fun keepBoth(item: BackupListReviewItem, name: String) = database.transaction {
        val current = items().singleOrNull { it.key == item.key }
        check(current == item) { "This list conflict changed; review it again." }
        val newName = name.trim()
        require(newName.isNotEmpty() && current.candidates.none { it.name == newName }) { "Choose an unused list name." }
        val backupStable = requireNotNull(current.incoming.stableId)
        val stableAvailable = database.accountSetupQueries.listByStableId(backupStable).executeAsOneOrNull() == null
        val id = database.accountSetupQueries.nextListId().executeAsOne()
        BackupExportService(database).restoreListRow(current.incoming.copy(id = id, name = newName,
            stableId = backupStable.takeIf { stableAvailable }))
        val created = database.movieEntityQueries.selectAllCustomLists().executeAsList().single { it.id == id }
        finish(current, created.stableId)
    }

    private fun finish(item: BackupListReviewItem, target: String) {
        val q = database.backupMergeQueries
        q.saveListMap(item.key, target)
        q.saveListDecision(requireNotNull(item.incoming.stableId), item.incoming.name, target)
        q.markApplied("customLists", item.key)
        q.removeReview("customLists", item.key)
    }
}
