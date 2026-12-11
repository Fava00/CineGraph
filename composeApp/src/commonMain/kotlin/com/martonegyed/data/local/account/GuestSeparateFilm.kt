package com.martonegyed.data.local.account

import com.martonegyed.data.remote.TmdbApiService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class GuestSeparateFilm(
    val tmdbId: Int,
    val title: String,
    val year: Long,
    val imdbId: String?,
    val posterPath: String?,
    val overview: String?,
    val runtimeMinutes: Long?
)

internal suspend fun lookupGuestSeparateFilm(id: Int): GuestSeparateFilm? {
    val client = HttpClient {
        install(HttpTimeout) { requestTimeoutMillis = 25_000; connectTimeoutMillis = 10_000; socketTimeoutMillis = 20_000 }
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }
    return try {
        val movie = TmdbApiService(client).getMovieDetails(id) ?: return null
        if (movie.id != id || movie.title.isBlank()) return null
        GuestSeparateFilm(movie.id, movie.title, movie.releaseDate?.take(4)?.toLongOrNull() ?: 0,
            movie.imdbId?.takeIf { it.isNotBlank() }, movie.posterPath, movie.overview, movie.runtime?.toLong())
    } finally { client.close() }
}
