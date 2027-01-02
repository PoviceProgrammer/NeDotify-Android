package ru.nedotify.app.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import ru.nedotify.app.ui.style.BrandedMotion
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
    val showIcon by remember(iconHalfWidth) { derivedStateOf { offset >= iconHalfWidth * 2 } }
    var armed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val revealColor = animateColorAsState(if (armed) colors.primary else colors.primaryContainer,
        BrandedMotion.switch(reduceMotion), label = "play-next-swipe")
    val gesture = Modifier.pointerInput(threshold, limit, reduceMotion) {
        fun finish(confirmed: Boolean) {
            armed = false
            settle?.cancel()
            if (reduceMotion) offset = 0f
            else if (offset != 0f) settle = scope.launch {
                animate(offset, 0f, animationSpec = BrandedMotion.damped()) { value, _ -> offset = value }
            }
            if (confirmed) action()
        }
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val start = awaitActionSwipe(down) { towardLeft -> !towardLeft } ?: return@awaitEachGesture
                settle?.cancel()
                val initialOffset = offset
                val maxOffset = minOf(limit, size.width.toFloat())
                var confirmed = false
                fun update(x: Float) {
                    val travelled = (initialOffset + (x - down.position.x)).coerceIn(0f, limit)
                    armed = travelled >= threshold
                    offset = travelled.coerceIn(0f, maxOffset)
                }
                update(start.position.x)
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    change.consume()
                    update(change.position.x)
                    if (!change.pressed) {
                        confirmed = armed
                        break
                    }
                }
                finish(confirmed)
            }
        } finally {
            armed = false
            if (offset != 0f && settle?.isActive != true) finish(false)
        }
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
                if (offset > 0f) drawRect(revealColor.value, size = Size(offset, size.height))
            },
    ) {
        if (showIcon) {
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
