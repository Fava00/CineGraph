package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.transfer.ImportedRating
import com.martonegyed.domain.model.MovieLogRules
import com.martonegyed.domain.model.StagedMovie
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val BACKUP_VERSION = 4
internal val backupRecordKinds = setOf("movies", "people", "logs", "customLists", "listEntries", "ignoredMovies")
internal val backupCsvReviewKinds = setOf("csvFilmReviews", "csvRatingReviews")

@Serializable
internal data class BackupCsvRating(
    val movieStableId: String,
    val movieTitle: String,
    val movieYear: Long,
    val targetLogStableId: String,
    val otherLogStableId: String? = null,
    val incoming: ImportedRating
) {
    fun validate() {
        require(listOfNotNull(movieStableId, targetLogStableId, otherLogStableId).all { it.matches(backupIdentityPattern) } &&
            targetLogStableId != otherLogStableId && movieTitle.isNotBlank() &&
            (!incoming.comparesStandaloneRating || otherLogStableId != null)) { "Invalid CSV rating review in backup." }
        require(MovieLogRules.ratingOrNull(incoming.rating) != null) { "Missing CSV rating in backup." }
        MovieLogRules.dateOrNull(incoming.watchedDate)
        MovieLogRules.dateOrNull(incoming.ratedDate)
    }
}

@Serializable
internal data class RestoredCsvRating(val review: BackupCsvRating, val sourceLogs: List<MovieLogBackupRow> = emptyList())

internal fun MovieLogEntity.csvBackupSnapshot() = MovieLogBackupRow(id, movieId, watchedDate, loggedDate, rating,
    review, isRewatch, sourceType, stableId, ratedDate, createdAt)

private val backupIdentityPattern = Regex("[0-9a-f]{32}")

internal fun StagedMovie.validateBackupReview() {
    require(name.isNotBlank()) { "Missing title in a CSV film review." }
    addedDate?.let(MovieLogRules::dateOrNull)
    logs.forEach {
        MovieLogRules.dateOrNull(it.watchedDate)
        MovieLogRules.dateOrNull(it.loggedDate)
        MovieLogRules.dateOrNull(it.ratedDate)
        MovieLogRules.ratingOrNull(it.rating)
    }
}

internal fun csvRatingReviewKey(target: String, other: String, incoming: ImportedRating): String =
    "$target:$other:${Json.encodeToString(incoming)}"

internal class BackupCsvReviews(private val db: CineGraphDatabase) {
    private val backupJson = Json { explicitNulls = false }
    private val history get() = db.csvReviewHistoryQueries
    private val ratings get() = db.csvRatingConflictQueries
    private val films get() = db.csvFilmConflictQueries

    fun filmsForBackup(): List<StagedMovie> = films.pending().executeAsList().map { Json.decodeFromString(it.payload) }

    fun ratingsForBackup(): List<BackupCsvRating> = ratings.backupRows().executeAsList().map {
        BackupCsvRating(it.movieStableId, it.movieTitle, it.movieYear, it.targetLogStableId,
            it.otherLogStableId.takeIf(String::isNotEmpty), Json.decodeFromString(it.incomingRow))
    } + history.detachedRatings().executeAsList().map { Json.decodeFromString<RestoredCsvRating>(it.payload).review }

    fun stageFilm(payload: String) {
        val film = backupJson.decodeFromString<StagedMovie>(payload)
        film.validateBackupReview()
        val key = Json.encodeToString(film)
        if (history.wasHandled("film", key).executeAsOne() == 0L) films.hold(key)
    }

    fun restoreRating(row: BackupCsvRating, movieStableId: String?, targetStableId: String?, otherStableId: String?,
        sourceLogs: List<MovieLogBackupRow> = emptyList()) {
        row.validate()
        val key = csvRatingReviewKey(row.targetLogStableId, row.otherLogStableId.orEmpty(), row.incoming)
        if (history.wasHandled("rating", key).executeAsOne() > 0L || history.attachedRating(key).executeAsOne() > 0L) return

        val movie = movieStableId?.let { db.accountSetupQueries.movieForBackupMerge(it).executeAsOneOrNull() }
        val target = targetStableId?.let { db.viewingSyncQueries.log(it).executeAsOneOrNull() }?.takeIf { it.movieId == movie?.id }
        val other = otherStableId?.let { db.viewingSyncQueries.log(it).executeAsOneOrNull() }
        val payload = Json.encodeToString(RestoredCsvRating(row, sourceLogs))
        if (target == null || row.otherLogStableId != null && (other == null || other.movieId != target.movieId || other.id == target.id)) {
            history.trackRestoredRating(key, payload, null)
            return
        }

        val otherId = other?.stableId.orEmpty()
        val localKey = csvRatingReviewKey(target.stableId, otherId, row.incoming)
        if (history.wasHandled("rating", localKey).executeAsOne() > 0L) {
            history.rememberDecision("rating", key)
            return
        }
        val incoming = Json.encodeToString(row.incoming)
        ratings.hold(target.movieId, target.stableId, otherId, incoming)
        val pendingId = ratings.pendingId(target.stableId, otherId, incoming).executeAsOne()
        history.trackRestoredRating(key, payload, pendingId)
    }

    fun applyStagedRating(recordKey: String, payload: String) {
        val row = backupJson.decodeFromString<BackupCsvRating>(payload)
        val q = db.backupMergeQueries
        val link = db.backupCsvRatingLinkQueries.get(recordKey).executeAsOne()
        val movie = q.recordByStableId("movies", link.movieStableId).executeAsOneOrNull()
            ?.let { q.movieMap(it).executeAsOneOrNull()?.movieStableId }
        val sourceLogs = listOfNotNull(row.targetLogStableId, row.otherLogStableId).mapNotNull { id ->
            q.logSnapshot(id).executeAsOneOrNull()?.let { backupJson.decodeFromString<MovieLogBackupRow>(it) }
        }
        restoreRating(row, movie, link.localTargetLogId, link.localOtherLogId, sourceLogs)
    }

    fun clearPending() {
        history.clearPending()
        ratings.clear()
        films.clear()
    }
}
