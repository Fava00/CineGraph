package com.martonegyed.presentation.analytics

import com.martonegyed.domain.model.Movie
import com.martonegyed.presentation.analytics.AnalyticsSharedModels.AnalyticsEntityMetric
import com.martonegyed.presentation.analytics.AnalyticsSharedModels.AnalyticsEntityRow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object AnalyticsEntityAggregator {

    internal class Acc(val position: Int) {
        private var firstMovieId = 0
        private var otherMovieIds: MutableSet<Int>? = null
        var count = 0
        var sumRating = 0.0
        var ratingCount = 0
        var totalMinutes = 0
        var totalRevenue = 0L
        var photoPath: String? = null

        fun addMovie(id: Int): Boolean {
            if (count == 0) {
                firstMovieId = id
                return true
            }
            if (id == firstMovieId) return false
            val ids = otherMovieIds ?: mutableSetOf<Int>().also { otherMovieIds = it }
            return ids.add(id)
        }
    }

    private suspend fun <T> accumulate(
        movies: List<Movie>, selector: (Movie) -> List<T>, nameOf: (T) -> String?, photoOf: (T) -> String?
    ): Map<String, Acc> {
        val map = linkedMapOf<String, Acc>()
        val seenNames = HashSet<String>()

        movies.forEach { movie ->
            currentCoroutineContext().ensureActive()
            val rating = movie.rating
            val minutes = movie.runtimeMinutes ?: 0
            val revenue = movie.revenue ?: 0L

            seenNames.clear()
            for (item in selector(movie)) {
                val name = nameOf(item)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val photoPath = photoOf(item)
                if (!seenNames.add(name)) continue
                val acc = map.getOrPut(name) { Acc(map.size) }
                if (acc.addMovie(movie.id)) {
                    acc.count++
                    if (rating != null) {
                        acc.sumRating += rating
                        acc.ratingCount++
                    }
                    acc.totalRevenue += revenue
                }
                acc.totalMinutes += minutes
                if (acc.photoPath == null && !photoPath.isNullOrBlank()) acc.photoPath = photoPath
            }
        }

        return map
    }

    private fun row(name: String, acc: Acc) = AnalyticsEntityRow(
        name = name, count = acc.count,
        avgRating = if (acc.ratingCount > 0) acc.sumRating / acc.ratingCount else null,
        totalMinutes = acc.totalMinutes, totalRevenue = acc.totalRevenue,
        photoPath = acc.photoPath, initials = initials(name)
    )

    suspend fun <T> aggregate(
        movies: List<Movie>, selector: (Movie) -> List<T>, nameOf: (T) -> String?, photoOf: (T) -> String? = { null }
    ): List<AnalyticsEntityRow> = accumulate(movies, selector, nameOf, photoOf).map { (name, acc) ->
        currentCoroutineContext().ensureActive()
        row(name, acc)
    }

    class Rankings internal constructor(private val results: Map<AnalyticsEntityMetric, List<AnalyticsEntityRow>>) {
        operator fun get(metric: AnalyticsEntityMetric): List<AnalyticsEntityRow> = results.getValue(metric)
    }

    class FullRanking internal constructor(private val entries: List<Map.Entry<String, Acc>>) {
        val size: Int get() = entries.size

        fun nameAt(index: Int): String = entries[index].key

        fun rowAt(index: Int): AnalyticsEntityRow = row(entries[index].key, entries[index].value)

        suspend fun search(query: String): IntArray {
            val text = query.trim()
            if (text.isEmpty()) return IntArray(0)
            val matches = IntArray(entries.size)
            val context = currentCoroutineContext()
            var count = 0
            entries.forEachIndexed { index, entry ->
                if (index % 256 == 0) context.ensureActive()
                if (entry.key.contains(text, ignoreCase = true)) matches[count++] = index
            }
            return matches.copyOf(count)
        }
    }

    private fun compare(
        metric: AnalyticsEntityMetric, name: String, acc: Acc, position: Int,
        otherName: String, otherAcc: Acc, otherPosition: Int
    ): Int {
        val primary = when (metric) {
            AnalyticsEntityMetric.COUNT -> otherAcc.count.compareTo(acc.count)
            AnalyticsEntityMetric.AVG_RATING -> {
                val left = if (acc.ratingCount > 0) acc.sumRating / acc.ratingCount else Double.NEGATIVE_INFINITY
                val right = if (otherAcc.ratingCount > 0) otherAcc.sumRating / otherAcc.ratingCount else Double.NEGATIVE_INFINITY
                right.compareTo(left)
            }
            AnalyticsEntityMetric.WATCH_TIME -> otherAcc.totalMinutes.compareTo(acc.totalMinutes)
            AnalyticsEntityMetric.REVENUE -> otherAcc.totalRevenue.compareTo(acc.totalRevenue)
        }
        if (primary != 0) return primary
        if (metric != AnalyticsEntityMetric.COUNT) {
            val count = otherAcc.count.compareTo(acc.count)
            if (count != 0) return count
            val alphabetical = name.compareTo(otherName)
            if (alphabetical != 0) return alphabetical
        }
        return position.compareTo(otherPosition)
    }

    private class Candidate(val name: String, val acc: Acc, val position: Int)

    private class Leaders(private val metric: AnalyticsEntityMetric, private val limit: Int) {
        val candidates = ArrayList<Candidate>()

        private fun compare(name: String, acc: Acc, position: Int, other: Candidate): Int {
            return AnalyticsEntityAggregator.compare(metric, name, acc, position,
                other.name, other.acc, other.position)
        }

        fun offer(name: String, acc: Acc, position: Int) {
            if (limit == 0 || candidates.size == limit && compare(name, acc, position, candidates.last()) >= 0) return
            var low = 0
            var high = candidates.size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (compare(name, acc, position, candidates[middle]) < 0) high = middle else low = middle + 1
            }
            candidates.add(low, Candidate(name, acc, position))
            if (candidates.size > limit) candidates.removeAt(candidates.lastIndex)
        }
    }

    suspend fun <T> rankings(
        movies: List<Movie>, selector: (Movie) -> List<T>, nameOf: (T) -> String?,
        photoOf: (T) -> String? = { null }, limit: Int = 100, minimumRatedCount: Int? = null,
        metrics: Set<AnalyticsEntityMetric> = AnalyticsEntityMetric.entries.toSet()
    ): Rankings {
        require(limit >= 0)
        require(minimumRatedCount == null || minimumRatedCount >= 0)
        val leaders = metrics.associateWith { Leaders(it, limit) }
        var position = 0
        for ((name, acc) in accumulate(movies, selector, nameOf, photoOf)) {
            currentCoroutineContext().ensureActive()
            for ((metric, selected) in leaders) {
                if (metric == AnalyticsEntityMetric.AVG_RATING && minimumRatedCount != null &&
                    (acc.count < minimumRatedCount || acc.ratingCount == 0)) continue
                selected.offer(name, acc, position)
            }
            position++
        }
        return Rankings(leaders.mapValues { (_, selected) -> selected.candidates.map { row(it.name, it.acc) } })
    }

    suspend fun <T> fullRanking(
        movies: List<Movie>, selector: (Movie) -> List<T>, nameOf: (T) -> String?,
        metric: AnalyticsEntityMetric, photoOf: (T) -> String? = { null }, minimumRatedCount: Int = 3
    ): FullRanking {
        val context = currentCoroutineContext()
        val entries = ArrayList<Map.Entry<String, Acc>>()
        for (entry in accumulate(movies, selector, nameOf, photoOf).entries) {
            context.ensureActive()
            if (metric != AnalyticsEntityMetric.AVG_RATING ||
                entry.value.count >= minimumRatedCount && entry.value.ratingCount > 0) entries.add(entry)
        }
        var comparisons = 0
        entries.sortWith { left, right ->
            if (comparisons++ % 256 == 0) context.ensureActive()
            compare(metric, left.key, left.value, left.value.position,
                right.key, right.value, right.value.position)
        }
        context.ensureActive()
        return FullRanking(entries)
    }

    private fun initials(name: String): String = buildString {
        var start = 0
        var words = 0
        while (start < name.length && words < 2) {
            val end = name.indexOf(' ', start).let { if (it < 0) name.length else it }
            if ((start until end).any { !name[it].isWhitespace() }) {
                append(name[start].uppercase())
                words++
            }
            start = end + 1
        }
    }

    private fun comparator(metric: AnalyticsSharedModels.AnalyticsEntityMetric): Comparator<AnalyticsSharedModels.AnalyticsEntityRow> =
        when (metric) {
            AnalyticsSharedModels.AnalyticsEntityMetric.COUNT -> compareByDescending { it.count }
            AnalyticsSharedModels.AnalyticsEntityMetric.AVG_RATING -> compareByDescending<AnalyticsSharedModels.AnalyticsEntityRow> {
                it.avgRating ?: Double.NEGATIVE_INFINITY
            }.thenByDescending { it.count }.thenBy { it.name }
            AnalyticsSharedModels.AnalyticsEntityMetric.WATCH_TIME -> compareByDescending<AnalyticsSharedModels.AnalyticsEntityRow> {
                it.totalMinutes
            }.thenByDescending { it.count }.thenBy { it.name }
            AnalyticsSharedModels.AnalyticsEntityMetric.REVENUE -> compareByDescending<AnalyticsSharedModels.AnalyticsEntityRow> {
                it.totalRevenue
            }.thenByDescending { it.count }.thenBy { it.name }
        }

    fun sort(rows: List<AnalyticsSharedModels.AnalyticsEntityRow>, metric: AnalyticsSharedModels.AnalyticsEntityMetric): List<AnalyticsSharedModels.AnalyticsEntityRow> =
        rows.sortedWith(comparator(metric))

    suspend fun sortCancellable(rows: List<AnalyticsSharedModels.AnalyticsEntityRow>, metric: AnalyticsSharedModels.AnalyticsEntityMetric): List<AnalyticsSharedModels.AnalyticsEntityRow> {
        val context = currentCoroutineContext()
        context.ensureActive()
        val order = comparator(metric)
        var comparisons = 0
        return rows.sortedWith { left, right ->
            if (comparisons++ % 256 == 0) context.ensureActive()
            order.compare(left, right)
        }.also { context.ensureActive() }
    }
}
