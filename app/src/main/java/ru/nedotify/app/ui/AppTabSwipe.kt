package ru.nedotify.app.ui

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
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
    settleJob: MutableState<Job?> = remember(motion) { mutableStateOf(null) },
    onNavigate: (AppNavigationState) -> Unit,
): Modifier {
    val active = enabled && !WindowInsets.isImeVisible
    val latest by rememberUpdatedState(navigation)
    val stillActive by rememberUpdatedState(active)
    val navigate by rememberUpdatedState(onNavigate)
    val reduced = LocalReduceMotion.current
    val forwardDragSign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1 else 1
    val scope = rememberCoroutineScope()
    val region = rememberGestureWindow()
    LaunchedEffect(active, motion) {
        if (!active && motion.currentState == latest && motion.targetState != latest) {
            settleJob.value?.cancel()
            settleJob.value = null
            motion.snapTo(latest)
        }
    }
    return then(region.placement).pointerInput(active, motion, reduced, forwardDragSign, region) {
        if (!active) return@pointerInput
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
            settleJob.value?.cancel()
            settleJob.value = null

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
                if (committed && !stillActive) {
                    preview?.cancel()
                    if (latest == origin) navigate(destination)
                } else {
                    settleJob.value?.cancel()
                    settleJob.value = null
                    val job = scope.launch {
                        try {
                            if (!committed && !stillActive) {
                                preview?.cancel()
                                if (latest == origin && motion.currentState == origin && motion.targetState != origin) {
                                    motion.snapTo(origin)
                                }
                            } else {
                                preview?.join()
                                if (latest == origin) {
                                    if (committed) navigate(destination)
                                    else if (preview != null) motion.cancelPreview(origin, destination, 160) { latest == origin }
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            preview?.cancel()
                            throw cancelled
                        } finally {
                            if (settleJob.value === coroutineContext[Job]) settleJob.value = null
                        }
                    }
                    if (!job.isCompleted) settleJob.value = job
                }
            }
        }
    }
}
