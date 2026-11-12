package ru.nedotify.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import ru.nedotify.app.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val SHAPE_POINTS = 96
private val welcomeProfiles = List(4) { shape ->
    List(SHAPE_POINTS) { point ->
        val angle = point * 2 * PI / SHAPE_POINTS
        when (shape) {
            0 -> .86 + .12 * cos(3 * angle) + .05 * sin(2 * angle)
            1 -> .85 + .12 * sin(4 * angle) + .04 * cos(3 * angle)
            2 -> .86 + .13 * cos(5 * angle) + .03 * sin(3 * angle)
            else -> .87 + .13 * sin(2 * angle) + .05 * sin(4 * angle)
        }.toFloat()
    }
}

@Composable
internal fun WelcomeShapeMorph() {
    val colors = MaterialTheme.colorScheme
    val phase = if (LocalReduceMotion.current) null else rememberInfiniteTransition(label = "welcome-shape")
        .animateFloat(0f, 4f, infiniteRepeatable(tween(14_000, easing = LinearEasing)), label = "morph")
    Box(Modifier.size(184.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val progress = phase?.value ?: 0f
            val from = progress.toInt() % welcomeProfiles.size
            val to = (from + 1) % welcomeProfiles.size
            val fraction = progress % 1f
            val eased = fraction * fraction * (3 - 2 * fraction)
            val path = Path()
            for (point in 0 until SHAPE_POINTS) {
                val radius = (welcomeProfiles[from][point] * (1 - eased) + welcomeProfiles[to][point] * eased) * size.minDimension / 2
                val angle = point * 2 * PI / SHAPE_POINTS + progress * PI / 2
                val position = center + Offset(cos(angle).toFloat() * radius, sin(angle).toFloat() * radius)
                if (point == 0) path.moveTo(position.x, position.y) else path.lineTo(position.x, position.y)
            }
            path.close()
            drawPath(path, Brush.linearGradient(listOf(colors.primary, colors.tertiary, colors.primaryContainer)))
        }
        Surface(Modifier.size(78.dp), shape = RoundedCornerShape(24.dp), shadowElevation = 8.dp) {
            Icon(painterResource(R.drawable.ic_nedotify), null, tint = androidx.compose.ui.graphics.Color.Unspecified)
        }
    }
}
