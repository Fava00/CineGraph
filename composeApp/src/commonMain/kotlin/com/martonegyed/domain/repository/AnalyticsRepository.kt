package com.martonegyed.domain.repository

import com.martonegyed.domain.model.AnalyticsSnapshot
import com.martonegyed.domain.model.Movie
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

interface AnalyticsRepository {
    suspend fun getSnapshot(forceRefresh: Boolean = false): AnalyticsSnapshot
    fun getCachedSnapshot(): AnalyticsSnapshot?
    suspend fun clearCache()
    suspend fun invalidate() = clearCache()
    fun observeSnapshots(): Flow<AnalyticsSnapshot> = flow { emit(getSnapshot()) }
    fun observeCalendarViewings(): Flow<List<Movie>> = observeSnapshots().map { it.viewings }
}
