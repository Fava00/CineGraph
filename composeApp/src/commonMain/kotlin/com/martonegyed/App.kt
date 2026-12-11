package com.martonegyed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import com.martonegyed.presentation.account.StartupScreen
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.account.SecureStoreFactory
import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.presentation.account.LibrarySessionController
import com.martonegyed.presentation.account.LibrarySessionState
import com.martonegyed.presentation.account.AccountPanel
import com.martonegyed.presentation.account.AccountPage
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.martonegyed.core.ui.CineGraphTheme
import org.koin.compose.KoinIsolatedContext
import com.martonegyed.data.local.database.DatabaseDriverFactory
import coil3.compose.setSingletonImageLoaderFactory
import com.martonegyed.domain.repository.ImportRepository

import com.martonegyed.core.util.getAsyncImageLoader
import com.martonegyed.presentation.components.common.AppNavigationShell
import org.koin.compose.koinInject

@Composable
fun App(driverFactory: DatabaseDriverFactory, secureStoreFactory: SecureStoreFactory) {

    setSingletonImageLoaderFactory { context ->
        getAsyncImageLoader(context)
    }
    val controller = remember {
        LibrarySessionController(driverFactory,
            AccountServices(BuildKonfig.SUPABASE_URL, BuildKonfig.SUPABASE_PUBLISHABLE_KEY, secureStoreFactory))
    }
    LaunchedEffect(controller) { controller.accountFlow.restore() }
    DisposableEffect(controller) { onDispose { controller.dispose() } }
    Box(Modifier.fillMaxSize()) {
        LibraryContent(controller)
        val libraryState by controller.state.collectAsState()
        if (libraryState !is LibrarySessionState.Active) AccountPanel(controller.accountFlow)
    }
}

@Composable
private fun LibraryContent(controller: LibrarySessionController) {
    val state by controller.state.collectAsState()
    val active = state as? LibrarySessionState.Active
    if (active == null) {
        CineGraphTheme {
            Surface(modifier = Modifier.fillMaxSize()) {
                Box(contentAlignment = Alignment.Center) {
                    if (state == LibrarySessionState.Failed) {
                        Button(onClick = { controller.accountFlow.restore() }) {
                            Text("Could not open your library. Retry")
                        }
                    } else {
                        StartupScreen()
                    }
                }
            }
        }
        return
    }
    val runtime = active.runtime
    key(runtime) {
        DisposableEffect(runtime) {
            runtime.attachUi()
            onDispose { runtime.detachUi() }
        }
        KoinIsolatedContext(runtime.application) {
            val importRepository: ImportRepository = koinInject()

            LaunchedEffect(Unit) {
                importRepository.refreshPendingEnrichment()
            }

            CineGraphTheme {

                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing),
                    color = MaterialTheme.colorScheme.background
                ) {
                    androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                        AppNavigationShell(controller.accountFlow, Modifier.weight(1f))
                        val accountState by controller.accountFlow.state.collectAsState()
                        if ((accountState.profileDeferred || accountState.profileSessionRequired) && accountState.page == AccountPage.CLOSED) {
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (accountState.profileSessionRequired) { if (accountState.profileDeferred) "Sign in again to finish setup" else "Sign in again to resume sync" } else if (accountState.profile != null) "Your profile is ready" else "Finish your profile to sync", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { if (accountState.profileDeferred) controller.accountFlow.finishDeferredProfile() else controller.accountFlow.signInAgain() }) { Text(if (accountState.profileSessionRequired) "Sign in" else if (accountState.profile != null) "Continue" else "Set up") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
