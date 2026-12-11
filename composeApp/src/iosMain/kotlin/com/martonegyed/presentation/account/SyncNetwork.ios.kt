package com.martonegyed.presentation.account

import kotlinx.coroutines.Job

actual fun createSyncNetwork(job: Job): SyncNetwork = UnsupportedSyncNetwork()
