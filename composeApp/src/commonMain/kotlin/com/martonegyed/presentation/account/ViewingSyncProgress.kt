package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.ViewingQueueCounts

enum class ViewingSyncPhase {
    IDLE, CHECKING, PREPARING, UPLOADING_VIEWINGS, UPLOADING_RATINGS, UPLOADING_CHANGES, RESOLVING_REVIEWS
}

fun viewingSyncPhaseLabel(phase: ViewingSyncPhase): String = when (phase) {
    ViewingSyncPhase.IDLE -> "Syncing viewing history"
    ViewingSyncPhase.CHECKING -> "Checking viewing history"
    ViewingSyncPhase.PREPARING -> "Preparing viewing sync"
    ViewingSyncPhase.UPLOADING_VIEWINGS -> "Uploading watched films and viewings"
    ViewingSyncPhase.UPLOADING_RATINGS -> "Uploading ratings and reviews"
    ViewingSyncPhase.UPLOADING_CHANGES -> "Uploading ratings, reviews and edits"
    ViewingSyncPhase.RESOLVING_REVIEWS -> "Syncing review decisions"
}

internal enum class ViewingSyncDiagnosticEvent { PHASE, HEARTBEAT, FAILED, PAUSED, CANCELLED }

internal data class ViewingSyncDiagnostic(
    val event: ViewingSyncDiagnosticEvent,
    val phase: ViewingSyncPhase,
    val counts: ViewingQueueCounts
) {
    fun logMessage() = "event=${event.name} phase=${phase.name} additions=${counts.additions} ratings=${counts.ratings} " +
        "edits=${counts.edits} decisions=${counts.decisions} awaiting_baseline=${counts.awaitingBaseline} blocked=${counts.blocked}"
}

internal expect fun recordViewingSyncDiagnostic(diagnostic: ViewingSyncDiagnostic)
internal expect fun viewingSyncDiagnosticsEnabled(): Boolean

internal class ViewingSyncDiagnostics(private val record: (ViewingSyncDiagnostic) -> Unit = ::recordViewingSyncDiagnostic) {
    private var lastPhase = ViewingSyncPhase.IDLE
    private var activeLogged = false

    fun phase(phase: ViewingSyncPhase, counts: ViewingQueueCounts) {
        if (phase == lastPhase && (phase == ViewingSyncPhase.IDLE || activeLogged || counts.pending == 0L && phase != ViewingSyncPhase.PREPARING)) return
        lastPhase = phase
        if (phase == ViewingSyncPhase.IDLE) {
            if (activeLogged) emit(ViewingSyncDiagnosticEvent.PHASE, phase, counts)
            activeLogged = false
        } else if (counts.pending > 0 || phase == ViewingSyncPhase.PREPARING || activeLogged) {
            emit(ViewingSyncDiagnosticEvent.PHASE, phase, counts)
            activeLogged = true
        }
    }

    fun heartbeat(phase: ViewingSyncPhase, counts: ViewingQueueCounts) {
        if (phase != ViewingSyncPhase.IDLE && (counts.pending > 0 || phase == ViewingSyncPhase.PREPARING)) {
            lastPhase = phase
            activeLogged = true
            emit(ViewingSyncDiagnosticEvent.HEARTBEAT, phase, counts)
        }
    }

    fun interrupted(event: ViewingSyncDiagnosticEvent, phase: ViewingSyncPhase, counts: ViewingQueueCounts) {
        require(event in setOf(ViewingSyncDiagnosticEvent.FAILED, ViewingSyncDiagnosticEvent.PAUSED, ViewingSyncDiagnosticEvent.CANCELLED))
        if (counts.pending > 0 || activeLogged) emit(event, phase, counts)
    }

    private fun emit(event: ViewingSyncDiagnosticEvent, phase: ViewingSyncPhase, counts: ViewingQueueCounts) {
        try { record(ViewingSyncDiagnostic(event, phase, counts)) } catch (_: Exception) { }
    }
}
