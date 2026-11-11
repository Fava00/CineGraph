package com.martonegyed.presentation.account

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.martonegyed.core.util.appContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow

actual fun createSyncNetwork(job: Job): SyncNetwork = AndroidSyncNetwork(appContext, job)

private class AndroidSyncNetwork(context: Context, job: Job) : SyncNetwork {
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    override val supported = true
    override val state = MutableStateFlow(SyncNetworkType.UNKNOWN)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh()
        override fun onLost(network: Network) = refresh()
    }

    init {
        try {
            manager.registerDefaultNetworkCallback(callback)
            job.invokeOnCompletion { runCatching { manager.unregisterNetworkCallback(callback) } }
            refresh()
        } catch (_: SecurityException) {
            state.value = SyncNetworkType.UNKNOWN
        }
    }

    private fun refresh() { state.value = current() }

    override fun current(): SyncNetworkType = try {
        val network = manager.activeNetwork
        val capabilities = network?.let(manager::getNetworkCapabilities)
        when {
            capabilities == null -> SyncNetworkType.UNKNOWN
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> SyncNetworkType.WIFI
            else -> SyncNetworkType.OTHER
        }
    } catch (_: SecurityException) { SyncNetworkType.UNKNOWN }
}
