package com.martonegyed.domain.repository

import com.martonegyed.domain.model.MovieSearchResult
import kotlinx.coroutines.flow.Flow

interface MovieSearchRepository {
    val recentQueries: Flow<List<String>>
    suspend fun recordQuery(query: String)
    suspend fun searchMyLibrary(query: String): List<MovieSearchResult>
    suspend fun searchTmdb(query: String): List<MovieSearchResult>
    suspend fun prepareForViewing(movie: MovieSearchResult): Long
    suspend fun addToWatchlist(movie: MovieSearchResult): MovieSearchResult
}
