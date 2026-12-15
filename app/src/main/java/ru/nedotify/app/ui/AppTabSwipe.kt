package ru.nedotify.app.ui

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Child scrollables and track-row gestures get first claim on horizontal drags. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.swipeAppTabs(
    navigation: AppNavigationState,
    motion: SeekableTransitionState<AppNavigationState>,
    enabled: Boolean,
    onNavigate: (AppNavigationState) -> Unit,
): Modifier {
    if (!enabled || WindowInsets.isImeVisible) return this
    val latest by rememberUpdatedState(navigation)
    val navigate by rememberUpdatedState(onNavigate)
    val reduced = LocalReduceMotion.current
    val forwardDragSign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1 else 1
    val scope = rememberCoroutineScope()
    val region = rememberGestureWindow()
    return then(region.placement).pointerInput(motion, reduced, forwardDragSign, region) {
        var settle: Job? = null
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!region.accepts(down.position)) return@awaitEachGesture
            val origin = latest
            var target: AppNavigationState? = null
            var step = 0
            var travelled = 0f
            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                step = if (overSlop * forwardDragSign > 0) 1 else -1
                // A gesture must not reset a scene already moving after a tap or cancelled drag.
                if (latest == origin && motion.currentState == origin && motion.targetState == origin) {
                    target = origin.adjacentChromeSection(step)
                }
                if (target != null) {
                    travelled = overSlop * step * forwardDragSign
                    change.consume()
                }
            } ?: return@awaitEachGesture
            val destination = target ?: return@awaitEachGesture
            if (latest != origin) return@awaitEachGesture
            settle?.cancel()

            val commitDistance = minOf(size.width * .20f, 76.dp.toPx())
            val previewDistance = minOf(size.width * .55f, 190.dp.toPx()).coerceAtLeast(1f)
            val samples = if (reduced) null else Channel<Float>(Channel.CONFLATED)
            val preview = samples?.let { progress ->
                scope.launch {
                    for (fraction in progress) {
                        if (latest != origin) break
                        motion.seekTo(fraction, destination)
                    }
                }
            }
            fun sample() {
                samples?.trySend((travelled / previewDistance).coerceIn(0f, .98f))
            }
            var committed = false
            try {
                sample()
                val released = horizontalDrag(drag.id) { change ->
                    travelled += (change.position.x - change.previousPosition.x) * step * forwardDragSign
                    change.consume()
                    sample()
                }
                committed = released && travelled >= commitDistance
            } finally {
                samples?.close()
                settle = scope.launch {
                    preview?.join()
                    if (latest == origin) {
                        if (committed) navigate(destination)
                        else if (preview != null) motion.animateTo(origin, tween(160, easing = LiquidEase))
                    }
                }
            }
        }
    }
}
