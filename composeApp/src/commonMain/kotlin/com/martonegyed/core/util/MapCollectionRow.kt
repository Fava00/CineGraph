package com.martonegyed.core.util

import com.martonegyed.domain.model.MovieCollectionRow
import kotlinx.serialization.json.Json

fun mapCollectionRow(
    id: Long,
    name: String,
    year: Long,
    posterPath: String?,
    tmdbId: String?,
    letterboxdUri: String?,
    imdbId: String?,
    tmdbVoteAverage: Double?,
    userRating: Double?,
    watchedDate: String?,
    watchlistDate: String?,
    isWatched: Long,
    inWatchlist: Long,
    runtimeMinutes: Long?,
    genres: String?,
    productionCountries: String?,
    originalLanguage: String?
): MovieCollectionRow = MovieCollectionRow(
    id = id.toInt(),
    name = name,
    year = year.toInt(),
    posterPath = posterPath,
    tmdbId = tmdbId?.toIntOrNull(),
    letterboxdUri = letterboxdUri,
    imdbId = imdbId,
    tmdbVoteAverage = tmdbVoteAverage,
    userRating = userRating,
    watchedDate = watchedDate,
    watchlistDate = watchlistDate,
    isWatched = isWatched != 0L,
    inWatchlist = inWatchlist != 0L,
    runtimeMinutes = runtimeMinutes?.toInt()?.takeIf { it > 0 },
    genres = decodeCollectionLabels(genres),
    productionCountries = decodeCollectionLabels(productionCountries),
    originalLanguage = originalLanguage?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
)

private fun decodeCollectionLabels(raw: String?): List<String> =
    raw?.let { runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull() }
        .orEmpty().filter { it.isNotBlank() }
