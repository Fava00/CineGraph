package com.martonegyed.presentation.components.analytics

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.martonegyed.presentation.components.common.*
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun <T> rememberAnalyticsResult(state: T, ready: Boolean): T? {
    var previous by remember { mutableStateOf<T?>(null) }
    if (ready) SideEffect { previous = state }
    return if (ready) state else previous
}

fun Modifier.analyticsUpdating(updating: Boolean): Modifier = if (!updating) this else
    alpha(0.6f).clearAndSetSemantics { contentDescription = "Updating analytics" }
        .onPreviewKeyEvent { true }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }

@Composable
fun AnalyticsRefreshIndicator(updating: Boolean, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(updating) {
        visible = false
        if (updating) {
            delay(150.milliseconds)
            visible = true
        }
    }
    if (updating && visible) LinearProgressIndicator(modifier = modifier.fillMaxWidth().height(2.dp))
}

@Composable
fun AnalyticsHeroSkeleton(vertical: Boolean = false) {
    if (vertical) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(4) { SkeletonCard(height = 100.dp) }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(4) { SkeletonCard(Modifier.weight(1f), height = 100.dp) }
    }
}

@Composable
fun StatisticsLoadingContent(expanded: Boolean, padding: PaddingValues) {
    Row(Modifier.fillMaxSize()) {
        if (expanded) Box(Modifier.width(240.dp).padding(16.dp)) { AnalyticsHeroSkeleton(vertical = true) }
        LazyColumn(
            Modifier.weight(1f), contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (!expanded) item { AnalyticsHeroSkeleton() }
            item { SkeletonCard(height = 200.dp, layout = SkeletonLayout.FILTER) }
            items(6) { SkeletonCard(height = 100.dp, layout = SkeletonLayout.RANKING) }
        }
    }
}

@Composable
fun WrappedLoadingContent(padding: PaddingValues) {
    LazyColumn(
        Modifier.widthIn(max = 1200.dp).fillMaxWidth(), contentPadding = padding,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item { AnalyticsHeroSkeleton() }
        item { SkeletonShape(Modifier.fillMaxWidth(0.45f).height(12.dp)) }
        item { SkeletonCard(height = 260.dp, layout = SkeletonLayout.PEOPLE) }
        items(3) { SkeletonCard(height = 300.dp, layout = SkeletonLayout.POSTERS) }
        items(2) { SkeletonCard(height = 220.dp, layout = SkeletonLayout.CHART) }
        items(2) { SkeletonCard(height = 260.dp, layout = SkeletonLayout.POSTERS) }
        items(2) { SkeletonCard(height = 220.dp, layout = SkeletonLayout.CHART) }
        item { SkeletonCard(height = 160.dp, layout = SkeletonLayout.PEOPLE) }
        item { SkeletonCard(height = 280.dp, layout = SkeletonLayout.MAP) }
    }
}

@Composable
fun CalendarGridSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier.clearAndSetSemantics { contentDescription = "Loading calendar" },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        repeat(5) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(7) { SkeletonShape(Modifier.weight(1f).aspectRatio(0.66f)) }
            }
        }
    }
}
