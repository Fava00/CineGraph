package com.martonegyed.domain.model

data class AnalyticsSnapshot(
    val movies: List<Movie> = emptyList(),
    val availableYears: List<Int> = emptyList(),
    val availableMonthsByYear: Map<Int, List<Int>> = emptyMap(),
    val viewings: List<Movie> = movies,
    val version: Long = 0
) {
    internal val cacheIdentity = Any()

    internal var cacheScope: Any? = null
        private set

    internal fun withCacheScope(scope: Any): AnalyticsSnapshot = copy().also { it.cacheScope = scope }
}
