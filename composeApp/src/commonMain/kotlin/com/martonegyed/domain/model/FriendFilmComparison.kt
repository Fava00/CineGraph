package com.martonegyed.domain.model

import com.martonegyed.domain.repository.FriendMovie
import kotlin.math.abs

internal data class ComparedFilm(val local: MovieCollectionRow, val friend: FriendMovie) {
    val ratingDifference: Double?
        get() {
            val yours = local.userRating ?: return null
            val theirs = friend.rating ?: return null
            return abs(yours - theirs)
        }
}

internal data class FriendFilmComparison(val films: List<ComparedFilm>) {
    val bothRatedCount = films.count { it.ratingDifference != null }
    val averageRatingDifference = films.mapNotNull { it.ratingDifference }.takeIf { it.isNotEmpty() }?.average()
}

internal fun compareWatchedFilms(localFilms: List<MovieCollectionRow>, friendFilms: List<FriendMovie>): FriendFilmComparison {
    val watched = localFilms.filter { it.isWatched }
    val byTmdb = watched.mapNotNull { film -> film.tmdbId?.takeIf { it > 0 }?.let { it to film } }
        .groupBy({ it.first }, { it.second })
    val byImdb = watched.mapNotNull { film -> normalizedImdbId(film.imdbId)?.let { it to film } }
        .groupBy({ it.first }, { it.second })

    val matches = friendFilms.distinctBy { it.movieId }.mapNotNull { friend ->
        val tmdb = friend.tmdbId?.takeIf { it > 0 }
        val imdb = normalizedImdbId(friend.imdbId)
        val tmdbMatches = byTmdb[tmdb]
        val local = if (tmdbMatches != null) {
            tmdbMatches.singleOrNull()?.takeIf {
                val localImdb = normalizedImdbId(it.imdbId)
                imdb == null || localImdb == null || localImdb == imdb
            }
        } else {
            byImdb[imdb]?.singleOrNull()?.takeIf {
                tmdb == null || it.tmdbId == null || it.tmdbId <= 0
            }
        }
        local?.let { ComparedFilm(it, friend) }
    }

    return FriendFilmComparison(
        matches.groupBy { it.local.id }.values.mapNotNull { it.singleOrNull() }
            .sortedWith(compareBy({ it.local.name.lowercase() }, { it.local.year }, { it.local.id }))
    )
}

private fun normalizedImdbId(value: String?): String? =
    value?.trim()?.lowercase()?.takeIf { it.length > 2 && it.startsWith("tt") && it.drop(2).all(Char::isDigit) }
