package ru.nedotify.app.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nedotify.app.ui.tokens.DesignTokens
import kotlin.math.roundToInt

internal const val PLAY_NEXT_LABEL = "Играть следующим"

@Composable
internal fun SwipeToPlayNext(
    onPlayNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (onPlayNext == null) {
        Box(modifier) { content() }
        return
    }
    val action by rememberUpdatedState(onPlayNext)
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    var offset by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val density = LocalDensity.current
    val threshold = with(density) { 72.dp.toPx() }
    val limit = with(density) { 112.dp.toPx() }
    val iconHalfWidth = with(density) { 11.dp.toPx() }
    var armed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val revealColor by animateColorAsState(if (armed) colors.primary else colors.primaryContainer,
        if (reduceMotion) snap() else tween(110, easing = LiquidEase), label = "play-next-swipe")
    val gesture = Modifier.pointerInput(threshold, limit, reduceMotion) {
        var travelled = 0f
        fun finish(confirmed: Boolean) {
            armed = false
            if (reduceMotion) offset = 0f
            else settle = scope.launch {
                animate(offset, 0f, animationSpec = spring(dampingRatio = .82f, stiffness = 500f)) { value, _ -> offset = value }
            }
            if (confirmed) action()
        }
        detectHorizontalDragGestures(
            onDragStart = {
                settle?.cancel()
                travelled = 0f
            },
            onHorizontalDrag = { change, delta ->
                change.consume()
                travelled = (travelled + delta).coerceIn(0f, limit)
                armed = travelled >= threshold
                offset = (offset + delta).coerceIn(0f, minOf(limit, size.width.toFloat()))
            },
            onDragEnd = { finish(armed) },
            onDragCancel = { finish(false) },
        )
    }
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
            .then(gesture)
            .semantics {
                customActions = listOf(CustomAccessibilityAction(PLAY_NEXT_LABEL) {
                    action()
                    true
                })
            }.drawBehind {
                if (offset > 0f) drawRect(revealColor, size = Size(offset, size.height))
            },
    ) {
        if (offset >= iconHalfWidth * 2) {
            LiquidSwap(armed, Modifier.align(AbsoluteAlignment.CenterLeft)
                    .absoluteOffset { IntOffset((offset / 2 - iconHalfWidth).roundToInt(), 0) }
                    .size(22.dp).graphicsLayer {
                        if (!reduceMotion) alpha = ((offset - iconHalfWidth * 2) / iconHalfWidth).coerceIn(0f, 1f)
                    }, label = "play-next-confirmation", motion = { _, _ -> LiquidTransition.Fade }) { confirmed ->
                AnimatedIcon(if (confirmed) AppIcons.Check else AppIcons.AddToQueue, null,
                    tint = if (confirmed) colors.onPrimary else colors.onPrimaryContainer)
            }
        }
        Box(Modifier.absoluteOffset { IntOffset(offset.roundToInt(), 0) }) { content() }
    }
}
