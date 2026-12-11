package com.martonegyed.data.remote

import com.martonegyed.BuildKonfig
import com.martonegyed.core.AppLogger
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.request.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TmdbMovie(
    val id: Int,
    val title: String,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val overview: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("original_title") val originalTitle: String? = null,
    val alternativeTitles: List<String> = emptyList()
)

@Serializable
data class TmdbSearchResponse(
    val results: List<TmdbMovie>
)


@Serializable
data class TmdbFindResponse(
    @SerialName("movie_results") val movieResults: List<TmdbMovie>
)

@Serializable
internal data class TmdbMovieCard(
    val id: Int,
    @SerialName("poster_path") val posterPath: String? = null,
    val runtime: Int? = null
)

@Serializable
data class TmdbExternalIds(@SerialName("imdb_id") val imdbId: String? = null)

@Serializable
data class TmdbGenre(val id: Int, val name: String)

@Serializable
data class TmdbProductionCompany(val name: String)

@Serializable
data class TmdbProductionCountry(
    @SerialName("name") val name: String
)

@Serializable
data class TmdbSpokenLanguage(
    @SerialName("english_name") val englishName: String
)

@Serializable
data class TmdbCollection(val name: String? = null)


@Serializable
data class TmdbCreditsResponse(
    val cast: List<TmdbCast> = emptyList(),
    val crew: List<TmdbCrew> = emptyList()
)

@Serializable
data class TmdbCast(
    val name: String,
    val character: String? = null,
    @SerialName("profile_path") val profilePath: String? = null
)

@Serializable
data class TmdbCrew(
    val name: String,
    val job: String,
    @SerialName("profile_path") val profilePath: String? = null
)


@Serializable
data class TmdbSimilarResponse(val results: List<TmdbMovie> = emptyList())


@Serializable
data class TmdbReviewsResponse(val results: List<TmdbReview> = emptyList())

@Serializable
data class TmdbReview(
    val author: String = "",
    val content: String = ""
)

@Serializable
data class TmdbVideosResponse(val results: List<TmdbVideo> = emptyList())

@Serializable
data class TmdbVideo(
    val key: String,
    val site: String,
    val type: String,
    val official: Boolean = false
)

@Serializable
data class TmdbReleaseDatesResponse(val results: List<TmdbReleaseDateCountry> = emptyList())

@Serializable
data class TmdbReleaseDateCountry(
    @SerialName("iso_3166_1") val country: String,
    @SerialName("release_dates") val releaseDates: List<TmdbReleaseDate> = emptyList()
)

@Serializable
data class TmdbReleaseDate(
    val certification: String = "",
    @SerialName("release_date") val releaseDate: String = ""
)

@Serializable
data class TmdbTranslationsResponse(val translations: List<TmdbTranslation> = emptyList())

@Serializable
data class TmdbTranslation(
    @SerialName("iso_3166_1") val country: String,
    @SerialName("iso_639_1") val language: String,
    val data: TmdbTranslationData = TmdbTranslationData()
)

@Serializable
data class TmdbTranslationData(val title: String = "")

@Serializable
data class TmdbAlternativeTitle(val title: String = "")

@Serializable
data class TmdbAlternativeTitles(val titles: List<TmdbAlternativeTitle> = emptyList())

@Serializable
data class TmdbTitleIdentity(
    val id: Int,
    @SerialName("alternative_titles") val alternativeTitles: TmdbAlternativeTitles? = null,
    val translations: TmdbTranslationsResponse? = null
) {
    val titles: List<String> get() = (alternativeTitles?.titles.orEmpty().map { it.title } +
        translations?.translations.orEmpty().map { it.data.title }).filter { it.isNotBlank() }.distinct()
}

@Serializable
data class TmdbMovieDetailsResponse(
    val id: Int = 0,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val overview: String? = null,
    val runtime: Int? = null,
    val tagline: String? = null,
    val budget: Long? = null,
    val revenue: Long? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    val popularity: Double? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("belongs_to_collection") val collection: TmdbCollection? = null,
    val genres: List<TmdbGenre> = emptyList(),
    @SerialName("production_companies") val studios: List<TmdbProductionCompany> = emptyList(),
    @SerialName("production_countries") val productionCountries: List<TmdbProductionCountry> = emptyList(),
    @SerialName("spoken_languages") val spokenLanguages: List<TmdbSpokenLanguage> = emptyList(),
    val credits: TmdbCreditsResponse? = null,
    val similar: TmdbSimilarResponse? = null,
    val reviews: TmdbReviewsResponse? = null,
    val videos: TmdbVideosResponse? = null,
    @SerialName("release_dates") val releaseDates: TmdbReleaseDatesResponse? = null,
    val translations: TmdbTranslationsResponse? = null,
    val title: String = "",
    @SerialName("release_date") val releaseDate: String? = null
) {
    val trailerKey: String?
        get() = videos?.results
            ?.filter { it.site == "YouTube" && it.type == "Trailer" }
            ?.maxByOrNull { if (it.official) 1 else 0 }
            ?.key
    val mpaaRating: String?
        get() = releaseDates?.results
            ?.firstOrNull { it.country == "US" }
            ?.releaseDates
            ?.firstOrNull { it.certification.isNotEmpty() }
            ?.certification

    val hungarianTitle: String?
        get() = translations?.translations
            ?.firstOrNull { it.country == "HU" && it.language == "hu" }
            ?.data?.title?.takeIf { it.isNotEmpty() }
}

@Serializable
data class TmdbPerson(
    val id: Int,
    val name: String,
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null
)

@Serializable
data class TmdbPersonSearchResponse(
    val results: List<TmdbPerson> = emptyList()
)

@Serializable
data class TmdbGenreListResponse(
    val genres: List<TmdbGenre> = emptyList()
)

@Serializable
data class TmdbDiscoverMovieResponse(
    val page: Int = 1,
    val results: List<TmdbMovie> = emptyList(),
    @SerialName("total_pages") val totalPages: Int = 1,
    @SerialName("total_results") val totalResults: Int = 0
)


class TmdbApiService(private val client: HttpClient, val scheduler: TmdbRequestScheduler = TmdbRequestScheduler()) {
    private val titleCacheLock = kotlinx.coroutines.sync.Mutex()
    private val titleCache = mutableMapOf<Int, List<String>>()

    suspend fun getMovieAlternativeTitles(id: Int): List<String> {
        titleCacheLock.lock()
        try { titleCache[id]?.let { return it } } finally { titleCacheLock.unlock() }
        val identity = limitedGet("$baseUrl/movie/$id") {
            parameter("api_key", apiKey)
            parameter("append_to_response", "alternative_titles,translations")
        }.body<TmdbTitleIdentity>()
        check(identity.id == id) { "TMDB returned a different movie" }
        val titles = identity.titles
        titleCacheLock.lock()
        try {
            if (titleCache.size >= 256) titleCache.remove(titleCache.keys.first())
            titleCache[id] = titles
        } finally { titleCacheLock.unlock() }
        return titles
    }
    private suspend fun limitedGet(url: String, block: HttpRequestBuilder.() -> Unit) =
        scheduler.execute(url) { client.get(url, block) }

    private val apiKey = BuildKonfig.TMDB_API_KEY
    private val baseUrl = "https://api.themoviedb.org/3"

    internal suspend fun getMovieCard(tmdbId: Int): TmdbMovieCard? =
        try {
            limitedGet("$baseUrl/movie/$tmdbId") { parameter("api_key", apiKey) }
                .body<TmdbMovieCard>().takeIf { it.id == tmdbId }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    suspend fun searchMovie(query: String, year: Int = 0): TmdbSearchResponse? {
        return try {
            limitedGet("https://api.themoviedb.org/3/search/movie") {
                parameter("api_key", BuildKonfig.TMDB_API_KEY)
                parameter("query", query)
                if (year > 0) parameter("primary_release_year", year)
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "searchmovie")
            null
        }
    }

    suspend fun findByImdbId(imdbId: String): TmdbFindResponse? {
        return try {
            limitedGet("https://api.themoviedb.org/3/find/$imdbId") {
                parameter("api_key", BuildKonfig.TMDB_API_KEY)
                parameter("external_source", "imdb_id")
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "findByImdbId")
            null
        }
    }

    suspend fun getMovieImdbId(tmdbId: Int): String? {
        return try {
            val response = limitedGet("https://api.themoviedb.org/3/movie/$tmdbId/external_ids") {
                parameter("api_key", apiKey)
            }
            response.body<TmdbExternalIds>().imdbId?.trim()?.takeIf { it.matches(Regex("tt[0-9]+")) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "getMovieImdbId")
            null
        }
    }

    private val detailRequestsLock = Mutex()
    private val detailRequests = mutableMapOf<Int, CompletableDeferred<TmdbMovieDetailsResponse?>>()

    suspend fun getMovieDetails(tmdbId: Int): TmdbMovieDetailsResponse? {
        val (request, leader) = detailRequestsLock.withLock {
            val existing = detailRequests[tmdbId]
            if (existing != null) existing to false
            else CompletableDeferred<TmdbMovieDetailsResponse?>().also { detailRequests[tmdbId] = it } to true
        }
        if (!leader) {
            val interactive = kotlinx.coroutines.currentCoroutineContext()[TmdbBulkRequest.Key] == null
            if (interactive) scheduler.promote("$baseUrl/movie/$tmdbId")
            try { return request.await() } finally {
                if (interactive) withContext(NonCancellable) { scheduler.releasePromotion("$baseUrl/movie/$tmdbId") }
            }
        }
        try {
            val result = fetchMovieDetails(tmdbId)
            request.complete(result)
            return result
        } catch (error: Throwable) {
            request.completeExceptionally(error)
            throw error
        } finally {
            withContext(NonCancellable) { detailRequestsLock.withLock { detailRequests.remove(tmdbId) } }
        }
    }

    private suspend fun fetchMovieDetails(tmdbId: Int): TmdbMovieDetailsResponse? {
        return try {
            limitedGet("$baseUrl/movie/$tmdbId") {
                parameter("api_key", apiKey)

                parameter("append_to_response", "credits,similar,reviews,videos,release_dates,translations")
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "getMovieDetails")

            null
        }
    }

    suspend fun searchPerson(query: String): TmdbPersonSearchResponse? {
        return try {
            limitedGet("$baseUrl/search/person") {
                parameter("api_key", apiKey)
                parameter("query", query)
                parameter("include_adult", false)
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "searchPerson")

            null
        }
    }

    suspend fun getMovieGenres(): TmdbGenreListResponse? {
        return try {
            limitedGet("$baseUrl/genre/movie/list") {
                parameter("api_key", apiKey)
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "getmoviegenres")

            null
        }
    }

    suspend fun discoverMovies(
        castIds: List<Int> = emptyList(),
        crewIds: List<Int> = emptyList(),
        includedGenreIds: List<Int> = emptyList(),
        excludedGenreIds: List<Int> = emptyList(),
        originalLanguages: List<String> = emptyList(),
        fromYear: Int? = null,
        toYear: Int? = null,
        minRuntime: Int? = null,
        maxRuntime: Int? = null,
        minVoteAverage: Float? = null,
        page: Int = 1
    ): TmdbDiscoverMovieResponse? {
        return try {
            limitedGet("$baseUrl/discover/movie") {
                parameter("api_key", apiKey)
                parameter("include_adult", false)
                parameter("include_video", false)
                parameter("sort_by", "popularity.desc")
                parameter("page", page)

                if (castIds.isNotEmpty()) {
                    parameter("with_cast", castIds.joinToString(","))
                }

                if (crewIds.isNotEmpty()) {
                    parameter("with_crew", crewIds.joinToString(","))
                }

                if (includedGenreIds.isNotEmpty()) {
                    parameter("with_genres", includedGenreIds.joinToString("|"))
                }

                if (excludedGenreIds.isNotEmpty()) {
                    parameter("without_genres", excludedGenreIds.joinToString(","))
                }

                if (originalLanguages.isNotEmpty()) {
                    parameter("with_original_language", originalLanguages.joinToString("|"))
                }

                fromYear?.let { parameter("primary_release_date.gte", "$it-01-01") }
                toYear?.let { parameter("primary_release_date.lte", "$it-12-31") }

                minRuntime?.let { parameter("with_runtime.gte", it) }
                maxRuntime?.let { parameter("with_runtime.lte", it) }
                minVoteAverage?.let { parameter("vote_average.gte", it) }
            }.body()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.exception("TMDBApiService", e, "discovermovies")
            null
        }
    }
}
