package com.martonegyed.presentation.account

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class SyncNetworkType { UNKNOWN, WIFI, OTHER }

interface SyncNetwork {
    val supported: Boolean
    val state: StateFlow<SyncNetworkType>
    fun current(): SyncNetworkType = state.value
}

internal class UnsupportedSyncNetwork : SyncNetwork {
    override val supported = false
    override val state = MutableStateFlow(SyncNetworkType.UNKNOWN)
}

expect fun createSyncNetwork(job: Job): SyncNetwork
