package ru.nedotify.app.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.data.PlayerSeekBarStyle

private class PositionAnchor(
    var posMs: Long,
    var frameNanos: Long = 0L,
    var sampleFrameNanos: Long = 0L,
    var lastAuthMs: Long = posMs,
    var lastPendingMs: Long? = null,
    var wasPaused: Boolean = true,
)

/**
 * Single frame-accurate playback clock derived exclusively from PlaybackConnection's
 * authoritative `(position, playing, playbackSpeed)` state. Freezes immediately on pause,
 * snaps on seeks/track changes, and scales with playback speed.
 */
@Composable
internal fun rememberPlaybackDisplayPosition(
    trackId: String,
    authoritativePosition: () -> Long,
    playing: Boolean,
    playbackSpeed: Float,
    durationMs: Long,
    seek: PlaybackSeekState,
    active: Boolean = true,
): State<Long> {
    val speed = playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
    val started = rememberLifecycleStarted()
    val interpolate = active && started && playing && !LocalReduceMotion.current && !LocalPowerSave.current
    val source by rememberUpdatedState(authoritativePosition)
    val displayPos = remember(trackId) {
        mutableLongStateOf(Snapshot.withoutReadObservation { (seek.overridePosition ?: source()).coerceAtLeast(0) })
    }
    val anchor = remember(trackId) { PositionAnchor(Snapshot.withoutReadObservation { displayPos.longValue }) }

    LaunchedEffect(trackId, interpolate, speed, durationMs, seek) {
        anchor.frameNanos = 0L
        anchor.sampleFrameNanos = 0L
        val durationLimit = durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val maxAhead = maxOf(600L, (450f * speed).toLong())
        snapshotFlow { source() to seek.overridePosition }.collectLatest { (actual, override) ->
            val clamped = actual.coerceIn(0L, durationLimit)
            val wasSeeking = anchor.lastPendingMs != null
            val moved = clamped != anchor.lastAuthMs
            if (override != null || wasSeeking || !interpolate || anchor.wasPaused || moved) {
                val next = override ?: clamped
                val drift = next - displayPos.longValue
                anchor.posMs = next
                anchor.sampleFrameNanos = 0L
                // Explicit seeks and large discontinuities still land immediately.
                // Modest positive drift is recovered by the visual clock below.
                if (override != null || wasSeeking || !interpolate || anchor.wasPaused ||
                    drift < -350L || drift > maxOf(1_500L, (1_500f * speed).toLong())) {
                    displayPos.longValue = next
                }
            }
            anchor.lastAuthMs = clamped
            anchor.lastPendingMs = override
            anchor.wasPaused = !interpolate
            if (!interpolate || override != null) return@collectLatest

            // Stop asking for frames once the last playback sample can no longer be extrapolated.
            val cap = clamped + minOf(durationLimit - clamped, maxAhead)
            while (displayPos.longValue < cap) {
                withFrameNanos { frameNanos ->
                    val frameMs = if (anchor.frameNanos == 0L) 16.0 else
                        ((frameNanos - anchor.frameNanos).coerceAtLeast(0L) / 1_000_000.0).coerceAtMost(32.0)
                    if (anchor.sampleFrameNanos == 0L) anchor.sampleFrameNanos = frameNanos
                    anchor.frameNanos = frameNanos
                    val elapsedMs = (frameNanos - anchor.sampleFrameNanos).coerceAtLeast(0L) / 1_000_000.0
                    val projected = anchor.posMs + (elapsedMs * speed).toLong()
                        .coerceAtMost((cap - anchor.posMs).coerceAtLeast(0L))
                    val current = displayPos.longValue
                    val error = projected - current
                    val step = (frameMs * speed + error * .12).coerceIn(0.0, frameMs * speed * 2.5)
                    val roundedStep = step.roundToLong().coerceAtLeast(if (error > 0) 1L else 0L)
                    displayPos.longValue = minOf(cap, current + roundedStep)
                }
            }
        }
    }

    return displayPos
}

@Stable
internal class PlaybackSeekState {
    // Keep each command distinct, including two consecutive seeks to the same time.
    internal class Request(val position: Long)

    var request by mutableStateOf<Request?>(null)
        private set
    var preview by mutableStateOf<Long?>(null)
    val overridePosition: Long? get() = preview ?: request?.position

    fun commit(position: Long, duration: Long, onSeek: (Long) -> Unit) {
        if (duration <= 0L) return
        val target = position.coerceIn(0L, duration)
        request = Request(target)
        preview = null
        onSeek(target)
    }

    fun acknowledge(completed: Request) {
        if (request === completed) request = null
    }
}

@Composable
internal fun ObservePlaybackSeek(seek: PlaybackSeekState, actualPosition: () -> Long) {
    val latestPosition by rememberUpdatedState(actualPosition)
    val request = seek.request
    LaunchedEffect(seek, request) {
        if (request == null) return@LaunchedEffect
        withTimeoutOrNull(1_500) {
            snapshotFlow { latestPosition() }.first { abs(it - request.position) <= 350L }
        }
        seek.acknowledge(request)
    }
}

@Composable
internal fun PlaybackSeekBar(
    duration: Long,
    position: State<Long>,
    seek: PlaybackSeekState,
    onSeek: (Long) -> Unit,
    fillColor: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = .25f),
    timeColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    style: PlayerSeekBarStyle = PlayerSeekBarStyle.CLASSIC,
    playing: Boolean = false,
    renderer: PlayerSeekBarRenderer = LocalPlayerSeekBarRenderer.current,
    fillColorState: State<Color>? = null,
    trackColorState: State<Color>? = null,
    timeColorState: State<Color>? = null,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptic = LocalHapticFeedback.current
    val seekEnabled = duration > 0L
    val latestSeek by rememberUpdatedState(onSeek)
    val scrubbing by remember(seek) { derivedStateOf { seek.preview != null } }
    val shownSecondState = remember(position, seek, duration) {
        derivedStateOf {
            val limit = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
            (seek.overridePosition ?: position.value).coerceIn(0L, limit) / 1000
        }
    }
    // Read strictly inside the Canvas draw phase so 60/120 FPS playback never recomposes this composable.
    val progressProvider = remember(position, seek, duration, seekEnabled) {
        {
            if (!seekEnabled) 0f
            else ((seek.overridePosition ?: position.value).toDouble() / duration).coerceIn(0.0, 1.0).toFloat()
        }
    }
    val gesture = if (!seekEnabled) Modifier else Modifier
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val step = when (event.key) {
                Key.DirectionLeft -> if (rtl) 5_000L else -5_000L
                Key.DirectionRight -> if (rtl) -5_000L else 5_000L
                else -> return@onKeyEvent false
            }
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            seek.commit((seek.overridePosition ?: position.value) + step, duration, latestSeek)
            true
        }
        .focusable()
        .pointerInput(seek, duration, rtl, haptic) {
            fun timeAt(x: Float): Long {
                val fraction = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                return (duration * (if (rtl) 1.0 - fraction else fraction.toDouble())).roundToLong()
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                seek.preview = timeAt(down.position.x)
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        val time = timeAt(change.position.x)
                        change.consume()
                        if (!change.pressed) {
                            seek.commit(time, duration, latestSeek)
                            break
                        }
                        seek.preview = time
                    }
                } finally {
                    seek.preview = null
                }
            }
        }
    val trackModifier = Modifier.fillMaxWidth().height(48.dp).testTag("playback-seek").semantics {
        contentDescription = "Позиция воспроизведения"
        if (seekEnabled) {
            val shown = (shownSecondState.value * 1000L).coerceAtMost(duration)
            progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..duration.toFloat())
            stateDescription = "${clock(shown)} из ${clock(duration)}"
            setProgress { value ->
                if (!value.isFinite()) return@setProgress false
                seek.commit(value.toLong(), duration, latestSeek)
                true
            }
        } else {
            disabled()
            stateDescription = "Длительность неизвестна"
        }
    }.then(gesture)
    val frost = LocalPlayerFrost.current
    val fallbackBgLuminance = MaterialTheme.colorScheme.background.luminance()
    Column(Modifier.fillMaxWidth()) {
        SeekBarTrackSurface(
            renderer = renderer,
            frost = frost,
            fallbackBgLuminance = fallbackBgLuminance,
            style = style,
            progress = progressProvider,
            scrubbing = scrubbing,
            playing = playing,
            enabled = seekEnabled,
            rtl = rtl,
            fillColor = fillColor,
            trackColor = trackColor,
            fillColorState = fillColorState,
            trackColorState = trackColorState,
            modifier = trackModifier,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val timeStyle = sonethReadout(MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
            SeekBarCurrentTimeLabel(shownSecondState, timeColor, timeColorState, timeStyle)
            SeekBarTimeLabel(if (seekEnabled) clock(duration) else "—:—", timeColor, timeColorState, timeStyle)
        }
    }
}

@Composable
private fun SeekBarTrackSurface(
    renderer: PlayerSeekBarRenderer,
    frost: PlayerFrostColors?,
    fallbackBgLuminance: Float,
    style: PlayerSeekBarStyle,
    progress: () -> Float,
    scrubbing: Boolean,
    playing: Boolean,
    enabled: Boolean,
    rtl: Boolean,
    fillColor: Color,
    trackColor: Color,
    fillColorState: State<Color>?,
    trackColorState: State<Color>?,
    modifier: Modifier,
) {
    val resolvedFill = fillColorState?.value ?: fillColor
    val resolvedTrack = trackColorState?.value ?: trackColor
    val darkBackdrop = if (frost != null) frost.inkState.value.luminance() > 0.5f else fallbackBgLuminance < 0.5f
    val thumbColor = if (darkBackdrop) Color(0xFFFFFDF7) else resolvedFill
    renderer.Render(
        spec = PlayerSeekBarVisualSpec(
            style = style,
            progress = progress,
            scrubbing = scrubbing,
            playing = playing,
            enabled = enabled,
            rtl = rtl,
            fillColor = resolvedFill,
            trackColor = resolvedTrack,
            thumbColor = thumbColor,
        ),
        modifier = modifier,
    )
}

@Composable
private fun SeekBarCurrentTimeLabel(
    shownSecond: State<Long>,
    fallbackColor: Color,
    colorState: State<Color>?,
    style: TextStyle,
) {
    SeekBarTimeLabel(clock(shownSecond.value * 1000L), fallbackColor, colorState, style)
}

@Composable
private fun SeekBarTimeLabel(
    text: String,
    fallbackColor: Color,
    colorState: State<Color>?,
    style: TextStyle,
) {
    Text(text, color = colorState?.value ?: fallbackColor, style = style, maxLines = 1)
}
