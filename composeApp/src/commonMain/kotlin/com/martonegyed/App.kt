package com.martonegyed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import com.martonegyed.data.local.account.SecureStoreFactory
import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.presentation.account.LibrarySessionController
import com.martonegyed.presentation.account.LibrarySessionState
import com.martonegyed.presentation.account.AccountPanel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.transitions.SlideTransition
import com.martonegyed.core.ui.CineGraphTheme
import org.koin.compose.KoinIsolatedContext
import com.martonegyed.data.local.database.DatabaseDriverFactory
import coil3.compose.setSingletonImageLoaderFactory
import com.martonegyed.domain.repository.ImportRepository

import com.martonegyed.presentation.screens.import.ImportScreen
import com.martonegyed.core.util.getAsyncImageLoader
import com.martonegyed.presentation.components.common.GlobalSyncOverlay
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
                        Box(Modifier.weight(1f)) {
                            Navigator(screen = ImportScreen()) { navigator ->
                                SlideTransition(navigator)
                            }
                            AccountPanel(controller.accountFlow)
                        }
                        GlobalSyncOverlay(controller.accountFlow)
                    }
                }
            }
        }
    }
}
