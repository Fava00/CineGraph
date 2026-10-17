package com.martonegyed.presentation.analytics

import com.martonegyed.domain.model.AnalyticsSnapshot
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface AnalyticsCacheKey<T : Any> {
    fun dependencies(source: AnalyticsSnapshot): Any? = null
}

class AnalyticsResultCache(private val capacity: Int = 32) {
    private data class Entry(val sourceIdentity: Any, val key: Any, val value: Any, val dependencies: Any?)
    private val entries = mutableListOf<Entry>()
    private var currentIdentity: Any? = null
    private var currentScope: Any? = null
    private var currentVersion: Long = 0
    private val mutex = Mutex()

    init {
        require(capacity > 0)
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> getOrCompute(
        source: AnalyticsSnapshot,
        key: AnalyticsCacheKey<T>,
        compute: suspend () -> T
    ): T {
        currentCoroutineContext().ensureActive()
        val candidate = mutex.withLock {
            if (currentIdentity !== source.cacheIdentity) {
                val sameScope = source.cacheScope != null && source.cacheScope === currentScope
                if (sameScope && source.version < currentVersion) return@withLock null
                if (!sameScope) entries.clear()
                currentIdentity = source.cacheIdentity
                currentScope = source.cacheScope
                currentVersion = source.version
            }
            entries.firstOrNull { it.key == key }?.also {
                if (it.sourceIdentity === source.cacheIdentity) {
                    entries.remove(it)
                    entries.add(it)
                    return it.value as T
                }
            }
        }
        val dependencies = key.dependencies(source)
        currentCoroutineContext().ensureActive()
        val result = if (candidate != null && dependencies != null && candidate.dependencies == dependencies)
            candidate.value as T else compute()
        currentCoroutineContext().ensureActive()
        return mutex.withLock {
            if (currentIdentity !== source.cacheIdentity) return@withLock result
            val index = entries.indexOfFirst { it.key == key }
            if (index >= 0 && entries[index].sourceIdentity === source.cacheIdentity) {
                entries.removeAt(index).also { entries.add(it) }.value as T
            } else {
                if (index >= 0) entries.removeAt(index)
                entries.add(Entry(source.cacheIdentity, key, result, dependencies))
                if (entries.size > capacity) entries.removeAt(0)
                result
            }
        }
    }
}
