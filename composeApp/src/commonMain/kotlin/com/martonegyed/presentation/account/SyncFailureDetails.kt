package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
internal fun SyncFailureDetails(failure: SyncFailure?, active: Boolean) {
    if (failure == null) return
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "Hide details" else if (active) "View error details" else "Last sync issue")
    }
    if (expanded) Column {
        Text(if (active) "Current issue" else "Previous issue; sync has since continued", style = MaterialTheme.typography.labelMedium)
        Text("Action: ${failure.step.label}", style = MaterialTheme.typography.bodySmall)
        Text("Type: ${failure.kind.name.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodySmall)
        failure.httpStatus?.let { Text("HTTP status: $it", style = MaterialTheme.typography.bodySmall) }
        failure.code?.let { Text("Error code: $it", style = MaterialTheme.typography.bodySmall) }
        Text("Error type: ${failure.exceptionType}", style = MaterialTheme.typography.bodySmall)
        Text("Time: ${Instant.fromEpochMilliseconds(failure.timeMillis).toLocalDateTime(TimeZone.currentSystemDefault()).toString().replace('T', ' ')}", style = MaterialTheme.typography.bodySmall)
    }
}
