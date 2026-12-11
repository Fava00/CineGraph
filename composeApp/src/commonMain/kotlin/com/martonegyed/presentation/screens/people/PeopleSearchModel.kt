package com.martonegyed.presentation.screens.people

import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.domain.repository.PersonSummary
import com.martonegyed.presentation.account.LibraryScreenModel
import com.martonegyed.presentation.account.SyncCallException
import com.martonegyed.presentation.account.SyncFailureKind
import com.martonegyed.presentation.account.SyncStep
import com.martonegyed.presentation.account.classifySyncFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private val usernamePrefix = Regex("^[a-z0-9_.]{1,20}$")

internal data class PeopleSearchState(
    val query: String = "",
    val matches: List<PersonSummary>? = null,
    val searching: Boolean = false,
    val error: String? = null
)

internal class PeopleSearchModel(private val repository: PeopleRepository, parentJob: Job) : LibraryScreenModel(parentJob) {
    private val mutable = MutableStateFlow(PeopleSearchState())
    val state = mutable.asStateFlow()
    private var searchJob: Job? = null

    fun updateQuery(query: String) {
        searchJob?.cancel()
        mutable.value = PeopleSearchState(query = query)
    }

    fun search() = search(showProgress = true)

    fun refreshResults() {
        if (mutable.value.matches != null) search(showProgress = false)
    }

    private fun search(showProgress: Boolean) {
        val current = mutable.value
        if (current.searching) return
        val prefix = current.query.trim().removePrefix("@").lowercase()
        if (!usernamePrefix.matches(prefix)) {
            mutable.value = current.copy(error = "Enter up to 20 letters, numbers, underscores, or periods.")
            return
        }
        searchJob?.cancel()
        if (showProgress) mutable.value = current.copy(searching = true, matches = null, error = null)
        searchJob = screenModelScope.launch {
            try {
                val matches = repository.search(prefix)
                ensureActive()
                mutable.value = current.copy(matches = matches, error = null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                mutable.value = current.copy(matches = null, error = peopleErrorMessage(error))
            }
        }
    }
}

internal fun peopleErrorMessage(error: Exception): String = when (classifySyncFailure(SyncCallException(SyncStep.CHECK, error)).kind) {
    SyncFailureKind.COMPATIBILITY -> "People is unavailable on this server."
    SyncFailureKind.SESSION, SyncFailureKind.ACCESS -> "Sign in with a completed profile to use People."
    SyncFailureKind.CONNECTION -> "Couldn’t connect. Check your internet connection and try again."
    SyncFailureKind.RATE_LIMIT -> "Too many requests. Wait a moment and try again."
    else -> "People is temporarily unavailable. Try again."
}
