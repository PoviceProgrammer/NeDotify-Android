package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import ru.nedotify.app.data.WaveMode
import ru.nedotify.app.data.WaveMood
import ru.nedotify.app.data.WaveSettings
import ru.nedotify.app.data.WaveStatus
import ru.nedotify.app.player.AudioLevelBridge
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.BrandedSurfaceLevel
import ru.nedotify.app.ui.style.brandedContourColor
import ru.nedotify.app.ui.style.brandedSurface
import ru.nedotify.app.ui.style.controls.BrandedChip
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

private val SoundwaveAlphasDark = floatArrayOf(0.42f, 0.28f, 0.18f)
private val SoundwaveAlphasLight = floatArrayOf(0.36f, 0.24f, 0.16f)
private val SoundwaveFreqs = floatArrayOf(2.4f, 3.6f, 5.0f)
private val SoundwavePhaseOffsets = floatArrayOf(0f, 1.15f, 2.3f)

private class SoundwavePathPool {
    val paths = Array(3) { Path() }
    val amps = FloatArray(3)
}

private class SoundwaveMotionState {
    var phase = 0f
    var bass = 0.14f
    var mid = 0.12f
    var high = 0.10f

    fun isResting() = abs(bass - .14f) < .002f && abs(mid - .12f) < .002f && abs(high - .10f) < .002f
}

/**
 * Sections 2 & 3 of the redesigned Home screen:
 * Seamlessly integrated "Моя волна" centerpiece (animated vinyl disc, dynamic cover-palette
 * backdrop, subtle audio-reactive soundwaves, play/pause, wave settings) + 6-mode chip bar
 * with inline mood selection.
 */
@Composable
internal fun MyWaveHero(
    state: LiquidHomeState,
    actions: LiquidHomeActions,
    gutter: Dp,
    isVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val lifecycleStarted = rememberLifecycleStarted()
    val dark = palette.background.luminance() < 0.5f
    val amoled = dark && palette.background == Color.Black

    val now = state.currentTrack
    val isPlayingActive = now != null && now.playing && !now.buffering
    val waveBlockedByError = state.waveStatus == WaveStatus.TEMPORARY_ERROR || state.waveStatus == WaveStatus.EXHAUSTED
    val isWavePreparing = state.waveStarting || state.waveStatus == WaveStatus.PREPARING
    val waveIsPlayingOrBuffering = state.waveActive && !waveBlockedByError &&
        now != null && (now.playing || (now.buffering && now.playWhenReady))
    val shouldSpinVinyl = state.waveActive && !waveBlockedByError && isPlayingActive
    val waveMotionEnabled = isVisible && lifecycleStarted && !reduced && !powerSave
    val shouldAnimateWave = shouldSpinVinyl && waveMotionEnabled

    DisposableEffect(shouldAnimateWave) {
        if (shouldAnimateWave) {
            AudioLevelBridge.acquireConsumer()
            onDispose { AudioLevelBridge.releaseConsumer() }
        } else {
            onDispose {}
        }
    }

    val backdropArtwork = if (state.waveActive) {
        now?.artwork?.takeIf { it.isNotBlank() }.orEmpty()
    } else {
        ""
    }
    val atmosphere = rememberCoverAtmosphere(
        artwork = if (!powerSave && backdropArtwork.isNotBlank()) backdropArtwork else "",
        offline = state.offline,
        retainWhileLoading = true,
    )

    val modeTint = modeAccentColor(state.waveSettings.mode, state.waveSettings.mood, palette.primary)
    val rawHeroAccent = if (atmosphere != null && !powerSave) {
        lerp(atmosphere.accent, modeTint, 0.36f)
    } else {
        modeTint
    }
    val rawBackdropUpper = if (atmosphere != null && !powerSave) {
        lerp(atmosphere.playerPalette.upper, modeTint, 0.25f)
    } else {
        lerp(palette.surfaceContainerHigh, modeTint, if (dark) 0.24f else 0.15f)
    }

    val colorSpec = BrandedMotion.palette<Color>(reduced)
    val heroAccent = animateColorAsState(rawHeroAccent, colorSpec, label = "wave-hero-accent")
    val backdropUpper = animateColorAsState(rawBackdropUpper, colorSpec, label = "wave-hero-upper")

    val vinylAngle = rememberVinylRotationAngle(
        enabled = true,
        playing = shouldSpinVinyl,
        saveKey = "home-wave-vinyl-angle",
        visible = isVisible,
    )

    val wavePhase = remember { mutableFloatStateOf(0f) }
    val waveBass = remember { mutableFloatStateOf(0.14f) }
    val waveMid = remember { mutableFloatStateOf(0.12f) }
    val waveHigh = remember { mutableFloatStateOf(0.10f) }
    val motionState = remember { SoundwaveMotionState() }
    val pathPool = remember { SoundwavePathPool() }

    LaunchedEffect(shouldAnimateWave, waveMotionEnabled) {
        fun rest() {
            motionState.bass = 0.14f
            motionState.mid = 0.12f
            motionState.high = 0.10f
            waveBass.floatValue = 0.14f
            waveMid.floatValue = 0.12f
            waveHigh.floatValue = 0.10f
        }
        if (!waveMotionEnabled) {
            rest()
            return@LaunchedEffect
        }
        var lastFrameNanos = 0L
        while (shouldAnimateWave || !motionState.isResting()) {
            withFrameNanos { frameNanos ->
                if (lastFrameNanos != 0L) {
                    val dt = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    if (shouldAnimateWave) {
                        // All fallback harmonics complete whole periods at 20π.
                        motionState.phase = (motionState.phase + dt * 2.5f) % (20f * PI.toFloat())
                    }
                    val liveLevels = if (shouldAnimateWave) AudioLevelBridge.current() else null
                    val targetBass: Float
                    val targetMid: Float
                    val targetHigh: Float
                    if (!shouldAnimateWave) {
                        targetBass = .14f
                        targetMid = .12f
                        targetHigh = .10f
                    } else if (liveLevels != null) {
                        targetBass = (0.16f + liveLevels.bass * 0.84f).coerceIn(0.16f, 1f)
                        targetMid = (0.14f + liveLevels.mid * 0.82f).coerceIn(0.14f, 1f)
                        targetHigh = (0.12f + liveLevels.high * 0.78f).coerceIn(0.12f, 1f)
                    } else {
                        // Graceful lightweight decorative fallback when PCM bridge has no active frames.
                        val p = motionState.phase
                        targetBass = 0.34f + 0.18f * sin(p * 1.1f)
                        targetMid = 0.28f + 0.16f * sin(p * 1.6f + 0.9f)
                        targetHigh = 0.22f + 0.14f * sin(p * 2.2f + 1.8f)
                    }
                    val smoothing = 1f - exp(-dt * 10f)
                    motionState.bass += (targetBass - motionState.bass) * smoothing
                    motionState.mid += (targetMid - motionState.mid) * smoothing
                    motionState.high += (targetHigh - motionState.high) * smoothing
                    wavePhase.floatValue = motionState.phase
                    waveBass.floatValue = motionState.bass
                    waveMid.floatValue = motionState.mid
                    waveHigh.floatValue = motionState.high
                }
                lastFrameNanos = frameNanos
            }
        }
        rest()
    }

    var settingsSheetOpen by rememberSaveable { mutableStateOf(false) }

    val backdropAlpha = when {
        amoled -> 0.14f
        dark -> 0.22f
        else -> 0.14f
    }
    val secondaryGlowAlpha = when {
        amoled -> 0.07f
        dark -> 0.11f
        else -> 0.08f
    }

    val heroBrushCache = remember {
        object {
            var width = -1f
            var height = -1f
            var bg = -1L
            var upper = -1L
            var accent = -1L
            var bgAlpha = -1f
            var secAlpha = -1f
            var vertical: Brush? = null
            var radial: Brush? = null
            var center = Offset.Zero
            var radius = 0f
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("my-wave-hero")
            .drawBehind {
                val bg = palette.background
                val upper = backdropUpper.value
                val accent = heroAccent.value
                if (heroBrushCache.width != size.width ||
                    heroBrushCache.height != size.height ||
                    heroBrushCache.bg != bg.value.toLong() ||
                    heroBrushCache.upper != upper.value.toLong() ||
                    heroBrushCache.accent != accent.value.toLong() ||
                    heroBrushCache.bgAlpha != backdropAlpha ||
                    heroBrushCache.secAlpha != secondaryGlowAlpha
                ) {
                    heroBrushCache.width = size.width
                    heroBrushCache.height = size.height
                    heroBrushCache.bg = bg.value.toLong()
                    heroBrushCache.upper = upper.value.toLong()
                    heroBrushCache.accent = accent.value.toLong()
                    heroBrushCache.bgAlpha = backdropAlpha
                    heroBrushCache.secAlpha = secondaryGlowAlpha
                    val glowCenter = Offset(size.width * 0.5f, size.height * 0.26f)
                    val glowRadius = size.width * 0.75f
                    heroBrushCache.center = glowCenter
                    heroBrushCache.radius = glowRadius
                    heroBrushCache.vertical = Brush.verticalGradient(
                        0f to bg.copy(alpha = 0f),
                        0.28f to upper.copy(alpha = secondaryGlowAlpha),
                        0.72f to accent.copy(alpha = secondaryGlowAlpha * 0.6f),
                        1f to bg.copy(alpha = 0f),
                    )
                    heroBrushCache.radial = Brush.radialGradient(
                        0f to accent.copy(alpha = backdropAlpha),
                        0.62f to upper.copy(alpha = backdropAlpha * 0.35f),
                        1f to Color.Transparent,
                        center = glowCenter,
                        radius = glowRadius,
                    )
                }
                heroBrushCache.vertical?.let { drawRect(brush = it) }
                heroBrushCache.radial?.let {
                    drawCircle(brush = it, radius = heroBrushCache.radius, center = heroBrushCache.center)
                }
            }
            .padding(top = 4.dp, bottom = 10.dp),
    ) {
        // Centerpiece: subtle soundwaves flanking/behind the spinning branded vinyl disc.
        Box(
            Modifier
                .fillMaxWidth()
                .height(126.dp),
            contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val waveStrokes = remember(density) {
                with(density) {
                    arrayOf(
                        Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
            val waveAlphas = if (dark) SoundwaveAlphasDark else SoundwaveAlphasLight
            val waveSecondary = palette.onBackground
            Canvas(Modifier.fillMaxSize().testTag("my-wave-soundwaves")) {
                val centerY = size.height * 0.5f
                val maxAmp = size.height * 0.34f
                val phase = wavePhase.floatValue
                val amps = pathPool.amps
                amps[0] = maxAmp * waveBass.floatValue
                amps[1] = maxAmp * 0.78f * waveMid.floatValue
                amps[2] = maxAmp * 0.56f * waveHigh.floatValue
                val wavePrimary = heroAccent.value
                val steps = 44
                val twoPi = 2f * PI.toFloat()

                for (layer in 0..2) {
                    val path = pathPool.paths[layer]
                    path.rewind()
                    val amp = amps[layer]
                    val freq = SoundwaveFreqs[layer]
                    val pOff = SoundwavePhaseOffsets[layer]
                    for (step in 0..steps) {
                        val t = step / steps.toFloat()
                        val x = t * size.width
                        // Taper smoothly to zero at outer edges and soften directly behind the vinyl center.
                        val edgeEnvelope = sin(t * PI).toFloat()
                        val distFromCenter = abs(t - 0.5f) * 2f
                        val centerDuck = (0.35f + 0.65f * distFromCenter.coerceIn(0f, 1f))
                        val y = centerY + sin(t * freq * twoPi + phase + pOff) * amp * edgeEnvelope * centerDuck
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    val color = if (layer == 0) wavePrimary else lerp(wavePrimary, waveSecondary, 0.25f)
                    drawPath(
                        path = path,
                        color = color.copy(alpha = waveAlphas[layer]),
                        style = waveStrokes[layer],
                    )
                }
            }

            val waveAction = actions.toggleWave ?: actions.startWave
            WaveVinylDisc(
                artwork = backdropArtwork,
                accent = heroAccent,
                angleState = vinylAngle,
                size = 114.dp,
                onClick = if (isWavePreparing) null else waveAction,
            )
        }

        Spacer(Modifier.height(10.dp))

        // Title, concise dynamic personalized subtitle, settings button, and circular Play/Pause.
        val wavePrimaryAction = actions.toggleWave ?: actions.startWave
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = gutter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val showModePill = !state.waveSettings.isDefault || waveIsPlayingOrBuffering
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "Моя волна",
                    style = MaterialTheme.typography.headlineMedium,
                    color = palette.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = wavePrimaryAction != null && !isWavePreparing,
                            role = Role.Button,
                        ) { wavePrimaryAction?.invoke() }
                        .semantics { heading() },
                )
                if (showModePill) {
                    val modeCaption = waveModeCaption(state.waveSettings)
                    val pillMix = if (dark) 0.22f else 0.14f
                    val pillBorderAlpha = if (dark) 0.42f else 0.34f
                    Row(
                        modifier = Modifier
                            .testTag("my-wave-mode-pill")
                            .heightIn(min = 32.dp)
                            .clip(CircleShape)
                            .drawBehind {
                                drawRect(lerp(palette.surfaceContainerHigh, heroAccent.value, pillMix))
                            }
                            .drawWithContent {
                                drawContent()
                                val strokePx = 1.dp.toPx()
                                val radius = (size.minDimension - strokePx) / 2f
                                drawRoundRect(
                                    color = heroAccent.value.copy(alpha = pillBorderAlpha),
                                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                                    size = Size(size.width - strokePx, size.height - strokePx),
                                    cornerRadius = CornerRadius(radius, radius),
                                    style = Stroke(width = strokePx),
                                )
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = rememberBrandedIndication(),
                                role = Role.Button,
                                onClickLabel = "Настроить «Мою волну»",
                            ) { settingsSheetOpen = true }
                            .semantics { contentDescription = "Режим волны: $modeCaption" }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        AnimatedIcon(
                            imageVector = waveModeIcon(state.waveSettings.mode),
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = palette.onSurface,
                        )
                        Text(
                            text = modeCaption,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Text(
                    text = resolveWaveSubtitle(state, waveIsPlayingOrBuffering),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (waveBlockedByError) palette.error else palette.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("my-wave-subtitle"),
                )
            }

            WaveSettingsCircleButton(
                onClick = { settingsSheetOpen = true },
                modifier = Modifier.testTag("my-wave-settings-button"),
            )

            WavePlayCircleButton(
                playing = waveIsPlayingOrBuffering,
                starting = isWavePreparing,
                enabled = actions.toggleWave != null || actions.startWave != null,
                accent = palette.primary,
                onAccent = palette.onPrimary,
                onClick = {
                    actions.toggleWave?.invoke() ?: actions.startWave?.invoke()
                },
                modifier = Modifier.testTag("my-wave-play-button"),
            )
        }

        AnimatedVisibility(
            visible = waveBlockedByError,
            enter = if (reduced) EnterTransition.None else expandVertically(tween(220, easing = LiquidEase)) + fadeIn(tween(180, easing = LiquidEase)),
            exit = if (reduced) ExitTransition.None else shrinkVertically(tween(180, easing = LiquidEase)) + fadeOut(tween(140)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = gutter, vertical = 6.dp)
                    .brandedSurface(BrandedSurfaceLevel.Matte, 12.dp, contour = true, backgroundColor = palette.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("my-wave-recovery-row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = state.waveStatusMessage ?: if (state.waveStatus == WaveStatus.EXHAUSTED) {
                        "Нет доступных рекомендаций под текущие настройки"
                    } else {
                        "Временная ошибка подбора треков"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!state.waveSettings.isDefault && actions.resetWaveSettings != null) {
                    BrandedTextButton(
                        onClick = { actions.resetWaveSettings.invoke() },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("my-wave-reset-button"),
                    ) {
                        Text("Сбросить")
                    }
                }
                val retryAction = actions.retryWave ?: actions.startWave
                if (retryAction != null) {
                    BrandedTextButton(
                        onClick = retryAction,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("my-wave-retry-button"),
                    ) {
                        Text("Повторить")
                    }
                }
            }
        }
    }

    if (settingsSheetOpen) {
        WaveSettingsBottomSheet(
            waveSettings = state.waveSettings,
            hasPersonalizationData = state.hasPersonalizationData,
            isColdStart = state.isColdStart,
            offline = state.offline,
            onDismiss = { settingsSheetOpen = false },
            onSelectMode = { mode ->
                actions.setWaveSettings?.invoke(state.waveSettings.copy(mode = mode))
                    ?: actions.setWaveMode?.invoke(mode)
            },
            onSelectMood = { mood ->
                val atomic = actions.setWaveSettings
                if (atomic != null) {
                    atomic(WaveSettings(WaveMode.MOOD, mood))
                } else {
                    actions.setWaveMood?.invoke(mood)
                    if (state.waveSettings.mode != WaveMode.MOOD) {
                        actions.setWaveMode?.invoke(WaveMode.MOOD)
                    }
                }
            },
            onResetWaveSettings = actions.resetWaveSettings ?: actions.setWaveSettings?.let { set ->
                { set(WaveSettings()) }
            },
            onOpenYourSound = actions.openWaveTuning?.let { open ->
                {
                    settingsSheetOpen = false
                    open()
                }
            },
            onOpenBlocked = actions.openWaveBlocked?.let { open ->
                {
                    settingsSheetOpen = false
                    open()
                }
            },
        )
    }
}

@Composable
private fun WaveVinylDisc(
    artwork: String,
    accent: State<Color>,
    angleState: State<Float>,
    size: Dp,
    onClick: (() -> Unit)? = null,
) {
    val surface = MaterialTheme.colorScheme.surface
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rimColor = if (dark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.22f)
    Box(
        Modifier
            .size(size)
            .testTag("my-wave-vinyl")
            .clip(CircleShape)
            .background(Color(0xFF13151B))
            .border(1.5.dp, rimColor, CircleShape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        // Rotating vinyl grooves + center label.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { rotationZ = angleState.value },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = this.size.minDimension / 2f
                val grooveStroke = 1.dp.toPx()
                drawCircle(Color.White.copy(alpha = 0.12f), radius = radius * 0.88f, style = Stroke(grooveStroke))
                drawCircle(Color.White.copy(alpha = 0.08f), radius = radius * 0.76f, style = Stroke(grooveStroke))
                drawCircle(Color.White.copy(alpha = 0.06f), radius = radius * 0.64f, style = Stroke(grooveStroke))
                drawCircle(accent.value.copy(alpha = 0.16f), radius = radius * 0.52f, style = Stroke(grooveStroke))
                // Small radial groove marker so rotation is smoothly perceptible even with neutral label.
                drawLine(
                    color = Color.White.copy(alpha = 0.18f),
                    start = Offset(center.x, center.y - radius * 0.86f),
                    end = Offset(center.x, center.y - radius * 0.68f),
                    strokeWidth = 1.4.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            val labelSize = size * 0.45f
            val context = LocalContext.current
            val model = if (artwork.isNotBlank()) {
                rememberArtworkModel(artwork, offline = LocalOffline.current)
            } else {
                null
            }
            val reduced = LocalReduceMotion.current
            val request = remember(model, context, reduced) {
                model?.let {
                    ImageRequest.Builder(context)
                        .data(it)
                        .crossfade(if (reduced) 0 else BrandedMotion.CoverCrossfade)
                        .build()
                }
            }
            Box(
                Modifier
                    .size(labelSize)
                    .clip(CircleShape)
                    .drawBehind { drawRect(lerp(Color(0xFF1F222C), accent.value, 0.36f)) }
                    .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedIcon(LiquidIcons.Wave, null, Modifier.size(labelSize * 0.46f), tint = Color.White)
                if (request != null) {
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop,
                        error = ColorPainter(Color.Transparent),
                    )
                }
            }
        }
        // Stationary specular light sheen across the turntable platter.
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.linearGradient(
                    0f to Color.White.copy(alpha = 0.10f),
                    0.45f to Color.Transparent,
                    0.7f to Color.Transparent,
                    1f to Color.White.copy(alpha = 0.06f),
                ),
            )
        }
        // Center spindle cap matching Soneth's Player VinylDiscOverlay aesthetic.
        Box(
            Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(Color(0xFFF3F4F6))
                .border(1.5.dp, surface.copy(alpha = 0.65f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF14151A)),
            )
        }
    }
}

@Composable
private fun WavePlayCircleButton(
    playing: Boolean,
    starting: Boolean,
    enabled: Boolean,
    accent: Color,
    onAccent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val label = when {
        starting -> "Запускаем «Мою волну»"
        playing -> "Пауза «Моя волна»"
        else -> "Включить «Мою волну»"
    }
    Box(
        modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (enabled) accent else accent.copy(alpha = 0.38f))
            .clickable(
                interactionSource = interaction,
                indication = rememberBrandedIndication(),
                enabled = enabled && !starting,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        MorphingPlayPauseGlyph(
            pause = playing,
            buffering = starting,
            tint = onAccent,
            size = 24.dp,
            ring = 36.dp,
        )
    }
}

@Composable
private fun WaveSettingsCircleButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    val contour = brandedContourColor()
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(palette.surfaceContainerHigh.copy(alpha = 0.72f))
            .border(1.dp, contour, CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = rememberBrandedIndication(),
                role = Role.Button,
                onClickLabel = "Настройки волны",
                onClick = onClick,
            )
            .semantics { contentDescription = "Настройки волны" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedIcon(
            imageVector = LiquidIcons.LyricsSettings,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = palette.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun WaveSettingsBottomSheet(
    waveSettings: WaveSettings,
    hasPersonalizationData: Boolean,
    isColdStart: Boolean,
    offline: Boolean,
    onDismiss: () -> Unit,
    onSelectMode: (WaveMode) -> Unit,
    onSelectMood: (WaveMood) -> Unit,
    onResetWaveSettings: (() -> Unit)?,
    onOpenYourSound: (() -> Unit)?,
    onOpenBlocked: (() -> Unit)?,
) {
    val palette = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val contour = brandedContourColor()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.surface,
        contentColor = palette.onSurface,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("wave-settings-sheet"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Настройка «Моей волны»", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = if (offline) {
                            "Офлайн-режим: поток из загруженных и локальных треков"
                        } else if (hasPersonalizationData && !isColdStart) {
                            "Персонализируется по вашей истории, лайкам и «Твоему звуку»"
                        } else {
                            "Стартовая настройка — оценивайте треки для точного подбора"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.onSurfaceVariant,
                    )
                }
                BrandedIconButton(onClick = onDismiss, contentDescription = "Закрыть") {
                    AnimatedIcon(LiquidIcons.Close, null, Modifier.size(20.dp))
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Характер потока", style = MaterialTheme.typography.titleSmall, color = palette.onSurface)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WaveMode.entries.forEach { mode ->
                        BrandedChip(
                            selected = waveSettings.mode == mode,
                            onClick = { onSelectMode(mode) },
                            label = { Text(mode.title) },
                            leadingIcon = waveModeIcon(mode),
                            modifier = Modifier.testTag("sheet-wave-mode-${mode.storageKey}"),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Настроение", style = MaterialTheme.typography.titleSmall, color = palette.onSurface)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WaveMood.entries.forEach { mood ->
                        BrandedChip(
                            selected = waveSettings.mode == WaveMode.MOOD && waveSettings.mood == mood,
                            onClick = { onSelectMood(mood) },
                            label = { Text(mood.title) },
                            modifier = Modifier.testTag("sheet-wave-mood-${mood.storageKey}"),
                        )
                    }
                }
            }

            if (onResetWaveSettings != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    BrandedTextButton(
                        onClick = onResetWaveSettings,
                        enabled = !waveSettings.isDefault,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("wave-sheet-reset"),
                    ) {
                        Text("Сбросить настройки волны")
                    }
                }
            }

            if (onOpenYourSound != null || onOpenBlocked != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surfaceContainerLow)
                        .border(1.dp, contour, RoundedCornerShape(14.dp)),
                ) {
                    if (onOpenYourSound != null) {
                        WaveSettingsLinkRow(
                            title = "Твой звук",
                            subtitle = "Настройка оттенков вкуса и частоты артистов",
                            icon = LiquidIcons.Soundwave,
                            onClick = onOpenYourSound,
                            modifier = Modifier.testTag("wave-sheet-your-sound"),
                        )
                    }
                    if (onOpenYourSound != null && onOpenBlocked != null) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(contour))
                    }
                    if (onOpenBlocked != null) {
                        WaveSettingsLinkRow(
                            title = "Заблокированное",
                            subtitle = "Скрытые треки и исполнители",
                            icon = AppIcons.Hide,
                            onClick = onOpenBlocked,
                            modifier = Modifier.testTag("wave-sheet-blocked"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WaveSettingsLinkRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedIcon(icon, null, Modifier.size(20.dp), tint = palette.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = palette.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(16.dp), tint = palette.onSurfaceVariant)
    }
}

internal fun waveModeCaption(settings: WaveSettings): String =
    if (settings.mode == WaveMode.MOOD) "${settings.mode.title} · ${settings.mood.title}"
    else settings.mode.title

private fun resolveWaveSubtitle(state: LiquidHomeState, wavePlaying: Boolean): String {
    val now = state.currentTrack
    return when {
        state.waveStarting || state.waveStatus == WaveStatus.PREPARING -> "Подготовка «Моей волны»…"
        state.waveStatus == WaveStatus.TEMPORARY_ERROR ->
            state.waveStatusMessage ?: "Временная ошибка подбора — попробуйте повторить"
        state.waveStatus == WaveStatus.EXHAUSTED ->
            state.waveStatusMessage ?: "Нет доступных рекомендаций под текущие настройки"
        state.waveStatus == WaveStatus.REPLENISHING ->
            if (now != null && now.title.isNotBlank()) "${now.title} · подбираем следующие…"
            else "Формируем рекомендации…"
        state.offline -> if (state.emptyLibrary) "Офлайн — добавьте музыку на устройство" else "Офлайн-поток из сохранённых треков"
        wavePlaying && now != null && now.title.isNotBlank() ->
            if (now.artist.isNotBlank()) "${now.title} · ${now.artist}" else now.title
        state.waveActive && state.waveStatus == WaveStatus.PAUSED && now != null && now.title.isNotBlank() ->
            "На паузе · ${now.title}"
        state.waveSettings.mode == WaveMode.MOOD -> "Настроение: ${state.waveSettings.mood.title}"
        state.isColdStart && state.waveSettings.mode == WaveMode.FOR_YOU ->
            if (state.hasPersonalizationData) "По выбранным артистам и первым лайкам" else "Стартовый поток — слушайте, чтобы настроить вкус"
        else -> state.waveSettings.mode.subtitle
    }
}

private fun waveModeIcon(mode: WaveMode): ImageVector = when (mode) {
    WaveMode.FOR_YOU -> LiquidIcons.Wave
    WaveMode.NEW -> AppIcons.Sparkles
    WaveMode.FAMILIAR -> LiquidIcons.Favorite
    WaveMode.MOOD -> LiquidIcons.Soundwave
    WaveMode.ENERGY -> AppIcons.PlayCircle
    WaveMode.CALM -> AppIcons.Headphones
}

private fun modeAccentColor(mode: WaveMode, mood: WaveMood, primary: Color): Color = when (mode) {
    WaveMode.FOR_YOU -> primary
    WaveMode.NEW -> lerp(primary, Color(0xFF4CC9FF), 0.36f)
    WaveMode.FAMILIAR -> lerp(primary, Color(0xFFF2BE74), 0.36f)
    WaveMode.MOOD -> when (mood) {
        WaveMood.BRIGHT -> lerp(primary, Color(0xFFFFB74D), 0.38f)
        WaveMood.MELANCHOLY -> lerp(primary, Color(0xFF7B93DB), 0.38f)
        WaveMood.FOCUS -> lerp(primary, Color(0xFF37D8BA), 0.38f)
        WaveMood.ROMANTIC -> lerp(primary, Color(0xFFFF86B8), 0.38f)
        WaveMood.NIGHT -> lerp(primary, Color(0xFF9E86FF), 0.40f)
    }
    WaveMode.ENERGY -> lerp(primary, Color(0xFFFF7A59), 0.38f)
    WaveMode.CALM -> lerp(primary, Color(0xFF5FB8A6), 0.38f)
}
