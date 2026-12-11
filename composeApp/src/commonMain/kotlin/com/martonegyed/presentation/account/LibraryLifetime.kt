package com.martonegyed.presentation.account

import cafe.adriel.voyager.core.model.ScreenModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel

class LibraryLifetime {
    val job = SupervisorJob()
    suspend fun stop() = job.cancelAndJoin()
}

abstract class LibraryScreenModel(parentJob: Job? = null) : ScreenModel {
    val screenModelScope = CoroutineScope(SupervisorJob(parentJob) + Dispatchers.Main.immediate)
    override fun onDispose() { screenModelScope.cancel() }
}
