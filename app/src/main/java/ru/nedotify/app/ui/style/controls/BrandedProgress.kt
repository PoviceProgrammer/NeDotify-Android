package ru.nedotify.app.ui.style.controls

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.animatedProgress
import ru.nedotify.app.ui.style.BrandedMotion

/**
 * The 4dp capsule is functional (like the switch pill), not a styling habit - everything else
 * in the kit keeps DesignTokens.Radius. Determinate fill reuses the app's animatedProgress
 * smoothing; the indeterminate segment slides linearly across the track.
 */
@Composable
internal fun BrandedLinearProgress(progress: Float?, modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    // The transition lives in composition, draw only reads the value.
    val slide = when {
        progress == null && !reduced -> rememberInfiniteTransition(label = "branded-progress")
            .animateFloat(
                -.3f, 1f,
                infiniteRepeatable(tween(BrandedMotion.IndeterminateLoop, easing = LinearEasing)),
                label = "branded-progress-slide")
            .value
        else -> 0f
    }
    val range = 0f..1f
    val semantic = Modifier.semantics {
        progressBarRangeInfo = progress?.let { ProgressBarRangeInfo(it.coerceIn(0f, 1f), range) }
            ?: ProgressBarRangeInfo.Indeterminate
    }
    // The smoothing call is composable and must stay out of the draw lambda.
    val filled = when {
        progress == null -> 0f
        reduced -> progress.coerceIn(0f, 1f)
        else -> animatedProgress(progress.coerceIn(0f, 1f)).value
    }
    Canvas(modifier.fillMaxWidth().height(4.dp).then(semantic)) {
        val radius = CornerRadius(2.dp.toPx())
        drawRoundRect(palette.surfaceContainerHighest, cornerRadius = radius)
        if (progress == null) {
            if (reduced) {
                // No motion: a static half-track segment still communicates "indeterminate".
                drawRoundRect(palette.primary, Offset(size.width * .25f, 0f),
                    Size(size.width * .5f, size.height), radius)
            } else {
                drawRoundRect(palette.primary, Offset(size.width * slide, 0f),
                    Size(size.width * .3f, size.height), radius)
            }
        } else if (filled > 0f) {
            drawRoundRect(palette.primary, Offset.Zero,
                Size(size.width * filled, size.height), radius)
        }
    }
}

/** Own drawArc spinner: a 270d arc of the accent, rotating; reduce-motion keeps it static. */
@Composable
internal fun BrandedSpinner(size: Dp = 24.dp, modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val transition = rememberInfiniteTransition(label = "branded-spinner")
    val rotation by transition.animateFloat(
        0f, 360f,
        infiniteRepeatable(tween(BrandedMotion.SpinnerLoop, easing = LinearEasing)),
        label = "branded-spinner-rotation")
    Canvas(modifier.size(size)) {
        val stroke = 2.dp.toPx()
        rotate(if (reduced) 0f else rotation) {
            drawArc(
                palette.primary,
                startAngle = -90f, sweepAngle = 270f, useCenter = false,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(this@Canvas.size.width - stroke, this@Canvas.size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
    }
}
