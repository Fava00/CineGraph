package com.martonegyed.presentation.account

import com.martonegyed.data.database.WatchlistPendingOperation
import com.martonegyed.data.remote.account.*
import io.github.jan.supabase.auth.exception.AuthRestException
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

enum class SyncStep(val label: String) {
    ENABLE("Enabling sync"), CHECK("Checking for changes"), UPLOAD("Sending changes"), REVIEW(
        "Checking a review"
    ),
    LOCAL("Processing local data")
}

enum class SyncFailureKind { SESSION, CONNECTION, RATE_LIMIT, SERVER, ACCESS, COMPATIBILITY, REJECTED, UNKNOWN }

data class SyncFailure(
    val kind: SyncFailureKind, val step: SyncStep, val duringEnable: Boolean,
    val httpStatus: Int?, val code: String?, val exceptionType: String, val timeMillis: Long
) {
    fun message(): String {
        val saved = "Changes already saved remain on this device."
        return when (kind) {
            SyncFailureKind.SESSION -> "Your account session couldn't be verified. Sign out on this device, then sign in to the same account again. $saved"
            SyncFailureKind.CONNECTION -> "Couldn't reach the sync service. Check your connection and try again. $saved"
            SyncFailureKind.RATE_LIMIT -> "Sync is temporarily limited. Wait a while before trying again. $saved"
            SyncFailureKind.SERVER -> "The sync service couldn't complete the request. Try again later. $saved"
            SyncFailureKind.ACCESS -> "The server didn't allow this sync. Check your account access or contact the app owner. $saved"
            SyncFailureKind.COMPATIBILITY -> "The app couldn't find a required sync operation on the server. Update the app or contact the app owner. $saved"
            SyncFailureKind.REJECTED -> "The server rejected a sync request. Retry or contact the app owner if it continues. $saved"
            SyncFailureKind.UNKNOWN -> "Sync couldn't finish while ${step.label.lowercase()}. Try again. $saved"
        }
    }
}

internal class SyncCallException(val step: SyncStep, cause: Exception) : Exception(cause)

internal suspend fun <T> syncCall(step: SyncStep, block: suspend () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (error: SyncPausedException) {
    throw error
} catch (error: SyncCallException) {
    throw error
} catch (error: Exception) {
    throw SyncCallException(step, error)
}

internal suspend fun <T> retryTransientSyncCall(
    canRetry: () -> Boolean,
    onRetry: (Boolean) -> Unit,
    block: suspend () -> T
): T {
    val delays = longArrayOf(1_000, 2_000)
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: SyncPausedException) {
            throw error
        } catch (error: Exception) {
            val transient = when (error) {
                is RestException -> error.statusCode in 500..599
                is HttpRequestTimeoutException -> true
                is IOException -> true
                else -> false
            }
            if (!transient || attempt >= delays.size) throw error
            if (!canRetry()) throw SyncPausedException()
            onRetry(true)
            try {
                delay(delays[attempt++].milliseconds)
            } finally {
                onRetry(false)
            }
            if (!canRetry()) throw SyncPausedException()
        }
    }
}

internal fun classifySyncFailure(error: Exception, duringEnable: Boolean = false): SyncFailure {
    val call = error as? SyncCallException
    val cause = (call?.cause as? Exception) ?: error
    val rest = cause as? RestException
    val code = (cause as? PostgrestRestException)?.code?.takeIf { it.matches(Regex("[A-Z0-9]{5,12}")) }
    val step = if (duringEnable) SyncStep.ENABLE else call?.step ?: SyncStep.LOCAL
    val kind = when {
        cause is SyncSessionUnavailableException || rest?.statusCode == 401 ||
                (cause is AuthRestException && cause.error in setOf(
                    "session_not_found",
                    "session_expired",
                    "refresh_token_not_found",
                    "refresh_token_already_used"
                )) -> SyncFailureKind.SESSION

        rest?.statusCode == 403 -> SyncFailureKind.ACCESS
        code == "CG001" || code == "PGRST202" || code == "42883" || code == "42P01" || code == "PGRST205" -> SyncFailureKind.COMPATIBILITY
        rest?.statusCode == 429 -> SyncFailureKind.RATE_LIMIT
        code in setOf("22023", "23514", "22007", "22008", "23505", "23503") -> SyncFailureKind.REJECTED
        rest != null && rest.statusCode in 500..599 -> SyncFailureKind.SERVER
        cause is IOException && call != null -> SyncFailureKind.CONNECTION
        else -> SyncFailureKind.UNKNOWN
    }
    val exceptionType = cause::class.simpleName?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,80}")) } ?: "Exception"
    return SyncFailure(
        kind,
        step,
        duringEnable,
        rest?.statusCode,
        code,
        exceptionType,
        Clock.System.now().toEpochMilliseconds()
    )
}

internal class DiagnosedWatchlistRemote(
    private val remote: WatchlistRemote,
    private val timer: SyncCheckTimer = SyncCheckTimer(),
    private val canRetry: () -> Boolean = { true },
    private val onRetry: (Boolean) -> Unit = {}
) : WatchlistRemote {
    override suspend fun pull(after: Long) = syncCall(SyncStep.CHECK) {
        retryTransientSyncCall(canRetry, onRetry) { timer.measure(SyncCheckOperation.WATCHLIST) { remote.pull(after) } }
    }

    override suspend fun push(operation: WatchlistPendingOperation, remoteId: String) = syncCall(SyncStep.UPLOAD) {
        retryTransientSyncCall(canRetry, onRetry) { remote.push(operation, remoteId) }
    }
}

internal class DiagnosedViewingRemote(
    private val remote: ViewingRemote,
    private val timer: SyncCheckTimer = SyncCheckTimer(),
    private val canRetry: () -> Boolean = { true },
    private val onRetry: (Boolean) -> Unit = {}
) : ViewingRemote {
    private val uploads = if (viewingSyncDiagnosticsEnabled()) ViewingUploadTimings() else null

    fun flushUploadTimings() = uploads?.flush()

    private suspend fun <T> upload(operation: SyncCheckOperation, call: suspend () -> T): T {
        var attempt = 0
        return retryTransientSyncCall(canRetry, onRetry) {
            attempt++
            if (uploads == null) call() else uploads.measure(operation, attempt > 1, call)
        }
    }

    override suspend fun pull(after: Long) = syncCall(SyncStep.CHECK) {
        retryTransientSyncCall(canRetry, onRetry) {
            timer.measure(SyncCheckOperation.VIEWING_HISTORY) {
                remote.pull(
                    after
                )
            }
        }
    }

    override suspend fun append(addition: ViewingAddition) = syncCall(SyncStep.UPLOAD) {
        upload(if (addition.logId == null) SyncCheckOperation.WATCHED_ADD else SyncCheckOperation.VIEWING_ADD) {
            remote.append(addition)
        }
    }

    override suspend fun resolve(request: ViewingResolutionRequest) =
        syncCall(SyncStep.REVIEW) { remote.resolve(request) }

    override suspend fun mutate(request: ViewingMutationRequest) = syncCall(SyncStep.UPLOAD) {
        upload(if (request.delete) SyncCheckOperation.VIEWING_DELETE else SyncCheckOperation.VIEWING_UPDATE) {
            remote.mutate(request)
        }
    }

    override suspend fun resolveDeleted(request: DeletedViewingResolutionRequest) =
        syncCall(SyncStep.REVIEW) { remote.resolveDeleted(request) }

    override suspend fun appendRating(addition: RatingOnlyAddition) =
        syncCall(SyncStep.UPLOAD) { retryTransientSyncCall(canRetry, onRetry) { remote.appendRating(addition) } }

    override suspend fun findViewing(id: String) = syncCall(SyncStep.REVIEW) { remote.findViewing(id) }
    override suspend fun existingViewingIds(ids: List<String>) = syncCall(SyncStep.REVIEW) {
        retryTransientSyncCall(canRetry, onRetry) { remote.existingViewingIds(ids) }
    }

    override suspend fun restoreFilm(request: FilmRestoreRequest) =
        syncCall(SyncStep.REVIEW) { remote.restoreFilm(request) }

    override suspend fun appendSelected(request: SelectedViewingRequest) =
        syncCall(SyncStep.UPLOAD) { upload(SyncCheckOperation.SELECTED_ADD) { remote.appendSelected(request) } }

    override suspend fun appendRelinked(request: RelinkedViewingRequest) =
        syncCall(SyncStep.UPLOAD) { retryTransientSyncCall(canRetry, onRetry) { remote.appendRelinked(request) } }

    override suspend fun appendSeparate(request: SeparateFilmViewingRequest) =
        syncCall(SyncStep.UPLOAD) { retryTransientSyncCall(canRetry, onRetry) { remote.appendSeparate(request) } }

    override suspend fun resolveViewingPair(request: ViewingPairChoiceRequest) =
        syncCall(SyncStep.REVIEW) { retryTransientSyncCall(canRetry, onRetry) { remote.resolveViewingPair(request) } }

    override suspend fun mergeAccountFilms(request: AccountFilmMergeRequest) =
        syncCall(SyncStep.REVIEW) { retryTransientSyncCall(canRetry, onRetry) { remote.mergeAccountFilms(request) } }

    override suspend fun filmMergeSnapshots(first: String, second: String) = syncCall(SyncStep.REVIEW) {
        retryTransientSyncCall(canRetry, onRetry) {
            remote.filmMergeSnapshots(
                first,
                second
            )
        }
    }

    override suspend fun appendSelectedRating(request: SelectedRatingRequest) =
        syncCall(SyncStep.UPLOAD) { retryTransientSyncCall(canRetry, onRetry) { remote.appendSelectedRating(request) } }

    override suspend fun findFilmCandidates(addition: ViewingAddition, linkedRemoteId: String?) =
        syncCall(SyncStep.REVIEW) { remote.findFilmCandidates(addition, linkedRemoteId) }
}
