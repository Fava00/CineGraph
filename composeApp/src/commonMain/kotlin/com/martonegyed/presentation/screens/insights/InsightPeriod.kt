package com.martonegyed.presentation.screens.insights

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.martonegyed.presentation.analytics.AnalyticsFilters
import com.martonegyed.presentation.analytics.StatRange

data class InsightPeriod(val range: StatRange = StatRange.ALL_TIME, val year: Int? = null, val month: Int? = null) {
    fun normalized(years: List<Int>, months: Map<Int, List<Int>>): InsightPeriod {
        val (range, year, month) = AnalyticsFilters.normalizeRangeSelection(range, year, month, years, months)
        return InsightPeriod(range, year, month)
    }
}

internal class InsightPeriodControl(val period: InsightPeriod, val setPeriod: (InsightPeriod) -> Unit)

internal val LocalInsightPeriod = staticCompositionLocalOf<InsightPeriodControl?> { null }

private val periodSaver = listSaver<InsightPeriod, Int>(
    save = { listOf(it.range.ordinal, it.year ?: 0, it.month ?: 0) },
    restore = { InsightPeriod(StatRange.entries[it[0]], it[1].takeIf { year -> year != 0 }, it[2].takeIf { month -> month != 0 }) }
)

@Composable
internal fun rememberInsightPeriod(): InsightPeriodControl {
    var period by rememberSaveable(stateSaver = periodSaver) { mutableStateOf(InsightPeriod()) }
    return InsightPeriodControl(period) { period = it }
}
