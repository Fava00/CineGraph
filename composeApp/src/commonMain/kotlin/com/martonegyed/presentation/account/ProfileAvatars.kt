package com.martonegyed.presentation.account

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ProfileAvatar(id: String, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawCircle(accent.copy(alpha = .16f))
        when (id) {
            "film" -> {
                drawCircle(accent, radius = w * .27f, style = Stroke(w * .055f))
                listOf(Offset(.42f, .40f), Offset(.58f, .40f), Offset(.42f, .60f), Offset(.58f, .60f)).forEach {
                    drawCircle(accent, radius = w * .045f, center = Offset(it.x * w, it.y * h))
                }
            }
            "ticket" -> {
                drawRoundRect(accent, topLeft = Offset(w * .22f, h * .34f), size = Size(w * .56f, h * .32f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .06f))
                drawLine(Color.White.copy(alpha = .8f), Offset(w * .55f, h * .39f), Offset(w * .55f, h * .61f), strokeWidth = w * .025f)
            }
            "star" -> {
                val path = Path()
                for (i in 0 until 10) {
                    val angle = -kotlin.math.PI / 2 + i * kotlin.math.PI / 5
                    val r = w * if (i % 2 == 0) .30f else .14f
                    val x = w * .5f + kotlin.math.cos(angle).toFloat() * r
                    val y = h * .5f + kotlin.math.sin(angle).toFloat() * r
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(path, accent)
            }
            "popcorn" -> {
                listOf(.36f, .5f, .64f).forEach { drawCircle(accent, w * .10f, Offset(w * it, h * .38f)) }
                val path = Path().apply { moveTo(w * .27f, h * .44f); lineTo(w * .34f, h * .72f); lineTo(w * .66f, h * .72f); lineTo(w * .73f, h * .44f); close() }
                drawPath(path, accent)
                drawLine(Color.White.copy(alpha = .8f), Offset(w * .45f, h * .48f), Offset(w * .45f, h * .67f), w * .025f)
                drawLine(Color.White.copy(alpha = .8f), Offset(w * .55f, h * .48f), Offset(w * .55f, h * .67f), w * .025f)
            }
            else -> {
                drawCircle(accent, w * .13f, Offset(w * .5f, h * .37f))
                drawArc(accent, 180f, 180f, true, topLeft = Offset(w * .25f, h * .51f), size = Size(w * .5f, h * .38f))
            }
        }
    }
}

@Composable
internal fun ProfileAvatarPicker(selected: String, enabled: Boolean, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf("default" to "Default", "film" to "Film", "ticket" to "Ticket", "star" to "Star", "popcorn" to "Popcorn").forEach { (id, label) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(onClick = { onSelect(id) }, enabled = enabled, shape = CircleShape,
                    border = BorderStroke(if (selected == id) 2.dp else 1.dp, if (selected == id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.size(60.dp).semantics { contentDescription = "$label avatar${if (selected == id) ", selected" else ""}" }) {
                    ProfileAvatar(id, Modifier.padding(3.dp).fillMaxSize())
                }
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
