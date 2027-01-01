package ru.nedotify.app.ui

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.ui.state.PlaybackConnection

internal const val MINI_SCRUB_HOLD_MS = 500L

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
    ) { vertical, scrubFraction, pendingPosition ->
        MiniProgress(model, now, vertical, scrubFraction, pendingPosition)
    }
}

/** Pure production layout used by native screenshot and interaction fixtures. */
@Composable
internal fun MiniPlayerBar(now: NowPlaying, position: Long, favorite: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLike: () -> Unit,
    modifier: Modifier = Modifier, artworkPainter: Painter? = null,
    scrubEnabled: Boolean = true, onSeek: ((Long) -> Unit)? = null) {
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
    progress: @Composable (vertical: Boolean, scrubFraction: Float?, pendingPosition: Long?) -> Unit,
) {
    val vertical = LocalVerticalMiniPlayer.current
    val canScrub = scrubEnabled && now.duration > 0L && onSeek != null
    var scrubFraction by remember(now.id) { mutableStateOf<Float?>(null) }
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
            scrubFraction = scrubFraction,
            onScrubChange = { scrubFraction = it },
            onScrubCommit = onScrubCommit,
        ) {
            progress(true, scrubFraction, pendingPosition)
        }
        return
    }

    val palette = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()
            .testTag("liquid-mini-player")
            .glass(18.dp, frosted = true)
            .border(1.dp, palette.outline.copy(alpha = .38f), RoundedCornerShape(18.dp))) {
            Row(Modifier.fillMaxWidth().heightIn(min = 61.dp).padding(start = 8.dp, end = 8.dp, top = 5.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("liquid-mini-open")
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
    scrubFraction: Float? = null,
    onScrubChange: (Float?) -> Unit = {},
    onScrubCommit: (Float) -> Unit = {},
    progress: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    BoxWithConstraints(
        modifier.fillMaxSize()
            .testTag("liquid-mini-player")
            .clip(shape)
            .background(palette.surfaceContainerHigh.copy(alpha = .58f))
            .border(1.dp, palette.outlineVariant.copy(alpha = .28f), shape)
            .padding(vertical = 8.dp, horizontal = 4.dp)
    ) {
        val compact = maxHeight < 185.dp
        val artSize = if (maxWidth >= 56.dp) 48.dp else 44.dp
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(artSize)
                    .testTag("liquid-mini-open")
                    .semantics {
                        contentDescription = "${now.title.ifBlank { "Без названия" }} — ${now.artist}"
                    }
                    .clip(RoundedCornerShape(14.dp))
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
            val middleModifier = if (canScrub) {
                Modifier.weight(1f)
                    .fillMaxWidth()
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
                    )
            } else {
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .testTag("liquid-mini-scrub-zone")
                    .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onOpen)
            }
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
            if (!compact) {
                FavoriteButton(favorite, onLike, Modifier.size(44.dp))
            }
            LiquidPlayPause(now, onToggle, vertical = true)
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
private fun Modifier.holdToScrub(
    key: Any,
    vertical: Boolean,
    onTap: (() -> Unit)?,
    onScrubStart: (Float) -> Unit,
    onScrubUpdate: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
): Modifier = composedHelper(key, vertical, onTap, onScrubStart, onScrubUpdate, onScrubEnd, onScrubCancel)

@Composable
private fun Modifier.composedHelper(
    key: Any,
    vertical: Boolean,
    onTap: (() -> Unit)?,
    onScrubStart: (Float) -> Unit,
    onScrubUpdate: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val currentOnTap by rememberUpdatedState(onTap)
    val currentStart by rememberUpdatedState(onScrubStart)
    val currentUpdate by rememberUpdatedState(onScrubUpdate)
    val currentEnd by rememberUpdatedState(onScrubEnd)
    val currentCancel by rememberUpdatedState(onScrubCancel)
    return this.pointerInput(key, vertical) {
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var lastPosition = down.position
            var endedEarly = false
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
                        endedEarly = true
                        return@withTimeoutOrNull Unit
                    }
                }
            }

            if (endedEarly || waitResult != null) {
                if (tapped) currentOnTap?.invoke()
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
