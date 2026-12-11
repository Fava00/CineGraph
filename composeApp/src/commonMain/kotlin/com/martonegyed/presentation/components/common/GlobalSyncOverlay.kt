package com.martonegyed.presentation.components.common

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.remote.TmdbApiService
import com.martonegyed.domain.repository.ImportRepository
import com.martonegyed.domain.repository.ImportPhase
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.account.viewingSyncPhaseLabel
import com.martonegyed.presentation.screens.people.YouAccountSection
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlobalSyncOverlay(account: AccountFlow, onOpenAccount: (YouAccountSection) -> Unit) {
    val imports: ImportRepository = koinInject()
    val api: TmdbApiService = koinInject()
    val phase by imports.phase.collectAsState()
    val imported by imports.importedCount.collectAsState()
    val importTotal by imports.importedTotal.collectAsState()
    val enriched by imports.enrichedCount.collectAsState()
    val enrichTotal by imports.enrichedTotal.collectAsState()
    val pending by imports.hasPendingEnrichment.collectAsState()
    val message by imports.lastMessage.collectAsState()
    val importError by imports.lastError.collectAsState()
    val requests by api.scheduler.state.collectAsState()
    val worker by account.watchlistSync.collectAsState()
    val globalPause = worker?.syncPause?.state?.collectAsState()?.value
    val sync = worker?.state?.collectAsState()?.value
    val metadata = worker?.metadata?.state?.collectAsState()?.value
    val viewings = worker?.viewings?.state?.collectAsState()?.value
    var expanded by remember { mutableStateOf(false) }
    fun open(section: YouAccountSection) {
        expanded = false
        onOpenAccount(section)
    }

    var time by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(requests.cooldownUntil) {
        time = Clock.System.now().toEpochMilliseconds()
        while (time < requests.cooldownUntil) {
            delay(250.milliseconds)
            time = Clock.System.now().toEpochMilliseconds()
        }
    }
    val cooling = time < requests.cooldownUntil
    val importing = phase != ImportPhase.IDLE
    val metadataPending = (metadata?.remaining ?: 0) > 0
    val pendingSync = (sync?.pending ?: 0) + (viewings?.pending ?: 0)
    val viewingReviews = (viewings?.blocked ?: 0) + (viewings?.localMergeReviews?.size ?: 0)
    val needsAttention =
        viewings?.failed == true || viewingReviews > 0 || importError != null || requests.error != null || sync?.message != null || sync?.conflicts?.isNotEmpty() == true || pending
    val visible = (viewings?.pending ?: 0) > 0 || (sync?.pending
        ?: 0) > 0 || importing || metadataPending || cooling || needsAttention
    var dismissed by remember(worker, needsAttention, visible) { mutableStateOf(false) }
    fun dismiss() {
        expanded = false
        dismissed = true
    }
    if (!visible) {
        LaunchedEffect(Unit) { expanded = false }
        return
    }
    if (dismissed) return
    val title = when {
        cooling -> "Waiting for TMDB \u00b7 retrying shortly"
        phase == ImportPhase.IMPORTING -> "Importing movies \u00b7 ${(importTotal - imported).coerceAtLeast(0)} remaining"
        phase == ImportPhase.ENRICHING || (metadata?.running == true && metadataPending) ->
            "Loading movie details \u00b7 ${
                ((if (phase == ImportPhase.ENRICHING) enrichTotal - enriched else 0).coerceAtLeast(
                    0
                )) + (metadata?.remaining ?: 0)
            } remaining"

        viewingReviews > 0 -> "Viewing history \u00b7 $viewingReviews need review"
        sync?.conflicts?.isNotEmpty() == true -> "Watchlist \u00b7 ${sync.conflicts.size} need review"
        viewings?.failed == true -> "Viewing sync \u00b7 needs attention"
        sync?.failure != null -> "Watchlist sync \u00b7 needs attention"
        importError != null || pending -> "Import \u00b7 needs attention"
        requests.error != null -> "TMDB \u00b7 needs attention"
        needsAttention -> "Activity \u00b7 needs attention"
        globalPause?.blocked == true && (metadataPending || pendingSync > 0) ->
            "${if (globalPause.paused) "Sync paused" else "Waiting for Wi-Fi"} \u00b7 ${if (pendingSync > 0) "$pendingSync changes pending" else "${metadata?.remaining} movie details pending"}"

        sync?.retrying == true && sync.pending > 0 -> "Watchlist sync \u00b7 retrying"
        viewings?.retrying == true && viewings.pending > 0 -> "Viewing sync \u00b7 retrying"
        sync?.busy == true && sync.pending > 0 -> if (sync.downloading) "Downloading watchlist changes" else "Syncing watchlist \u00b7 ${sync.pending} remaining"
        viewings?.busy == true && viewings.pending > 0 -> "${viewingSyncPhaseLabel(viewings.phase)} \u00b7 ${viewings.pending} pending"
        (sync?.pending ?: 0) > 0 -> "Watchlist sync \u00b7 ${sync?.pending} pending"
        (viewings?.pending ?: 0) > 0 -> "Viewing history \u00b7 ${viewings?.pending} pending"
        else -> "Movie details \u00b7 ${metadata?.remaining ?: 0} pending"
    }
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(),
        backgroundContent = {},
        onDismiss = { dismiss() },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Surface(
            Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp
        ) {
            Column(Modifier.padding(horizontal = 12.dp).heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.weight(1f)) {
                        Text(title, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        Text(if (expanded) "Hide" else "Details")
                    }
                    IconButton(onClick = ::dismiss, modifier = Modifier.size(40.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Dismiss activity",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (expanded) {
                    if (globalPause?.blocked == true) {
                        ActivityRow(
                            "Automatic sync",
                            "${if (globalPause.paused) "Paused" else "Waiting for Wi-Fi"} \u00b7 changes remain on this device"
                        ) {
                            if (globalPause.paused) TextButton(onClick = { worker?.syncPause?.resume() }) { Text("Resume sync") }
                            else TextButton(onClick = { open(YouAccountSection.SYNC) }) { Text("Sync preferences") }
                        }
                    }
                    if (importing || pending || importError != null) {
                        ActivityRow(
                            "Import", when (phase) {
                                ImportPhase.IMPORTING -> "$imported of $importTotal imported"
                                ImportPhase.ENRICHING -> "$enriched of $enrichTotal processed"
                                else -> importError ?: message ?: "Some movie details need retrying"
                            }
                        ) {
                            if (importing) TextButton(onClick = imports::cancelAll) { Text("Cancel") }
                            else if (pending) TextButton(onClick = { imports.startImportAndEnrich(emptyList()) }) {
                                Text(
                                    "Retry"
                                )
                            }
                        }
                    }
                    if (sync != null && (sync.pending > 0 || sync.message != null || sync.conflicts.isNotEmpty())) {
                        ActivityRow(
                            "Watchlist sync", sync.message ?: when {
                                sync.retrying -> "Sync interrupted \u00b7 retrying"
                                sync.pauseRequested && !sync.paused -> "Pausing after current requests"
                                sync.paused -> "Paused \u00b7 ${sync.pending} pending"
                                sync.downloading -> "Checking changes from other devices"
                                else -> "${sync.completed} sent \u00b7 ${sync.pending} pending"
                            }
                        ) {
                            if (globalPause?.blocked != true) TextButton(
                                onClick = { worker?.pause(!sync.paused) },
                                enabled = !sync.pauseRequested || sync.paused
                            ) { Text(if (sync.paused) "Resume" else "Pause") }
                            if (!sync.busy && !sync.paused && globalPause?.blocked != true) TextButton(onClick = { worker?.retryFromUser() }) {
                                Text(
                                    "Retry"
                                )
                            }
                            if (sync.failure != null) TextButton(onClick = { open(YouAccountSection.SYNC) }) { Text("Details in Account") }
                            if (sync.conflicts.isNotEmpty()) TextButton(onClick = { open(YouAccountSection.REVIEWS) }) {
                                Text(
                                    "Review in Account"
                                )
                            }
                        }
                    }
                    if (viewings != null && (viewings.pending > 0 || viewingReviews > 0 || viewings.failed)) {
                        ActivityRow(
                            "Viewing history", viewings.message ?: when {
                                viewings.retrying -> "Sync interrupted \u00b7 retrying"
                                viewings.paused || globalPause?.blocked == true -> "Paused \u00b7 ${viewings.pending} pending"
                                viewings.busy -> "${viewingSyncPhaseLabel(viewings.phase)} \u00b7 ${viewings.pending} pending, $viewingReviews held for review"
                                else -> "${viewings.pending} pending, $viewingReviews held for review"
                            }
                        ) {
                            if (globalPause?.blocked != true) TextButton(onClick = { worker?.viewings?.pause(!viewings.paused) }) {
                                Text(
                                    if (viewings.paused) "Resume" else "Pause"
                                )
                            }
                            if (!viewings.busy && !viewings.paused && globalPause?.blocked != true) TextButton(onClick = { worker?.viewings?.retryFromUser() }) {
                                Text(
                                    "Retry"
                                )
                            }
                            if (viewings.failure != null) TextButton(onClick = { open(YouAccountSection.SYNC) }) {
                                Text(
                                    "Details in Account"
                                )
                            }
                            if (viewingReviews > 0) TextButton(onClick = { open(YouAccountSection.REVIEWS) }) { Text("Review in Account") }
                        }
                    }
                    if (metadataPending) {
                        ActivityRow(
                            "Movie details", when {
                                cooling -> "Waiting for TMDB \u00b7 retrying shortly"
                                globalPause?.waitingForWifi == true && !globalPause.paused -> "Waiting for Wi-Fi \u00b7 ${metadata?.remaining} remaining"
                                sync?.paused == true || globalPause?.paused == true -> "Paused \u00b7 ${metadata?.remaining} remaining"
                                metadata?.running == true -> "${metadata.completed} loaded \u00b7 ${metadata.remaining} remaining"
                                else -> "${metadata?.remaining} remaining \u00b7 saved for a later retry"
                            }
                        ) {
                            if (globalPause?.blocked != true) TextButton(onClick = { worker?.pause(sync?.paused != true) }) {
                                Text(
                                    if (sync?.paused == true) "Resume sync & details" else "Pause sync & details"
                                )
                            }
                        }
                    }
                    requests.error?.let { ActivityRow("TMDB", it) {} }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityRow(title: String, detail: String, controls: @Composable FlowRowScope.() -> Unit) {
    HorizontalDivider()
    Column(Modifier.padding(top = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(Modifier.fillMaxWidth(), content = controls)
    }
}
