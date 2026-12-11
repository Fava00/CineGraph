package com.martonegyed.presentation.screens.people

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.martonegyed.presentation.account.LibrarySessionController
import com.martonegyed.presentation.account.SyncNetworkType
import org.koin.compose.koinInject

@Composable
internal fun peopleNetworkAvailable(): Boolean {
    val controller = koinInject<LibrarySessionController>()
    val worker = controller.watchlistSync.collectAsState().value
    val network = worker?.syncPause?.state?.collectAsState()?.value
    return network?.networkSupported != true || network.network != SyncNetworkType.UNKNOWN
}
