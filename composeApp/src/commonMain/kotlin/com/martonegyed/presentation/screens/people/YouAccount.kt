package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.presentation.account.*
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.screens.import.ImportScreen
import org.koin.compose.koinInject

private data class YouReviews(val count: Long, val guest: Boolean) {
    val visible get() = count > 0 || guest
    val subtitle get() = when (count) {
        0L -> "Guest library needs attention"
        1L -> "1 entry needs attention"
        else -> "$count entries need attention"
    }
}

@Composable
private fun youReviews(account: AccountFlow, guest: Boolean): YouReviews {
    val worker = account.watchlistSync.collectAsState().value
    val watchlist = worker?.state?.collectAsState()?.value
    val viewing = worker?.viewings?.state?.collectAsState()?.value
    return YouReviews((viewing?.blocked ?: 0L) + (watchlist?.conflicts?.size ?: 0) +
        (viewing?.localMergeReviews?.size ?: 0), guest)
}

@Composable
internal fun YouAccountHome(
    account: AccountFlow, wide: Boolean, section: YouAccountSection, onSelect: (YouAccountSection) -> Unit
) {
    val state by account.state.collectAsState()
    val owner = koinInject<LibraryOwner>()
    val signedIn = state.owner != null
    val reviews = youReviews(account, state.pendingGuestIdentity)
    if (wide) {
        Row(Modifier.fillMaxSize()) {
            Surface(Modifier.width(244.dp).fillMaxHeight(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountIdentity(state, owner, account, edit = false)
                    YouMenuRow("Profile", { onSelect(YouAccountSection.PROFILE) }, icon = Icons.Default.Person,
                        selected = section == YouAccountSection.PROFILE)
                    if (signedIn) YouMenuRow("Library & sync", { onSelect(YouAccountSection.SYNC) },
                        badge = reviews.count.takeIf { it > 0 }?.toString(), icon = Icons.Default.Sync,
                        selected = section == YouAccountSection.SYNC || section == YouAccountSection.REVIEWS)
                    YouMenuRow("Data & backups", { onSelect(YouAccountSection.DATA) }, icon = Icons.Default.Storage,
                        selected = section == YouAccountSection.DATA)
                    if (signedIn) YouMenuRow("Account management", { onSelect(YouAccountSection.MANAGEMENT) },
                        icon = Icons.Default.Security, selected = section == YouAccountSection.MANAGEMENT)
                }
            }
            VerticalDivider()
            val visibleSection = if (!signedIn && section != YouAccountSection.DATA) YouAccountSection.PROFILE else section
            Column(Modifier.weight(1f).fillMaxHeight().then(
                if (visibleSection == YouAccountSection.REVIEWS) Modifier else Modifier.verticalScroll(rememberScrollState())
            ).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(visibleSection.title, style = MaterialTheme.typography.headlineSmall)
                key(visibleSection) { YouAccountContent(account, visibleSection, onSelect) }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AccountIdentity(state, owner, account, edit = true)
            if (signedIn) {
                AccountSessionNotice(state, account)
                HorizontalDivider()
                Text("Library & sync", style = MaterialTheme.typography.titleSmall)
                if (reviews.visible) {
                    YouMenuRow("Pending reviews", { onSelect(YouAccountSection.REVIEWS) }, reviews.subtitle,
                        icon = Icons.Default.Info, compact = true)
                }
                YouMenuRow("Sync", { onSelect(YouAccountSection.SYNC) }, "Watchlist and viewing history",
                    icon = Icons.Default.Sync, compact = true)
            } else GuestAccountActions(state, account)
            YouMenuRow("Data & backups", { onSelect(YouAccountSection.DATA) }, "Import, export, and restore",
                icon = Icons.Default.Storage, compact = true)
            if (signedIn) {
                HorizontalDivider()
                Text("Account management", style = MaterialTheme.typography.titleSmall)
                AccountManagement(state, account)
            }
        }
    }
}

internal data class YouAccountPage(private val section: YouAccountSection) : Screen {
    override val key: String = uniqueScreenKey

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val account = koinInject<AccountFlow>()
        Scaffold(topBar = {
            AppTopBar(title = { Text(section.title) }, navigationIcon = { AppBackButton(navigator) })
        }) { padding ->
            if (section == YouAccountSection.REVIEWS) {
                PendingReviews(account, Modifier.padding(padding).padding(16.dp))
            } else {
                Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    YouAccountContent(account, section) { navigator.push(YouAccountPage(it)) }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.YouAccountContent(
    account: AccountFlow, section: YouAccountSection, onSelect: (YouAccountSection) -> Unit
) {
    val state by account.state.collectAsState()
    val worker = account.watchlistSync.collectAsState().value
    val owner = koinInject<LibraryOwner>()
    val navigator = LocalNavigator.currentOrThrow
    when (section) {
        YouAccountSection.PROFILE -> {
            if (state.owner == null) {
                AccountIdentity(state, owner, account, edit = false)
                GuestAccountActions(state, account)
            } else AccountSessionNotice(state, account)
            val profile = state.profile
            if (profile != null) {
                if (!state.profileDeferred && !state.profileSessionRequired) {
                    OutlinedButton(onClick = { account.page(AccountPage.PROFILE_SETTINGS) }, enabled = !state.busy) { Text("Edit profile") }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Avatar", Modifier.weight(1f))
                    ProfileAvatar(profile.avatarId, Modifier.size(36.dp))
                }
                HorizontalDivider()
                ProfileValue("Username", "@${profile.username}")
                ProfileValue("Profile privacy", if (profile.visibility == "public") "Public" else "Private")
            }
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        YouAccountSection.SYNC -> {
            val reviews = youReviews(account, state.pendingGuestIdentity)
            if (reviews.visible) YouMenuRow("Pending reviews", { onSelect(YouAccountSection.REVIEWS) }, reviews.subtitle,
                icon = Icons.Default.Info, compact = true)
            AccountSessionNotice(state, account)
            worker?.syncPause?.let { SyncPreferencesCard(it) }
            if (worker != null) WatchlistSyncCard(worker)
        }
        YouAccountSection.REVIEWS -> PendingReviews(account, Modifier.weight(1f))
        YouAccountSection.DATA -> {
            YouMenuRow("Open data management", { navigator.push(ImportScreen()) }, "Import, export, and restore",
                icon = Icons.Default.Storage, compact = true)
        }
        YouAccountSection.MANAGEMENT -> AccountManagement(state, account)
    }
}

@Composable
private fun AccountIdentity(state: AccountUiState, owner: LibraryOwner, account: AccountFlow, edit: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ProfileAvatar(state.profile?.avatarId ?: "default", Modifier.size(42.dp))
        Column(Modifier.weight(1f)) {
            Text(state.profile?.username?.let { "@$it" } ?: when (owner) {
                is LibraryOwner.Account -> "Account"
                is LibraryOwner.LocalCopy -> "Saved library"
                LibraryOwner.Guest -> "Guest"
            }, style = MaterialTheme.typography.titleMedium)
            Text(when (owner) {
                is LibraryOwner.Account -> "Account library"
                is LibraryOwner.LocalCopy -> "On this device"
                LibraryOwner.Guest -> "Guest library"
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (edit && state.profile != null && !state.profileDeferred && !state.profileSessionRequired) {
            OutlinedButton(onClick = { account.page(AccountPage.PROFILE_SETTINGS) }, enabled = !state.busy) { Text("Edit profile") }
        }
    }
}

@Composable
private fun GuestAccountActions(state: AccountUiState, account: AccountFlow) {
    if (account.configured) {
        Button(onClick = account::show, enabled = !state.busy) { Text("Sign in") }
        TextButton(onClick = { account.page(AccountPage.SIGN_UP) }, enabled = !state.busy) { Text("Create an account") }
    }
    YouMenuRow("Switch library", account::showSavedLibraries, icon = Icons.Default.FolderOpen,
        compact = true, enabled = !state.busy)
}

@Composable
private fun AccountSessionNotice(state: AccountUiState, account: AccountFlow) {
    if (state.profileSessionRequired || state.profileDeferred) {
        Text(if (state.profileSessionRequired) "Sign in again to resume sync. Your local data is available."
            else "Finish setting up your account to enable sync and People.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { if (state.profileSessionRequired) account.signInAgain() else account.show() },
            enabled = !state.busy) {
            Text(if (state.profileSessionRequired) "Sign in again" else "Finish account setup")
        }
    }
}

@Composable
private fun AccountManagement(state: AccountUiState, account: AccountFlow) {
    var signOut by remember { mutableStateOf(false) }
    LaunchedEffect(account, state.owner, state.page) { account.refreshAccountDeletionAvailability() }
    state.email.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    state.message?.takeUnless { it == "Profile updated." }?.let { AccountNotice(it) }
    YouMenuRow("Sign out on this device", { signOut = true },
        icon = Icons.AutoMirrored.Filled.ExitToApp, compact = true, enabled = !state.busy)
    if (state.deletionAvailable && !state.profileSessionRequired) {
        YouMenuRow("Delete account", account::prepareAccountDeletion,
            icon = Icons.Default.DeleteOutline, compact = true, danger = true, enabled = !state.busy)
    }
    if (signOut) AccountSignOutDialog(account) { signOut = false }
}

@Composable
private fun ProfileValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider()
}
