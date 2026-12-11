package com.martonegyed.domain.repository

import com.martonegyed.domain.model.Movie
import com.martonegyed.domain.model.MovieLog
import kotlinx.coroutines.flow.Flow

data class MoviePersonalState(
    val logs: List<MovieLog>,
    val rating: Double?,
    val watchedDate: String?,
    val inWatchlist: Boolean,
    val addedDate: String?,
    val isRewatch: Boolean
)

data class MovieCardMetadata(val posterPath: String?, val runtimeMinutes: Int?)

interface MovieDetailsRepository {
    suspend fun getMovie(movieId: Long): Movie?
    suspend fun resolveMovie(movie: Movie): Movie?
    suspend fun getLogs(movieId: Long): List<MovieLog>
    fun observePersonalState(movieId: Long): Flow<MoviePersonalState?>
    fun needsEnrichment(movie: Movie): Boolean

    suspend fun refreshMovie(movie: Movie): Movie
    suspend fun getCardMetadata(tmdbId: Int, known: MovieCardMetadata): MovieCardMetadata
    suspend fun findTmdbIdByImdbId(imdbId: String): Int?
}
