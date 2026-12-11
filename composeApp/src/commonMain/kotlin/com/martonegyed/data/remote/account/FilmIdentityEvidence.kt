package com.martonegyed.data.remote.account

import com.martonegyed.data.remote.TmdbApiService
import kotlinx.coroutines.CancellationException

data class FilmIdentifiers(val tmdbId: Long? = null, val imdbId: String? = null, val letterboxdUri: String? = null)

enum class FilmIdentityAssessment { SAME_FILM, DIFFERENT_TMDB_RECORDS, UNVERIFIED }

enum class FilmIdentityUncertainty { MISSING_IDENTIFIERS, INVALID_IDENTIFIER, LOOKUP_UNAVAILABLE, IMDB_NOT_FOUND, AMBIGUOUS_IMDB, INCONSISTENT_IDENTIFIERS, LETTERBOXD_DISAGREEMENT }

data class FilmIdentityEvidence(
    val assessment: FilmIdentityAssessment,
    val firstTmdbId: Long? = null,
    val secondTmdbId: Long? = null,
    val uncertainty: FilmIdentityUncertainty? = null
)

class FilmIdentityEvidenceService(private val findImdbMovies: suspend (String) -> List<Long>?) {
    constructor(tmdb: TmdbApiService) : this({ id -> tmdb.findByImdbId(id)?.movieResults?.map { it.id.toLong() } })

    suspend fun compare(first: FilmIdentifiers, second: FilmIdentifiers): FilmIdentityEvidence {
        val cache = mutableMapOf<String, List<Long>?>()
        suspend fun resolve(ids: FilmIdentifiers): Pair<Long?, FilmIdentityUncertainty?> {
            val tmdbId = ids.tmdbId
            if (tmdbId != null && tmdbId <= 0) return null to FilmIdentityUncertainty.INVALID_IDENTIFIER
            val imdb = ids.imdbId?.trim()?.takeIf { it.isNotEmpty() }
            if (imdb != null && !imdb.matches(Regex("tt[0-9]+"))) return null to FilmIdentityUncertainty.INVALID_IDENTIFIER
            if (imdb == null) return tmdbId to null
            val movies = if (cache.containsKey(imdb)) cache[imdb] else {
                val result = try { findImdbMovies(imdb) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
                cache[imdb] = result
                result
            } ?: return null to FilmIdentityUncertainty.LOOKUP_UNAVAILABLE
            val valid = movies.distinct()
            if (valid.any { it <= 0 }) return null to FilmIdentityUncertainty.INVALID_IDENTIFIER
            if (valid.isEmpty()) return null to FilmIdentityUncertainty.IMDB_NOT_FOUND
            if (valid.size != 1) return null to FilmIdentityUncertainty.AMBIGUOUS_IMDB
            if (tmdbId != null && tmdbId != valid.single()) return null to FilmIdentityUncertainty.INCONSISTENT_IDENTIFIERS
            return valid.single() to null
        }
        val (firstId, firstIssue) = resolve(first)
        val (secondId, secondIssue) = resolve(second)
        val issue = firstIssue ?: secondIssue
        if (issue != null) return FilmIdentityEvidence(FilmIdentityAssessment.UNVERIFIED, firstId, secondId, issue)
        if (firstId == null || secondId == null) return FilmIdentityEvidence(FilmIdentityAssessment.UNVERIFIED, firstId, secondId, FilmIdentityUncertainty.MISSING_IDENTIFIERS)
        if (firstId != secondId) return FilmIdentityEvidence(FilmIdentityAssessment.DIFFERENT_TMDB_RECORDS, firstId, secondId)
        val firstUri = first.letterboxdUri?.trim()?.takeIf { it.isNotEmpty() }
        val secondUri = second.letterboxdUri?.trim()?.takeIf { it.isNotEmpty() }
        if (firstUri != null && secondUri != null && firstUri != secondUri) {
            return FilmIdentityEvidence(FilmIdentityAssessment.UNVERIFIED, firstId, secondId, FilmIdentityUncertainty.LETTERBOXD_DISAGREEMENT)
        }
        return FilmIdentityEvidence(FilmIdentityAssessment.SAME_FILM, firstId, secondId)
    }
}


data class FilmIdentityDetails(val tmdbId: Long, val title: String, val year: Int?, val posterPath: String?, val directors: List<String>)

class FilmIdentityDetailsService(private val fetch: suspend (Int) -> FilmIdentityDetails?) {
    constructor(tmdb: TmdbApiService) : this({ id ->
        tmdb.getMovieDetails(id)?.takeIf { it.id == id }?.let { details ->
            FilmIdentityDetails(id.toLong(), details.title, details.releaseDate?.take(4)?.toIntOrNull(), details.posterPath,
                details.credits?.crew.orEmpty().filter { it.job.equals("Director", ignoreCase = true) }
                    .map { it.name }.filter { it.isNotBlank() }.distinct())
        }
    })

    suspend fun get(id: Long?): FilmIdentityDetails? {
        if (id == null || id <= 0 || id > Int.MAX_VALUE) return null
        val result = try { fetch(id.toInt()) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
        return result?.takeIf { it.tmdbId == id }
    }
}
