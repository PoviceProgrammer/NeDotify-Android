package ru.nedotify.app.ui.style.controls

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.LocalAnimatedPalette
import ru.nedotify.app.ui.LocalReduceMotion
import ru.nedotify.app.ui.tokens.DesignTokens
import ru.nedotify.app.ui.style.BrandedMotion
import kotlin.math.roundToInt

/**
 * Authored slider, no material3.Slider: 6dp track, accent fill, flat 20dp onSurface thumb that
 * grows ~15% while dragged. The 48dp-high box is the hit area; track and thumb are inset by the
 * thumb radius so the fill meets the thumb edge. Steps snap; without steps the keyboard moves 5%.
 */
@Composable
internal fun BrandedSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    showSteps: Boolean = true,
    trackHeight: Dp = 6.dp,
    inactiveTrackColor: Color? = null,
    thumbColor: Color? = null,
    thumbBorderColor: Color? = null,
    thumbSize: Dp = 20.dp,
    thumbElevation: Dp = 0.dp,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val palette = MaterialTheme.colorScheme
    val animated = LocalAnimatedPalette.current
    val reduced = LocalReduceMotion.current
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f) ((value - valueRange.start) / span).coerceIn(0f, 1f) else 0f
    val stepFraction = if (steps > 0) 1f / (steps + 1) else .05f
    val thumbPx = with(LocalDensity.current) { thumbSize.toPx() }
    val halfThumbPx = thumbPx / 2f
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    var widthPx by remember { mutableIntStateOf(0) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val onValueChangeLatest by rememberUpdatedState(onValueChange)
    val onFinishedLatest by rememberUpdatedState(onValueChangeFinished)
    val thumbScale = animateFloatAsState(
        if (dragged) 1.15f else 1f,
        if (reduced) snap() else BrandedMotion.runner(), label = "slider-thumb")

    fun snapFraction(f: Float): Float =
        if (steps > 0) (f / stepFraction).roundToInt() * stepFraction else f

    fun commit(f: Float) {
        onValueChangeLatest(valueRange.start + span * snapFraction(f).coerceIn(0f, 1f))
    }

    fun commitAndFinish(f: Float) {
        commit(f)
        onFinishedLatest?.invoke()
    }

    Box(
        modifier.heightIn(min = DesignTokens.Layout.touchTarget.dp)
            .alpha(if (enabled) 1f else .38f)
            .then(if (enabled) Modifier else Modifier.semantics { disabled() })
            .onSizeChanged { widthPx = it.width }
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(valueRange), valueRange, steps)
                if (enabled) setProgress { target ->
                    commitAndFinish(if (span > 0f) (target - valueRange.start) / span else 0f)
                    true
                }
                stateDescription = "${(fraction * 100).roundToInt()}%"
            }
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.DirectionUp -> { commitAndFinish(fraction + stepFraction); true }
                    Key.DirectionLeft, Key.DirectionDown -> { commitAndFinish(fraction - stepFraction); true }
                    Key.MoveHome -> { commitAndFinish(0f); true }
                    Key.MoveEnd -> { commitAndFinish(1f); true }
                    else -> false
                }
            }
            .focusable(enabled, interaction)
            .pointerInput(enabled, valueRange, steps) {
                if (enabled) detectTapGestures { pos ->
                    if (widthPx > thumbPx) {
                        commitAndFinish((pos.x - halfThumbPx) / (widthPx - thumbPx))
                    }
                }
            }
            .draggable(
                rememberDraggableState { delta ->
                    if (enabled && widthPx > thumbPx) {
                        dragFraction = (dragFraction + delta / (widthPx - thumbPx)).coerceIn(0f, 1f)
                        commit(dragFraction)
                    }
                },
                Orientation.Horizontal,
                enabled = enabled,
                interactionSource = interaction,
                onDragStarted = { dragFraction = fraction },
                onDragStopped = { onFinishedLatest?.invoke() },
            ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val trackPx = trackHeight.toPx()
            val cy = size.height / 2
            val x0 = halfThumbPx
            val x1 = size.width - halfThumbPx
            val top = cy - trackPx / 2
            val radius = CornerRadius(trackPx / 2)
            if (x1 > x0) {
                drawRoundRect(inactiveTrackColor ?: palette.surfaceContainerHighest, Offset(x0, top), Size(x1 - x0, trackPx), radius)
                if (fraction > 0f) {
                    drawRoundRect(animated?.primary?.value ?: palette.primary, Offset(x0, top), Size((x1 - x0) * fraction, trackPx), radius)
                }
            }
            if (showSteps && steps > 0 && x1 > x0) {
                repeat(steps) { i ->
                    val x = x0 + (x1 - x0) * ((i + 1) / (steps + 1f))
                    drawCircle(palette.onSurfaceVariant, 2.dp.toPx(), Offset(x, cy))
                }
            }
        }
        Box(
            Modifier.align(Alignment.CenterStart)
                .size(thumbSize)
                .offset { IntOffset(((widthPx - thumbPx) * fraction).roundToInt(), 0) }
                .graphicsLayer { val s = thumbScale.value; scaleX = s; scaleY = s }
                .then(if (thumbElevation > 0.dp) Modifier.shadow(thumbElevation, CircleShape) else Modifier)
                .clip(CircleShape)
                .background(thumbColor ?: palette.onSurface)
                .then(if (thumbBorderColor != null) Modifier.border(1.dp, thumbBorderColor, CircleShape) else Modifier),
        )
    }
}
