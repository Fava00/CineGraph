package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.repository.FriendshipAction
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.PeopleProfile
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.domain.repository.PublicProfileStats
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.account.ProfileAvatar
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppSearchField
import com.martonegyed.presentation.components.common.AppTopBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun ColumnScope.FindPeople(screen: Screen, onProfile: (String) -> Unit) {
    val model = screen.koinScreenModel<PeopleSearchModel>()
    val state by model.state.collectAsState()
    LaunchedEffect(model, state.query) {
        if (state.query.isNotBlank() && state.matches == null && !state.searching && state.error == null) {
            delay(300.milliseconds)
            model.search()
        }
    }
    LaunchedEffect(model) {
        while (true) {
            model.refreshResults()
            delay(peopleRefreshInterval.milliseconds)
        }
    }
    PeopleSearchField(state, model::updateQuery, model::search)
    PeopleSearchResults(state, onProfile)
}

@Composable
internal fun PeopleSearchField(
    state: PeopleSearchState,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    inline: Boolean = false
) {
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() {
        if (state.query.isNotBlank() && !state.searching) {
            keyboard?.hide()
            onSearch()
        }
    }

    AppSearchField(
        value = state.query,
        onValueChange = onQuery,
        label = if (inline) "Find people by username" else "Search by username",
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Search
        ),
        onSubmit = ::submit,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun ColumnScope.PeopleSearchResults(state: PeopleSearchState, onProfile: (String) -> Unit) {
    when {
        state.searching -> LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error != null -> Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
        state.matches?.isEmpty() == true -> Text(
            "No matching usernames.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        state.matches != null -> LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.matches.orEmpty(), key = { it.ownerId }) { person ->
                Card(onClick = { onProfile(person.ownerId) }, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ProfileAvatar(person.avatarId, Modifier.size(36.dp))
                        Text(person.username, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        else -> Unit
    }
}

internal data class PeopleProfileScreen(val ownerId: String) : Screen {
    @Composable
    override fun Content() = PeopleLayout("Profile") {
        val navigator = LocalNavigator.currentOrThrow
        PeopleProfileContent(
            ownerId,
            onCompare = { username -> navigator.push(FriendComparisonScreen(ownerId, username)) },
            onBlocked = { navigator.push(BlockedPeopleScreen()) }
        )
    }
}

@Composable
internal fun ColumnScope.PeopleProfileContent(ownerId: String, onCompare: (String) -> Unit, onBlocked: () -> Unit) {
    val navigator = LocalNavigator.currentOrThrow
    val repository = koinInject<PeopleRepository>()
    val scope = rememberCoroutineScope()
    var retry by remember(ownerId) { mutableIntStateOf(0) }
    var profile by remember(ownerId, retry) { mutableStateOf<PeopleProfile?>(null) }
    var loading by remember(ownerId, retry) { mutableStateOf(true) }
    var error by remember(ownerId, retry) { mutableStateOf<String?>(null) }
    var actionError by remember(ownerId) { mutableStateOf<String?>(null) }
    var changing by remember(ownerId) { mutableStateOf(false) }
    var blockedHere by remember(ownerId) { mutableStateOf(false) }
    var confirmBlock by remember(ownerId) { mutableStateOf(false) }
    var confirmRemove by remember(ownerId) { mutableStateOf(false) }
    var showActions by remember(ownerId) { mutableStateOf(false) }
    LaunchedEffect(repository, ownerId, retry) {
        while (true) {
            try {
                if (!changing) {
                    profile = repository.profile(ownerId)
                    error = null
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                profile = null
                error = peopleErrorMessage(failure)
            } finally {
                loading = false
            }
            delay(peopleRefreshInterval.milliseconds)
        }
    }
    when {
        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        error != null -> {
            Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { retry++ }) { Text("Retry") }
        }

        profile == null -> {
            Text(
                if (blockedHere) "This person is blocked." else "This profile is unavailable.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (blockedHere) OutlinedButton(onClick = onBlocked) { Text("Blocked people") }
        }

        else -> profile?.let { selected ->
            val friendship = selected.friendship
            val isFriend = friendship?.state == FriendshipState.FRIENDS
            val username = selected.person.username
            fun updateRelationship(action: FriendshipAction) {
                if (changing || friendship == null) return
                changing = true
                actionError = null
                scope.launch {
                    try {
                        val result = repository.changeConnection(ownerId, action, friendship.revision)
                        if (result?.friendship?.state == FriendshipState.BLOCKED) blockedHere = true
                        if (result?.applied == false) actionError =
                            "This relationship changed. Check the available actions."
                        retry++
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        actionError = peopleErrorMessage(failure)
                        retry++
                    } finally {
                        changing = false
                    }
                }
            }
            LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        ProfileAvatar(selected.person.avatarId, Modifier.size(56.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(username, style = MaterialTheme.typography.headlineSmall)
                            if (isFriend) Text(
                                "Friends",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (friendship != null && friendship.state != FriendshipState.BLOCKED) {
                            Box {
                                IconButton(onClick = { showActions = true }, enabled = !changing) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Profile actions")
                                }
                                DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                                    if (isFriend) DropdownMenuItem(
                                        text = { Text("Remove friend", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            showActions = false
                                            confirmRemove = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Block", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            showActions = false
                                            confirmBlock = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    val stats = selected.stats
                    if (stats == null) Text(
                        "This profile is private.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    else ProfileStats(stats)
                }
                if (friendship != null) {
                    if (!isFriend) item {
                        FriendshipControls(username, friendship.state, !changing, ::updateRelationship)
                    }
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isFriend) {
                                OutlinedButton(
                                    onClick = { navigator.push(FriendLibraryScreen(ownerId, username)) },
                                    enabled = !changing
                                ) { Text("View library") }
                                OutlinedButton(onClick = { onCompare(username) }, enabled = !changing) {
                                    Text("Compare films")
                                }
                            }
                            OutlinedButton(
                                onClick = { navigator.push(SharedListsScreen(ownerId)) },
                                enabled = !changing
                            ) { Text("Shared lists") }
                        }
                    }
                }
                actionError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            }
            if (confirmRemove && isFriend) RemoveFriendDialog(
                username,
                enabled = !changing,
                onDismiss = { confirmRemove = false },
                onConfirm = {
                    confirmRemove = false
                    updateRelationship(FriendshipAction.REMOVE)
                }
            )
            if (confirmBlock) AlertDialog(
                onDismissRequest = { confirmBlock = false },
                title = { Text("Block $username?") },
                text = { Text("This ends any friendship or pending request. Both of you will lose access to each other’s profiles and won’t be able to send requests.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmBlock = false
                        updateRelationship(FriendshipAction.BLOCK)
                    }, enabled = !changing) { Text("Block", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text("Cancel") } }
            )
        }
    }
}

internal class BlockedPeopleScreen : Screen {
    @Composable
    override fun Content() = PeopleLayout("Blocked people") {
        PeopleConnections(ConnectionsSection.BLOCKED)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PeopleLayout(
    title: String,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    val navigator = LocalNavigator.currentOrThrow
    val account = koinInject<AccountFlow>()
    val owner = koinInject<LibraryOwner>()
    val session by account.state.collectAsState()
    val signedIn = owner is LibraryOwner.Account && session.owner == owner &&
            !session.profileSessionRequired && !session.profileDeferred
    Scaffold(topBar = {
        AppTopBar(
            title = { Text(title) }, navigationIcon = { AppBackButton(navigator) },
            actions = { if (signedIn) actions() })
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (signedIn) {
                    content()
                } else {
                    Text(if (session.profileDeferred) "Finish setting up your account to find people." else "Sign in to find people by username.")
                    if (account.configured) {
                        Button(onClick = { if (session.profileSessionRequired) account.signInAgain() else account.show() }) {
                            Text(if (session.profileDeferred) "Finish account setup" else "Sign in")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileStats(stats: PublicProfileStats) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ProfileStatRow("Films watched", stats.filmsWatched.toString())
            ProfileStatRow("Average rating", stats.averageRating?.let { "$it / 5" } ?: "No ratings yet")
            ProfileStatRow("Watch time", stats.knownWatchMinutes?.let { minutes ->
                if (minutes < 60) "$minutes min" else "${minutes / 60}h ${minutes % 60}m"
            } ?: "Runtime unavailable")
            if (stats.knownWatchMinutes != null && stats.viewingsWithoutRuntime > 0) {
                Text(
                    "Watch time includes viewings with a known runtime.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ProfileStatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}
