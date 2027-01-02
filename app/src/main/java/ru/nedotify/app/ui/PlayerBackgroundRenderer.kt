package ru.nedotify.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import ru.nedotify.app.data.PlayerBackgroundStyle
import ru.nedotify.app.ui.style.BrandedMotion

private const val MESH_CYCLE_MILLIS = 22_000
private const val MESH_TWO_PI = (2.0 * PI).toFloat()

/**
 * Snapshot of inputs passed to [PlayerBackgroundRenderer].
 */
@Immutable
internal data class PlayerBackgroundInput(
    val style: PlayerBackgroundStyle,
    val atmosphere: CoverAtmosphere?,
    val dark: Boolean,
    val reducedMotion: Boolean,
    val powerSave: Boolean,
    val glassEnabled: Boolean,
    val extraBlurPx: Int,
    val playing: Boolean = false,
)

/**
 * Isolated rendering contract for the full-screen player dynamic background.
 */
internal interface PlayerBackgroundRenderer {
    @Composable
    fun resolveColors(input: PlayerBackgroundInput): PlayerFrostColors

    @Composable
    fun Render(
        input: PlayerBackgroundInput,
        backdropModifier: Modifier,
        content: @Composable () -> Unit,
    )
}

internal val LocalPlayerBackgroundRenderer = staticCompositionLocalOf<PlayerBackgroundRenderer> {
    DefaultPlayerBackgroundRenderer
}

/**
 * Whether the chosen background mode uses a darkened canvas requiring light system bar icons
 * even when the app theme itself is Light.
 */
internal fun PlayerBackgroundStyle.usesDarkBackdrop(darkTheme: Boolean): Boolean =
    darkTheme || this == PlayerBackgroundStyle.COVER

@Composable
private fun rememberMeshDriftClock(active: Boolean): State<Float> {
    val started = rememberLifecycleStarted()
    val visible = LocalChromeContentVisible.current
    if (!active || !started || !visible) return remember { mutableFloatStateOf(0f) }
    val transition = rememberInfiniteTransition(label = "player-mesh-drift")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = MESH_CYCLE_MILLIS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "player-mesh-cycle",
    )
}

/**
 * Stage 3 dynamic background renderer:
 * - Smooth color interpolation across track changes
 * - Flicker-free Crossfade across all 5 background modes (NONE, TINT, BLENDED, COVER, COLOR)
 * - Slow, breathing multi-color fluid mesh gradient for BLENDED during playback
 * - Smooth adaptive foreground ink/muted/active contrast interpolation
 */
private data class FrostColorTargets(
    val ink: Color,
    val muted: Color,
    val active: Color,
    val lightweight: Boolean,
)

internal object DefaultPlayerBackgroundRenderer : PlayerBackgroundRenderer {
    @Composable
    override fun resolveColors(input: PlayerBackgroundInput): PlayerFrostColors {
        val scheme = MaterialTheme.colorScheme
        val lightweight = input.powerSave || !input.glassEnabled
        val palette = input.atmosphere?.playerPalette
        val neutral = if (input.dark) Color(0xFF202127) else Color(0xFFDADCE1)
        val colorSpec = BrandedMotion.palette<Color>(input.reducedMotion)

        val target = when (input.style) {
            PlayerBackgroundStyle.NONE -> FrostColorTargets(
                ink = scheme.onBackground,
                muted = scheme.onSurfaceVariant,
                active = scheme.primary,
                lightweight = true,
            )

            PlayerBackgroundStyle.TINT -> {
                val base = palette?.base ?: neutral
                val ink = scheme.onBackground
                val active = if (palette != null) {
                    val accentCandidate = base.mix(if (input.dark) Color(0xFFFFF2C6) else Color(0xFF1F2B24), 0.32f)
                    contrastInk(scheme.background, accentCandidate)
                } else {
                    scheme.primary
                }
                FrostColorTargets(
                    ink = ink,
                    muted = ink.copy(alpha = if (input.dark) 0.76f else 0.72f),
                    active = active,
                    lightweight = lightweight,
                )
            }

            PlayerBackgroundStyle.BLENDED -> {
                val base = palette?.base ?: neutral
                val ink = base.mix(if (input.dark) Color(0xFFFFFDF7) else Color(0xFF191917), 0.06f)
                FrostColorTargets(
                    ink = ink,
                    muted = ink.copy(alpha = if (input.dark) 0.79f else 0.78f),
                    active = base.mix(if (input.dark) Color(0xFFFFE7AC) else Color(0xFF2F2514), 0.14f),
                    lightweight = lightweight,
                )
            }

            PlayerBackgroundStyle.COVER -> {
                val base = palette?.base ?: Color(0xFF1B1C22)
                val ink = base.mix(Color(0xFFFFFDF7), 0.05f)
                FrostColorTargets(
                    ink = ink,
                    muted = ink.copy(alpha = 0.78f),
                    active = base.mix(Color(0xFFFFE7AC), 0.14f),
                    lightweight = lightweight,
                )
            }

            PlayerBackgroundStyle.COLOR -> {
                val solidTarget = resolvedSolidAccentColor(input.atmosphere, input.dark, scheme.surfaceContainer)
                val preferredInk = if (solidTarget.luminance() < 0.38f) Color(0xFFFFFDF7) else Color(0xFF17181B)
                val ink = contrastInk(solidTarget, preferredInk)
                val activePreferred = if (solidTarget.luminance() < 0.38f) Color(0xFFFFE7AC) else Color(0xFF2B2111)
                FrostColorTargets(
                    ink = ink,
                    muted = ink.copy(alpha = 0.84f),
                    active = contrastInk(solidTarget, activePreferred),
                    lightweight = lightweight,
                )
            }
        }

        val inkState = animateColorAsState(target.ink, colorSpec, label = "player-ink")
        val mutedState = animateColorAsState(target.muted, colorSpec, label = "player-muted")
        val activeState = animateColorAsState(target.active, colorSpec, label = "player-active")
        return remember(inkState, mutedState, activeState, target.lightweight) {
            PlayerFrostColors(
                inkState = inkState,
                mutedState = mutedState,
                activeState = activeState,
                lightweight = target.lightweight,
            )
        }
    }

    @Composable
    override fun Render(
        input: PlayerBackgroundInput,
        backdropModifier: Modifier,
        content: @Composable () -> Unit,
    ) {
        val scheme = MaterialTheme.colorScheme
        val lightweight = input.powerSave || !input.glassEnabled
        val colorAnimSpec = if (input.reducedMotion || lightweight) snap<Color>() else tween(BrandedMotion.Atmospheric, easing = LiquidEase)
        val modeFadeSpec = if (input.reducedMotion) snap<Float>() else tween(500, easing = LiquidEase)
        val neutral = if (input.dark) Color(0xFF202127) else Color(0xFFDADCE1)
        val palette = input.atmosphere?.playerPalette
        val hasArtwork = palette != null

        val baseTarget = if (hasArtwork) palette!!.base.tonedForBackdrop(input.dark, glow = false) else neutral
        val upperTarget = if (hasArtwork) palette!!.upper.tonedForBackdrop(input.dark, glow = true) else neutral
        val lowerTarget = if (hasArtwork) palette!!.lower.tonedForBackdrop(input.dark, glow = true) else neutral
        val accentTarget = resolvedSolidAccentColor(input.atmosphere, input.dark, scheme.surfaceContainer)
        val coverFallbackTarget = if (hasArtwork) {
            palette!!.base.tonedForBackdrop(dark = true, glow = false)
        } else {
            Color(0xFF18191F)
        }

        // Keep animated colors as State so their 60 fps interpolation is read in the draw
        // phase instead of recomposing the whole backdrop (and its content) every frame.
        val base = animateColorAsState(baseTarget, colorAnimSpec, label = "player-bg-base")
        val upper = animateColorAsState(upperTarget, colorAnimSpec, label = "player-bg-upper")
        val lower = animateColorAsState(lowerTarget, colorAnimSpec, label = "player-bg-lower")
        val accentSolid = animateColorAsState(accentTarget, colorAnimSpec, label = "player-bg-accent")
        val coverFallback = animateColorAsState(coverFallbackTarget, colorAnimSpec, label = "player-bg-cover-fallback")
        val themeBg = animateColorAsState(scheme.background, colorAnimSpec, label = "player-bg-theme")

        // Smooth breathing drift energy for BLENDED mesh mode while playing.
        val meshEnergy = animateFloatAsState(
            targetValue = if (input.style == PlayerBackgroundStyle.BLENDED && input.playing && !input.reducedMotion && !input.powerSave) 1f else 0f,
            animationSpec = if (input.reducedMotion) snap() else tween(BrandedMotion.MeshEnergy, easing = LiquidEase),
            label = "player-mesh-energy",
        )
        val runMeshClock by remember(input.style, input.playing, input.reducedMotion, input.powerSave) {
            derivedStateOf {
                input.style == PlayerBackgroundStyle.BLENDED &&
                    !input.reducedMotion &&
                    !input.powerSave &&
                    (input.playing || meshEnergy.value > 0.01f)
            }
        }
        val meshClock = rememberMeshDriftClock(active = runMeshClock)

        Box(Modifier.fillMaxSize().testTag("player-background-${input.style.storageKey}")) {
            Box(
                Modifier
                    .matchParentSize()
                    .clipToBounds()
                    .then(backdropModifier),
            ) {
                Crossfade(
                    targetState = input.style,
                    modifier = Modifier.fillMaxSize(),
                    animationSpec = modeFadeSpec,
                    label = "player-bg-mode-crossfade",
                ) { activeStyle ->
                    when (activeStyle) {
                        PlayerBackgroundStyle.NONE -> {
                            Box(Modifier.fillMaxSize().drawBehind { drawRect(themeBg.value) })
                        }

                        PlayerBackgroundStyle.TINT -> {
                            val tintCache = remember { TintBrushCache() }
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .drawBehind {
                                        val theme = themeBg.value
                                        val rawTopTint = if (hasArtwork) {
                                            lerp(base.value, upper.value, 0.36f)
                                        } else {
                                            lerp(theme, scheme.primary, if (input.dark) 0.14f else 0.12f)
                                        }
                                        // Gently keep top tint in a high-contrast range so header/title stay readable on vivid covers.
                                        val topTint = if (input.dark && rawTopTint.luminance() > 0.18f) {
                                            lerp(rawTopTint, Color(0xFF121318), 0.32f)
                                        } else if (!input.dark && rawTopTint.luminance() < 0.42f) {
                                            lerp(rawTopTint, Color(0xFFF6F7F9), 0.35f)
                                        } else {
                                            rawTopTint
                                        }
                                        drawRect(tintCache.get(topTint, theme))
                                    },
                            )
                        }

                        PlayerBackgroundStyle.BLENDED -> {
                            BreathingMeshBackdrop(
                                base = base,
                                upper = upper,
                                lower = lower,
                                accent = accentSolid,
                                dark = input.dark,
                                hasArtwork = hasArtwork,
                                powerSave = input.powerSave,
                                meshClock = meshClock,
                                meshEnergy = meshEnergy,
                            )
                        }

                        PlayerBackgroundStyle.COVER -> {
                            val coverBrightness = remember(palette) {
                                if (palette == null) 0f
                                else maxOf(palette.base.luminance(), palette.upper.luminance() * 0.9f, palette.lower.luminance() * 0.9f)
                            }
                            val scrimAlphas = remember(coverBrightness) {
                                coverScrimAlphas(coverBrightness)
                            }
                            val coverFadeSpec = if (input.reducedMotion || lightweight) snap<Float>() else tween(480, easing = LiquidEase)
                            val scrimTop = animateFloatAsState(scrimAlphas.top, coverFadeSpec, label = "cover-scrim-top")
                            val scrimMid = animateFloatAsState(scrimAlphas.mid, coverFadeSpec, label = "cover-scrim-mid")
                            val scrimBottom = animateFloatAsState(scrimAlphas.bottom, coverFadeSpec, label = "cover-scrim-bottom")
                            Box(Modifier.fillMaxSize().drawBehind { drawRect(coverFallback.value) }) {
                                val visibleBitmap = input.atmosphere?.blurred
                                Crossfade(
                                    targetState = visibleBitmap,
                                    modifier = Modifier.fillMaxSize(),
                                    animationSpec = coverFadeSpec,
                                    label = "player-bg-cover",
                                ) { bitmap ->
                                    val image = rememberSoftBlurredBitmap(
                                        bitmap,
                                        extraRadius = (6 + input.extraBlurPx / 3).coerceIn(6, 14),
                                    )
                                    if (image != null) {
                                        val scaled = Modifier.fillMaxSize().graphicsLayer {
                                            scaleX = 1.16f
                                            scaleY = 1.16f
                                        }
                                        Image(
                                            bitmap = image,
                                            contentDescription = null,
                                            modifier = scaled,
                                            contentScale = ContentScale.Crop,
                                            filterQuality = FilterQuality.Medium,
                                        )
                                    }
                                }
                                val scrimCache = remember { CoverScrimBrushCache() }
                                Box(Modifier.fillMaxSize().drawBehind {
                                    drawRect(scrimCache.get(scrimTop.value, scrimMid.value, scrimBottom.value))
                                })
                            }
                        }

                        PlayerBackgroundStyle.COLOR -> {
                            Box(Modifier.fillMaxSize().drawBehind { drawRect(accentSolid.value) })
                        }
                    }
                }
            }
            PlayerFrostContent(input, content)
        }
    }
}

/** Keeps the palette animation's recomposition confined to frost consumers, not the backdrop. */
@Composable
private fun PlayerFrostContent(input: PlayerBackgroundInput, content: @Composable () -> Unit) {
    val frostColors = DefaultPlayerBackgroundRenderer.resolveColors(input)
    CompositionLocalProvider(LocalPlayerFrost provides frostColors, content = content)
}

internal data class CoverScrimAlphas(val top: Float, val mid: Float, val bottom: Float)

/**
 * Computes luminance-adaptive darkening scrim opacities for COVER mode so white/bright artworks
 * still retain >= 4.5:1 foreground contrast while dark artworks stay vibrant.
 */
internal fun coverScrimAlphas(coverLuminance: Float): CoverScrimAlphas {
    val bright = ((coverLuminance - 0.14f) / 0.72f).coerceIn(0f, 1f)
    return CoverScrimAlphas(
        top = 0.42f + 0.22f * bright,
        mid = 0.48f + 0.20f * bright,
        bottom = 0.68f + 0.14f * bright,
    )
}

internal fun resolvedSolidAccentColor(
    atmosphere: CoverAtmosphere?,
    dark: Boolean,
    fallback: Color,
): Color {
    val palette = atmosphere?.playerPalette ?: return fallback
    val baseToned = palette.base.tonedForBackdrop(dark, glow = false)
    val accentToned = atmosphere.accent.tonedForBackdrop(dark, glow = true)
    var color = lerp(baseToned, accentToned, 0.30f)
    // Keep solid fill out of the low-contrast mid-luminance band so both ink and muted labels stay crisp.
    val lum = color.luminance()
    if (dark && lum > 0.16f) {
        color = lerp(color, Color(0xFF14151A), ((lum - 0.16f) / 0.30f).coerceIn(0.18f, 0.52f))
    } else if (!dark && lum < 0.48f) {
        color = lerp(color, Color(0xFFF6F7F9), ((0.48f - lum) / 0.35f).coerceIn(0.18f, 0.52f))
    }
    return color
}

private class TintBrushCache {
    private var topTint: Color = Color.Unspecified
    private var theme: Color = Color.Unspecified
    private var brush: Brush? = null

    fun get(newTopTint: Color, newTheme: Color): Brush {
        val cached = brush
        if (cached != null && topTint == newTopTint && theme == newTheme) return cached
        return Brush.verticalGradient(
            0f to newTopTint,
            0.46f to lerp(newTopTint, newTheme, 0.58f),
            0.84f to newTheme,
            1f to newTheme,
        ).also {
            topTint = newTopTint
            theme = newTheme
            brush = it
        }
    }
}

private class CoverScrimBrushCache {
    private var top: Float = Float.NaN
    private var mid: Float = Float.NaN
    private var bottom: Float = Float.NaN
    private var brush: Brush? = null

    fun get(newTop: Float, newMid: Float, newBottom: Float): Brush {
        val cached = brush
        if (cached != null && top == newTop && mid == newMid && bottom == newBottom) return cached
        return Brush.verticalGradient(
            0f to Color(0xFF0A0B0F).copy(alpha = newTop),
            0.44f to Color(0xFF0A0B0F).copy(alpha = newMid),
            1f to Color(0xFF0A0B0F).copy(alpha = newBottom),
        ).also {
            top = newTop
            mid = newMid
            bottom = newBottom
            brush = it
        }
    }
}

private class MeshBrushCache {
    private var bgBase: Color = Color.Unspecified
    private var bgUpper: Color = Color.Unspecified
    private var bgLower: Color = Color.Unspecified
    private var bgBrush: Brush? = null

    private var upperColor: Color = Color.Unspecified
    private var upperBrush: Brush? = null

    private var lowerColor: Color = Color.Unspecified
    private var lowerBrush: Brush? = null

    private var accentColor: Color = Color.Unspecified
    private var accentBrush: Brush? = null

    fun background(base: Color, upper: Color, lower: Color): Brush {
        val cached = bgBrush
        if (cached != null && bgBase == base && bgUpper == upper && bgLower == lower) return cached
        return Brush.verticalGradient(
            0f to lerp(upper, base, 0.35f),
            0.52f to base,
            1f to lerp(lower, base, 0.25f),
        ).also {
            bgBase = base
            bgUpper = upper
            bgLower = lower
            bgBrush = it
        }
    }

    fun upperOrb(color: Color): Brush {
        val cached = upperBrush
        if (cached != null && upperColor == color) return cached
        return Brush.radialGradient(
            colors = listOf(color.copy(alpha = 0.86f), color.copy(alpha = 0.34f), Color.Transparent),
            center = Offset.Zero,
            radius = 1f,
        ).also {
            upperColor = color
            upperBrush = it
        }
    }

    fun lowerOrb(color: Color): Brush {
        val cached = lowerBrush
        if (cached != null && lowerColor == color) return cached
        return Brush.radialGradient(
            colors = listOf(color.copy(alpha = 0.82f), color.copy(alpha = 0.28f), Color.Transparent),
            center = Offset.Zero,
            radius = 1f,
        ).also {
            lowerColor = color
            lowerBrush = it
        }
    }

    fun accentOrb(color: Color): Brush {
        val cached = accentBrush
        if (cached != null && accentColor == color) return cached
        return Brush.radialGradient(
            colors = listOf(color.copy(alpha = 0.44f), Color.Transparent),
            center = Offset.Zero,
            radius = 1f,
        ).also {
            accentColor = color
            accentBrush = it
        }
    }
}

/**
 * Hardware-accelerated breathing mesh gradient rendered purely inside Canvas draw phase
 * (zero recompositions during slow orbital drift), finished with a subtle adaptive contrast veil.
 */
@Composable
private fun BreathingMeshBackdrop(
    base: State<Color>,
    upper: State<Color>,
    lower: State<Color>,
    accent: State<Color>,
    dark: Boolean,
    hasArtwork: Boolean,
    powerSave: Boolean,
    meshClock: State<Float>,
    meshEnergy: State<Float>,
) {
    val contrastVeil = remember(dark) {
        if (dark) {
            Brush.verticalGradient(
                0f to Color(0xFF0A0B0F).copy(alpha = 0.16f),
                0.50f to Color(0xFF0A0B0F).copy(alpha = 0.14f),
                1f to Color(0xFF0A0B0F).copy(alpha = 0.34f),
            )
        } else {
            Brush.verticalGradient(
                0f to Color(0xFFFAF9F6).copy(alpha = 0.10f),
                0.50f to Color(0xFFFAF9F6).copy(alpha = 0.08f),
                1f to Color(0xFFFAF9F6).copy(alpha = 0.24f),
            )
        }
    }
    val brushCache = remember { MeshBrushCache() }
    Box(
        Modifier
            .fillMaxSize()
            .drawWithCache {
                val w = size.width
                val h = size.height
                val baseRadiusPrimary = maxOf(w * 0.94f, h * 0.54f, 1f)
                val baseRadiusSecondary = maxOf(w * 0.88f, h * 0.48f, 1f)
                val radiusAccent = maxOf(w * 0.76f, h * 0.42f, 1f)
                onDrawBehind {
                    if (w <= 0f || h <= 0f) return@onDrawBehind
                    val baseColor = base.value
                    val upperColor = upper.value
                    val lowerColor = lower.value
                    val accentColor = accent.value

                    drawRect(brush = brushCache.background(baseColor, upperColor, lowerColor))
                    if (!powerSave && hasArtwork) {
                        val t = meshClock.value * MESH_TWO_PI
                        val drift = meshEnergy.value

                        // Slow, serene Lissajous orbits with integer frequencies (seamless 22s loop).
                        val upperCx = w * (0.18f + 0.18f * drift * sin(t))
                        val upperCy = h * (0.18f + 0.12f * drift * cos(t * 2f))
                        val lowerCx = w * (0.82f + 0.16f * drift * cos(t))
                        val lowerCy = h * (0.80f + 0.12f * drift * sin(t * 2f))
                        val midCx = w * (0.52f + 0.22f * drift * sin(t + 1.4f))
                        val midCy = h * (0.48f + 0.16f * drift * cos(t + 0.7f))

                        val breath = 1f + 0.09f * drift * sin(t * 2f)
                        val radiusPrimary = baseRadiusPrimary * breath
                        val radiusSecondary = baseRadiusSecondary * (2f - breath)

                        withTransform({
                            translate(left = upperCx, top = upperCy)
                            scale(scaleX = radiusPrimary, scaleY = radiusPrimary, pivot = Offset.Zero)
                        }) {
                            drawCircle(brush = brushCache.upperOrb(upperColor), radius = 1f, center = Offset.Zero)
                        }
                        withTransform({
                            translate(left = lowerCx, top = lowerCy)
                            scale(scaleX = radiusSecondary, scaleY = radiusSecondary, pivot = Offset.Zero)
                        }) {
                            drawCircle(brush = brushCache.lowerOrb(lowerColor), radius = 1f, center = Offset.Zero)
                        }
                        withTransform({
                            translate(left = midCx, top = midCy)
                            scale(scaleX = radiusAccent, scaleY = radiusAccent, pivot = Offset.Zero)
                        }) {
                            drawCircle(brush = brushCache.accentOrb(accentColor), radius = 1f, center = Offset.Zero)
                        }
                    }
                    drawRect(brush = contrastVeil)
                }
            },
    )
}
