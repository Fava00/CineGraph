package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.martonegyed.presentation.components.common.AppSearchField
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.repository.FriendshipAction
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.PeopleConnection
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.ProfileAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private enum class RequestsPanel(val label: String, val state: FriendshipState) {
    INCOMING("Incoming", FriendshipState.INCOMING), SENT("Sent", FriendshipState.SENT)
}

internal class FriendRequestsPage : Screen {
    @Composable
    override fun Content() {
        var managing by remember { mutableStateOf(false) }
        val changing = remember { mutableStateOf(false) }
        PeopleLayout("Friend requests", actions = {
            TextButton(onClick = { managing = !managing }, enabled = !changing.value) {
                Text(if (managing) "Done" else "Manage")
            }
        }) {
            RequestsContent(managing, changing)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ColumnScope.RequestsContent(managing: Boolean, changingState: MutableState<Boolean>) {
    var changing by changingState
    val navigator = LocalNavigator.currentOrThrow
    val repository = koinInject<PeopleRepository>()
    val connections = rememberPeopleConnections(poll = !changing)
    val scope = rememberCoroutineScope()
    var panel by rememberSaveable { mutableStateOf(RequestsPanel.INCOMING) }
    var incomingQuery by rememberSaveable { mutableStateOf("") }
    var sentQuery by rememberSaveable { mutableStateOf("") }
    var selected by remember(managing, panel) { mutableStateOf(emptySet<PeopleConnection>()) }
    var blockTargets by remember(panel) { mutableStateOf(emptyList<PeopleConnection>()) }
    var feedback by remember(panel) { mutableStateOf<String?>(null) }
    var actionError by remember(panel) { mutableStateOf<String?>(null) }
    val incoming = panel == RequestsPanel.INCOMING
    val query = if (incoming) incomingQuery else sentQuery
    val rows = connections.rows.orEmpty().filter { it.friendship.state == panel.state }
    val search = query.trim().removePrefix("@")
    val filtered = rows.filter { it.person.username.contains(search, ignoreCase = true) }
    val targets = filtered.filter { it in selected }

    LaunchedEffect(filtered) { selected = selected.intersect(filtered.toSet()) }

    fun apply(action: FriendshipAction, requests: List<PeopleConnection>) {
        if (changing || requests.isEmpty()) return
        changing = true
        feedback = null
        actionError = null
        scope.launch {
            val updated = mutableSetOf<PeopleConnection>()
            var failureMessage: String? = null
            try {
                for (request in requests) {
                    try {
                        val result =
                            repository.changeConnection(request.person.ownerId, action, request.friendship.revision)
                        if (result?.applied == true) {
                            updated += request
                        } else {
                            failureMessage = "A relationship changed. Check the refreshed requests."
                        }
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        failureMessage = peopleErrorMessage(failure)
                    }
                }
                selected -= updated
                if (updated.isNotEmpty()) {
                    feedback = when (action) {
                        FriendshipAction.ACCEPT -> "Accepted ${requestCount(updated.size)}."
                        FriendshipAction.DECLINE -> "Declined ${requestCount(updated.size)}."
                        FriendshipAction.CANCEL -> "Cancelled ${requestCount(updated.size)}."
                        else -> if (updated.size == 1) "Blocked 1 person." else "Blocked ${updated.size} people."
                    }
                }
                if (failureMessage != null) {
                    actionError = "${requestCount(requests.size - updated.size)} couldn’t be updated. $failureMessage"
                }
                connections.load(repository)
            } finally {
                changing = false
            }
        }
    }

    PrimaryTabRow(selectedTabIndex = panel.ordinal) {
        RequestsPanel.entries.forEach { candidate ->
            Tab(
                selected = panel == candidate, onClick = { panel = candidate }, enabled = !changing,
                text = { Text(candidate.label) })
        }
    }
    AppSearchField(
        value = query,
        onValueChange = { if (incoming) incomingQuery = it else sentQuery = it },
        label = if (incoming) "Search incoming requests" else "Search sent requests",
        enabled = !changing,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth()
    )
    if (changing || (connections.rows == null && connections.error == null)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (managing) {
        Text("${targets.size} selected", style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            if (incoming) Button(enabled = targets.isNotEmpty() && !changing, onClick = {
                apply(FriendshipAction.ACCEPT, targets)
            }) { Text("Accept") }
            OutlinedButton(enabled = targets.isNotEmpty() && !changing, onClick = {
                apply(if (incoming) FriendshipAction.DECLINE else FriendshipAction.CANCEL, targets)
            }) { Text(if (incoming) "Decline" else "Cancel requests") }
            TextButton(enabled = targets.isNotEmpty() && !changing, onClick = { blockTargets = targets }) {
                Text("Block")
            }
        }
    }
    feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    actionError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    val loadError = connections.error
    when {
        loadError != null -> {
            Text(loadError, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = connections::refresh, enabled = !changing) { Text("Retry") }
        }

        connections.rows != null && filtered.isEmpty() -> Text(
            when {
                rows.isEmpty() && incoming -> "No incoming requests."
                rows.isEmpty() -> "No sent requests."
                else -> "No matching usernames."
            }, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().imePadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(filtered, key = { it.person.ownerId }) { request ->
            RequestCard(request, incoming, managing, request in targets, !changing, onProfileOrSelect = {
                if (managing) selected = if (request in selected) selected - request else selected + request
                else navigator.push(PeopleProfileScreen(request.person.ownerId))
            }, onAction = { apply(it, listOf(request)) })
        }
    }
    if (blockTargets.isNotEmpty()) AlertDialog(
        onDismissRequest = { blockTargets = emptyList() },
        title = { Text(if (blockTargets.size == 1) "Block this person?" else "Block ${blockTargets.size} people?") },
        text = { Text("Blocking ends the request and prevents future requests and profile access between you.") },
        confirmButton = {
            TextButton(onClick = {
                val confirmed = blockTargets
                blockTargets = emptyList()
                apply(FriendshipAction.BLOCK, confirmed)
            }) { Text("Block", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { blockTargets = emptyList() }) { Text("Cancel") } }
    )
}

private fun requestCount(count: Int) = if (count == 1) "1 request" else "$count requests"

@ExperimentalMaterial3ExpressiveApi
@Composable
private fun RequestCard(
    request: PeopleConnection,
    incoming: Boolean,
    managing: Boolean,
    selected: Boolean,
    enabled: Boolean,
    onProfileOrSelect: () -> Unit,
    onAction: (FriendshipAction) -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (managing) Checkbox(checked = selected, onCheckedChange = { onProfileOrSelect() }, enabled = enabled)
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onProfileOrSelect)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProfileAvatar(request.person.avatarId, Modifier.size(32.dp))
                Text(
                    "@${request.person.username}", style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            if (!managing) {
                val buttonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                if (incoming) Button(
                    onClick = { onAction(FriendshipAction.ACCEPT) }, shape = ButtonDefaults.squareShape,
                    enabled = enabled, contentPadding = buttonPadding
                ) { Text("Accept") }
                TextButton(
                    onClick = { onAction(if (incoming) FriendshipAction.DECLINE else FriendshipAction.CANCEL) },
                    shape = ButtonDefaults.squareShape, enabled = enabled, contentPadding = buttonPadding
                ) { Text(if (incoming) "Decline" else "Cancel request") }
            }
        }
    }
}
