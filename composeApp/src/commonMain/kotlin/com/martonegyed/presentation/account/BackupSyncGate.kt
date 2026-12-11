package com.martonegyed.presentation.account

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class BackupSyncGate {
    private val mutex = Mutex()

    suspend fun <T> local(owner: Any, action: suspend () -> T): T = mutex.withLock(owner) { action() }

    suspend fun <T> checkpoint(action: suspend () -> T): T = mutex.withLock { action() }

    suspend fun <T> network(owner: Any, action: suspend () -> T): T {
        mutex.unlock(owner)
        try {
            return action()
        } finally {
            withContext(NonCancellable) { mutex.lock(owner) }
        }
    }
}
