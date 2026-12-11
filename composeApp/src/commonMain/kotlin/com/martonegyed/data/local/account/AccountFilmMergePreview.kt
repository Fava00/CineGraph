package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.AccountFilmSnapshotResponse
import com.martonegyed.data.remote.account.validateFilmSnapshots
import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.stableKey

data class AccountFilmSnapshot(val film: WatchlistMovie, val viewings: List<RemoteViewing>, val complete: Boolean = false,
    val isWatched: Boolean? = null, val hasPendingWork: Boolean? = null)

data class FilmViewingMerge(val sourceId: String, val targetId: String)
data class FilmViewingReview(val sourceId: String, val candidateIds: List<String>)

data class AccountFilmMergePreview(
    val targetFilmId: String,
    val sourceFilmId: String,
    val targetVersion: Long,
    val sourceVersion: Long,
    val inWatchlist: Boolean,
    val isWatched: Boolean?,
    val additions: List<String>,
    val merges: List<FilmViewingMerge>,
    val reviews: List<FilmViewingReview>,
    val blockers: Set<FilmMergeBlocker>
)

enum class FilmMergeBlocker { IDENTITY_UNVERIFIED, INCOMPLETE_SNAPSHOT, DELETED_FILM, DELETED_VIEWINGS, WATCHLIST_DATE_CONFLICT, DUPLICATE_LOG_ID, MULTIPLE_MATCHES, WATCHED_STATUS_UNAVAILABLE, PENDING_WORK_UNCHECKED, PENDING_WORK }

object AccountFilmMergePreviewer {
    fun preview(target: AccountFilmSnapshot, source: AccountFilmSnapshot, evidence: FilmIdentityAssessment): AccountFilmMergePreview {
        val targetId = stableKey(target.film.id)
        val sourceId = stableKey(source.film.id)
        require(targetId != sourceId && stableKey(target.film.ownerId) == stableKey(source.film.ownerId))
        require(target.film.version > 0 && source.film.version > 0)
        fun validate(snapshot: AccountFilmSnapshot) {
            snapshot.viewings.forEach {
                require(stableKey(it.ownerId) == stableKey(snapshot.film.ownerId) && stableKey(it.movieId) == stableKey(snapshot.film.id) && it.version > 0)
                stableKey(it.id)
            }
        }
        validate(target); validate(source)
        val blockers = mutableSetOf<FilmMergeBlocker>()
        if (evidence != FilmIdentityAssessment.SAME_FILM || target.film.tmdbId == null || target.film.tmdbId != source.film.tmdbId ||
            target.film.imdbId != null && source.film.imdbId != null && target.film.imdbId != source.film.imdbId ||
            target.film.letterboxdUri != null && source.film.letterboxdUri != null && target.film.letterboxdUri != source.film.letterboxdUri)
            blockers.add(FilmMergeBlocker.IDENTITY_UNVERIFIED)
        if (!target.complete || !source.complete) blockers.add(FilmMergeBlocker.INCOMPLETE_SNAPSHOT)
        if (target.isWatched == null || source.isWatched == null) blockers.add(FilmMergeBlocker.WATCHED_STATUS_UNAVAILABLE)
        if (target.hasPendingWork == null || source.hasPendingWork == null) blockers.add(FilmMergeBlocker.PENDING_WORK_UNCHECKED)
        if (target.hasPendingWork == true || source.hasPendingWork == true) blockers.add(FilmMergeBlocker.PENDING_WORK)
        if (target.film.deletedAt != null || source.film.deletedAt != null) blockers.add(FilmMergeBlocker.DELETED_FILM)
        if ((target.viewings + source.viewings).any { it.deletedAt != null }) blockers.add(FilmMergeBlocker.DELETED_VIEWINGS)
        if (target.film.inWatchlist && source.film.inWatchlist && target.film.addedDate != null && source.film.addedDate != null &&
            target.film.addedDate != source.film.addedDate) blockers.add(FilmMergeBlocker.WATCHLIST_DATE_CONFLICT)
        if (target.viewings.groupBy { stableKey(it.id) }.any { it.value.size > 1 } ||
            source.viewings.groupBy { stableKey(it.id) }.any { it.value.size > 1 }) blockers.add(FilmMergeBlocker.DUPLICATE_LOG_ID)
        val additions = mutableListOf<String>()
        val merges = mutableListOf<FilmViewingMerge>()
        val reviews = mutableListOf<FilmViewingReview>()
        source.viewings.filter { it.deletedAt == null }.sortedBy { stableKey(it.id) }.forEach { incoming ->
            val id = stableKey(incoming.id)
            val candidates = target.viewings.filter { other -> other.deletedAt == null && (
                incoming.watchedDate != null && incoming.watchedDate == other.watchedDate ||
                incoming.watchedDate == null && incoming.ratedDate == null ||
                other.watchedDate == null && other.ratedDate == null ||
                incoming.watchedDate == null && incoming.ratedDate != null && incoming.ratedDate in listOf(other.watchedDate, other.ratedDate) ||
                other.watchedDate == null && other.ratedDate != null && other.ratedDate in listOf(incoming.watchedDate, incoming.ratedDate)) }
                .map { stableKey(it.id) }
            if (candidates.isEmpty()) additions.add(id) else reviews.add(FilmViewingReview(id, candidates))
        }
        return AccountFilmMergePreview(targetId, sourceId, target.film.version, source.film.version,
            target.film.inWatchlist || source.film.inWatchlist,
            if (target.isWatched == null || source.isWatched == null) null else target.isWatched || source.isWatched,
            additions, merges, reviews, blockers)
    }
}


data class AccountFilmSnapshotPreview(val viewingRevision: Long, val watchlistRevision: Long, val preview: AccountFilmMergePreview)

fun previewAccountFilmSnapshots(response: AccountFilmSnapshotResponse, ownerId: String, targetId: String, sourceId: String,
                                evidence: FilmIdentityAssessment, localPendingWork: Boolean? = null): AccountFilmSnapshotPreview {
    validateFilmSnapshots(response, ownerId, targetId, sourceId)
    fun snapshot(id: String): AccountFilmSnapshot {
        val remote = response.films.single { stableKey(it.film.id) == stableKey(id) }
        return AccountFilmSnapshot(remote.film, remote.viewings, remote.complete, remote.isWatched, hasPendingWork = localPendingWork)
    }
    return AccountFilmSnapshotPreview(response.viewingRevision, response.watchlistRevision,
        AccountFilmMergePreviewer.preview(snapshot(targetId), snapshot(sourceId), evidence))
}
