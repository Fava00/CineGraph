package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.repository.BackupSource
import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.json.Json

internal data class BackupReadProgress(val movies: Int, val logs: Int)

internal class BackupMergeStaging(private val database: CineGraphDatabase, private val driver: SqlDriver? = null) {
    private val json = Json { explicitNulls = false }
    private val stablePattern = Regex("[0-9a-f]{32}")

    fun stage(source: BackupSource, checkActive: () -> Unit = {}, onProgress: (BackupReadProgress) -> Unit = {}) =
        stageRecords(checkActive, onProgress) { consume ->
            val input = source.open()
            try {
                BackupRecordReader(input, checkActive).read(
                    backupRecordKinds + backupCsvReviewKinds, record = consume
                )
            } finally { input.close() }
        }

    fun stageLibrary(source: CineGraphDatabase, checkActive: () -> Unit) =
        stageRecords(checkActive, {}) { consume ->
            BackupExportService(source).writeBackupRecords(checkActive) { kind, rows ->
                rows.forEach { consume(kind, it) }
            }
            BACKUP_VERSION
        }

    private fun stageRecords(checkActive: () -> Unit, onProgress: (BackupReadProgress) -> Unit,
        read: ((String, String) -> Unit) -> Int) {
        database.transaction {
            val q = database.backupMergeQueries
            check(q.session().executeAsOneOrNull() == null) { "A backup is already awaiting review." }
            check(q.deferredChanges().executeAsList().isEmpty()) { "A previous backup is awaiting sync reconciliation." }
            val libraryIds = mutableSetOf<String>()
            val peopleBatch = driver?.let { BackupPersonStagingBatch(it, checkActive) }
            var count = 0
            var movies = 0
            var logs = 0
            fun stable(value: String?): String {
                require(value != null && value.matches(stablePattern)) { "Invalid stable identifier in backup" }
                return value
            }
            fun positive(value: Long): String {
                require(value > 0) { "Invalid record identifier in backup" }
                return value.toString()
            }
            val version = read { kind, payload ->
                checkActive()
                if (kind != "people") peopleBatch?.flush()
                when (kind) {
                    "movies" -> {
                        val row = json.decodeFromString<MovieBackupRow>(payload)
                        val libraryId = row.libraryStableId
                        require(libraryId != null || (row.isWatched == 0L && row.inWatchlist == 0L && row.addedDate == null)) {
                            "Backup personal movie state has no library identifier"
                        }
                        if (libraryId != null) require(libraryIds.add(stable(libraryId))) { "Duplicate library identifier" }
                        q.insertRecord(kind, positive(row.id), stable(row.stableId), null, null, payload)
                        movies++
                    }
                    "people" -> {
                        val row = json.decodeFromString<MoviePersonBackupRow>(payload)
                        val id = positive(row.id)
                        val movieId = positive(row.movieId)
                        if (peopleBatch == null) q.insertRecord(kind, id, null, movieId, null, payload)
                        else peopleBatch.add(id, movieId, payload)
                    }
                    "logs" -> {
                        val row = json.decodeFromString<MovieLogBackupRow>(payload)
                        q.insertRecord(kind, positive(row.id), stable(row.stableId), positive(row.movieId), null, payload)
                        logs++
                    }
                    "customLists" -> {
                        val row = json.decodeFromString<CustomListBackupRow>(payload)
                        q.insertRecord(kind, positive(row.id), stable(row.stableId), null, null, payload)
                    }
                    "listEntries" -> {
                        val row = json.decodeFromString<ListEntryBackupRow>(payload)
                        val movie = positive(row.movieId)
                        val list = positive(row.listId)
                        q.insertRecord(kind, "$list:$movie", null, movie, list, payload)
                    }
                    "ignoredMovies" -> {
                        val row = json.decodeFromString<IgnoredMovieBackupRow>(payload)
                        q.insertRecord(kind, positive(row.tmdbId), null, null, null, payload)
                    }
                    "csvFilmReviews" -> {
                        json.decodeFromString<com.martonegyed.domain.model.StagedMovie>(payload).validateBackupReview()
                        q.insertRecord(kind, (count + 1).toString(), null, null, null, payload)
                    }
                    "csvRatingReviews" -> {
                        val row = json.decodeFromString<BackupCsvRating>(payload)
                        row.validate()
                        val key = (count + 1).toString()
                        q.insertRecord(kind, key, null, null, null, payload)
                        database.backupCsvRatingLinkQueries.stage(key, row.movieStableId, row.targetLogStableId, row.otherLogStableId)
                    }
                }
                count++
                if (count % 250 == 0) onProgress(BackupReadProgress(movies, logs))
            }
            peopleBatch?.flush()
            require(version in 3..BACKUP_VERSION) { "Only CineGraph version 3 or 4 backups can be merged." }
            require(version >= 4 || backupCsvReviewKinds.all { q.countRecords(it).executeAsOne() == 0L }) {
                "CSV reviews require CineGraph backup version 4."
            }
            require(q.missingMovies().executeAsOne() == 0L) { "Backup contains records referring to a missing film." }
            require(q.missingLists().executeAsOne() == 0L) { "Backup contains records referring to a missing list." }
            checkActive()
            if (peopleBatch?.wroteRecords == true) q.notifyStagedRecords()
            q.createSession(version.toLong(), "staged")
            onProgress(BackupReadProgress(movies, logs))
        }
    }

    fun discard() = database.transaction {
        database.backupMergeQueries.clearReviews()
        database.backupMergeQueries.clearRecords()
        database.backupMergeQueries.clearMovieMap()
        database.backupMergeQueries.clearListMap()
        database.backupCsvRatingLinkQueries.clear()
        database.backupMergeQueries.clearSession()
    }
}
