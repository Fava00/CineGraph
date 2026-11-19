package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.repository.BackupSource
import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.json.Json

internal data class BackupReadProgress(val movies: Int, val logs: Int)

internal class BackupMergeStaging(private val database: CineGraphDatabase, private val driver: SqlDriver? = null) {
    private val json = Json { explicitNulls = false }
    private val stablePattern = Regex("[0-9a-f]{32}")

    fun stage(source: BackupSource, checkActive: () -> Unit = {}, onProgress: (BackupReadProgress) -> Unit = {}) {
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
            val input = source.open()
            val version = try {
                BackupRecordReader(input, checkActive).read(
                    setOf("movies", "people", "logs", "customLists", "listEntries", "ignoredMovies")
                ) { kind, payload ->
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
                    }
                    count++
                    if (count % 250 == 0) onProgress(BackupReadProgress(movies, logs))
                }
            } finally {
                input.close()
            }
            peopleBatch?.flush()
            require(version == 3) { "Only CineGraph version 3 backups can be merged." }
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
        database.backupMergeQueries.clearSession()
    }
}
