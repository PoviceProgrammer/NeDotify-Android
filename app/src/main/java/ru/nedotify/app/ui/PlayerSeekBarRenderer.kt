package ru.nedotify.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import ru.nedotify.app.data.PlayerSeekBarStyle
import ru.nedotify.app.ui.style.BrandedMotion

private const val TWO_PI = (2.0 * PI).toFloat()
private const val SEEKBAR_CYCLE_MILLIS = 12_000

/**
 * Snapshot of visual inputs passed to [PlayerSeekBarRenderer].
 * [progress] is supplied as a lambda so the Canvas reads it strictly in the draw phase
 * (avoiding per-frame recompositions at 60/120 FPS).
 */
@Immutable
internal data class PlayerSeekBarVisualSpec(
    val style: PlayerSeekBarStyle,
    val progress: () -> Float,
    val scrubbing: Boolean,
    val playing: Boolean,
    val enabled: Boolean,
    val rtl: Boolean,
    val fillColor: Color,
    val trackColor: Color,
    val thumbColor: Color,
)

/**
 * Isolated rendering contract for the player seek bar.
 */
internal fun interface PlayerSeekBarRenderer {
    @Composable
    fun Render(spec: PlayerSeekBarVisualSpec, modifier: Modifier)
}

internal val LocalPlayerSeekBarRenderer = staticCompositionLocalOf<PlayerSeekBarRenderer> {
    DefaultPlayerSeekBarRenderer
}

/**
 * Reusable pre-allocated path scratchpad to eliminate per-frame allocations inside Canvas draw loops.
 */
internal class SeekBarPathPool {
    val primary: Path = Path()
    val secondary: Path = Path()
    val tertiary: Path = Path()

    private val shimmerBrushes = arrayOfNulls<Brush>(3)
    private val shimmerColors = Array(3) { Color.Unspecified }
    private val shimmerTopAlphas = FloatArray(3) { Float.NaN }
    private val shimmerTopYs = FloatArray(3) { Float.NaN }
    private val shimmerBaselineYs = FloatArray(3) { Float.NaN }

    fun shimmerBrush(
        slot: Int,
        fillColor: Color,
        topAlpha: Float,
        topY: Float,
        baselineY: Float,
    ): Brush {
        val cached = shimmerBrushes[slot]
        if (
            cached != null &&
            shimmerColors[slot] == fillColor &&
            shimmerTopAlphas[slot] == topAlpha &&
            shimmerTopYs[slot] == topY &&
            shimmerBaselineYs[slot] == baselineY
        ) {
            return cached
        }
        return Brush.verticalGradient(
            colors = listOf(
                fillColor.copy(alpha = topAlpha),
                fillColor.copy(alpha = topAlpha * 0.18f),
            ),
            startY = topY,
            endY = baselineY,
        ).also {
            shimmerBrushes[slot] = it
            shimmerColors[slot] = fillColor
            shimmerTopAlphas[slot] = topAlpha
            shimmerTopYs[slot] = topY
            shimmerBaselineYs[slot] = baselineY
        }
    }
}

/**
 * Observes whether the hosting Lifecycle is at least [Lifecycle.State.STARTED]
 * so infinite visual animations pause automatically when the app is backgrounded or screen is off.
 */
@Composable
internal fun rememberLifecycleStarted(): Boolean {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return lifecycleState.isAtLeast(Lifecycle.State.STARTED)
}

/**
 * Shared seamless normalized animation clock in [0f, 1f) over [SEEKBAR_CYCLE_MILLIS].
 * All wave/shimmer/equalizer harmonics use integer multiples of 2*PI so loop wraps are completely seamless.
 * Returns a static 0f state when inactive, backgrounded, or when reduced motion / power save is enabled.
 */
@Composable
internal fun rememberSeekBarAnimationClock(
    active: Boolean,
    label: String = "seekbar-clock",
): State<Float> {
    val reduced = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val started = rememberLifecycleStarted()
    val visible = LocalChromeContentVisible.current
    if (!active || !started || !visible || reduced || powerSave) {
        return remember { mutableFloatStateOf(0f) }
    }
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SEEKBAR_CYCLE_MILLIS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "$label-cycle",
    )
}

internal fun PlayerSeekBarStyle.usesContinuousPlaybackMotion(): Boolean = when (this) {
    PlayerSeekBarStyle.CLASSIC,
    PlayerSeekBarStyle.THIN,
    PlayerSeekBarStyle.SMOOTH -> false
    PlayerSeekBarStyle.WAVY,
    PlayerSeekBarStyle.SHIMMER,
    PlayerSeekBarStyle.WAVEFORM,
    PlayerSeekBarStyle.LIVE_WAVE -> true
}

/**
 * Stage 2 hardware-accelerated, zero-recomposition animated Canvas implementation
 * for all 7 seek bar styles.
 */
internal object DefaultPlayerSeekBarRenderer : PlayerSeekBarRenderer {
    @Composable
    override fun Render(spec: PlayerSeekBarVisualSpec, modifier: Modifier) {
        val reduced = LocalReduceMotion.current
        val paths = remember { SeekBarPathPool() }

        // Elastic spring response when the user grabs & scrubs the seek bar.
        val scrubSpring = remember(reduced) {
            if (reduced) snap<Float>() else BrandedMotion.damped()
        }
        val scrubFactor = animateFloatAsState(
            targetValue = if (spec.scrubbing) 1f else 0f,
            animationSpec = scrubSpring,
            label = "seekbar-scrub-spring",
        )

        // Smooth Play <-> Pause energy transition (e.g. WAVY flattens cleanly on pause).
        val playEnergy = animateFloatAsState(
            targetValue = if (spec.playing) 1f else 0f,
            animationSpec = BrandedMotion.palette(reduced),
            label = "seekbar-play-energy",
        )

        val needsClock by remember(spec.style, spec.playing) {
            derivedStateOf {
                spec.style.usesContinuousPlaybackMotion() && (spec.playing || playEnergy.value > 0.005f)
            }
        }
        val cycle = rememberSeekBarAnimationClock(active = needsClock, label = "player-seekbar-clock")

        Canvas(modifier) {
            drawPlayerSeekBar(
                spec = spec,
                progress = spec.progress(),
                scrubFactor = scrubFactor.value,
                playEnergy = playEnergy.value,
                cycle = cycle.value,
                paths = paths,
                compactPreview = false,
            )
        }
    }
}

/**
 * Deterministic preview motion profile derived purely from [cycle] in [0f, 1f),
 * so every Bottom Sheet card and settings chip displays a live, seamless looped mini-animation.
 */
internal data class SeekBarPreviewMotion(
    val progress: Float,
    val scrubFactor: Float,
    val playEnergy: Float,
)

internal fun previewMotionForStyle(
    style: PlayerSeekBarStyle,
    cycle: Float,
    animated: Boolean,
): SeekBarPreviewMotion {
    if (!animated) {
        return SeekBarPreviewMotion(progress = 0.46f, scrubFactor = 0f, playEnergy = 1f)
    }
    val glide = 0.48f + 0.12f * sin(cycle * 3f * TWO_PI)
    return when (style) {
        PlayerSeekBarStyle.CLASSIC -> {
            val pulse = ((sin(cycle * 6f * TWO_PI - PI.toFloat() / 2f) + 1f) * 0.5f)
            SeekBarPreviewMotion(
                progress = glide,
                scrubFactor = pulse * pulse * 0.72f,
                playEnergy = 1f,
            )
        }
        PlayerSeekBarStyle.THIN -> {
            val bounce = ((sin(cycle * 6f * TWO_PI) + 1f) * 0.5f)
            SeekBarPreviewMotion(
                progress = glide,
                scrubFactor = bounce * bounce * 0.85f,
                playEnergy = 1f,
            )
        }
        PlayerSeekBarStyle.SMOOTH -> {
            val breath = ((sin(cycle * 6f * TWO_PI + 0.7f) + 1f) * 0.5f)
            SeekBarPreviewMotion(
                progress = glide,
                scrubFactor = breath * 0.65f,
                playEnergy = 1f,
            )
        }
        PlayerSeekBarStyle.WAVY -> SeekBarPreviewMotion(
            progress = 0.48f + 0.05f * sin(cycle * 2f * TWO_PI),
            scrubFactor = 0f,
            playEnergy = 1f,
        )
        PlayerSeekBarStyle.SHIMMER -> SeekBarPreviewMotion(
            progress = 0.47f + 0.06f * sin(cycle * 2f * TWO_PI),
            scrubFactor = 0.15f * ((sin(cycle * 4f * TWO_PI) + 1f) * 0.5f),
            playEnergy = 1f,
        )
        PlayerSeekBarStyle.WAVEFORM -> SeekBarPreviewMotion(
            progress = 0.48f + 0.14f * sin(cycle * 2f * TWO_PI),
            scrubFactor = 0f,
            playEnergy = 1f,
        )
        PlayerSeekBarStyle.LIVE_WAVE -> SeekBarPreviewMotion(
            progress = 0.48f + 0.05f * sin(cycle * 2f * TWO_PI),
            scrubFactor = 0f,
            playEnergy = 1f,
        )
    }
}

private val waveformProfile = floatArrayOf(
    0.42f, 0.72f, 0.50f, 0.90f, 0.62f, 0.80f, 0.96f, 0.56f, 0.76f, 0.88f,
    0.46f, 0.94f, 0.68f, 0.84f, 0.54f, 0.92f, 0.72f, 0.60f, 0.86f, 0.50f,
    0.78f, 0.95f, 0.64f, 0.82f, 0.44f, 0.74f, 0.88f, 0.58f, 0.80f, 0.66f,
    0.92f, 0.52f, 0.74f, 0.86f, 0.60f, 0.48f, 0.70f, 0.42f,
)

/**
 * Pure draw-phase renderer for all 7 seek bar styles.
 * Used identically by the full-screen player, Bottom Sheet preview cards, and settings row chip.
 */
internal fun DrawScope.drawPlayerSeekBar(
    spec: PlayerSeekBarVisualSpec,
    progress: Float = spec.progress(),
    scrubFactor: Float = if (spec.scrubbing) 1f else 0f,
    playEnergy: Float = if (spec.playing) 1f else 0f,
    cycle: Float = 0f,
    paths: SeekBarPathPool = SeekBarPathPool(),
    compactPreview: Boolean = false,
) {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return

    val fraction = progress.coerceIn(0f, 1f)
    val scrub = scrubFactor.coerceIn(-0.15f, 1.35f)
    val energy = playEnergy.coerceIn(0f, 1f)
    val centerY = height / 2f
    val splitX = if (spec.rtl) width * (1f - fraction) else width * fraction
    val scale = if (compactPreview) 0.70f else 1f

    when (spec.style) {
        PlayerSeekBarStyle.CLASSIC -> drawClassicSeekBar(
            spec, width, height, centerY, fraction, scrub, scale,
        )

        PlayerSeekBarStyle.THIN -> drawThinSeekBar(
            spec, width, height, centerY, fraction, splitX, scrub, scale,
        )

        PlayerSeekBarStyle.SMOOTH -> drawSmoothSeekBar(
            spec, width, height, centerY, splitX, scrub, scale,
        )

        PlayerSeekBarStyle.WAVY -> drawWavySeekBar(
            spec, width, height, centerY, splitX, scrub, energy, cycle, scale, paths,
        )

        PlayerSeekBarStyle.SHIMMER -> drawShimmerSeekBar(
            spec, width, height, centerY, fraction, splitX, scrub, energy, cycle, scale, paths,
        )

        PlayerSeekBarStyle.WAVEFORM -> drawWaveformSeekBar(
            spec, width, height, centerY, splitX, scrub, energy, cycle, scale,
        )

        PlayerSeekBarStyle.LIVE_WAVE -> drawLiveWaveSeekBar(
            spec, width, height, centerY, splitX, scrub, energy, cycle, scale, paths,
        )
    }
}

private fun DrawScope.drawClassicSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    fraction: Float,
    scrub: Float,
    scale: Float,
) {
    val barH = ((5f + 5.5f * scrub) * scale).dp.toPx().coerceIn(1.5f, height * 0.85f)
    val top = centerY - barH / 2f
    val radius = barH / 2f
    drawRoundRect(spec.trackColor, Offset(0f, top), Size(width, barH), CornerRadius(radius))
    val filled = width * fraction
    if (filled > 0f) {
        val left = if (spec.rtl) width - filled else 0f
        drawRoundRect(
            spec.fillColor,
            Offset(left, top),
            Size(filled, barH),
            CornerRadius(minOf(radius, filled / 2f)),
        )
    }
}

private fun DrawScope.drawThinSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    fraction: Float,
    splitX: Float,
    scrub: Float,
    scale: Float,
) {
    val barH = ((2.3f + 1.4f * scrub.coerceAtLeast(0f)) * scale).dp.toPx().coerceIn(1.2f, height * 0.45f)
    val thumbR = ((5.6f + 4.0f * scrub) * scale).dp.toPx().coerceIn(2f, height * 0.45f)
    val top = centerY - barH / 2f
    val radius = barH / 2f

    drawRoundRect(spec.trackColor, Offset(0f, top), Size(width, barH), CornerRadius(radius))
    val filled = width * fraction
    if (filled > 0f) {
        val left = if (spec.rtl) width - filled else 0f
        drawRoundRect(
            spec.fillColor,
            Offset(left, top),
            Size(filled, barH),
            CornerRadius(minOf(radius, filled / 2f)),
        )
    }

    val thumbX = splitX.coerceIn(thumbR, (width - thumbR).coerceAtLeast(thumbR))
    val haloAlpha = (0.14f + 0.16f * scrub.coerceAtLeast(0f)).coerceIn(0f, 0.35f)
    val haloRadius = (thumbR + (1.2f + 2.6f * scrub.coerceAtLeast(0f)) * scale.dp.toPx()).coerceAtMost(height * 0.49f)
    drawCircle(spec.fillColor.copy(alpha = haloAlpha), radius = haloRadius, center = Offset(thumbX, centerY))
    drawCircle(spec.thumbColor, radius = thumbR, center = Offset(thumbX, centerY))
}

private fun DrawScope.drawSmoothSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    splitX: Float,
    scrub: Float,
    scale: Float,
) {
    val positiveScrub = scrub.coerceAtLeast(0f)
    val barH = ((4.2f + 1.8f * positiveScrub) * scale).dp.toPx().coerceAtMost(height * 0.5f)
    val pillW = ((3.6f + 1.4f * positiveScrub) * scale).dp.toPx()
    val pillH = ((17f + 7f * scrub) * scale).dp.toPx().coerceIn(barH + 4f, height * 0.90f)
    val gap = ((5.2f + 1.8f * positiveScrub) * scale).dp.toPx()
    val thumbX = splitX.coerceIn(pillW / 2f, (width - pillW / 2f).coerceAtLeast(pillW / 2f))
    val top = centerY - barH / 2f
    val radius = barH / 2f

    val leftEnd = (thumbX - pillW / 2f - gap).coerceAtLeast(0f)
    val rightStart = (thumbX + pillW / 2f + gap).coerceAtMost(width)
    val leftColor = if (spec.rtl) spec.trackColor else spec.fillColor
    val rightColor = if (spec.rtl) spec.fillColor else spec.trackColor

    if (leftEnd > 0f) {
        drawRoundRect(leftColor, Offset(0f, top), Size(leftEnd, barH), CornerRadius(minOf(radius, leftEnd / 2f)))
    }
    if (width - rightStart > 0f) {
        val rem = width - rightStart
        drawRoundRect(rightColor, Offset(rightStart, top), Size(rem, barH), CornerRadius(minOf(radius, rem / 2f)))
    }

    if (positiveScrub > 0.02f) {
        val glowW = pillW + 4.dp.toPx() * scale * positiveScrub
        val glowH = (pillH + 4.dp.toPx() * scale * positiveScrub).coerceAtMost(height)
        drawRoundRect(
            spec.fillColor.copy(alpha = 0.18f * positiveScrub),
            Offset(thumbX - glowW / 2f, centerY - glowH / 2f),
            Size(glowW, glowH),
            CornerRadius(glowW / 2f),
        )
    }
    drawRoundRect(
        spec.thumbColor,
        Offset(thumbX - pillW / 2f, centerY - pillH / 2f),
        Size(pillW, pillH),
        CornerRadius(pillW / 2f),
    )
}

private fun DrawScope.drawWavySeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    splitX: Float,
    scrub: Float,
    energy: Float,
    cycle: Float,
    scale: Float,
    paths: SeekBarPathPool,
) {
    val positiveScrub = scrub.coerceAtLeast(0f)
    val strokeW = ((3.4f + 1.3f * positiveScrub) * scale).dp.toPx()
    val maxAmp = ((4.2f + 1.2f * positiveScrub) * scale).dp.toPx().coerceAtMost(height * 0.34f)
    // Material 3 Expressive: wave smoothly flattens into a straight line on pause.
    val activeAmp = maxAmp * energy
    val wavelength = (24f * scale).dp.toPx().coerceAtLeast(8f)
    val phaseRad = cycle * 10f * TWO_PI

    val activeStart = if (spec.rtl) splitX else 0f
    val activeEnd = if (spec.rtl) width else splitX
    val inactiveStart = if (spec.rtl) 0f else splitX
    val inactiveEnd = if (spec.rtl) splitX else width

    if (inactiveEnd - inactiveStart > 0.5f) {
        drawLine(
            color = spec.trackColor,
            start = Offset(inactiveStart, centerY),
            end = Offset(inactiveEnd, centerY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
    }

    val span = activeEnd - activeStart
    if (span <= 0.5f) return

    if (activeAmp < 0.2f) {
        drawLine(
            color = spec.fillColor,
            start = Offset(activeStart, centerY),
            end = Offset(activeEnd, centerY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
        return
    }

    val taperSpan = (10f * scale).dp.toPx().coerceAtMost(span * 0.45f)
    val steps = (span / 2.2f).toInt().coerceIn(10, 180)
    val path = paths.primary
    path.rewind()
    val dir = if (spec.rtl) 1f else -1f

    for (i in 0..steps) {
        val t = i.toFloat() / steps
        val x = activeStart + span * t
        val distToEdge = if (spec.rtl) x - activeStart else activeEnd - x
        val edgeTaper = if (taperSpan > 0f) (distToEdge / taperSpan).coerceIn(0f, 1f) else 1f
        val smoothTaper = edgeTaper * edgeTaper * (3f - 2f * edgeTaper)
        val y = centerY + sin((x / wavelength) * TWO_PI + dir * phaseRad) * activeAmp * smoothTaper
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }

    drawPath(
        path = path,
        color = spec.fillColor,
        style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

private fun DrawScope.drawShimmerSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    fraction: Float,
    splitX: Float,
    scrub: Float,
    energy: Float,
    cycle: Float,
    scale: Float,
    paths: SeekBarPathPool,
) {
    val positiveScrub = scrub.coerceAtLeast(0f)
    val barH = ((3.2f + 1.3f * positiveScrub) * scale).dp.toPx()
    val top = centerY - barH / 2f
    val radius = barH / 2f
    val thumbR = ((5.4f + 3.0f * scrub) * scale).dp.toPx().coerceIn(2f, height * 0.42f)
    val auraBreath = 0.86f + 0.14f * sin(cycle * 4f * TWO_PI)
    val energyScale = (0.30f + 0.70f * energy) * auraBreath
    val maxAuraH = ((13f + 3.5f * positiveScrub) * scale).dp.toPx().coerceAtMost(height * 0.46f) * energyScale

    drawRoundRect(spec.trackColor, Offset(0f, top), Size(width, barH), CornerRadius(radius))

    val filled = width * fraction
    val activeStart = if (spec.rtl) width - filled else 0f
    val activeEnd = if (spec.rtl) width else filled

    if (filled > 2f) {
        drawAnimatedShimmerAura(
            startX = activeStart,
            endX = activeEnd,
            baselineY = centerY,
            maxHeight = maxAuraH,
            cycle = cycle,
            energy = energy,
            fillColor = spec.fillColor,
            paths = paths,
        )
        drawRoundRect(
            spec.fillColor,
            Offset(activeStart, top),
            Size(filled, barH),
            CornerRadius(minOf(radius, filled / 2f)),
        )
    }

    val thumbX = splitX.coerceIn(thumbR, (width - thumbR).coerceAtLeast(thumbR))
    val glowR = (thumbR * (1.35f + 0.25f * energy * auraBreath + 0.25f * positiveScrub)).coerceAtMost(height * 0.49f)
    drawCircle(spec.fillColor.copy(alpha = 0.22f + 0.10f * energy), radius = glowR, center = Offset(thumbX, centerY))
    drawCircle(spec.fillColor, radius = thumbR, center = Offset(thumbX, centerY))
}

private fun DrawScope.drawAnimatedShimmerAura(
    startX: Float,
    endX: Float,
    baselineY: Float,
    maxHeight: Float,
    cycle: Float,
    energy: Float,
    fillColor: Color,
    paths: SeekBarPathPool,
) {
    val span = endX - startX
    if (span <= 4f || maxHeight <= 0.5f) return
    val steps = 36

    fun fillLayer(
        slot: Int,
        path: Path,
        freq1: Float,
        phase1: Float,
        freq2: Float,
        phase2: Float,
        heightScale: Float,
        topAlpha: Float,
    ) {
        val layerH = maxHeight * heightScale
        if (layerH <= 0.001f) return
        path.rewind()
        path.moveTo(startX, 1f)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = startX + span * t
            val envelope = sin(t * PI.toFloat()).coerceIn(0f, 1f)
            val lobe = (0.54f + 0.46f * sin(t * freq1 * PI.toFloat() - phase1)) *
                (0.64f + 0.36f * sin(t * freq2 * PI.toFloat() + phase2))
            path.lineTo(x, 1f - envelope * lobe.coerceAtLeast(0f))
        }
        path.lineTo(endX, 1f)
        path.close()
        val topY = baselineY - layerH
        val brush = paths.shimmerBrush(slot, fillColor, topAlpha, topY = 0f, baselineY = 1f)
        withTransform({
            translate(left = 0f, top = topY)
            scale(scaleX = 1f, scaleY = layerH, pivot = Offset.Zero)
        }) {
            drawPath(path = path, brush = brush)
        }
    }

    val p1 = cycle * 6f * TWO_PI
    val p2 = cycle * 9f * TWO_PI
    val p3 = cycle * 4f * TWO_PI
    val alphaBoost = 0.72f + 0.28f * energy

    fillLayer(0, paths.primary, 2.2f, p1, 1.3f, p3 * 0.5f + 0.8f, 1.0f, 0.24f * alphaBoost)
    fillLayer(1, paths.secondary, 3.0f, p2 + 1.2f, 1.8f, -p1 * 0.5f + 0.4f, 0.78f, 0.28f * alphaBoost)
    fillLayer(2, paths.tertiary, 3.8f, -p3 + 2.1f, 2.2f, p2 * 0.5f, 0.52f, 0.22f * alphaBoost)
}

private fun DrawScope.drawWaveformSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    splitX: Float,
    scrub: Float,
    energy: Float,
    cycle: Float,
    scale: Float,
) {
    val positiveScrub = scrub.coerceAtLeast(0f)
    val barW = (3.1f * scale).dp.toPx().coerceAtLeast(1.5f)
    val step = (6.2f * scale).dp.toPx().coerceAtLeast(barW + 1.5f)
    val count = (width / step).toInt().coerceAtLeast(6)
    val totalUsed = (count - 1) * step + barW
    val startOffset = ((width - totalUsed) / 2f).coerceAtLeast(0f)
    val maxBarH = ((19f + 4.5f * positiveScrub) * scale).dp.toPx().coerceAtMost(height * 0.88f)
    val minBarH = (4f * scale).dp.toPx()

    val eqPhase1 = cycle * 12f * TWO_PI
    val eqPhase2 = cycle * 7f * TWO_PI
    val spotlightWidth = (width * 0.13f).coerceAtLeast(18f)

    for (i in 0 until count) {
        val x = startOffset + i * step
        val centerX = x + barW / 2f
        val normalized = i.toFloat() / (count - 1).coerceAtLeast(1)
        val sampleIdx = (normalized * (waveformProfile.size - 1)).toInt().coerceIn(0, waveformProfile.lastIndex)
        val edgeEnvelope = sin(normalized * PI.toFloat()).coerceIn(0.36f, 1f)

        // Smooth fractional fill across the boundary bar right at splitX.
        val fillFactor = if (!spec.rtl) {
            ((splitX - x) / barW).coerceIn(0f, 1f)
        } else {
            ((x + barW - splitX) / barW).coerceIn(0f, 1f)
        }
        val barColor = when {
            fillFactor >= 1f -> spec.fillColor
            fillFactor <= 0f -> spec.trackColor
            else -> lerp(spec.trackColor, spec.fillColor, fillFactor)
        }

        // Subtle live equalizer pulsation on played bars while playing.
        val eqPulse = if (energy > 0.005f && fillFactor > 0f) {
            val wave = sin(i * 0.82f + eqPhase1) * 0.6f + cos(i * 0.47f - eqPhase2) * 0.4f
            1f + energy * fillFactor * 0.24f * wave
        } else 1f

        // Smooth Gaussian spotlight lift near the user's finger while scrubbing.
        val scrubLift = if (positiveScrub > 0.01f) {
            val d = abs(centerX - splitX) / spotlightWidth
            1f + exp(-d * d * 2.2f) * 0.28f * positiveScrub
        } else 1f

        val barH = (minBarH + (maxBarH - minBarH) * waveformProfile[sampleIdx] * edgeEnvelope * eqPulse * scrubLift)
            .coerceIn(minBarH, height * 0.92f)

        drawRoundRect(
            color = barColor,
            topLeft = Offset(x, centerY - barH / 2f),
            size = Size(barW, barH),
            cornerRadius = CornerRadius(barW / 2f),
        )
    }
}

private fun DrawScope.drawLiveWaveSeekBar(
    spec: PlayerSeekBarVisualSpec,
    width: Float,
    height: Float,
    centerY: Float,
    splitX: Float,
    scrub: Float,
    energy: Float,
    cycle: Float,
    scale: Float,
    paths: SeekBarPathPool,
) {
    val positiveScrub = scrub.coerceAtLeast(0f)
    val strokeW = ((3.2f + 1.2f * positiveScrub) * scale).dp.toPx()
    val baseAmp = ((4.0f + 1.5f * positiveScrub) * scale).dp.toPx().coerceAtMost(height * 0.34f)
    val energyAmp = baseAmp * (0.16f + 0.84f * energy)
    val wavelength = (24f * scale).dp.toPx().coerceAtLeast(8f)

    val phase1 = cycle * 9f * TWO_PI
    val phase2 = cycle * 14f * TWO_PI
    val ampEnvPhase = cycle * 5f * TWO_PI
    val dividerBreath = sin(cycle * 8f * TWO_PI) * 2.4f * energy

    val pillW = ((3.2f + 1.2f * positiveScrub) * scale).dp.toPx()
    val pillH = ((16f + dividerBreath + 7f * scrub) * scale).dp.toPx().coerceIn(8f, height * 0.90f)
    val gap = ((5.5f + 1.5f * positiveScrub) * scale).dp.toPx()
    val thumbX = splitX.coerceIn(pillW / 2f, (width - pillW / 2f).coerceAtLeast(pillW / 2f))

    val waveStart: Float
    val waveEnd: Float
    val lineStart: Float
    val lineEnd: Float
    if (!spec.rtl) {
        waveStart = 0f
        waveEnd = (thumbX - pillW / 2f - gap).coerceAtLeast(0f)
        lineStart = (thumbX + pillW / 2f + gap).coerceAtMost(width)
        lineEnd = width
    } else {
        lineStart = 0f
        lineEnd = (thumbX - pillW / 2f - gap).coerceAtLeast(0f)
        waveStart = (thumbX + pillW / 2f + gap).coerceAtMost(width)
        waveEnd = width
    }

    if (lineEnd - lineStart > 0.5f) {
        drawLine(
            color = spec.trackColor,
            start = Offset(lineStart, centerY),
            end = Offset(lineEnd, centerY),
            strokeWidth = strokeW,
            cap = StrokeCap.Round,
        )
    }

    val span = waveEnd - waveStart
    if (span > 1f) {
        val steps = (span / 2.2f).toInt().coerceIn(10, 180)
        val path = paths.primary
        path.rewind()
        val dir = if (spec.rtl) 1f else -1f
        val taperSpan = (8f * scale).dp.toPx().coerceAtMost(span * 0.4f)

        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = waveStart + span * t
            val distToDivider = if (spec.rtl) x - waveStart else waveEnd - x
            val edgeTaper = if (taperSpan > 0f) (distToDivider / taperSpan).coerceIn(0f, 1f) else 1f
            // Organic spatially and temporally varying amplitude envelope.
            val organicEnvelope = 0.58f + 0.42f * sin(t * 2.5f * PI.toFloat() + dir * ampEnvPhase)
            val carrier = sin((x / wavelength) * TWO_PI + dir * phase1) +
                0.32f * sin((x / (wavelength * 0.62f)) * TWO_PI + dir * phase2)
            val y = centerY + (carrier / 1.32f) * energyAmp * organicEnvelope * edgeTaper
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = spec.fillColor,
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }

    // Animated vertical divider bar between active fluid wave and calm remaining line.
    if (positiveScrub > 0.02f) {
        val glowW = pillW + 4.dp.toPx() * scale * positiveScrub
        val glowH = (pillH + 4.dp.toPx() * scale * positiveScrub).coerceAtMost(height)
        drawRoundRect(
            color = spec.fillColor.copy(alpha = 0.20f * positiveScrub),
            topLeft = Offset(thumbX - glowW / 2f, centerY - glowH / 2f),
            size = Size(glowW, glowH),
            cornerRadius = CornerRadius(glowW / 2f),
        )
    }
    drawRoundRect(
        color = spec.fillColor,
        topLeft = Offset(thumbX - pillW / 2f, centerY - pillH / 2f),
        size = Size(pillW, pillH),
        cornerRadius = CornerRadius(pillW / 2f),
    )
}
