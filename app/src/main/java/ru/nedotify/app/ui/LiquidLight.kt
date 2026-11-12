package ru.nedotify.app.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** Cached light and reflection paths. The caller clips them to the surface when needed. */
internal fun Modifier.liquidRibbon(accent: Color, strength: Float, mirrored: Boolean = false): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    if(w<=0f || h<=0f || strength<=0f)return@drawWithCache onDrawBehind { }
    val edge = if (mirrored) 0f else w
    val highlight = Offset(if (mirrored) w * .18f else w * .83f, h * .16f)
    val reflection = Path().apply {
        moveTo(if (mirrored) w * .86f else w * .14f, h * .56f)
        cubicTo(w * .51f, h * .60f, highlight.x, h * .51f, edge, -h * .10f)
    }
    val fill = Path().apply {
        addPath(reflection)
        lineTo(if (mirrored) w else 0f, -h * .10f)
        close()
    }
    val halo = Brush.radialGradient(listOf(accent.copy(alpha = .28f * strength), Color.Transparent),
        center = highlight, radius = (w * .48f).coerceAtLeast(1f))
    val sheen = Brush.linearGradient(listOf(Color.Transparent, accent.copy(alpha = .56f * strength), Color.Transparent),
        start = Offset(if (mirrored) w * .84f else w * .16f, h * .5f), end = Offset(edge, 0f))
    onDrawBehind {
        drawPath(fill, halo)
        drawPath(reflection, sheen, style = Stroke(1.dp.toPx()))
    }
}
