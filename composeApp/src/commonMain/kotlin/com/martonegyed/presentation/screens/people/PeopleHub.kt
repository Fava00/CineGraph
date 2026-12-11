package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.presentation.account.ProfileAvatar
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private enum class PeoplePane(val title: String) {
    FIND("Find people"), REQUESTS("Friend requests"), BLOCKED("Blocked people"), PROFILE("Profile"), COMPARE("Compare films")
}

@Composable
internal fun PeopleHub(wide: Boolean, screen: Screen) {
    val navigator = LocalNavigator.currentOrThrow
    val connections = rememberPeopleConnections()
    val rows = connections.rows.orEmpty()
    val incoming = rows.count { it.friendship.state == FriendshipState.INCOMING }
    val blocked = rows.count { it.friendship.state == FriendshipState.BLOCKED }
    val friends = rows.filter { it.friendship.state == FriendshipState.FRIENDS }
    var pane by rememberSaveable { mutableStateOf<PeoplePane?>(null) }
    var person by rememberSaveable { mutableStateOf<String?>(null) }
    var comparisonUsername by rememberSaveable { mutableStateOf("") }
    var lastFriend by rememberSaveable { mutableStateOf<String?>(null) }

    fun openProfile(id: String) {
        if (friends.any { it.person.ownerId == id }) lastFriend = id
        if (wide) {
            person = id
            pane = PeoplePane.PROFILE
        } else navigator.push(PeopleProfileScreen(id))
    }

    fun openPane(target: PeoplePane) {
        if (wide) pane = target
        else navigator.push(
            when (target) {
                PeoplePane.REQUESTS -> FriendRequestsPage()
                PeoplePane.BLOCKED -> BlockedPeopleScreen()
                PeoplePane.FIND, PeoplePane.PROFILE, PeoplePane.COMPARE -> error("Use the inline People content")
            }
        )
    }

    LaunchedEffect(wide, connections.rows) {
        if (!wide || pane != null || connections.rows == null) return@LaunchedEffect
        val previous = friends.firstOrNull { it.person.ownerId == lastFriend }
        when {
            incoming > 0 -> pane = PeoplePane.REQUESTS
            previous != null -> openProfile(previous.person.ownerId)
            else -> pane = PeoplePane.FIND
        }
    }

    val menu: @Composable (Modifier) -> Unit = { modifier ->
        LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (wide) item {
                YouMenuRow(
                    "Find people", { openPane(PeoplePane.FIND) }, icon = Icons.Default.Search,
                    selected = wide && pane == PeoplePane.FIND, compact = !wide
                )
            }
            item {
                YouMenuRow(
                    "Friend requests", { openPane(PeoplePane.REQUESTS) },
                    subtitle = "$incoming incoming".takeIf { !wide && incoming > 0 },
                    badge = incoming.takeIf { wide && it > 0 }?.toString(), icon = Icons.Default.PersonAdd,
                    selected = wide && pane == PeoplePane.REQUESTS, compact = !wide
                )
            }
            item { Text("Friends", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall) }
            val error = connections.error
            when {
                error != null -> item {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = connections::refresh) { Text("Retry") }
                }

                connections.rows == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                friends.isEmpty() -> item {
                    Text(
                        "No friends yet.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(friends, key = { it.person.ownerId }) { connection ->
                val friend = connection.person
                YouMenuRow(
                    "@${friend.username}", { openProfile(friend.ownerId) },
                    selected = wide && (pane == PeoplePane.PROFILE || pane == PeoplePane.COMPARE) && person == friend.ownerId,
                    compact = !wide,
                    leading = { ProfileAvatar(friend.avatarId, Modifier.size(36.dp)) })
            }
            item {
                YouMenuRow(
                    "Blocked people",
                    { openPane(PeoplePane.BLOCKED) },
                    badge = connections.rows?.let { blocked.toString() },
                    icon = Icons.Default.Block,
                    selected = wide && pane == PeoplePane.BLOCKED,
                    compact = !wide
                )
            }
        }
    }
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Surface(Modifier.width(244.dp).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                menu(Modifier.fillMaxSize())
            }
            VerticalDivider()
            Column(
                Modifier.weight(1f).fillMaxHeight().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val detail = pane
                if (detail != null) {
                    if (detail == PeoplePane.COMPARE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { pane = PeoplePane.PROFILE }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to profile")
                            }
                            Text(detail.title, style = MaterialTheme.typography.headlineSmall)
                        }
                    } else Text(detail.title, style = MaterialTheme.typography.headlineSmall)
                    if (detail == PeoplePane.REQUESTS && incoming > 0) Text(if (incoming == 1) "1 incoming request" else "$incoming incoming requests")
                    key(detail, person.takeIf { detail == PeoplePane.PROFILE || detail == PeoplePane.COMPARE }) {
                        when (detail) {
                            PeoplePane.FIND -> FindPeople(screen, ::openProfile)
                            PeoplePane.REQUESTS -> PeopleConnections(
                                ConnectionsSection.REQUESTS,
                                connections,
                                ::openProfile
                            )

                            PeoplePane.BLOCKED -> PeopleConnections(ConnectionsSection.BLOCKED, connections)
                            PeoplePane.PROFILE -> person?.let { id ->
                                PeopleProfileContent(
                                    id,
                                    onCompare = { username ->
                                        comparisonUsername = username
                                        pane = PeoplePane.COMPARE
                                    },
                                    onBlocked = { openPane(PeoplePane.BLOCKED) }
                                )
                            }
                            PeoplePane.COMPARE -> person?.let {
                                FriendComparisonContent(it, comparisonUsername, visible = navigator.lastItem === screen)
                            }
                        }
                    }
                }
            }
        }
    } else {
        val model = screen.koinScreenModel<PeopleSearchModel>()
        val search by model.state.collectAsState()
        val keyboard = LocalSoftwareKeyboardController.current
        val query = search.query
        LaunchedEffect(model, query) {
            if (query.isNotBlank() && search.matches == null && !search.searching && search.error == null) {
                delay(300.milliseconds)
                model.search()
            }
        }
        Column(Modifier.fillMaxSize().imePadding()) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                PeopleSearchField(search, model::updateQuery, model::search, inline = true)
            }
            if (query.isBlank()) menu(Modifier.weight(1f).fillMaxWidth())
            else Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
                PeopleSearchResults(search) {
                    keyboard?.hide()
                    openProfile(it)
                }
            }
        }
    }
}
