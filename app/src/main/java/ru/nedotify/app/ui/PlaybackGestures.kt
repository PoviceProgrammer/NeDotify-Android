package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.nedotify.app.data.GestureAction
import ru.nedotify.app.data.GestureSettings
import ru.nedotify.app.data.GestureSlot
import ru.nedotify.app.ui.style.BrandedMotion
import kotlin.math.abs

internal val LocalGestureSettings = compositionLocalOf { GestureSettings() }
internal val LocalLibraryGestureSurface = staticCompositionLocalOf { false }

@Composable
internal fun LibraryTrackSwipe(
    trackId: String,
    enabled: Boolean,
    playNext: (() -> Unit)?,
    enqueue: (() -> Unit)?,
    favorite: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    if (enabled && LocalLibraryGestureSurface.current) {
        val actions = remember(playNext, enqueue, favorite) {
            buildMap {
                playNext?.let { put(GestureAction.PLAY_NEXT, it) }
                enqueue?.let { put(GestureAction.ENQUEUE, it) }
                favorite?.let { put(GestureAction.FAVORITE, it) }
            }
        }
        GestureSwipeRow(trackId, GestureSlot.LIBRARY_LEFT, GestureSlot.LIBRARY_RIGHT, actions, content)
    } else {
        SwipeToPlayNext(playNext.takeIf { enabled }, content = content)
    }
}

internal fun playerGestureActions(
    now: NowPlaying,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggle: () -> Unit,
    onFavorite: (() -> Unit)?,
): Map<GestureAction, () -> Unit> = buildMap {
    if (now.canSkipPrevious) put(GestureAction.PREVIOUS, onPrevious)
    if (now.canSkipNext) put(GestureAction.NEXT, onNext)
    if (now.id.isNotBlank()) put(GestureAction.TOGGLE, onToggle)
    onFavorite?.let { put(GestureAction.FAVORITE, it) }
}

internal class GestureWindow(private val left: Int, private val right: Int, private val width: () -> Int) {
    private var coordinates: LayoutCoordinates? = null
    val placement = Modifier.onPlaced { coordinates = it }

    fun accepts(position: Offset): Boolean {
        val layout = coordinates?.takeIf { it.isAttached } ?: return false
        val x = layout.localToRoot(position).x
        return x.isFinite() && x >= left && x <= width() - right
    }
}

@Composable
internal fun rememberGestureWindow(): GestureWindow {
    val view = LocalView.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val edge = with(density) { 16.dp.roundToPx() }
    val left = maxOf(edge, WindowInsets.systemGestures.getLeft(density, direction))
    val right = maxOf(edge, WindowInsets.systemGestures.getRight(density, direction))
    return remember(view, left, right) { GestureWindow(left, right) { view.width } }
}

/** Claim a single horizontal pointer only when its initial movement is predominantly horizontal. */
internal suspend fun AwaitPointerEventScope.awaitActionSwipe(
    down: PointerInputChange,
    acceptsDirection: (left: Boolean) -> Boolean,
): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (change.isConsumed || !change.pressed || event.changes.any { it.id != down.id && it.pressed }) return null
        val travel = change.position - down.position
        if (abs(travel.y) >= viewConfiguration.touchSlop && abs(travel.y) >= abs(travel.x)) return null
        if (abs(travel.x) >= viewConfiguration.touchSlop && abs(travel.x) > abs(travel.y)) {
            if (!acceptsDirection(travel.x < 0f)) return null
            change.consume()
            return change
        }
    }
}

internal class ActiveGestureSwipe(
    val modifier: Modifier,
    val offset: State<Float>,
    val available: Boolean,
    val armed: State<Boolean> = mutableStateOf(false),
)

@Composable
internal fun rememberActionSwipe(
    targetKey: Any,
    left: GestureAction,
    right: GestureAction,
    actions: Map<GestureAction, () -> Unit>,
    reservedBottomDp: Int = 0,
    preventUnderlyingSwipe: Boolean = false,
    retainOffsetOnTargetChange: Boolean = false,
): ActiveGestureSwipe {
    val settingsActions by rememberUpdatedState(actions)
    val haptic = LocalHapticFeedback.current
    val reduced = LocalReduceMotion.current
    val visualKey = if (retainOffsetOnTargetChange) Unit else targetKey
    val offset = remember(visualKey, left, right) { mutableFloatStateOf(0f) }
    val armed = remember(targetKey, left, right) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val settle = remember(offset) { mutableStateOf<Job?>(null) }
    fun returnToCenter() {
        settle.value?.cancel()
        if (reduced) offset.floatValue = 0f
        else settle.value = scope.launch {
            animate(offset.floatValue, 0f, animationSpec = BrandedMotion.damped()) { value, _ ->
                offset.floatValue = value
            }
        }
    }
    LaunchedEffect(reduced) {
        if (reduced) {
            settle.value?.cancel()
            offset.floatValue = 0f
        }
    }
    val region = rememberGestureWindow()
    val canSwipe = left in actions || right in actions
    if (!canSwipe && !preventUnderlyingSwipe) return ActiveGestureSwipe(Modifier, offset, false, armed)

    val modifier = region.placement.pointerInput(targetKey, left, right, reduced, reservedBottomDp, preventUnderlyingSwipe, region) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!region.accepts(down.position) || down.position.y >= size.height - reservedBottomDp.dp.toPx()) return@awaitEachGesture
                val start = awaitActionSwipe(down) { towardLeft ->
                    preventUnderlyingSwipe || (if (towardLeft) left else right) in settingsActions
                }
                    ?: return@awaitEachGesture
                val direction = if (start.position.x < down.position.x) -1 else 1
                val assigned = if (direction < 0) left else right
                val action = settingsActions[assigned]
                val distance = minOf(68.dp.toPx(), size.width * .26f)
                val limit = minOf(108.dp.toPx(), size.width * .55f)
                settle.value?.cancel()
                val initialOffset = offset.floatValue
                var ticked = false
                fun travel(position: Offset) = ((position.x - down.position.x) * direction).coerceIn(0f, limit)
                fun sample(position: Offset) {
                    val progress = travel(position)
                    val reached = action != null && progress >= distance
                    if (reached && !armed.value) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        ticked = true
                    }
                    armed.value = reached
                    if (!reduced && action != null) {
                        offset.floatValue = (initialOffset + progress * direction).coerceIn(-limit, limit)
                    }
                }
                sample(start.position)
                var confirmed = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                    change.consume()
                    sample(change.position)
                    if (!change.pressed) {
                        confirmed = travel(change.position) >= distance
                        break
                    }
                }
                armed.value = false
                returnToCenter()
                if (confirmed && action != null) {
                    if (!ticked) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    action()
                }
            }
        } finally {
            armed.value = false
            // The player can change tracks before the spring has completed. Only
            // the pointer coroutine is replaced; its visible offset keeps settling.
            if (offset.floatValue != 0f && settle.value?.isActive != true) returnToCenter()
        }
    }.semantics {
        customActions = listOf(left, right).distinct().mapNotNull { assigned ->
            actions[assigned]?.let { action -> CustomAccessibilityAction(assigned.label) { action(); true } }
        }
    }
    return ActiveGestureSwipe(modifier, offset, canSwipe, armed)
}

@Composable
internal fun GestureSwipeRow(
    key: Any,
    leftSlot: GestureSlot,
    rightSlot: GestureSlot,
    actions: Map<GestureAction, () -> Unit>,
    content: @Composable () -> Unit,
) {
    val settings = LocalGestureSettings.current
    val left = settings[leftSlot]
    val right = settings[rightSlot]
    val swipe = rememberActionSwipe(key, left, right, actions, preventUnderlyingSwipe = true)
    val armed by swipe.armed
    val reduced = LocalReduceMotion.current
    val density = LocalDensity.current
    val minIconPx = with(density) { 28.dp.toPx() }
    val halfIconPx = with(density) { 11.dp.toPx() }
    val isSwiping by remember(swipe.offset) { derivedStateOf { swipe.offset.value != 0f } }
    val palette = MaterialTheme.colorScheme
    val reducedHighlight = if (reduced && armed) {
        Modifier.border(1.5.dp, palette.primary, SwipeRowClipShape)
    } else Modifier
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (isSwiping) Modifier.clip(SwipeRowClipShape) else Modifier)
            .then(reducedHighlight)
            .then(swipe.modifier),
    ) {
        if (isSwiping) {
            GestureSwipeRevealLayer(
                offset = swipe.offset,
                armed = armed,
                left = left,
                right = right,
                reduced = reduced,
                minIconPx = minIconPx,
                halfIconPx = halfIconPx,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(Modifier.offset { IntOffset(swipe.offset.value.roundToInt(), 0) }) { content() }
    }
}

private val SwipeRowClipShape = RoundedCornerShape(12.dp)

@Composable
private fun GestureSwipeRevealLayer(
    offset: State<Float>,
    armed: Boolean,
    left: GestureAction,
    right: GestureAction,
    reduced: Boolean,
    minIconPx: Float,
    halfIconPx: Float,
    modifier: Modifier = Modifier,
) {
    val isLeft by remember(offset) { derivedStateOf { offset.value < 0f } }
    val showIcon by remember(offset, minIconPx) { derivedStateOf { abs(offset.value) >= minIconPx } }
    val palette = MaterialTheme.colorScheme
    val assigned = if (isLeft) left else right
    val removable = assigned == GestureAction.REMOVE
    val colorSpec = BrandedMotion.switch<Color>(reduced)
    val revealBg = animateColorAsState(
        targetValue = when {
            removable && armed -> palette.error
            removable -> palette.errorContainer
            armed -> palette.primary
            else -> palette.primaryContainer
        },
        animationSpec = colorSpec,
        label = "gesture-swipe-bg",
    )
    val revealTint = animateColorAsState(
        targetValue = when {
            removable && armed -> palette.onError
            removable -> palette.onErrorContainer
            armed -> palette.onPrimary
            else -> palette.onPrimaryContainer
        },
        animationSpec = colorSpec,
        label = "gesture-swipe-tint",
    )
    Box(
        modifier.drawBehind {
            val o = offset.value
            if (o > 0f) {
                drawRect(revealBg.value, size = Size(o, size.height))
            } else if (o < 0f) {
                drawRect(revealBg.value, topLeft = Offset(size.width + o, 0f), size = Size(-o, size.height))
            }
        },
    ) {
        if (showIcon) {
            SwipeRevealIcon(
                icon = gestureActionIcon(assigned),
                tint = revealTint,
                modifier = Modifier
                    .align(if (isLeft) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                    .graphicsLayer {
                        val o = offset.value
                        translationX = if (o < 0f) o / 2f + halfIconPx else o / 2f - halfIconPx
                    }
                    .size(22.dp),
            )
        }
    }
}

@Composable
private fun SwipeRevealIcon(icon: ImageVector, tint: State<Color>, modifier: Modifier = Modifier) {
    AnimatedIcon(icon, null, modifier, tint = tint.value)
}

/** Wait for the next press before deciding whether the preceding taps are a complete sequence. */
@Composable
internal fun rememberArtworkTaps(
    trackId: String,
    actions: Map<GestureAction, () -> Unit>,
    onSingle: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    onPerformed: ((GestureAction) -> Unit)? = null,
): Modifier {
    val settings = LocalGestureSettings.current
    val double = settings[GestureSlot.DOUBLE_TAP]
    val triple = settings[GestureSlot.TRIPLE_TAP]
    if (trackId.isBlank() || (double !in actions && triple !in actions)) return Modifier
    val latest by rememberUpdatedState(actions)
    val single by rememberUpdatedState(onSingle)
    val longPress by rememberUpdatedState(onLongPress)
    val performed by rememberUpdatedState(onPerformed)
    val haptic = LocalHapticFeedback.current
    val region = rememberGestureWindow()
    return region.placement.pointerInput(trackId, double, triple, region) {
        fun perform(action: GestureAction) {
            latest[action]?.let { callback ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                performed?.invoke(action)
                callback()
            }
        }
        awaitEachGesture {
            val first = awaitFirstDown()
            if (!region.accepts(first.position)) return@awaitEachGesture
            first.consume()
            val firstUp = if (longPress != null) {
                val result = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { listOf(waitForUpOrCancellation()) }
                if (result == null) {
                    longPress?.invoke()
                    return@awaitEachGesture
                }
                result.single()
            } else waitForUpOrCancellation()
            firstUp ?: return@awaitEachGesture
            firstUp.consume()

            val second = awaitFollowingTap(firstUp, region)
            if (second == null) {
                single?.invoke()
                return@awaitEachGesture
            }
            second.consume()
            val secondUp = waitForUpOrCancellation() ?: return@awaitEachGesture
            secondUp.consume()
            val third = if (triple != GestureAction.OFF && triple in latest) awaitFollowingTap(secondUp, region) else null
            if (third == null) {
                perform(double)
            } else {
                third.consume()
                waitForUpOrCancellation()?.let { up -> up.consume(); perform(triple) }
            }
        }
    }.semantics {
        customActions = listOf(double, triple).distinct().mapNotNull { assigned ->
            actions[assigned]?.let { action -> CustomAccessibilityAction(assigned.label) { action(); true } }
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitFollowingTap(up: PointerInputChange, region: GestureWindow): PointerInputChange? =
    withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
        var down: PointerInputChange
        do {
            down = awaitFirstDown()
            if (currentEvent.changes.any { it.id != down.id && it.pressed }) return@withTimeoutOrNull null
            if (!region.accepts(down.position)) return@withTimeoutOrNull null
        } while (down.uptimeMillis < up.uptimeMillis + viewConfiguration.doubleTapMinTimeMillis)
        down
    }
