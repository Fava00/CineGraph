package com.martonegyed.presentation.analytics

import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.domain.model.Movie
import com.martonegyed.domain.model.Person

internal data class AnalyticsPeriod(val range: StatRange, val year: Int?, val month: Int?) {
    fun movies(source: AnalyticsSnapshot): List<Movie> =
        AnalyticsFilters.filterMoviesByRange(source.viewings, range, year, month)

    fun <T> entities(source: AnalyticsSnapshot, selector: (Movie) -> T): Any = movies(source).map {
        EntityInput(it.id, it.rating, it.runtimeMinutes, it.revenue, selector(it))
    }

    fun insights(source: AnalyticsSnapshot): Any = movies(source).map {
        InsightInput(it.id, it.year, it.rating, it.watchedDate, it.isRewatch, it.productionCountries)
    }

    fun duos(source: AnalyticsSnapshot, includeDirectors: Boolean): Any = movies(source).distinctBy { it.id }.map {
        DuoInput(it.id, it.actors, if (includeDirectors) it.directors else null)
    }
}

private data class InsightInput(val id: Int, val year: Int, val rating: Double?, val date: String?,
    val rewatch: Boolean, val countries: List<String>?)

private data class DuoInput(val id: Int, val actors: List<Person>?, val directors: List<Person>?)

private data class EntityInput<T>(val id: Int, val rating: Double?, val runtime: Int?, val revenue: Long?, val entities: T)
