package ru.nedotify.app.ui

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.ui.state.PlaybackConnection

internal const val MINI_SCRUB_HOLD_MS = 500L

internal enum class TrackSwipeDirection { PREVIOUS, NEXT }

internal fun detectQuickTrackSwipe(
    primaryDeltaPx: Float,
    crossDeltaPx: Float,
    thresholdPx: Float,
): TrackSwipeDirection? {
    if (thresholdPx <= 0f) return null
    val absPrimary = abs(primaryDeltaPx)
    if (absPrimary < thresholdPx || absPrimary <= abs(crossDeltaPx)) return null
    return if (primaryDeltaPx < 0f) TrackSwipeDirection.NEXT else TrackSwipeDirection.PREVIOUS
}

internal fun scrubFractionFromOffset(offset: Float, length: Float): Float =
    if (length > 0f) (offset / length).coerceIn(0f, 1f) else 0f

internal fun scrubPositionMs(fraction: Float, durationMs: Long): Long =
    if (durationMs > 0L) (fraction.coerceIn(0f, 1f).toDouble() * durationMs).roundToLong().coerceIn(0L, durationMs) else 0L

/** Only the progress leaf observes position. Transport state comes from the shared Media3 mirror. */
@Composable
fun MiniPlayer(model: PlaybackConnection, now: NowPlaying, favorite: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLike: () -> Unit, scrubEnabled: Boolean = true) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(
        now = now,
        favorite = favorite,
        onOpen = onOpen,
        onToggle = onToggle,
        onLike = onLike,
        scrubEnabled = scrubEnabled,
        onSeek = model::seek,
        onNext = model::next,
        onPrevious = model::previous,
    ) { vertical, scrubFraction, pendingPosition ->
        MiniProgress(model, now, vertical, scrubFraction, pendingPosition)
    }
}

/** Pure production layout used by native screenshot and interaction fixtures. */
@Composable
internal fun MiniPlayerBar(now: NowPlaying, position: Long, favorite: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLike: () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null,
    scrubEnabled: Boolean = true, onSeek: ((Long) -> Unit)? = null,
    onNext: (() -> Unit)? = null, onPrevious: (() -> Unit)? = null) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(
        now = now,
        favorite = favorite,
        onOpen = onOpen,
        onToggle = onToggle,
        onLike = onLike,
        modifier = modifier,
        artworkPainter = artworkPainter,
        scrubEnabled = scrubEnabled,
        onSeek = onSeek,
        onNext = onNext,
        onPrevious = onPrevious,
    ) { vertical, scrubFraction, pendingPosition ->
        MiniProgressBar(
            position = pendingPosition ?: position,
            duration = now.duration,
            vertical = vertical,
            scrubFraction = scrubFraction,
        )
    }
}

@Composable
private fun MiniPlayerLayout(
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    scrubEnabled: Boolean = true,
    onSeek: ((Long) -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    progress: @Composable (vertical: Boolean, scrubFraction: Float?, pendingPosition: Long?) -> Unit,
) {
    val vertical = LocalVerticalMiniPlayer.current
    val canScrub = scrubEnabled && now.duration > 0L && onSeek != null
    val canSwipeTrack = onNext != null || onPrevious != null
    val reduceMotion = LocalReduceMotion.current
    val maxVisualOffsetPx = with(LocalDensity.current) { 24.dp.toPx() }
    var scrubFraction by remember(now.id) { mutableStateOf<Float?>(null) }
    var swipeVisualOffset by remember(now.id) { mutableFloatStateOf(0f) }
    var pendingPosition by rememberSaveable(now.id) { mutableStateOf<Long?>(null) }
    var committedAt by rememberSaveable(now.id) { mutableLongStateOf(0L) }
    LaunchedEffect(pendingPosition) {
        if (pendingPosition != null) {
            delay(2_000)
            pendingPosition = null
        }
    }
    val onScrubCommit: (Float) -> Unit = { fraction ->
        val target = scrubPositionMs(fraction, now.duration)
        if (now.duration > 0L) {
            pendingPosition = target
            committedAt = SystemClock.elapsedRealtime()
            onSeek?.invoke(target)
        }
    }
    val onSwipeOffsetChange: (Float) -> Unit = { rawDelta ->
        swipeVisualOffset = if (reduceMotion) 0f else (rawDelta * 0.35f).coerceIn(-maxVisualOffsetPx, maxVisualOffsetPx)
    }
    val onSwipeFinish: (TrackSwipeDirection?) -> Unit = { direction ->
        swipeVisualOffset = 0f
        when (direction) {
            TrackSwipeDirection.NEXT -> onNext?.invoke()
            TrackSwipeDirection.PREVIOUS -> onPrevious?.invoke()
            null -> Unit
        }
    }

    if (vertical) {
        VerticalMiniPlayerLayout(
            now = now,
            favorite = favorite,
            onOpen = onOpen,
            onToggle = onToggle,
            onLike = onLike,
            modifier = modifier,
            artworkPainter = artworkPainter,
            canScrub = canScrub,
            canSwipeTrack = canSwipeTrack,
            scrubFraction = scrubFraction,
            swipeVisualOffset = swipeVisualOffset,
            onScrubChange = { scrubFraction = it },
            onScrubCommit = onScrubCommit,
            onSwipeOffsetChange = onSwipeOffsetChange,
            onSwipeFinish = onSwipeFinish,
        ) {
            progress(true, scrubFraction, pendingPosition)
        }
        return
    }

    val palette = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().graphicsLayer { translationX = swipeVisualOffset }) {
        Column(Modifier.fillMaxWidth()
            .testTag("liquid-mini-player")
            .glass(18.dp, frosted = true)
            .border(1.dp, palette.outline.copy(alpha = .38f), RoundedCornerShape(18.dp))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 61.dp).padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("liquid-mini-open")
                    .then(
                        if (canSwipeTrack) Modifier.quickTrackSwipe(
                            key = now.id,
                            vertical = false,
                            onSwipeOffset = onSwipeOffsetChange,
                            onSwipeFinish = onSwipeFinish,
                        ) else Modifier
                    )
                    .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (artworkPainter == null) Cover(now.artwork, Modifier.sharedPlayerArtwork(now.id).size(44.dp))
                    else Image(artworkPainter, null, Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                    LiquidSwap(now.title to now.artist,Modifier.weight(1f).padding(start = 10.dp, end = 8.dp).sharedPlayerTitle(now.id),label="mini-track") { (title,artist) ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(title.ifBlank { "Без названия" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                        }
                    }
                }
                LiquidPlayPause(now, onToggle)
            }
            progress(false, scrubFraction, pendingPosition)
        }
        if (canScrub) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .height(16.dp)
                    .testTag("liquid-mini-scrub-zone")
                    .holdToScrub(
                        key = now.id,
                        vertical = false,
                        onTap = null,
                        onScrubStart = { scrubFraction = it },
                        onScrubUpdate = { scrubFraction = it },
                        onScrubEnd = { finalFraction ->
                            scrubFraction = null
                            onScrubCommit(finalFraction)
                        },
                        onScrubCancel = { scrubFraction = null },
                        onQuickSwipeOffset = if (canSwipeTrack) onSwipeOffsetChange else null,
                        onQuickSwipeFinish = if (canSwipeTrack) onSwipeFinish else null,
                    )
            )
            scrubFraction?.let { fraction ->
                val previewMs = scrubPositionMs(fraction, now.duration)
                ScrubTimeBadge(
                    label = clock(previewMs),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun VerticalMiniPlayerLayout(
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    canScrub: Boolean = false,
    canSwipeTrack: Boolean = false,
    scrubFraction: Float? = null,
    swipeVisualOffset: Float = 0f,
    onScrubChange: (Float?) -> Unit = {},
    onScrubCommit: (Float) -> Unit = {},
    onSwipeOffsetChange: (Float) -> Unit = {},
    onSwipeFinish: (TrackSwipeDirection?) -> Unit = {},
    progress: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    BoxWithConstraints(
        modifier.fillMaxSize()
            .graphicsLayer { translationY = swipeVisualOffset }
            .testTag("liquid-mini-player")
            .clip(shape)
            .background(palette.surfaceContainerHigh.copy(alpha = .58f))
            .border(1.dp, palette.outlineVariant.copy(alpha = .28f), shape)
            .padding(vertical = 8.dp, horizontal = 4.dp)
    ) {
        val compact = maxHeight < 185.dp
        val artSize = if (maxWidth >= 56.dp) 48.dp else 44.dp
        val reversed = LocalSwapDockBars.current
        val reverseProgress by animateFloatAsState(
            targetValue = if (reversed) 1f else 0f,
            animationSpec = if (LocalReduceMotion.current) snap() else spring(dampingRatio = 0.84f, stiffness = 360f),
            label = "vertical-mini-order",
        )
        val middleModifier = if (canScrub) {
            Modifier.fillMaxSize()
                .testTag("liquid-mini-scrub-zone")
                .semantics {
                    onClick(label = "Открыть плеер") { onOpen(); true }
                }
                .holdToScrub(
                    key = now.id,
                    vertical = true,
                    onTap = onOpen,
                    onScrubStart = { onScrubChange(it) },
                    onScrubUpdate = { onScrubChange(it) },
                    onScrubEnd = { finalFraction ->
                        onScrubChange(null)
                        onScrubCommit(finalFraction)
                    },
                    onScrubCancel = { onScrubChange(null) },
                    onQuickSwipeOffset = if (canSwipeTrack) onSwipeOffsetChange else null,
                    onQuickSwipeFinish = if (canSwipeTrack) onSwipeFinish else null,
                )
        } else {
            Modifier.fillMaxSize()
                .testTag("liquid-mini-scrub-zone")
                .then(
                    if (canSwipeTrack) Modifier.quickTrackSwipe(
                        key = now.id,
                        vertical = true,
                        onSwipeOffset = onSwipeOffsetChange,
                        onSwipeFinish = onSwipeFinish,
                    ) else Modifier
                )
                .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen)
        }
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                // 0: Artwork
                Box(
                    Modifier.size(artSize)
                        .testTag("liquid-mini-open")
                        .semantics {
                            contentDescription = "${now.title.ifBlank { "Без названия" }} — ${now.artist}"
                        }
                        .clip(RoundedCornerShape(14.dp))
                        .then(
                            if (canSwipeTrack) Modifier.quickTrackSwipe(
                                key = now.id,
                                vertical = true,
                                onSwipeOffset = onSwipeOffsetChange,
                                onSwipeFinish = onSwipeFinish,
                            ) else Modifier
                        )
                        .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen),
                    contentAlignment = Alignment.Center,
                ) {
                    if (artworkPainter == null) {
                        Cover(now.artwork, Modifier.sharedPlayerArtwork(now.id).fillMaxSize())
                    } else {
                        Image(
                            artworkPainter,
                            null,
                            Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                // 1: Progress + scrub zone
                Box(middleModifier, contentAlignment = Alignment.Center) {
                    progress()
                    scrubFraction?.let { fraction ->
                        val previewMs = scrubPositionMs(fraction, now.duration)
                        ScrubTimeBadge(
                            label = clock(previewMs),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                // 2: Favorite button (empty when compact)
                if (!compact) {
                    FavoriteButton(favorite, onLike, Modifier.size(44.dp))
                } else {
                    Spacer(Modifier.size(0.dp))
                }
                // 3: Play/Pause button
                LiquidPlayPause(now, onToggle, vertical = true)
            },
        ) { measurables, constraints ->
            val gapPx = 8.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val artPlaceable = measurables[0].measure(loose)
            val favPlaceable = measurables[2].measure(loose)
            val playPlaceable = measurables[3].measure(loose)
            val hasFav = !compact && favPlaceable.height > 0
            val gapCount = if (hasFav) 3 else 2
            val favH = if (hasFav) favPlaceable.height else 0
            val progH = (constraints.maxHeight - artPlaceable.height - playPlaceable.height - favH - gapCount * gapPx).coerceAtLeast(0)
            val progPlaceable = measurables[1].measure(
                constraints.copy(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth, minHeight = progH, maxHeight = progH)
            )
            val totalH = constraints.maxHeight
            val artY0 = 0
            val progY0 = artPlaceable.height + gapPx
            val favY0 = progY0 + progH + gapPx
            val playY0 = (totalH - playPlaceable.height).coerceAtLeast(0)

            val playY1 = 0
            val favY1 = playPlaceable.height + gapPx
            val progY1 = playPlaceable.height + gapPx + if (hasFav) favH + gapPx else 0
            val artY1 = (totalH - artPlaceable.height).coerceAtLeast(0)

            fun lerpY(y0: Int, y1: Int): Int = (y0 + (y1 - y0) * reverseProgress).roundToInt()

            layout(constraints.maxWidth, totalH) {
                progPlaceable.placeRelative(0, lerpY(progY0, progY1), zIndex = 0f)
                if (hasFav) {
                    favPlaceable.placeRelative((constraints.maxWidth - favPlaceable.width) / 2, lerpY(favY0, favY1), zIndex = 1f)
                }
                artPlaceable.placeRelative((constraints.maxWidth - artPlaceable.width) / 2, lerpY(artY0, artY1), zIndex = 1f)
                playPlaceable.placeRelative((constraints.maxWidth - playPlaceable.width) / 2, lerpY(playY0, playY1), zIndex = 1f)
            }
        }
    }
}

@Composable
private fun ScrubTimeBadge(label: String, modifier: Modifier = Modifier) {
    val palette = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(palette.inverseSurface.copy(alpha = .92f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = palette.inverseOnSurface,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun Modifier.quickTrackSwipe(
    key: Any,
    vertical: Boolean,
    onSwipeOffset: (Float) -> Unit,
    onSwipeFinish: (TrackSwipeDirection?) -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val currentOffset by rememberUpdatedState(onSwipeOffset)
    val currentFinish by rememberUpdatedState(onSwipeFinish)
    val minSwipePx = with(LocalDensity.current) { 40.dp.toPx() }
    return this.pointerInput(key, vertical) {
        val touchSlop = viewConfiguration.touchSlop
        val thresholdPx = maxOf(minSwipePx, touchSlop * 2f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var swiping = false
            var primaryDelta = 0f
            var crossDelta = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    val total = change.position - down.position
                    primaryDelta = if (vertical) total.y else total.x
                    crossDelta = if (vertical) total.x else total.y
                    if (!swiping) {
                        val absPrimary = abs(primaryDelta)
                        if (absPrimary > touchSlop && absPrimary > abs(crossDelta)) {
                            swiping = true
                        }
                    }
                    if (swiping) {
                        change.consume()
                        currentOffset(primaryDelta)
                    }
                    if (!change.pressed) break
                }
            } finally {
                if (swiping) {
                    val direction = detectQuickTrackSwipe(primaryDelta, crossDelta, thresholdPx)
                    if (direction != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentFinish(direction)
                }
            }
        }
    }
}

@Composable
private fun Modifier.holdToScrub(
    key: Any,
    vertical: Boolean,
    onTap: (() -> Unit)?,
    onScrubStart: (Float) -> Unit,
    onScrubUpdate: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
    onQuickSwipeOffset: ((Float) -> Unit)? = null,
    onQuickSwipeFinish: ((TrackSwipeDirection?) -> Unit)? = null,
): Modifier = composedHelper(
    key, vertical, onTap, onScrubStart, onScrubUpdate, onScrubEnd, onScrubCancel,
    onQuickSwipeOffset, onQuickSwipeFinish,
)

@Composable
private fun Modifier.composedHelper(
    key: Any,
    vertical: Boolean,
    onTap: (() -> Unit)?,
    onScrubStart: (Float) -> Unit,
    onScrubUpdate: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
    onQuickSwipeOffset: ((Float) -> Unit)? = null,
    onQuickSwipeFinish: ((TrackSwipeDirection?) -> Unit)? = null,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val currentOnTap by rememberUpdatedState(onTap)
    val currentStart by rememberUpdatedState(onScrubStart)
    val currentUpdate by rememberUpdatedState(onScrubUpdate)
    val currentEnd by rememberUpdatedState(onScrubEnd)
    val currentCancel by rememberUpdatedState(onScrubCancel)
    val currentSwipeOffset by rememberUpdatedState(onQuickSwipeOffset)
    val currentSwipeFinish by rememberUpdatedState(onQuickSwipeFinish)
    val minSwipePx = with(LocalDensity.current) { 40.dp.toPx() }
    return this.pointerInput(key, vertical) {
        val touchSlop = viewConfiguration.touchSlop
        val swipeThresholdPx = maxOf(minSwipePx, touchSlop * 2f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var lastPosition = down.position
            var endedEarly = false
            var movedEarly = false
            var tapped = false

            val waitResult = withTimeoutOrNull(MINI_SCRUB_HOLD_MS) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                    if (!change.pressed) {
                        change.consume()
                        tapped = true
                        endedEarly = true
                        return@withTimeoutOrNull Unit
                    }
                    lastPosition = change.position
                    val delta = lastPosition - down.position
                    if (delta.getDistance() > touchSlop) {
                        movedEarly = true
                        endedEarly = true
                        return@withTimeoutOrNull Unit
                    }
                }
            }

            if (endedEarly || waitResult != null) {
                if (tapped) {
                    currentOnTap?.invoke()
                } else if (movedEarly && (currentSwipeOffset != null || currentSwipeFinish != null)) {
                    var total = lastPosition - down.position
                    var primaryDelta = if (vertical) total.y else total.x
                    var crossDelta = if (vertical) total.x else total.y
                    var swiping = abs(primaryDelta) > abs(crossDelta)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            total = change.position - down.position
                            primaryDelta = if (vertical) total.y else total.x
                            crossDelta = if (vertical) total.x else total.y
                            if (!swiping && abs(primaryDelta) > abs(crossDelta)) swiping = true
                            if (swiping) {
                                change.consume()
                                currentSwipeOffset?.invoke(primaryDelta)
                            }
                            if (!change.pressed) break
                        }
                    } finally {
                        val direction = if (swiping) detectQuickTrackSwipe(primaryDelta, crossDelta, swipeThresholdPx) else null
                        if (direction != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentSwipeFinish?.invoke(direction)
                    }
                }
                return@awaitEachGesture
            }

            fun fractionFor(pos: Offset, boxSize: IntSize): Float = if (vertical) {
                scrubFractionFromOffset(pos.y, boxSize.height.toFloat())
            } else {
                scrubFractionFromOffset(pos.x, boxSize.width.toFloat())
            }

            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            var finalFraction = fractionFor(lastPosition, size)
            currentStart(finalFraction)
            var committed = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    lastPosition = change.position
                    finalFraction = fractionFor(lastPosition, size)
                    currentUpdate(finalFraction)
                    if (!change.pressed) {
                        committed = true
                        break
                    }
                }
            } finally {
                if (committed) currentEnd(finalFraction) else currentCancel()
            }
        }
    }
}

/** The touch area stays fixed while the pause pill morphs into a circle. */
@Composable
private fun LiquidPlayPause(now: NowPlaying, onToggle: () -> Unit, vertical: Boolean = false) {
    val pause = now.playing || now.buffering && now.playWhenReady
    val reducedMotion = rememberReducedMotion()
    val animation = tween<androidx.compose.ui.unit.Dp>(if (reducedMotion) 0 else 210, easing = FastOutSlowInEasing)
    val boxWidth = if (vertical) 48.dp else 64.dp
    val boxHeight = if (vertical) 52.dp else 48.dp
    val width by animateDpAsState(
        when {
            vertical && pause -> 44.dp
            vertical -> 46.dp
            pause -> 64.dp
            else -> 48.dp
        },
        animation,
        label = "mini-control-width",
    )
    val height by animateDpAsState(
        when {
            vertical && pause -> 52.dp
            vertical -> 46.dp
            pause -> 44.dp
            else -> 48.dp
        },
        animation,
        label = "mini-control-height",
    )
    val radius by animateDpAsState(
        when {
            vertical && pause -> 16.dp
            vertical -> 23.dp
            pause -> 14.dp
            else -> 24.dp
        },
        animation,
        label = "mini-control-radius",
    )
    Box(Modifier.size(width = boxWidth, height = boxHeight).testTag("liquid-mini-toggle")
        .semantics {
            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
            stateDescription = if (now.buffering) "Буферизация" else if (pause) "Воспроизведение" else "На паузе"
        }
        .clickable(role = Role.Button, onClick = onToggle), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = width, height = height).testTag("liquid-mini-toggle-shape")
            .clip(RoundedCornerShape(radius)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            TransportGlyph(
                pause,
                now.buffering,
                MaterialTheme.colorScheme.onPrimary,
                if (vertical) 24.dp else 26.dp,
                if (vertical) 32.dp else 34.dp,
            )
        }
    }
}

@Composable
private fun MiniProgress(
    model: PlaybackConnection,
    now: NowPlaying,
    vertical: Boolean = false,
    scrubFraction: Float? = null,
    pendingPosition: Long? = null,
) {
    val position by model.positionMs.collectAsStateWithLifecycle()
    val shown = pendingPosition ?: position
    val animated = if (pendingPosition == null) rememberAnimatedPosition(now.id, position, now.playing) else null
    MiniProgressBar(shown, now.duration, animated, vertical = vertical, scrubFraction = scrubFraction)
}

@Composable
private fun MiniProgressBar(
    position: Long,
    duration: Long,
    animated: State<Float>? = null,
    vertical: Boolean = false,
    scrubFraction: Float? = null,
) {
    val scrubbing = scrubFraction != null
    val baseFraction = if (duration > 0) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f) else 0f
    val displayFraction = scrubFraction ?: baseFraction
    val thickness by animateDpAsState(
        if (scrubbing) 8.dp else 4.dp,
        tween(140, easing = FastOutSlowInEasing),
        label = "mini-progress-thickness",
    )
    val palette = MaterialTheme.colorScheme
    val canvasModifier = if (vertical) {
        Modifier.padding(vertical = 4.dp).width(thickness).fillMaxHeight()
    } else {
        Modifier.padding(start = 12.dp, end = 12.dp, bottom = 3.dp).fillMaxWidth().height(thickness)
    }
    Canvas(canvasModifier
        .testTag("liquid-mini-progress").semantics {
        contentDescription = "Прогресс воспроизведения"
        progressBarRangeInfo = ProgressBarRangeInfo(displayFraction, 0f..1f)
        stateDescription = if (duration > 0) {
            val ms = scrubPositionMs(displayFraction, duration)
            "${clock(ms)} из ${clock(duration)}"
        } else "Длительность неизвестна"
    }) {
        val drawn = when {
            scrubFraction != null -> scrubFraction.coerceIn(0f, 1f)
            duration > 0 && animated != null -> (animated.value / duration).coerceIn(0f, 1f)
            else -> baseFraction
        }
        if (vertical) {
            val radius = CornerRadius(size.width / 2f, size.width / 2f)
            drawRoundRect(palette.onSurface.copy(alpha = .24f), cornerRadius = radius)
            if (drawn > 0f) {
                drawRoundRect(palette.primary, size = Size(size.width, size.height * drawn), cornerRadius = radius)
            }
            if (scrubbing) {
                val centerY = (size.height * drawn).coerceIn(0f, size.height)
                drawCircle(palette.surface, radius = 6.dp.toPx(), center = Offset(size.width / 2f, centerY))
                drawCircle(palette.primary, radius = 4.5.dp.toPx(), center = Offset(size.width / 2f, centerY))
            }
        } else {
            val radius = CornerRadius(size.height / 2f, size.height / 2f)
            drawRoundRect(palette.onSurface.copy(alpha = .24f), cornerRadius = radius)
            if (drawn > 0f) {
                drawRoundRect(palette.primary, size = Size(size.width * drawn, size.height), cornerRadius = radius)
            }
            if (scrubbing) {
                val centerX = (size.width * drawn).coerceIn(0f, size.width)
                drawCircle(palette.surface, radius = 6.dp.toPx(), center = Offset(centerX, size.height / 2f))
                drawCircle(palette.primary, radius = 4.5.dp.toPx(), center = Offset(centerX, size.height / 2f))
            }
        }
    }
}
