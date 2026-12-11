package com.martonegyed.domain.model

data class MovieCollectionRow(
    val id: Int,
    val name: String,
    val year: Int,
    val posterPath: String?,
    val tmdbId: Int?,
    val letterboxdUri: String?,
    val imdbId: String?,
    val tmdbVoteAverage: Double?,
    val userRating: Double?,
    val watchedDate: String?,
    val watchlistDate: String?,
    val isWatched: Boolean = watchedDate != null,
    val inWatchlist: Boolean = watchlistDate != null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val productionCountries: List<String> = emptyList(),
    val originalLanguage: String? = null,
    val listPosition: Int? = null,
    val listAddedOn: String? = null,
    val listNote: String? = null
) {
    fun toMovie(preferWatchlistDate: Boolean = false): Movie =
        Movie(
            id = id,
            name = name,
            year = year,
            posterPath = posterPath,
            tmdbId = tmdbId,
            letterboxdUri = letterboxdUri,
            imdbId = imdbId,
            rating = userRating,
            watchedDate = if (preferWatchlistDate) {
                watchlistDate ?: watchedDate
            } else {
                watchedDate ?: watchlistDate
            },
            tmdbVoteAverage = tmdbVoteAverage
        )
}

