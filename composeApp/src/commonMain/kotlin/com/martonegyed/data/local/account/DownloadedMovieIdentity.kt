package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.remote.account.WatchlistMovie
import com.martonegyed.data.remote.account.stableKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class IdentityValues(val id: String, val tmdb: String?, val imdb: String?, val letterboxd: String?)

@Serializable
private data class IdentityApprovalSnapshot(val remote: IdentityValues, val locals: List<IdentityValues>)

private fun CineGraphDatabase.identityApprovalSnapshot(movie: WatchlistMovie, local: String): String {
    val q = watchlistDownloadQueries
    val locals = (q.identityCandidates(movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri).executeAsList() +
        listOfNotNull(q.localMovie(local).executeAsOneOrNull())).distinctBy { it.stableId }.sortedBy { it.stableId }
        .map { IdentityValues(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri) }
    return Json.encodeToString(IdentityApprovalSnapshot(IdentityValues(stableKey(movie.id), movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri), locals))
}

internal fun CineGraphDatabase.approveIdentity(movie: WatchlistMovie, local: String) {
    identityReviewQueries.save(stableKey(movie.id), local, identityApprovalSnapshot(movie, local))
}

internal fun CineGraphDatabase.hasApprovedIdentity(movie: WatchlistMovie, local: String): Boolean {
    val approval = identityReviewQueries.approval(stableKey(movie.id), local).executeAsOneOrNull() ?: return false
    val q = watchlistDownloadQueries
    return q.localIdentity(stableKey(movie.id)).executeAsOneOrNull() == local &&
        q.remoteIdentity(local).executeAsOneOrNull()?.let(::stableKey) == stableKey(movie.id) &&
        approval.snapshot == identityApprovalSnapshot(movie, local)
}

private fun CineGraphDatabase.approvedMovie(remoteId: String, local: String): WatchlistMovie? {
    val row = identityReviewQueries.approval(stableKey(remoteId), local).executeAsOneOrNull() ?: return null
    val snapshot = Json.decodeFromString<IdentityApprovalSnapshot>(row.snapshot)
    val remote = snapshot.remote
    return WatchlistMovie(remote.id, "", 1, "", tmdbId = remote.tmdb?.toLongOrNull(),
        imdbId = remote.imdb, letterboxdUri = remote.letterboxd, inWatchlist = false)
}

internal fun CineGraphDatabase.hasApprovedIdentityConflict(remoteId: String, local: String): Boolean {
    val movie = approvedMovie(remoteId, local) ?: return false
    return hasApprovedIdentity(movie, local) && !normallyCanReceiveIdentity(movie, local)
}

internal fun CineGraphDatabase.hasStaleIdentityApproval(remoteId: String, local: String): Boolean {
    val movie = approvedMovie(remoteId, local) ?: return false
    return !hasApprovedIdentity(movie, local)
}

internal fun CineGraphDatabase.canReceiveIdentity(movie: WatchlistMovie, local: String): Boolean {
    val approval = identityReviewQueries.approval(stableKey(movie.id), local).executeAsOneOrNull()
    return if (approval == null) normallyCanReceiveIdentity(movie, local) else hasApprovedIdentity(movie, local)
}

internal fun CineGraphDatabase.requiresIdentityApproval(movie: WatchlistMovie, local: String): Boolean =
    !normallyCanReceiveIdentity(movie, local) || identityReviewQueries.approval(stableKey(movie.id), local).executeAsOneOrNull() != null

private fun CineGraphDatabase.normallyCanReceiveIdentity(movie: WatchlistMovie, local: String): Boolean {
    val q = watchlistDownloadQueries
    val existing = q.localMovie(local).executeAsOneOrNull() ?: return true
    if (q.identityCandidates(movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri)
            .executeAsList().any { it.stableId != local }) return false
    return (movie.tmdbId == null || existing.tmdbId?.toLongOrNull()?.takeIf { it > 0 }?.let { it == movie.tmdbId } != false) &&
        (movie.imdbId == null || existing.imdbId == null || movie.imdbId == existing.imdbId) &&
        (movie.letterboxdUri == null || existing.letterboxdUri == null || movie.letterboxdUri == existing.letterboxdUri)
}

internal fun CineGraphDatabase.receiveMissingIdentity(movie: WatchlistMovie, local: String) {
    require(canReceiveIdentity(movie, local)) { "Movie identifiers need review before linking" }
    if (!normallyCanReceiveIdentity(movie, local)) return
    val existing = watchlistDownloadQueries.localMovie(local).executeAsOneOrNull() ?: return
    if ((movie.tmdbId == null || (existing.tmdbId?.toLongOrNull() ?: 0) > 0) &&
        (movie.imdbId == null || existing.imdbId != null) &&
        (movie.letterboxdUri == null || existing.letterboxdUri != null)) return
    watchlistDownloadQueries.fillMissingIdentity(movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri, local)
}
