package com.martonegyed.presentation.components.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class SkeletonLayout { TEXT, CHART, RANKING, POSTERS, PEOPLE, MAP, FILTER, HEADER }

@Composable
fun SkeletonShape(modifier: Modifier, shape: Shape = RoundedCornerShape(6.dp)) {
    Box(modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), shape))
}

@Composable
fun SkeletonCard(
    modifier: Modifier = Modifier,
    height: Dp,
    layout: SkeletonLayout = SkeletonLayout.TEXT
) {
    Surface(
        modifier = modifier.fillMaxWidth().height(height)
            .clearAndSetSemantics { contentDescription = "Loading content" },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (layout != SkeletonLayout.RANKING && layout != SkeletonLayout.HEADER && (layout != SkeletonLayout.FILTER || height >= 100.dp)) {
                SkeletonShape(Modifier.fillMaxWidth(0.42f).height(14.dp))
            }
            when (layout) {
                SkeletonLayout.CHART -> Row(Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                    listOf(0.28f, 0.45f, 0.38f, 0.65f, 0.8f, 0.9f, 0.7f).forEach { fraction ->
                        SkeletonShape(Modifier.weight(1f).fillMaxHeight(fraction))
                    }
                }
                SkeletonLayout.RANKING -> Row(Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkeletonShape(Modifier.size(40.dp), CircleShape)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SkeletonShape(Modifier.fillMaxWidth(0.7f).height(12.dp))
                        SkeletonShape(Modifier.fillMaxWidth(0.45f).height(10.dp))
                    }
                    SkeletonShape(Modifier.width(24.dp).height(16.dp))
                }
                SkeletonLayout.POSTERS -> Row(Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(3) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SkeletonShape(Modifier.fillMaxWidth().weight(1f), RoundedCornerShape(10.dp))
                            SkeletonShape(Modifier.fillMaxWidth(0.8f).height(10.dp))
                        }
                    }
                }
                SkeletonLayout.PEOPLE -> Row(Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    repeat(2) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SkeletonShape(Modifier.size(64.dp), CircleShape)
                            SkeletonShape(Modifier.width(80.dp).height(12.dp))
                        }
                    }
                }
                SkeletonLayout.MAP -> {
                    SkeletonShape(Modifier.fillMaxWidth().weight(1f), RoundedCornerShape(24.dp))
                    SkeletonShape(Modifier.fillMaxWidth(0.7f).height(10.dp))
                }
                SkeletonLayout.FILTER -> Column(Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.SpaceEvenly) {
                    repeat(if (height >= 150.dp) 3 else 1) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            repeat(3) { SkeletonShape(Modifier.weight(1f).height(28.dp), RoundedCornerShape(14.dp)) }
                        }
                    }
                }
                SkeletonLayout.HEADER -> Row(Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkeletonShape(Modifier.size(20.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SkeletonShape(Modifier.fillMaxWidth(0.6f).height(12.dp))
                        SkeletonShape(Modifier.fillMaxWidth(0.4f).height(10.dp))
                    }
                    SkeletonShape(Modifier.size(20.dp))
                }
                SkeletonLayout.TEXT -> {
                    SkeletonShape(Modifier.fillMaxWidth(0.65f).height(18.dp))
                    if (height >= 100.dp) SkeletonShape(Modifier.fillMaxWidth(0.85f).height(10.dp))
                }
            }
        }
    }
}
