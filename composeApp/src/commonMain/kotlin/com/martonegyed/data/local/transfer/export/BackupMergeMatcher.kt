package com.martonegyed.data.local.transfer.export

import kotlinx.serialization.Serializable

@Serializable
internal data class BackupMovieIdentity(
    val stableId: String,
    val tmdbId: String?,
    val imdbId: String?,
    val letterboxdUri: String?,
    val name: String? = null,
    val year: Long? = null
)

internal sealed interface BackupMatch {
    data object Add : BackupMatch
    data class Merge(val stableId: String) : BackupMatch
    data class Review(val candidates: List<String>) : BackupMatch
}

internal class BackupMergeMatcher(
    movies: List<BackupMovieIdentity>,
    logs: List<MovieLogBackupRow>
) {
    private val movieByStableId = movies.associateBy { it.stableId }
    private val movieByTmdb = movies.filter { it.tmdbId != null }.groupBy { it.tmdbId }
    private val movieByImdb = movies.filter { it.imdbId != null }.groupBy { it.imdbId }
    private val movieByLetterboxd = movies.filter { it.letterboxdUri != null }.groupBy { it.letterboxdUri }
    private val movieByNameAndYear = movies.filter { it.name != null && it.year != null }
        .groupBy { it.name!!.trim().lowercase() to it.year }
    private val logsByStableId = logs.filter { it.stableId != null }.groupBy { it.stableId }
    private val logsByMovieId = logs.groupBy { it.movieId }

    fun movie(incoming: BackupMovieIdentity): BackupMatch {
        val candidates = buildList {
            movieByStableId[incoming.stableId]?.let(::add)
            incoming.tmdbId?.let { addAll(movieByTmdb[it].orEmpty()) }
            incoming.imdbId?.let { addAll(movieByImdb[it].orEmpty()) }
            incoming.letterboxdUri?.let { addAll(movieByLetterboxd[it].orEmpty()) }
        }.distinctBy { it.stableId }
        if (candidates.isEmpty()) {
            val possible = if (incoming.name != null && incoming.year != null) {
                movieByNameAndYear[incoming.name.trim().lowercase() to incoming.year].orEmpty()
            } else emptyList()
            return if (possible.isEmpty()) BackupMatch.Add else BackupMatch.Review(possible.map { it.stableId })
        }
        if (candidates.size != 1) return BackupMatch.Review(candidates.map { it.stableId })
        val candidate = candidates.single()
        val disagreement = incompatible(candidate.tmdbId, incoming.tmdbId) ||
            incompatible(candidate.imdbId, incoming.imdbId) ||
            incompatible(candidate.letterboxdUri, incoming.letterboxdUri)
        return if (disagreement) BackupMatch.Review(listOf(candidate.stableId)) else BackupMatch.Merge(candidate.stableId)
    }

    fun log(incoming: MovieLogBackupRow, targetMovieId: Long): BackupMatch {
        val stableId = requireNotNull(incoming.stableId)
        val byIdentity = logsByStableId[stableId].orEmpty()
        if (byIdentity.isNotEmpty()) {
            if (byIdentity.size != 1 || byIdentity.single().movieId != targetMovieId) {
                return BackupMatch.Review(byIdentity.mapNotNull { it.stableId })
            }
            return if (compatible(byIdentity.single(), incoming)) BackupMatch.Merge(stableId)
            else BackupMatch.Review(listOf(stableId))
        }
        val sameMovie = logsByMovieId[targetMovieId].orEmpty()
        val candidates = if (incoming.watchedDate != null) {
            sameMovie.filter { it.watchedDate == incoming.watchedDate }
        } else {
            sameMovie.filter { it.watchedDate == null }
        }
        if (candidates.isEmpty()) return BackupMatch.Add
        val ids = candidates.mapNotNull { it.stableId }
        if (incoming.watchedDate == null || candidates.size != 1 || !compatible(candidates.single(), incoming)) {
            return BackupMatch.Review(ids)
        }
        return BackupMatch.Merge(requireNotNull(candidates.single().stableId))
    }

    private fun compatible(existing: MovieLogBackupRow, incoming: MovieLogBackupRow): Boolean =
        isRatingOnly(existing) == isRatingOnly(incoming) && existing.isRewatch == incoming.isRewatch &&
            !incompatible(existing.watchedDate, incoming.watchedDate) &&
            !incompatible(existing.loggedDate, incoming.loggedDate) &&
            !incompatible(existing.rating, incoming.rating) &&
            !incompatible(existing.review?.takeUnless { it.isBlank() }, incoming.review?.takeUnless { it.isBlank() }) &&
            !incompatible(existing.ratedDate, incoming.ratedDate)

    private fun isRatingOnly(log: MovieLogBackupRow): Boolean = log.watchedDate == null &&
        log.sourceType.uppercase() in setOf("RATINGS", "MANUAL_RATING")

    private fun <T> incompatible(left: T?, right: T?): Boolean = left != null && right != null && left != right
}
