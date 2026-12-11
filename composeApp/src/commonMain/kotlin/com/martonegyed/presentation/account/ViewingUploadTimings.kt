package com.martonegyed.presentation.account

import kotlin.time.TimeSource

internal expect fun recordViewingUploadTiming(message: String)

internal class ViewingUploadTimings(
    timeSource: TimeSource = TimeSource.Monotonic,
    private val emit: (String) -> Unit = ::recordViewingUploadTiming
) {
    private data class Counts(
        var attempts: Int = 0, var successes: Int = 0, var retries: Int = 0,
        var timeouts: Int = 0, var failures: Int = 0, var interrupted: Int = 0,
        var totalMs: Long = 0, var maxMs: Long = 0
    )

    private val counts = mutableMapOf<SyncCheckOperation, Counts>()
    private val awaitingFirstCompletion = mutableSetOf<SyncCheckOperation>()
    private val timer = SyncCheckTimer(timeSource) { sample ->
        val row = counts.getValue(sample.operation)
        row.attempts++
        row.totalMs += sample.durationMillis
        row.maxMs = maxOf(row.maxMs, sample.durationMillis)
        when (sample.outcome) {
            SyncCheckOutcome.SUCCESS -> row.successes++
            SyncCheckOutcome.REQUEST_TIMEOUT, SyncCheckOutcome.SOCKET_TIMEOUT -> row.timeouts++
            SyncCheckOutcome.PAUSED, SyncCheckOutcome.CANCELLED -> row.interrupted++
            else -> row.failures++
        }
        if (awaitingFirstCompletion.remove(sample.operation) || row.attempts >= 50 || sample.outcome != SyncCheckOutcome.SUCCESS || sample.durationMillis >= 5000) {
            report(sample.operation, row)
            counts[sample.operation] = Counts()
        }
    }

    suspend fun <T> measure(operation: SyncCheckOperation, retry: Boolean, call: suspend () -> T): T {
        val row = counts.getOrPut(operation) {
            awaitingFirstCompletion.add(operation)
            runCatching { emit("upload_start operation=${operation.name}") }
            Counts()
        }
        if (retry) row.retries++
        return timer.measure(operation, call)
    }

    fun flush() {
        counts.forEach { (operation, row) -> if (row.attempts > 0) report(operation, row) }
        counts.clear()
        awaitingFirstCompletion.clear()
    }

    private fun report(operation: SyncCheckOperation, row: Counts) {
        runCatching {
            emit("upload_summary operation=${operation.name} attempts=${row.attempts} successes=${row.successes} " +
                "retries=${row.retries} timeouts=${row.timeouts} failures=${row.failures} interrupted=${row.interrupted} " +
                "total_ms=${row.totalMs} max_ms=${row.maxMs}")
        }
    }
}
