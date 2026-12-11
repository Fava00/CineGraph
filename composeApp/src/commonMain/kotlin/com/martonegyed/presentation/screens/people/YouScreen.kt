package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.screens.import.ImportScreen
import org.koin.compose.koinInject

internal enum class YouAccountSection(val title: String) {
    PROFILE("Profile"), SYNC("Library & sync"), REVIEWS("Pending reviews"),
    DATA("Data & backups"), MANAGEMENT("Account management")
}

internal class YouAccountRequest(val section: YouAccountSection, val consume: () -> Unit)
internal val LocalYouAccountRequest = staticCompositionLocalOf<YouAccountRequest?> { null }

internal class YouScreen : Screen {
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val account = koinInject<AccountFlow>()
        val session by account.state.collectAsState()
        val owner = koinInject<LibraryOwner>()
        val signedIn = owner is LibraryOwner.Account && session.owner == owner
        var accountTab by rememberSaveable(owner) { mutableStateOf(!signedIn) }
        var accountSection by rememberSaveable { mutableStateOf(YouAccountSection.PROFILE) }
        val tabs = rememberSaveableStateHolder()
        val request = LocalYouAccountRequest.current

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 720.dp
            LaunchedEffect(request, wide) {
                if (request != null) {
                    if (navigator.lastItem !== this@YouScreen) return@LaunchedEffect
                    accountTab = true
                    if (wide) accountSection = request.section
                    else navigator.push(YouAccountPage(request.section))
                    request.consume()
                }
            }
            Column(Modifier.fillMaxSize()) {
                val colors = MaterialTheme.colorScheme
                val tabBar: @Composable (Modifier) -> Unit = { modifier ->
                    PrimaryTabRow(
                        selectedTabIndex = if (accountTab) 1 else 0,
                        modifier = modifier,
                        containerColor = if (wide) colors.background else colors.surface
                    ) {
                        Tab(selected = !accountTab, onClick = { accountTab = false }, text = { Text("People") })
                        Tab(selected = accountTab, onClick = { accountTab = true }, text = { Text("Account") })
                    }
                }
                if (wide) {
                    Surface(color = colors.background) {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("You", style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.width(20.dp))
                            tabBar(Modifier.width(240.dp))
                        }
                    }
                    HorizontalDivider()
                } else {
                    AppTopBar(title = { Text("You") }, navigationIcon = { AppBackButton(navigator) })
                    tabBar(Modifier.fillMaxWidth())
                }

                tabs.SaveableStateProvider(if (accountTab) "account" else "people") {
                    if (accountTab) {
                        YouAccountHome(account, wide, accountSection) { section ->
                            if (wide) accountSection = section
                            else if (section == YouAccountSection.DATA) navigator.push(ImportScreen())
                            else navigator.push(YouAccountPage(section))
                        }
                    } else if (signedIn && !session.profileDeferred && !session.profileSessionRequired) {
                        PeopleHub(wide, this@YouScreen)
                    } else {
                        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(if (session.profileDeferred) "Finish setting up your account to find people." else "Sign in to find people and see your friends’ films.")
                            if (account.configured) Button(onClick = {
                                if (session.profileSessionRequired) account.signInAgain() else account.show()
                            }) { Text(if (session.profileDeferred) "Finish account setup" else "Sign in") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun YouMenuRow(
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    badge: String? = null,
    icon: ImageVector? = null,
    selected: Boolean = false,
    compact: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
        color = if (selected) colors.secondaryContainer else colors.surfaceContainer,
        contentColor = when {
            danger -> colors.error
            selected -> colors.onSecondaryContainer
            else -> colors.onSurface
        },
        shape = MaterialTheme.shapes.medium
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leading?.invoke()
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(20.dp)) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            badge?.let { Badge { Text(it) } }
            if (compact) Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}
