package com.martonegyed.presentation.account

import io.github.jan.supabase.exceptions.HttpRequestException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlin.time.TimeSource

internal enum class SyncCheckOperation { WATCHLIST, VIEWING_HISTORY, VIEWING_ADD, WATCHED_ADD, VIEWING_UPDATE, VIEWING_DELETE, SELECTED_ADD }

internal enum class SyncCheckOutcome { SUCCESS, SOCKET_TIMEOUT, REQUEST_TIMEOUT, CONNECTION_FAILURE, FAILURE, CANCELLED, PAUSED }

internal data class SyncCheckTiming(
    val operation: SyncCheckOperation,
    val durationMillis: Long,
    val outcome: SyncCheckOutcome
) {
    fun logMessage(): String = "operation=${operation.name} duration_ms=$durationMillis outcome=${outcome.name}"
}

internal expect fun recordSyncCheckTiming(timing: SyncCheckTiming)

internal class SyncCheckTimer(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val record: (SyncCheckTiming) -> Unit = ::recordSyncCheckTiming
) {
    suspend fun <T> measure(operation: SyncCheckOperation, block: suspend () -> T): T {
        val start = timeSource.markNow()
        var outcome = SyncCheckOutcome.SUCCESS
        try {
            return block()
        } catch (error: CancellationException) {
            outcome = SyncCheckOutcome.CANCELLED
            throw error
        } catch (error: SyncPausedException) {
            outcome = SyncCheckOutcome.PAUSED
            throw error
        } catch (error: Exception) {
            outcome = when {
                error is SocketTimeoutException -> SyncCheckOutcome.SOCKET_TIMEOUT
                error is HttpRequestTimeoutException -> SyncCheckOutcome.REQUEST_TIMEOUT
                error is HttpRequestException && error.message?.contains("Socket timeout has expired", ignoreCase = true) == true -> SyncCheckOutcome.SOCKET_TIMEOUT
                error is IOException -> SyncCheckOutcome.CONNECTION_FAILURE
                else -> SyncCheckOutcome.FAILURE
            }
            throw error
        } finally {
            val timing = SyncCheckTiming(operation, start.elapsedNow().inWholeMilliseconds, outcome)
            try {
                record(timing)
            } catch (_: Exception) {
            }
        }
    }
}
