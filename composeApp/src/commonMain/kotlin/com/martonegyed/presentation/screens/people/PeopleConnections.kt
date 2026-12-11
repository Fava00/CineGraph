package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.domain.repository.FriendshipAction
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.PeopleConnection
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.presentation.account.ProfileAvatar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

internal const val peopleRefreshInterval = 15_000L

internal enum class ConnectionsSection { REQUESTS, BLOCKED }

internal class PeopleConnectionList {
    var rows by mutableStateOf<List<PeopleConnection>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var revision by mutableIntStateOf(0)
        private set

    fun refresh() {
        revision++
    }

    suspend fun load(repository: PeopleRepository) {
        try {
            rows = repository.connections()
            error = null
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            rows = null
            error = peopleErrorMessage(failure)
        }
    }
}

@Composable
internal fun rememberPeopleConnections(poll: Boolean = true): PeopleConnectionList {
    val list = remember { PeopleConnectionList() }
    val repository = koinInject<PeopleRepository>()
    LaunchedEffect(repository, list.revision, poll) {
        if (!poll) return@LaunchedEffect
        while (true) {
            list.load(repository)
            delay(peopleRefreshInterval.milliseconds)
        }
    }
    return list
}

@Composable
internal fun ColumnScope.PeopleConnections(
    section: ConnectionsSection,
    connections: PeopleConnectionList = rememberPeopleConnections(),
    onProfile: ((String) -> Unit)? = null
) {
    val repository = koinInject<PeopleRepository>()
    val scope = rememberCoroutineScope()
    var actionError by remember { mutableStateOf<String?>(null) }
    var changing by remember { mutableStateOf(false) }
    val loadError = connections.error

    val groups = when (section) {
        ConnectionsSection.REQUESTS -> listOf("Incoming" to FriendshipState.INCOMING, "Sent" to FriendshipState.SENT)
        ConnectionsSection.BLOCKED -> listOf("Blocked people" to FriendshipState.BLOCKED)
    }
    if (connections.rows == null && loadError == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            loadError?.let { error ->
                item {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = connections::refresh, enabled = !changing) { Text("Retry") }
                }
            }
            actionError?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error) } }
            if (loadError == null) groups.forEach { (heading, state) ->
                val rows = connections.rows.orEmpty().filter { it.friendship.state == state }
                if (section == ConnectionsSection.REQUESTS) item {
                    Text(
                        heading,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                if (rows.isEmpty()) item {
                    Text(
                        when (state) {
                            FriendshipState.INCOMING -> "No incoming requests."
                            FriendshipState.SENT -> "No sent requests."
                            FriendshipState.BLOCKED -> "No blocked people."
                            else -> "No friends yet. Use Find people to send a request."
                        }, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                items(rows, key = { it.person.ownerId }) { connection ->
                    val person = connection.person
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ProfileAvatar(person.avatarId, Modifier.size(36.dp))
                                Text(person.username, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                if (onProfile != null) {
                                    TextButton(
                                        onClick = { onProfile(person.ownerId) },
                                        enabled = !changing
                                    ) { Text("View profile") }
                                }
                            }
                            FriendshipControls(person.username, state, !changing) { action ->
                                changing = true
                                actionError = null
                                scope.launch {
                                    try {
                                        val result = repository.changeConnection(
                                            person.ownerId,
                                            action,
                                            connection.friendship.revision
                                        )
                                        if (result?.applied == false) actionError =
                                            "This relationship changed. Check the available actions."
                                    } catch (failure: CancellationException) {
                                        throw failure
                                    } catch (failure: Exception) {
                                        actionError = peopleErrorMessage(failure)
                                    } finally {
                                        changing = false
                                        connections.refresh()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FriendshipControls(
    username: String,
    state: FriendshipState,
    enabled: Boolean,
    onAction: (FriendshipAction) -> Unit
) {
    var confirmRemove by remember(username, state) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        when (state) {
            FriendshipState.NONE ->
                Button(onClick = { onAction(FriendshipAction.SEND) }, enabled = enabled) { Text("Send friend request") }

            FriendshipState.INCOMING -> {
                Button(onClick = { onAction(FriendshipAction.ACCEPT) }, enabled = enabled) { Text("Accept request") }
                OutlinedButton(onClick = { onAction(FriendshipAction.DECLINE) }, enabled = enabled) { Text("Decline") }
            }

            FriendshipState.SENT -> {
                Text("Request sent", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onClick = { onAction(FriendshipAction.CANCEL) },
                    enabled = enabled
                ) { Text("Cancel request") }
            }

            FriendshipState.FRIENDS -> {
                Text("Friends", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { confirmRemove = true }, enabled = enabled) {
                    Text(
                        "Remove friend",
                        color = if (enabled) MaterialTheme.colorScheme.error else LocalContentColor.current
                    )
                }
            }

            FriendshipState.BLOCKED -> OutlinedButton(
                onClick = { onAction(FriendshipAction.UNBLOCK) },
                enabled = enabled
            ) {
                Text("Unblock")
            }
        }
    }
    if (confirmRemove) {
        RemoveFriendDialog(
            username,
            enabled,
            onDismiss = { confirmRemove = false },
            onConfirm = {
                confirmRemove = false
                onAction(FriendshipAction.REMOVE)
            }
        )
    }
}

@Composable
internal fun RemoveFriendDialog(username: String, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove $username as a friend?") },
        text = { Text("Both of you will lose access to the other person’s friends-only library.") },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = enabled) {
                Text("Remove friend", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
