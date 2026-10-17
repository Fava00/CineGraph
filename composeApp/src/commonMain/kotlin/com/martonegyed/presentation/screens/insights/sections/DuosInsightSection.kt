package com.martonegyed.presentation.screens.insights.sections

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.navigator.Navigator
import com.martonegyed.presentation.components.common.SkeletonLayout
import com.martonegyed.presentation.components.analytics.analyticsUpdating
import com.martonegyed.presentation.screens.insights.InsightsState
import com.martonegyed.presentation.components.common.SkeletonCard
import com.martonegyed.presentation.components.common.cards.SectionCard
import com.martonegyed.presentation.components.insights.DuoRankCard
import com.martonegyed.presentation.screens.insights.DuoType

import com.martonegyed.presentation.screens.movies.CollectionType
import com.martonegyed.presentation.screens.movies.MovieCollectionScreen

fun LazyListScope.duosInsightItems(
    requested: InsightsState,
    content: InsightsState?,
    navigator: Navigator,
    onDuoTypeSelect: (DuoType) -> Unit
) {
    item(key = "duo-type", contentType = "duo-type") {
        DuosTypeSelector(requested.selectedDuoType, onDuoTypeSelect)
    }
    if (content == null) {
        items(6, key = { "duo-placeholder-$it" }, contentType = { "duo-placeholder" }) {
            SkeletonCard(height = 96.dp, layout = SkeletonLayout.RANKING)
        }
    } else if (content.topDuos.isEmpty()) {
        item(key = "duo-empty") {
            Box(Modifier.analyticsUpdating(requested.isSectionLoading)) {
                SectionCard(title = "No duos yet", subtitle = "Watch more movies to see repeated collaborations here.")
            }
        }
    } else {
        itemsIndexed(content.topDuos,
            key = { _, row -> "duo:${content.selectedDuoType}:${row.leftName.length}:${row.leftName}${row.rightName}" },
            contentType = { _, _ -> "duo-result" }) { index, row ->
            Box(Modifier.analyticsUpdating(requested.isSectionLoading)) {
                DuoRankCard(rank = index + 1, row = row, onClick = {
                    if (!requested.isSectionLoading) navigator.push(MovieCollectionScreen(
                        type = CollectionType.BY_DUO,
                        firstName = row.leftName,
                        secondName = row.rightName,
                        firstJob = "Actor",
                        secondJob = if (content.selectedDuoType == DuoType.ACTOR_ACTOR) "Actor" else "Director",
                        range = content.selectedRange,
                        year = content.selectedYear,
                        month = content.selectedMonth
                    ))
                })
            }
        }
    }
}

@Composable
private fun DuosTypeSelector(selectedDuoType: DuoType, onDuoTypeSelect: (DuoType) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            DuoType.entries.forEach { type ->
                val isSelected = type == selectedDuoType
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) colors.surface else Color.Transparent,
                    shadowElevation = if (isSelected) 2.dp else 0.dp,
                    onClick = { onDuoTypeSelect(type) }
                ) {
                    Text(
                        text = type.label,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        textAlign = TextAlign.Center,
                        color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}
