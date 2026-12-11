package com.martonegyed.data.local.transfer

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.FindCsvFilmCandidates
import com.martonegyed.domain.model.MovieImportKey
import com.martonegyed.domain.model.StagedMovie
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal data class CsvFilmMatch(
    val candidates: List<FindCsvFilmCandidates>,
    val matching: FindCsvFilmCandidates?,
    val canAddSeparate: Boolean
) {
    val needsReview get() = matching == null && candidates.isNotEmpty()
}

internal fun CineGraphDatabase.matchCsvFilm(key: MovieImportKey): CsvFilmMatch {
    val uri = key.letterboxdUri?.takeIf { it.isNotBlank() }
    val imdb = key.imdbId?.takeIf { it.isNotBlank() }
    val candidates = movieEntityQueries.findCsvFilmCandidates(uri, imdb, key.name, key.year.toLong()).executeAsList()
    val identified = candidates.filter { (uri != null && it.letterboxdUri == uri) || (imdb != null && it.imdbId == imdb) }
    val matching = identified.ifEmpty { candidates }.singleOrNull()?.takeIf {
        (uri == null || it.letterboxdUri.isNullOrBlank() || it.letterboxdUri == uri) &&
            (imdb == null || it.imdbId.isNullOrBlank() || it.imdbId == imdb)
    }
    return CsvFilmMatch(identified + candidates.filterNot { it in identified }, matching,
        candidates.isEmpty() || (matching == null && identified.isEmpty() && (uri != null || imdb != null)))
}

internal fun StagedMovie.importKey() = MovieImportKey(name, year, letterboxdUri, imdbId)

internal data class CsvFilmReview(val id: Long, val movie: StagedMovie)

internal sealed interface CsvFilmChoice {
    data class UseFilm(val stableId: String) : CsvFilmChoice
    data object AddSeparate : CsvFilmChoice
    data object Skip : CsvFilmChoice
}

internal class CsvFilmReviewStore(
    private val db: CineGraphDatabase,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val queries get() = db.csvFilmConflictQueries
    val reviews get() = queries.pending().asFlow().mapToList(dispatcher).map { rows ->
        rows.map { CsvFilmReview(it.id, Json.decodeFromString(it.payload)) }
    }

    fun hold(movie: StagedMovie) = queries.hold(Json.encodeToString(movie))

    fun get(id: Long): CsvFilmReview? = queries.get(id).executeAsOneOrNull()?.let {
        CsvFilmReview(it.id, Json.decodeFromString(it.payload))
    }

    suspend fun matches(review: CsvFilmReview): CsvFilmMatch = withContext(dispatcher) {
        db.matchCsvFilm(review.movie.importKey())
    }

    fun remove(review: CsvFilmReview) {
        db.csvReviewHistoryQueries.rememberDecision("film", Json.encodeToString(review.movie))
        queries.remove(review.id)
    }
}
