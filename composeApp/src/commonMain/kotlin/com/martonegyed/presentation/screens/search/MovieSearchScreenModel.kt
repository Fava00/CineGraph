package com.martonegyed.presentation.screens.search

import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.domain.model.MovieSearchResult
import com.martonegyed.domain.repository.MovieSearchRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MovieSearchUiState(
    val query: String = "",
    val tmdbTab: Boolean = false,
    val results: List<MovieSearchResult> = emptyList(),
    val isSearching: Boolean = false,
    val savingMovieKey: String? = null,
    val error: String? = null,
    val actionError: String? = null,
    val notice: String? = null,
    val hasSearched: Boolean = false
)

class MovieSearchScreenModel(private val repository: MovieSearchRepository,
    parentJob: kotlinx.coroutines.Job? = null
) : LibraryScreenModel(parentJob) {
    private val _state = MutableStateFlow(MovieSearchUiState())
    val state = _state.asStateFlow()
    val recentQueries = repository.recentQueries
    private var searchJob: Job? = null

    fun setQuery(query: String) {
        searchJob?.cancel()
        _state.value = _state.value.copy(query = query, results = emptyList(),
            isSearching = false, hasSearched = false, error = null, actionError = null, notice = null)
    }

    fun setTmdbTab(tmdb: Boolean) {
        if (_state.value.tmdbTab == tmdb) return
        searchJob?.cancel()
        _state.value = _state.value.copy(tmdbTab = tmdb, results = emptyList(),
            isSearching = false, hasSearched = false, error = null, actionError = null, notice = null)
    }

    fun search(recordHistory: Boolean = true, debounceRemote: Boolean = false) {
        val query = _state.value.query.trim()
        if (query.length < 2) {
            _state.value = _state.value.copy(error = "Enter at least two characters", results = emptyList())
            return
        }
        if (recordHistory) recordCurrentQuery()
        searchJob?.cancel()
        val tmdb = _state.value.tmdbTab
        searchJob = screenModelScope.launch {
            _state.value = _state.value.copy(isSearching = true, error = null, notice = null)
            try {
                if (tmdb && debounceRemote) delay(300)
                val results = if (tmdb) repository.searchTmdb(query) else repository.searchMyLibrary(query)
                _state.value = _state.value.copy(results = results, isSearching = false,
                    hasSearched = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(isSearching = false, error = e.message ?: "Search failed")
            }
        }
    }

    fun recordCurrentQuery() {
        val query = _state.value.query.trim()
        if (query.length < 2) return
        screenModelScope.launch {
            try {
                repository.recordQuery(query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun searchBoth(immediateRemote: Boolean = false) {
        searchJob?.cancel()
        val query = _state.value.query.trim()
        if (query.length < 2) return
        _state.value = _state.value.copy(isSearching = true, hasSearched = false, error = null)
        searchJob = screenModelScope.launch {
            coroutineScope {
                launch { loadQuickResults(query, remote = false) }
                launch {
                    if (!immediateRemote) delay(300)
                    loadQuickResults(query, remote = true)
                }
            }
            _state.value = _state.value.copy(isSearching = false, hasSearched = true)
        }
    }

    private suspend fun loadQuickResults(query: String, remote: Boolean) {
        try {
            val incoming = if (remote) repository.searchTmdb(query) else repository.searchMyLibrary(query)
            val current = _state.value
            val ordered = if (remote) current.results + incoming else incoming + current.results
            _state.value = current.copy(results = mergeQuickResults(ordered))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val message = if (remote) "Could not search TMDb." else "Could not search your library."
            val current = _state.value
            _state.value = current.copy(error = listOfNotNull(current.error, message).distinct().joinToString(" "))
        }
    }

    fun addToWatchlist(movie: MovieSearchResult, onSaved: () -> Unit = {}) {
        if (_state.value.savingMovieKey != null || (movie.tmdbId == null && movie.localId == null)) return
        screenModelScope.launch {
            _state.value = _state.value.copy(savingMovieKey = movie.key, actionError = null, notice = null)
            try {
                val saved = repository.addToWatchlist(movie)
                _state.value = _state.value.copy(
                    results = _state.value.results.map { if (it.searchIdentity == movie.searchIdentity) saved else it },
                    savingMovieKey = null,
                    notice = "${saved.title} added to your watchlist"
                )
                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(savingMovieKey = null,
                    actionError = e.message ?: "Could not add the movie")
            }
        }
    }

    fun prepareViewing(movie: MovieSearchResult, onPrepared: (Long) -> Unit) {
        if (_state.value.savingMovieKey != null) return
        _state.value = _state.value.copy(savingMovieKey = movie.key, actionError = null, notice = null)
        screenModelScope.launch {
            try {
                val localId = repository.prepareForViewing(movie)
                if (_state.value.results.any { it.searchIdentity == movie.searchIdentity }) onPrepared(localId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(actionError = e.message ?: "Could not open this movie. Try again.")
            } finally {
                _state.value = _state.value.copy(savingMovieKey = null)
            }
        }
    }

    fun clearActionError() {
        _state.value = _state.value.copy(actionError = null)
    }
}

internal val MovieSearchResult.searchIdentity: String
    get() = tmdbId?.takeIf { it > 0 }?.let { "tmdb:$it" } ?: key

private fun mergeQuickResults(movies: List<MovieSearchResult>): List<MovieSearchResult> {
    val merged = linkedMapOf<String, MovieSearchResult>()
    for (movie in movies) {
        val previous = merged[movie.searchIdentity]
        merged[movie.searchIdentity] = previous?.copy(
            localId = previous.localId ?: movie.localId,
            year = previous.year?.takeIf { it > 0 } ?: movie.year,
            posterPath = previous.posterPath ?: movie.posterPath,
            overview = previous.overview ?: movie.overview,
            isWatched = previous.isWatched || movie.isWatched,
            inWatchlist = previous.inWatchlist || movie.inWatchlist,
            isInLibrary = previous.isInLibrary || movie.isInLibrary
        ) ?: movie
    }
    return merged.values.toList()
}
