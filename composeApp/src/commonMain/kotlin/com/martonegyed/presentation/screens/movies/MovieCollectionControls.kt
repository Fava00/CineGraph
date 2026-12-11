package com.martonegyed.presentation.screens.movies

import com.martonegyed.core.ui.languageDisplayName
import com.martonegyed.domain.model.MovieCollectionRow

enum class SortOption(
    val label: String,
    private val ascendingLabel: String,
    private val descendingLabel: String,
    val ascendingByDefault: Boolean = false
) {
    DATE_WATCHED("Date watched", "Oldest first", "Newest first"),
    DATE_ADDED("Date added", "Oldest first", "Newest first"),
    RELEASE_YEAR("Release year", "Oldest first", "Newest first"),
    RATING("Your rating", "Lowest first", "Highest first"),
    NAME("Name", "A–Z", "Z–A", ascendingByDefault = true),
    TMDB_RATING("Average rating (TMDB)", "Lowest first", "Highest first"),
    LENGTH("Film length", "Shortest first", "Longest first", ascendingByDefault = true),
    LIST_RANK("List rank", "Highest rank first", "Lowest rank first", ascendingByDefault = true),
    LIST_ORDER("List order", "First to last", "Last to first", ascendingByDefault = true);

    fun direction(ascending: Boolean): String = if (ascending) ascendingLabel else descendingLabel
}

internal data class CollectionSort(
    val option: SortOption = SortOption.DATE_WATCHED,
    val ascending: Boolean = option.ascendingByDefault
) {
    fun select(option: SortOption): CollectionSort =
        if (option == this.option) copy(ascending = !ascending) else CollectionSort(option)

    fun applyTo(rows: List<MovieCollectionRow>): List<MovieCollectionRow> = when (option) {
        SortOption.DATE_WATCHED -> ordered(rows) { it.watchedDate?.takeIf(String::isNotBlank) }
        SortOption.DATE_ADDED -> ordered(rows) { if (it.listPosition != null) it.listAddedOn else it.watchlistDate?.takeIf(String::isNotBlank) }
        SortOption.RELEASE_YEAR -> ordered(rows) { it.year.takeIf { year -> year > 0 } }
        SortOption.RATING -> ordered(rows) { it.userRating }
        SortOption.NAME -> ordered(rows) { it.name.lowercase() }
        SortOption.TMDB_RATING -> ordered(rows) { it.tmdbVoteAverage }
        SortOption.LENGTH -> ordered(rows) { it.runtimeMinutes?.takeIf { minutes -> minutes > 0 } }
        SortOption.LIST_RANK, SortOption.LIST_ORDER -> ordered(rows) { it.listPosition }
    }

    private fun <T : Comparable<T>> ordered(
        rows: List<MovieCollectionRow>,
        value: (MovieCollectionRow) -> T?
    ): List<MovieCollectionRow> {
        val knownFirst = compareBy<MovieCollectionRow> { value(it) == null }
        val direction = if (ascending) compareBy(selector = value) else compareByDescending(selector = value)
        return rows.sortedWith(knownFirst.then(direction))
    }
}

internal enum class FilterChoice {
    ANY, INCLUDED, EXCLUDED;

    fun next(): FilterChoice = entries[(ordinal + 1) % entries.size]

    fun matches(present: Boolean): Boolean = this == ANY || (this == INCLUDED) == present
}

internal enum class FilmLength(val label: String) {
    ANY("Any"), FEATURE("Feature"), SHORT("Short");

    fun next(): FilmLength = entries[(ordinal + 1) % entries.size]

    fun matches(runtime: Int?): Boolean = when (this) {
        ANY -> true
        FEATURE -> runtime != null && runtime > 40
        SHORT -> runtime != null && runtime in 1..40
    }
}

internal enum class FilmFacet(val label: String, val supportsExclusion: Boolean = false) {
    DECADE("Decade"),
    GENRE("Genre", supportsExclusion = true),
    COUNTRY("Country"),
    LANGUAGE("Language");

    fun nextChoice(current: FilterChoice): FilterChoice = when {
        supportsExclusion -> current.next()
        current == FilterChoice.ANY -> FilterChoice.INCLUDED
        else -> FilterChoice.ANY
    }

    fun values(row: MovieCollectionRow): List<String> = when (this) {
        DECADE -> row.year.takeIf { it > 0 }?.let { listOf((it / 10 * 10).toString()) }.orEmpty()
        GENRE -> row.genres
        COUNTRY -> row.productionCountries
        LANGUAGE -> listOfNotNull(row.originalLanguage)
    }

    fun display(value: String): String = when (this) {
        DECADE -> "${value}s"
        LANGUAGE -> languageDisplayName(value)
        GENRE, COUNTRY -> value
    }
}

internal data class CollectionFilters(
    val watched: FilterChoice = FilterChoice.ANY,
    val watchlist: FilterChoice = FilterChoice.ANY,
    val length: FilmLength = FilmLength.ANY,
    val facets: Map<FilmFacet, Map<String, FilterChoice>> = emptyMap()
) {
    fun withChoice(facet: FilmFacet, value: String, choice: FilterChoice): CollectionFilters {
        val selected = facets[facet].orEmpty()
        val updated = if (choice == FilterChoice.ANY) selected - value else selected + (value to choice)
        return copy(facets = if (updated.isEmpty()) facets - facet else facets + (facet to updated))
    }

    fun matches(row: MovieCollectionRow): Boolean =
        watched.matches(row.isWatched) && watchlist.matches(row.inWatchlist) &&
            length.matches(row.runtimeMinutes) &&
            facets.all { (facet, selected) ->
                val values = facet.values(row)
                val excluded = values.any { selected[it] == FilterChoice.EXCLUDED }
                val matchesIncluded = FilterChoice.INCLUDED !in selected.values ||
                    values.any { selected[it] == FilterChoice.INCLUDED }
                !excluded && matchesIncluded
            }
}
