package ru.nedotify.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerOverrides
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.style.BrandedMotion

private const val PreviewBackgroundCrossfadeMs = 300
private const val PreviewIndicatorFadeMs = 220
private val CompactWidthThreshold = 220.dp

/**
 * Снимок данных трека для предпросмотра мини-плеера.
 * При пустой очереди используется [Fallback] из дизайн-макетов.
 */
@Immutable
internal data class MiniPlayerPreviewTrack(
    val hasTrack: Boolean,
    val title: String,
    val artist: String,
    val artwork: String,
    val isPlaying: Boolean,
    val progress: Float,
) {
    companion object {
        const val FALLBACK_TITLE = "Название трека"
        const val FALLBACK_ARTIST = "Исполнитель"
        const val FALLBACK_PROGRESS = 0.35f

        val Fallback = MiniPlayerPreviewTrack(
            hasTrack = false,
            title = FALLBACK_TITLE,
            artist = FALLBACK_ARTIST,
            artwork = "",
            isPlaying = true,
            progress = FALLBACK_PROGRESS,
        )
    }
}

/**
 * Живое состояние предпросмотра мини-плеера.
 * Прогресс читается через [progressProvider] строго в фазе отрисовки Canvas (0 рекомпозиций на тик).
 */
@Stable
internal class MiniPlayerPreviewState(
    val track: MiniPlayerPreviewTrack,
    val atmosphere: CoverAtmosphere?,
    val progressProvider: () -> Float,
    val blurredImageBitmap: ImageBitmap? = atmosphere?.blurred?.asImageBitmap(),
) {
    companion object {
        val Fallback = MiniPlayerPreviewState(
            track = MiniPlayerPreviewTrack.Fallback,
            atmosphere = null,
            progressProvider = { MiniPlayerPreviewTrack.FALLBACK_PROGRESS },
            blurredImageBitmap = null,
        )

        fun fromNowPlaying(
            now: NowPlaying,
            positionMs: Long,
            atmosphere: CoverAtmosphere? = null,
        ): MiniPlayerPreviewState {
            val resolved = resolveMiniPlayerPreviewTrack(now, positionMs)
            val resolvedAtmosphere = if (resolved.hasTrack) atmosphere else null
            return MiniPlayerPreviewState(
                track = resolved,
                atmosphere = resolvedAtmosphere,
                progressProvider = { resolved.progress },
                blurredImageBitmap = resolvedAtmosphere?.blurred?.asImageBitmap(),
            )
        }
    }
}

/**
 * Преобразует реальное состояние плеера [NowPlaying] в снимок для предпросмотра
 * с автоматическим fallback при пустой очереди.
 */
internal fun resolveMiniPlayerPreviewTrack(
    now: NowPlaying,
    positionMs: Long,
): MiniPlayerPreviewTrack {
    if (now.id.isBlank()) return MiniPlayerPreviewTrack.Fallback
    val progress = if (now.duration > 0L) {
        (positionMs.toDouble() / now.duration.toDouble()).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    return MiniPlayerPreviewTrack(
        hasTrack = true,
        title = now.title.ifBlank { "Без названия" },
        artist = now.artist,
        artwork = now.artwork,
        isPlaying = now.playing || (now.buffering && now.playWhenReady),
        progress = progress,
    )
}

/**
 * Подключает живое состояние текущего трека из [PlaybackConnection] (обложка, название,
 * исполнитель, статус play/pause, плавный текущий прогресс и палитра обложки).
 * Может быть поднято один раз на уровне экрана/шторки и передано во все карточки [MiniPlayerPreview].
 */
@Composable
internal fun rememberMiniPlayerPreviewState(
    playback: PlaybackConnection?,
): MiniPlayerPreviewState {
    if (playback == null) return MiniPlayerPreviewState.Fallback

    val now by playback.playback.collectAsStateWithLifecycle()
    val position = playback.positionMs.collectAsStateWithLifecycle()
    val reduced = LocalReduceMotion.current
    val lifecycleStarted = rememberLifecycleStarted()
    val chromeVisible = LocalChromeContentVisible.current
    val seek = remember(now.id) { PlaybackSeekState() }
    val effectivePlaying = lifecycleStarted && now.id.isNotBlank() && now.playing && !now.buffering && !reduced
    val displayPosition = rememberPlaybackDisplayPosition(
        trackId = now.id,
        authoritativePosition = { position.value },
        playing = effectivePlaying && chromeVisible,
        playbackSpeed = now.playbackSpeed,
        durationMs = now.duration,
        seek = seek,
    )
    val atmosphere = rememberCoverAtmosphere(
        artwork = if (now.id.isNotBlank()) now.artwork else "",
        offline = LocalOffline.current,
        retainWhileLoading = true,
    )
    val track = remember(now.id, now.title, now.artist, now.artwork, now.playing, now.buffering, now.playWhenReady) {
        if (now.id.isBlank()) {
            MiniPlayerPreviewTrack.Fallback
        } else {
            MiniPlayerPreviewTrack(
                hasTrack = true,
                title = now.title.ifBlank { "Без названия" },
                artist = now.artist,
                artwork = now.artwork,
                isPlaying = now.playing || (now.buffering && now.playWhenReady),
                progress = 0f,
            )
        }
    }
    val hasTrack = track.hasTrack
    val activeAtmosphere = if (hasTrack) atmosphere else null
    // Кэшируем мягкий ImageBitmap один раз на весь экран/шторку, чтобы не размывать и не конвертировать Bitmap в каждой карточке.
    val blurredImageBitmap = rememberSoftBlurredBitmap(activeAtmosphere?.blurred, extraRadius = 4)
    val duration = now.duration
    return remember(track, activeAtmosphere, blurredImageBitmap, hasTrack, duration, displayPosition) {
        MiniPlayerPreviewState(
            track = track,
            atmosphere = activeAtmosphere,
            progressProvider = {
                if (!hasTrack) {
                    MiniPlayerPreviewTrack.FALLBACK_PROGRESS
                } else if (duration > 0L) {
                    (displayPosition.value.toDouble() / duration.toDouble()).coerceIn(0.0, 1.0).toFloat()
                } else {
                    0f
                }
            },
            blurredImageBitmap = blurredImageBitmap,
        )
    }
}

/**
 * Переиспользуемый компонент живого предпросмотра мини-плеера, подключённый к реальному [PlaybackConnection].
 * Все элементы управления внутри являются строго декоративными и не перехватывают нажатия у родительской карточки.
 */
@Composable
internal fun MiniPlayerPreview(
    config: MiniPlayerConfig,
    playback: PlaybackConnection?,
    modifier: Modifier = Modifier,
    overrides: MiniPlayerOverrides = MiniPlayerOverrides.None,
    compact: Boolean = false,
    artworkPainter: Painter? = null,
    artworkAccent: Color? = null,
) {
    val previewState = rememberMiniPlayerPreviewState(playback)
    MiniPlayerPreview(
        config = config,
        previewState = previewState,
        modifier = modifier,
        overrides = overrides,
        compact = compact,
        artworkPainter = artworkPainter,
        artworkAccent = artworkAccent,
    )
}

/**
 * Переиспользуемый компонент живого предпросмотра мини-плеера с общим [MiniPlayerPreviewState].
 * Поддерживает все 4 стиля, все комбинации параметров, живой морфинг параметров и точечные [overrides].
 * Кнопки управления внутри не имеют обработчиков касаний и не перехватывают клики у родительской карточки.
 */
@Composable
internal fun MiniPlayerPreview(
    config: MiniPlayerConfig,
    previewState: MiniPlayerPreviewState,
    modifier: Modifier = Modifier,
    overrides: MiniPlayerOverrides = MiniPlayerOverrides.None,
    compact: Boolean = false,
    artworkPainter: Painter? = null,
    artworkAccent: Color? = null,
) {
    val effective = remember(config, overrides) { config.applyOverrides(overrides) }
    val colorScheme = MaterialTheme.colorScheme
    val isDark = colorScheme.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current

    val defaultColors = remember(colorScheme, isDark) {
        resolveMiniPlayerColors(
            background = MiniPlayerBackground.DEFAULT,
            colorScheme = colorScheme,
            isDark = isDark,
            atmosphere = null,
            artworkAccent = null,
        )
    }
    val coverColorPalette = remember(colorScheme, isDark, previewState.atmosphere, artworkAccent) {
        resolveMiniPlayerColors(
            background = MiniPlayerBackground.COVER_COLOR,
            colorScheme = colorScheme,
            isDark = isDark,
            atmosphere = previewState.atmosphere,
            artworkAccent = artworkAccent,
        )
    }
    val coverBlurPalette = remember(colorScheme, isDark, previewState.atmosphere, artworkAccent) {
        resolveMiniPlayerColors(
            background = MiniPlayerBackground.COVER_BLUR,
            colorScheme = colorScheme,
            isDark = isDark,
            atmosphere = previewState.atmosphere,
            artworkAccent = artworkAccent,
        )
    }
    val targetColors = when (effective.background) {
        MiniPlayerBackground.DEFAULT -> defaultColors
        MiniPlayerBackground.COVER_COLOR -> coverColorPalette
        MiniPlayerBackground.COVER_BLUR -> coverBlurPalette
    }

    val colorSpec = BrandedMotion.screen<Color>(reduced)
    val defaultSurfaceColor by animateColorAsState(defaultColors.containerSurface, colorSpec, label = "mini-preview-default-surface")
    val blurFallbackSurface by animateColorAsState(coverBlurPalette.containerSurface, colorSpec, label = "mini-preview-blur-surface")
    val coverGrad0 by animateColorAsState(
        coverColorPalette.gradientColors?.getOrNull(0) ?: coverColorPalette.containerSurface,
        colorSpec,
        label = "mini-preview-grad-0",
    )
    val coverGrad1 by animateColorAsState(
        coverColorPalette.gradientColors?.getOrNull(1) ?: coverColorPalette.containerSurface,
        colorSpec,
        label = "mini-preview-grad-1",
    )
    val coverGrad2 by animateColorAsState(
        coverColorPalette.gradientColors?.getOrNull(2) ?: coverColorPalette.containerSurface,
        colorSpec,
        label = "mini-preview-grad-2",
    )
    val coverGradient = remember(coverGrad0, coverGrad1, coverGrad2) {
        listOf(coverGrad0, coverGrad1, coverGrad2)
    }
    val surfaceColor by animateColorAsState(targetColors.containerSurface, colorSpec, label = "mini-preview-surface")
    val borderColor by animateColorAsState(targetColors.borderColor, colorSpec, label = "mini-preview-border")
    val deck1Color by animateColorAsState(targetColors.deckLayer1Color, colorSpec, label = "mini-preview-deck-1")
    val deck2Color by animateColorAsState(targetColors.deckLayer2Color, colorSpec, label = "mini-preview-deck-2")
    val titleColor by animateColorAsState(targetColors.titleColor, colorSpec, label = "mini-preview-title")
    val artistColor by animateColorAsState(targetColors.artistColor, colorSpec, label = "mini-preview-artist")
    val controlColor by animateColorAsState(targetColors.controlColor, colorSpec, label = "mini-preview-controls")
    val progressColor by animateColorAsState(targetColors.progressColor, colorSpec, label = "mini-preview-progress")
    val progressTrackColor by animateColorAsState(targetColors.progressTrackColor, colorSpec, label = "mini-preview-progress-track")

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .testTag("mini-player-preview"),
        contentAlignment = Alignment.Center,
    ) {
        val isCompact = compact || maxWidth < CompactWidthThreshold
        val metrics = remember(effective.style, isCompact) {
            miniPlayerMetrics(effective.style, isCompact)
        }
        val targetCornerDp = remember(effective.cornerRadius, metrics.cardHeight, isCompact) {
            miniPlayerCornerRadiusDp(effective.cornerRadius, metrics.cardHeight, isCompact)
        }
        val animatedCornerDp by animateDpAsState(
            targetValue = targetCornerDp,
            animationSpec = BrandedMotion.screen(reduced),
            label = "mini-preview-corner-radius",
        )
        val containerShape = remember(animatedCornerDp) { RoundedCornerShape(animatedCornerDp) }
        val widthModifier = if (metrics.widthFraction < 1f) {
            Modifier.fillMaxWidth(metrics.widthFraction)
        } else {
            Modifier.fillMaxWidth()
        }

        if (effective.style == MiniPlayerStyle.DECK) {
            Box(
                modifier = widthModifier
                    .height(metrics.cardHeight + metrics.deckStep2)
                    .testTag("mini-player-preview-deck"),
                contentAlignment = Alignment.TopCenter,
            ) {
                // Нижняя карта колоды
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.deckInset2)
                        .offset(y = metrics.deckStep2)
                        .height(metrics.cardHeight)
                        .clip(containerShape)
                        .background(deck2Color)
                        .border(metrics.borderWidth, borderColor.copy(alpha = 0.62f), containerShape),
                )
                // Средняя карта колоды
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.deckInset1)
                        .offset(y = metrics.deckStep1)
                        .height(metrics.cardHeight)
                        .clip(containerShape)
                        .background(deck1Color)
                        .border(metrics.borderWidth, borderColor.copy(alpha = 0.80f), containerShape),
                )
                // Основная верхняя карта мини-плеера
                MiniPlayerPreviewCard(
                    config = effective,
                    metrics = metrics,
                    containerShape = containerShape,
                    previewState = previewState,
                    artworkPainter = artworkPainter,
                    surfaceColor = surfaceColor,
                    defaultSurfaceColor = defaultSurfaceColor,
                    coverGradientColors = coverGradient,
                    blurFallbackSurface = blurFallbackSurface,
                    borderColor = borderColor,
                    titleColor = titleColor,
                    artistColor = artistColor,
                    controlColor = controlColor,
                    progressColor = progressColor,
                    progressTrackColor = progressTrackColor,
                    progressFillAlpha = targetColors.progressFillAlpha,
                    isDark = isDark,
                    reducedMotion = reduced,
                    powerSave = powerSave,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            MiniPlayerPreviewCard(
                config = effective,
                metrics = metrics,
                containerShape = containerShape,
                previewState = previewState,
                artworkPainter = artworkPainter,
                surfaceColor = surfaceColor,
                defaultSurfaceColor = defaultSurfaceColor,
                coverGradientColors = coverGradient,
                blurFallbackSurface = blurFallbackSurface,
                borderColor = borderColor,
                titleColor = titleColor,
                artistColor = artistColor,
                controlColor = controlColor,
                progressColor = progressColor,
                progressTrackColor = progressTrackColor,
                progressFillAlpha = targetColors.progressFillAlpha,
                isDark = isDark,
                reducedMotion = reduced,
                powerSave = powerSave,
                modifier = widthModifier,
            )
        }
    }
}

@Composable
private fun MiniPlayerPreviewCard(
    config: MiniPlayerConfig,
    metrics: MiniPlayerMetrics,
    containerShape: Shape,
    previewState: MiniPlayerPreviewState,
    artworkPainter: Painter?,
    surfaceColor: Color,
    defaultSurfaceColor: Color,
    coverGradientColors: List<Color>,
    blurFallbackSurface: Color,
    borderColor: Color,
    titleColor: Color,
    artistColor: Color,
    controlColor: Color,
    progressColor: Color,
    progressTrackColor: Color,
    progressFillAlpha: Float,
    isDark: Boolean,
    reducedMotion: Boolean,
    powerSave: Boolean,
    modifier: Modifier = Modifier,
) {
    val coverVisible = config.coverShape != MiniPlayerCoverShape.HIDDEN
    val dpSpec = BrandedMotion.screen<Dp>(reducedMotion)
    val fadeSpec = if (reducedMotion) snap<Float>() else tween(PreviewIndicatorFadeMs, easing = LiquidEase)

    val startPadding by animateDpAsState(
        targetValue = if (coverVisible) metrics.startPadding else metrics.startPaddingNoCover,
        animationSpec = dpSpec,
        label = "mini-preview-start-padding",
    )
    val backgroundFillAlpha = animateFloatAsState(
        targetValue = if (config.progressIndicator == MiniPlayerProgressIndicator.BACKGROUND_FILL) 1f else 0f,
        animationSpec = fadeSpec,
        label = "mini-preview-fill-alpha",
    )
    val bottomLineAlpha = animateFloatAsState(
        targetValue = if (config.progressIndicator == MiniPlayerProgressIndicator.BOTTOM_LINE) 1f else 0f,
        animationSpec = fadeSpec,
        label = "mini-preview-bottom-line-alpha",
    )
    val showBackgroundFill by remember(config.progressIndicator) {
        derivedStateOf {
            config.progressIndicator == MiniPlayerProgressIndicator.BACKGROUND_FILL || backgroundFillAlpha.value > 0.001f
        }
    }
    val showBottomLine by remember(config.progressIndicator) {
        derivedStateOf {
            config.progressIndicator == MiniPlayerProgressIndicator.BOTTOM_LINE || bottomLineAlpha.value > 0.001f
        }
    }

    // Сохраняем последнюю видимую форму обложки, чтобы при сворачивании в HIDDEN углы не дёргались.
    var lastVisibleCoverShape by remember {
        mutableStateOf(
            if (config.coverShape == MiniPlayerCoverShape.HIDDEN) MiniPlayerCoverShape.CIRCLE else config.coverShape,
        )
    }
    if (config.coverShape != MiniPlayerCoverShape.HIDDEN) {
        lastVisibleCoverShape = config.coverShape
    }

    Box(
        modifier = modifier
            .height(metrics.cardHeight)
            .clip(containerShape)
            .background(surfaceColor)
            .testTag("mini-player-preview-card-${config.style.storageKey}"),
    ) {
        // 1. Фоновый слой с плавным кроссфейдом 300ms между DEFAULT / COVER_COLOR / COVER_BLUR
        MiniPlayerBackgroundLayer(
            background = config.background,
            defaultSurfaceColor = defaultSurfaceColor,
            coverGradientColors = coverGradientColors,
            blurFallbackSurface = blurFallbackSurface,
            blurredImageBitmap = previewState.blurredImageBitmap,
            coverLuminance = remember(previewState.atmosphere) {
                previewState.atmosphere?.playerPalette?.let { palette ->
                    maxOf(palette.base.luminance(), palette.upper.luminance() * 0.9f, palette.lower.luminance() * 0.9f)
                } ?: if (isDark) 0.25f else 0.72f
            },
            artworkPainter = artworkPainter,
            isDark = isDark,
            reducedMotion = reducedMotion,
            powerSave = powerSave,
            modifier = Modifier.matchParentSize(),
        )

        // 2. Индикатор прогресса «Заливка фона» с плавным появлением/исчезновением
        if (showBackgroundFill) {
            Canvas(
                Modifier
                    .matchParentSize()
                    .testTag("mini-player-preview-progress-fill"),
            ) {
                val fillAlpha = backgroundFillAlpha.value
                val fraction = previewState.progressProvider().coerceIn(0f, 1f)
                if (fraction > 0f && fillAlpha > 0.001f) {
                    val fillWidth = size.width * fraction
                    val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - fillWidth
                    drawRect(
                        color = progressColor.copy(alpha = progressFillAlpha * fillAlpha),
                        topLeft = Offset(left, 0f),
                        size = Size(fillWidth, size.height),
                    )
                }
            }
        }

        // 3. Основное содержимое строки (обложка с плавным сворачиванием + метаданные + декоративные кнопки)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = startPadding, end = metrics.endPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = coverVisible,
                enter = if (reducedMotion) {
                    EnterTransition.None
                } else {
                    fadeIn(tween(PreviewIndicatorFadeMs, easing = LiquidEase)) +
                        expandHorizontally(
                            animationSpec = BrandedMotion.screen(false),
                            expandFrom = Alignment.Start,
                        )
                },
                exit = if (reducedMotion) {
                    ExitTransition.None
                } else {
                    fadeOut(BrandedMotion.switch(false)) +
                        shrinkHorizontally(
                            animationSpec = BrandedMotion.screen(false),
                            shrinkTowards = Alignment.Start,
                        )
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MiniPlayerCoverSlot(
                        coverShape = lastVisibleCoverShape,
                        showRing = config.progressIndicator == MiniPlayerProgressIndicator.COVER_RING,
                        slotSize = metrics.coverSize,
                        roundedCornerDp = metrics.coverCornerRadius,
                        ringStrokeWidth = metrics.ringStrokeWidth,
                        ringInset = metrics.ringInset,
                        track = previewState.track,
                        artworkPainter = artworkPainter,
                        progressColor = progressColor,
                        progressTrackColor = progressTrackColor,
                        progressProvider = previewState.progressProvider,
                        reducedMotion = reducedMotion,
                    )
                    Spacer(Modifier.width(metrics.contentGap))
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = metrics.contentGap)
                    .testTag("mini-player-preview-metadata"),
                verticalArrangement = Arrangement.spacedBy(metrics.textSpacing),
            ) {
                Text(
                    text = previewState.track.title,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = metrics.titleSize,
                        lineHeight = metrics.titleLineHeight,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = titleColor,
                )
                if (previewState.track.artist.isNotBlank()) {
                    Text(
                        text = previewState.track.artist,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = metrics.artistSize,
                            lineHeight = metrics.artistLineHeight,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = artistColor,
                    )
                }
            }

            MiniPlayerControlsRow(
                style = config.style,
                isPlaying = previewState.track.isPlaying,
                metrics = metrics,
                tint = controlColor,
            )
        }

        // 4. Индикатор прогресса «Линия внизу» с плавным crossfade
        if (showBottomLine) {
            Canvas(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(metrics.bottomLineHeight)
                    .testTag("mini-player-preview-progress-bottom"),
            ) {
                val lineAlpha = bottomLineAlpha.value
                if (lineAlpha <= 0.001f) return@Canvas
                drawRect(
                    color = progressTrackColor.copy(alpha = progressTrackColor.alpha * lineAlpha),
                    topLeft = Offset.Zero,
                    size = size,
                )
                val fraction = previewState.progressProvider().coerceIn(0f, 1f)
                if (fraction > 0f) {
                    val fillWidth = size.width * fraction
                    val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - fillWidth
                    drawRect(
                        color = progressColor.copy(alpha = progressColor.alpha * lineAlpha),
                        topLeft = Offset(left, 0f),
                        size = Size(fillWidth, size.height),
                    )
                }
            }
        }

        // 5. Тонкая внешняя рамка поверх фоновых слоёв для аккуратного силуэта при любых фонах
        Box(
            Modifier
                .matchParentSize()
                .border(metrics.borderWidth, borderColor, containerShape),
        )
    }
}

@Composable
internal fun MiniPlayerBackgroundLayer(
    background: MiniPlayerBackground,
    defaultSurfaceColor: Color,
    coverGradientColors: List<Color>,
    blurFallbackSurface: Color,
    blurredImageBitmap: ImageBitmap?,
    coverLuminance: Float,
    artworkPainter: Painter?,
    isDark: Boolean,
    reducedMotion: Boolean,
    powerSave: Boolean,
    modifier: Modifier = Modifier,
) {
    Crossfade(
        targetState = background,
        modifier = modifier,
        animationSpec = if (reducedMotion) snap() else tween(PreviewBackgroundCrossfadeMs, easing = LiquidEase),
        label = "mini-preview-background-crossfade",
    ) { activeBackground ->
        when (activeBackground) {
            MiniPlayerBackground.DEFAULT -> {
                Box(Modifier.fillMaxSize().background(defaultSurfaceColor))
            }

            MiniPlayerBackground.COVER_COLOR -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val brush = Brush.linearGradient(
                                colors = coverGradientColors,
                                start = Offset.Zero,
                                end = Offset(size.width, size.height * 0.35f),
                            )
                            onDrawBehind { drawRect(brush) }
                        },
                )
            }

            MiniPlayerBackground.COVER_BLUR -> {
                val allowExtraBlur = !reducedMotion && !powerSave
                val lightFrostFilter = remember(isDark) {
                    if (isDark) {
                        val matrix = ColorMatrix().apply { setToSaturation(1.22f) }
                        ColorFilter.colorMatrix(matrix)
                    } else {
                        val matrix = ColorMatrix().apply { setToSaturation(1.28f) }
                        val values = matrix.values
                        val scale = 0.50f
                        val offset = 255f * 0.50f
                        for (row in 0..2) {
                            val base = row * 5
                            values[base] *= scale
                            values[base + 1] *= scale
                            values[base + 2] *= scale
                            values[base + 4] = offset
                        }
                        ColorFilter.colorMatrix(matrix)
                    }
                }
                Box(Modifier.fillMaxSize().background(blurFallbackSurface)) {
                    when {
                        blurredImageBitmap != null -> {
                            val imgModifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = 1.18f
                                    scaleY = 1.18f
                                }
                            Image(
                                bitmap = blurredImageBitmap,
                                contentDescription = null,
                                modifier = imgModifier,
                                contentScale = ContentScale.Crop,
                                colorFilter = lightFrostFilter,
                                filterQuality = FilterQuality.Medium,
                            )
                        }

                        artworkPainter != null -> {
                            val imgModifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = 1.18f
                                    scaleY = 1.18f
                                }
                                .then(
                                    if (allowExtraBlur) {
                                        Modifier.blur(14.dp, BlurredEdgeTreatment.Rectangle)
                                    } else {
                                        Modifier
                                    },
                                )
                            Image(
                                painter = artworkPainter,
                                contentDescription = null,
                                modifier = imgModifier,
                                contentScale = ContentScale.Crop,
                                colorFilter = lightFrostFilter,
                            )
                        }

                        else -> {
                            SyntheticBlurredCoverBackdrop(
                                isDark = isDark,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }

                    val scrimAlpha = remember(isDark, coverLuminance) {
                        if (isDark) coverScrimAlphas(coverLuminance).mid else 0.28f
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                if (isDark) {
                                    Color(0xFF0A0B0F).copy(alpha = scrimAlpha)
                                } else {
                                    Color(0xFFF7F8FA).copy(alpha = scrimAlpha)
                                },
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SyntheticBlurredCoverBackdrop(
    isDark: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) {
                onDrawBehind {}
            } else {
                val baseColor = if (isDark) Color(0xFF1E222B) else Color(0xFFD9DCE2)
                val blob1 = Brush.radialGradient(
                    colors = listOf(
                        (if (isDark) Color(0xFF505B72) else Color(0xFFAAB4C4)).copy(alpha = if (isDark) 0.72f else 0.85f),
                        Color.Transparent,
                    ),
                    center = Offset(w * if (isDark) 0.16f else 0.14f, h * if (isDark) 0.45f else 0.52f),
                    radius = maxOf(w * if (isDark) 0.44f else 0.40f, h * 1.6f),
                )
                val blob2 = Brush.radialGradient(
                    colors = listOf(
                        (if (isDark) Color(0xFF7B5752) else Color(0xFFF3E2DA)).copy(alpha = if (isDark) 0.62f else 0.92f),
                        Color.Transparent,
                    ),
                    center = Offset(w * if (isDark) 0.50f else 0.48f, h * if (isDark) 0.55f else 0.48f),
                    radius = maxOf(w * if (isDark) 0.42f else 0.40f, h * 1.5f),
                )
                val blob3 = Brush.radialGradient(
                    colors = listOf(
                        (if (isDark) Color(0xFF39485C) else Color(0xFFB5BCC8)).copy(alpha = if (isDark) 0.78f else 0.88f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.84f, h * if (isDark) 0.48f else 0.50f),
                    radius = maxOf(w * if (isDark) 0.46f else 0.42f, h * 1.6f),
                )
                onDrawBehind {
                    drawRect(baseColor)
                    drawRect(blob1)
                    drawRect(blob2)
                    drawRect(blob3)
                }
            }
        },
    )
}

@Composable
private fun MiniPlayerCoverSlot(
    coverShape: MiniPlayerCoverShape,
    showRing: Boolean,
    slotSize: Dp,
    roundedCornerDp: Dp,
    ringStrokeWidth: Dp,
    ringInset: Dp,
    track: MiniPlayerPreviewTrack,
    artworkPainter: Painter?,
    progressColor: Color,
    progressTrackColor: Color,
    progressProvider: () -> Float,
    reducedMotion: Boolean,
) {
    val isCircle = coverShape == MiniPlayerCoverShape.CIRCLE
    val dpSpec = BrandedMotion.screen<Dp>(reducedMotion)
    val floatSpec = if (reducedMotion) snap<Float>() else tween(PreviewIndicatorFadeMs, easing = LiquidEase)

    val animatedOuterCornerDp by animateDpAsState(
        targetValue = if (isCircle) slotSize / 2 else roundedCornerDp,
        animationSpec = dpSpec,
        label = "mini-preview-cover-corner",
    )
    val animatedRingInset by animateDpAsState(
        targetValue = if (showRing) ringInset else 0.dp,
        animationSpec = dpSpec,
        label = "mini-preview-ring-inset",
    )
    val animatedRingAlpha = animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = floatSpec,
        label = "mini-preview-ring-alpha",
    )
    val showRingOverlay by remember(showRing) {
        derivedStateOf { showRing || animatedRingAlpha.value > 0.001f }
    }
    val vinylCircleFactor = animateFloatAsState(
        targetValue = if (isCircle) 1f else 0f,
        animationSpec = BrandedMotion.screen(reducedMotion),
        label = "mini-preview-vinyl-factor",
    )
    val innerCornerDp = (animatedOuterCornerDp - animatedRingInset).coerceAtLeast(3.dp)
    val artworkShape = remember(innerCornerDp) { RoundedCornerShape(innerCornerDp) }

    Box(
        modifier = Modifier
            .size(slotSize)
            .testTag("mini-player-preview-cover"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(animatedRingInset)
                .clip(artworkShape),
            contentAlignment = Alignment.Center,
        ) {
            VinylPlaceholderCover(
                circularFraction = { vinylCircleFactor.value },
                modifier = Modifier.fillMaxSize(),
            )
            when {
                artworkPainter != null -> {
                    Image(
                        painter = artworkPainter,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }

                track.hasTrack && track.artwork.isNotBlank() -> {
                    val context = LocalContext.current
                    val offline = LocalOffline.current
                    val model = rememberArtworkModel(track.artwork, offline = offline)
                    val request = remember(model, context, reducedMotion) {
                        model?.let {
                            ImageRequest.Builder(context)
                                .data(it)
                                .crossfade(if (reducedMotion) 0 else BrandedMotion.CoverCrossfade)
                                .build()
                        }
                    }
                    if (request != null) {
                        AsyncImage(
                            model = request,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            error = ColorPainter(Color.Transparent),
                        )
                    }
                }
            }
        }

        if (showRingOverlay) {
            CoverProgressRing(
                cornerRadiusDp = animatedOuterCornerDp,
                strokeWidth = ringStrokeWidth,
                alpha = { animatedRingAlpha.value },
                activeColor = progressColor,
                trackColor = progressTrackColor,
                progressProvider = progressProvider,
                modifier = Modifier
                    .matchParentSize()
                    .testTag("mini-player-preview-progress-ring"),
            )
        }
    }
}

@Composable
internal fun CoverProgressRing(
    cornerRadiusDp: Dp,
    strokeWidth: Dp,
    alpha: () -> Float,
    activeColor: Color,
    trackColor: Color,
    progressProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val perimeterPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    Box(
        modifier.drawWithCache {
            val strokePx = strokeWidth.toPx()
            val halfStroke = strokePx / 2f
            val insetWidth = (size.width - strokePx).coerceAtLeast(1f)
            val insetHeight = (size.height - strokePx).coerceAtLeast(1f)
            val maxCorner = minOf(insetWidth, insetHeight) / 2f
            val corner = cornerRadiusDp.toPx().coerceIn(0f, maxCorner)
            val isCircle = corner >= maxCorner - 0.5f
            val trackStroke = Stroke(width = strokePx)
            val activeStroke = Stroke(width = strokePx, cap = StrokeCap.Round)
            val diameter = (size.minDimension - strokePx).coerceAtLeast(1f)
            val arcTopLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            val rectTopLeft = Offset(halfStroke, halfStroke)
            val rectSize = Size(insetWidth, insetHeight)
            val rectCorner = CornerRadius(corner, corner)
            val perimeterLength = if (isCircle) {
                0f
            } else {
                buildTopCenterRoundedRectPath(
                    path = perimeterPath,
                    left = halfStroke,
                    top = halfStroke,
                    right = halfStroke + insetWidth,
                    bottom = halfStroke + insetHeight,
                    radius = corner,
                )
                pathMeasure.setPath(perimeterPath, forceClosed = false)
                pathMeasure.length
            }

            onDrawBehind {
                val ringAlpha = alpha().coerceIn(0f, 1f)
                if (ringAlpha <= 0.001f) return@onDrawBehind
                val progress = progressProvider().coerceIn(0f, 1f)
                val effectiveTrack = trackColor.copy(alpha = trackColor.alpha * ringAlpha)
                val effectiveActive = activeColor.copy(alpha = activeColor.alpha * ringAlpha)

                if (isCircle) {
                    drawArc(
                        color = effectiveTrack,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = trackStroke,
                    )
                    if (progress > 0f) {
                        drawArc(
                            color = effectiveActive,
                            startAngle = -90f,
                            sweepAngle = 360f * progress,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = activeStroke,
                        )
                    }
                } else {
                    drawRoundRect(
                        color = effectiveTrack,
                        topLeft = rectTopLeft,
                        size = rectSize,
                        cornerRadius = rectCorner,
                        style = trackStroke,
                    )
                    if (progress > 0f && perimeterLength > 0f) {
                        segmentPath.rewind()
                        pathMeasure.getSegment(
                            startDistance = 0f,
                            stopDistance = perimeterLength * progress,
                            destination = segmentPath,
                            startWithMoveTo = true,
                        )
                        drawPath(
                            path = segmentPath,
                            color = effectiveActive,
                            style = activeStroke,
                        )
                    }
                }
            }
        },
    )
}

private fun buildTopCenterRoundedRectPath(
    path: Path,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radius: Float,
) {
    val r = radius.coerceIn(0f, minOf(right - left, bottom - top) / 2f)
    val midX = (left + right) / 2f
    path.reset()
    path.moveTo(midX, top)
    path.lineTo(right - r, top)
    if (r > 0f) {
        path.arcTo(Rect(right - 2f * r, top, right, top + 2f * r), -90f, 90f, false)
    }
    path.lineTo(right, bottom - r)
    if (r > 0f) {
        path.arcTo(Rect(right - 2f * r, bottom - 2f * r, right, bottom), 0f, 90f, false)
    }
    path.lineTo(left + r, bottom)
    if (r > 0f) {
        path.arcTo(Rect(left, bottom - 2f * r, left + 2f * r, bottom), 90f, 90f, false)
    }
    path.lineTo(left, top + r)
    if (r > 0f) {
        path.arcTo(Rect(left, top, left + 2f * r, top + 2f * r), 180f, 90f, false)
    }
    path.lineTo(midX, top)
}

/**
 * Векторная виниловая пластинка в стиле макетов (используется при пустой очереди или отсутствии обложки).
 */
@Composable
internal fun VinylPlaceholderCover(
    circular: Boolean,
    modifier: Modifier = Modifier,
) = VinylPlaceholderCover(
    circularFraction = if (circular) 1f else 0f,
    modifier = modifier,
)

@Composable
internal fun VinylPlaceholderCover(
    circularFraction: Float,
    modifier: Modifier = Modifier,
) = VinylPlaceholderCover(
    circularFraction = { circularFraction },
    modifier = modifier,
)

@Composable
internal fun VinylPlaceholderCover(
    circularFraction: () -> Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .testTag("mini-player-vinyl-fallback")
            .drawWithCache {
                val w = size.width
                val h = size.height
                val minDim = minOf(w, h)
                if (minDim <= 0f) {
                    onDrawBehind {}
                } else {
                    val sleeveBrush = Brush.linearGradient(
                        colors = listOf(Color(0xFF1F242C), Color(0xFF14171D)),
                        start = Offset.Zero,
                        end = Offset(w, h),
                    )
                    val discRatio = 0.44f + 0.06f * circularFraction().coerceIn(0f, 1f)
                    val discRadius = minDim * discRatio
                    val discCenter = Offset(w / 2f, h / 2f)
                    val discBrush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF282D36),
                            Color(0xFF111318),
                            Color(0xFF2B303A),
                            Color(0xFF121419),
                        ),
                        start = Offset(discCenter.x - discRadius, discCenter.y - discRadius),
                        end = Offset(discCenter.x + discRadius, discCenter.y + discRadius),
                    )
                    val sheenDiameter = discRadius * 1.62f
                    val sheenTopLeft = Offset(discCenter.x - sheenDiameter / 2f, discCenter.y - sheenDiameter / 2f)
                    val sheenSize = Size(sheenDiameter, sheenDiameter)
                    val sheenStroke = Stroke(width = discRadius * 0.14f, cap = StrokeCap.Round)
                    val grooveStroke = Stroke(width = (minDim * 0.016f).coerceAtLeast(0.6f))
                    onDrawBehind {
                        drawRect(brush = sleeveBrush)
                        drawCircle(brush = discBrush, radius = discRadius, center = discCenter)
                        drawArc(
                            color = Color.White.copy(alpha = 0.14f),
                            startAngle = -58f,
                            sweepAngle = 36f,
                            useCenter = false,
                            topLeft = sheenTopLeft,
                            size = sheenSize,
                            style = sheenStroke,
                        )
                        drawArc(
                            color = Color.White.copy(alpha = 0.10f),
                            startAngle = 122f,
                            sweepAngle = 36f,
                            useCenter = false,
                            topLeft = sheenTopLeft,
                            size = sheenSize,
                            style = sheenStroke,
                        )
                        for (factor in floatArrayOf(0.84f, 0.70f, 0.56f)) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.10f),
                                radius = discRadius * factor,
                                center = discCenter,
                                style = grooveStroke,
                            )
                        }
                        drawCircle(color = Color(0xFFD9534F), radius = discRadius * 0.27f, center = discCenter)
                        drawCircle(color = Color(0xFF15171C), radius = discRadius * 0.085f, center = discCenter)
                    }
                }
            },
    )
}

/**
 * Декоративная панель кнопок управления внутри превью.
 * Строго без clickable / pointerInput / IconButton, чтобы клики полностью проходили к родительской карточке.
 */
@Composable
private fun MiniPlayerControlsRow(
    style: MiniPlayerStyle,
    isPlaying: Boolean,
    metrics: MiniPlayerMetrics,
    tint: Color,
) {
    val primaryIcon = if (isPlaying) LiquidIcons.Pause else LiquidIcons.Play
    Row(
        modifier = Modifier.testTag("mini-player-preview-controls-${style.storageKey}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(metrics.controlGap),
    ) {
        when (style) {
            MiniPlayerStyle.CAPSULE, MiniPlayerStyle.MINIMAL -> {
                Icon(
                    imageVector = primaryIcon,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.playIconSize),
                    tint = tint,
                )
            }

            MiniPlayerStyle.STANDARD -> {
                Icon(
                    imageVector = LiquidIcons.Previous,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.skipIconSize),
                    tint = tint,
                )
                Icon(
                    imageVector = primaryIcon,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.playIconSize),
                    tint = tint,
                )
                Icon(
                    imageVector = LiquidIcons.Next,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.skipIconSize),
                    tint = tint,
                )
            }

            MiniPlayerStyle.DECK -> {
                Icon(
                    imageVector = primaryIcon,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.playIconSize),
                    tint = tint,
                )
                Icon(
                    imageVector = LiquidIcons.Next,
                    contentDescription = null,
                    modifier = Modifier.size(metrics.skipIconSize),
                    tint = tint,
                )
            }
        }
    }
}

@Immutable
internal data class MiniPlayerMetrics(
    val cardHeight: Dp,
    val widthFraction: Float,
    val coverSize: Dp,
    val coverCornerRadius: Dp,
    val ringStrokeWidth: Dp,
    val ringInset: Dp,
    val startPadding: Dp,
    val startPaddingNoCover: Dp,
    val endPadding: Dp,
    val contentGap: Dp,
    val textSpacing: Dp,
    val titleSize: TextUnit,
    val titleLineHeight: TextUnit,
    val artistSize: TextUnit,
    val artistLineHeight: TextUnit,
    val playIconSize: Dp,
    val skipIconSize: Dp,
    val controlGap: Dp,
    val bottomLineHeight: Dp,
    val borderWidth: Dp,
    val deckStep1: Dp,
    val deckStep2: Dp,
    val deckInset1: Dp,
    val deckInset2: Dp,
)

internal fun miniPlayerMetrics(
    style: MiniPlayerStyle,
    compact: Boolean,
    live: Boolean = false,
): MiniPlayerMetrics {
    val base = when {
        !compact -> when (style) {
            MiniPlayerStyle.CAPSULE -> MiniPlayerMetrics(
                cardHeight = 58.dp,
                widthFraction = 1f,
                coverSize = 40.dp,
                coverCornerRadius = 9.dp,
                ringStrokeWidth = 2.dp,
                ringInset = 3.5.dp,
                startPadding = 10.dp,
                startPaddingNoCover = 18.dp,
                endPadding = 16.dp,
                contentGap = 11.dp,
                textSpacing = 1.dp,
                titleSize = 14.sp,
                titleLineHeight = 18.sp,
                artistSize = 12.sp,
                artistLineHeight = 15.sp,
                playIconSize = 20.dp,
                skipIconSize = 17.dp,
                controlGap = 6.dp,
                bottomLineHeight = 3.dp,
                borderWidth = 1.dp,
                deckStep1 = 4.dp,
                deckStep2 = 8.dp,
                deckInset1 = 8.dp,
                deckInset2 = 16.dp,
            )

            MiniPlayerStyle.STANDARD -> MiniPlayerMetrics(
                cardHeight = 60.dp,
                widthFraction = 1f,
                coverSize = 40.dp,
                coverCornerRadius = 9.dp,
                ringStrokeWidth = 2.dp,
                ringInset = 3.5.dp,
                startPadding = 10.dp,
                startPaddingNoCover = 16.dp,
                endPadding = 12.dp,
                contentGap = 10.dp,
                textSpacing = 1.dp,
                titleSize = 14.sp,
                titleLineHeight = 18.sp,
                artistSize = 12.sp,
                artistLineHeight = 15.sp,
                playIconSize = 20.dp,
                skipIconSize = 17.dp,
                controlGap = 6.dp,
                bottomLineHeight = 3.dp,
                borderWidth = 1.dp,
                deckStep1 = 4.dp,
                deckStep2 = 8.dp,
                deckInset1 = 8.dp,
                deckInset2 = 16.dp,
            )

            MiniPlayerStyle.MINIMAL -> MiniPlayerMetrics(
                cardHeight = 46.dp,
                widthFraction = 1f,
                coverSize = 30.dp,
                coverCornerRadius = 7.dp,
                ringStrokeWidth = 1.8.dp,
                ringInset = 3.dp,
                startPadding = 9.dp,
                startPaddingNoCover = 15.dp,
                endPadding = 14.dp,
                contentGap = 9.dp,
                textSpacing = 0.dp,
                titleSize = 13.sp,
                titleLineHeight = 16.sp,
                artistSize = 11.sp,
                artistLineHeight = 14.sp,
                playIconSize = 17.dp,
                skipIconSize = 15.dp,
                controlGap = 5.dp,
                bottomLineHeight = 2.5.dp,
                borderWidth = 1.dp,
                deckStep1 = 4.dp,
                deckStep2 = 8.dp,
                deckInset1 = 8.dp,
                deckInset2 = 16.dp,
            )

            MiniPlayerStyle.DECK -> MiniPlayerMetrics(
                cardHeight = 58.dp,
                widthFraction = 1f,
                coverSize = 40.dp,
                coverCornerRadius = 9.dp,
                ringStrokeWidth = 2.dp,
                ringInset = 3.5.dp,
                startPadding = 10.dp,
                startPaddingNoCover = 16.dp,
                endPadding = 14.dp,
                contentGap = 10.dp,
                textSpacing = 1.dp,
                titleSize = 14.sp,
                titleLineHeight = 18.sp,
                artistSize = 12.sp,
                artistLineHeight = 15.sp,
                playIconSize = 19.dp,
                skipIconSize = 17.dp,
                controlGap = 6.dp,
                bottomLineHeight = 3.dp,
                borderWidth = 1.dp,
                deckStep1 = 4.dp,
                deckStep2 = 8.dp,
                deckInset1 = 8.dp,
                deckInset2 = 16.dp,
            )
        }

        else -> when (style) {
            MiniPlayerStyle.CAPSULE -> MiniPlayerMetrics(
                cardHeight = 42.dp,
                widthFraction = 1f,
                coverSize = 26.dp,
                coverCornerRadius = 6.dp,
                ringStrokeWidth = 1.6.dp,
                ringInset = 2.5.dp,
                startPadding = 7.dp,
                startPaddingNoCover = 11.dp,
                endPadding = 10.dp,
                contentGap = 6.dp,
                textSpacing = 0.dp,
                titleSize = 9.5.sp,
                titleLineHeight = 12.sp,
                artistSize = 8.sp,
                artistLineHeight = 10.sp,
                playIconSize = 14.dp,
                skipIconSize = 11.dp,
                controlGap = 3.dp,
                bottomLineHeight = 2.dp,
                borderWidth = 0.85.dp,
                deckStep1 = 3.dp,
                deckStep2 = 6.dp,
                deckInset1 = 6.dp,
                deckInset2 = 12.dp,
            )

            MiniPlayerStyle.STANDARD -> MiniPlayerMetrics(
                cardHeight = 44.dp,
                widthFraction = 1f,
                coverSize = 24.dp,
                coverCornerRadius = 6.dp,
                ringStrokeWidth = 1.5.dp,
                ringInset = 2.4.dp,
                startPadding = 6.dp,
                startPaddingNoCover = 10.dp,
                endPadding = 6.dp,
                contentGap = 5.dp,
                textSpacing = 0.dp,
                titleSize = 8.5.sp,
                titleLineHeight = 11.sp,
                artistSize = 7.sp,
                artistLineHeight = 9.sp,
                playIconSize = 12.dp,
                skipIconSize = 10.dp,
                controlGap = 2.dp,
                bottomLineHeight = 2.dp,
                borderWidth = 0.85.dp,
                deckStep1 = 3.dp,
                deckStep2 = 6.dp,
                deckInset1 = 6.dp,
                deckInset2 = 12.dp,
            )

            MiniPlayerStyle.MINIMAL -> MiniPlayerMetrics(
                cardHeight = 34.dp,
                widthFraction = 0.86f,
                coverSize = 20.dp,
                coverCornerRadius = 5.dp,
                ringStrokeWidth = 1.4.dp,
                ringInset = 2.2.dp,
                startPadding = 6.dp,
                startPaddingNoCover = 9.dp,
                endPadding = 8.dp,
                contentGap = 5.dp,
                textSpacing = 0.dp,
                titleSize = 8.5.sp,
                titleLineHeight = 10.5.sp,
                artistSize = 7.sp,
                artistLineHeight = 9.sp,
                playIconSize = 12.dp,
                skipIconSize = 10.dp,
                controlGap = 2.dp,
                bottomLineHeight = 2.dp,
                borderWidth = 0.85.dp,
                deckStep1 = 3.dp,
                deckStep2 = 6.dp,
                deckInset1 = 6.dp,
                deckInset2 = 12.dp,
            )

            MiniPlayerStyle.DECK -> MiniPlayerMetrics(
                cardHeight = 42.dp,
                widthFraction = 1f,
                coverSize = 24.dp,
                coverCornerRadius = 6.dp,
                ringStrokeWidth = 1.5.dp,
                ringInset = 2.4.dp,
                startPadding = 6.dp,
                startPaddingNoCover = 10.dp,
                endPadding = 7.dp,
                contentGap = 5.dp,
                textSpacing = 0.dp,
                titleSize = 9.sp,
                titleLineHeight = 11.5.sp,
                artistSize = 7.5.sp,
                artistLineHeight = 9.5.sp,
                playIconSize = 13.dp,
                skipIconSize = 11.dp,
                controlGap = 3.dp,
                bottomLineHeight = 2.dp,
                borderWidth = 0.85.dp,
                deckStep1 = 3.dp,
                deckStep2 = 6.dp,
                deckInset1 = 6.dp,
                deckInset2 = 12.dp,
            )
        }
    }
    return if (live && !compact) base.enlargedForLive(style) else base
}

private fun MiniPlayerMetrics.enlargedForLive(style: MiniPlayerStyle): MiniPlayerMetrics = when (style) {
    MiniPlayerStyle.CAPSULE -> copy(
        cardHeight = 66.dp,
        coverSize = 46.dp,
        coverCornerRadius = 11.dp,
        startPadding = 11.dp,
        contentGap = 12.dp,
        titleSize = 15.sp,
        titleLineHeight = 19.sp,
        artistSize = 12.5.sp,
        artistLineHeight = 16.sp,
        playIconSize = 22.dp,
        skipIconSize = 18.dp,
    )
    MiniPlayerStyle.STANDARD -> copy(
        cardHeight = 68.dp,
        coverSize = 46.dp,
        coverCornerRadius = 11.dp,
        startPadding = 11.dp,
        contentGap = 11.dp,
        titleSize = 15.sp,
        titleLineHeight = 19.sp,
        artistSize = 12.5.sp,
        artistLineHeight = 16.sp,
        playIconSize = 22.dp,
        skipIconSize = 18.dp,
    )
    MiniPlayerStyle.MINIMAL -> copy(
        cardHeight = 52.dp,
        coverSize = 34.dp,
        coverCornerRadius = 8.dp,
        startPadding = 10.dp,
        contentGap = 10.dp,
        titleSize = 13.5.sp,
        titleLineHeight = 17.sp,
        artistSize = 11.5.sp,
        artistLineHeight = 14.5.sp,
        playIconSize = 18.dp,
        skipIconSize = 16.dp,
    )
    MiniPlayerStyle.DECK -> copy(
        cardHeight = 64.dp,
        coverSize = 44.dp,
        coverCornerRadius = 10.dp,
        startPadding = 11.dp,
        contentGap = 11.dp,
        titleSize = 14.5.sp,
        titleLineHeight = 18.5.sp,
        artistSize = 12.5.sp,
        artistLineHeight = 15.5.sp,
        playIconSize = 21.dp,
        skipIconSize = 18.dp,
    )
}

/**
 * Вычисляет числовой радиус углов контейнера в Dp для плавной анимации морфинга.
 */
internal fun miniPlayerCornerRadiusDp(
    cornerRadius: MiniPlayerCornerRadius,
    cardHeight: Dp,
    compact: Boolean = false,
): Dp = when (cornerRadius) {
    MiniPlayerCornerRadius.NONE -> 0.dp
    MiniPlayerCornerRadius.SOFT -> if (compact) 6.dp else 8.dp
    MiniPlayerCornerRadius.ROUNDED -> if (compact) 11.dp else 16.dp
    MiniPlayerCornerRadius.PILL -> cardHeight / 2f
}

internal fun miniPlayerContainerShape(
    cornerRadius: MiniPlayerCornerRadius,
    compact: Boolean = false,
): Shape = when (cornerRadius) {
    MiniPlayerCornerRadius.NONE -> RoundedCornerShape(0.dp)
    MiniPlayerCornerRadius.SOFT -> RoundedCornerShape(if (compact) 6.dp else 8.dp)
    MiniPlayerCornerRadius.ROUNDED -> RoundedCornerShape(if (compact) 11.dp else 16.dp)
    MiniPlayerCornerRadius.PILL -> RoundedCornerShape(percent = 50)
}

@Immutable
internal data class MiniPlayerResolvedColors(
    val containerSurface: Color,
    val gradientColors: List<Color>?,
    val borderColor: Color,
    val deckLayer1Color: Color,
    val deckLayer2Color: Color,
    val titleColor: Color,
    val artistColor: Color,
    val controlColor: Color,
    val progressColor: Color,
    val progressTrackColor: Color,
    val progressFillAlpha: Float,
)

internal fun resolveMiniPlayerColors(
    background: MiniPlayerBackground,
    colorScheme: ColorScheme,
    isDark: Boolean,
    atmosphere: CoverAtmosphere?,
    artworkAccent: Color? = null,
): MiniPlayerResolvedColors {
    val defaultSurface = if (isDark) colorScheme.surfaceContainerHigh else colorScheme.surface
    return when (background) {
        MiniPlayerBackground.DEFAULT -> {
            val border = colorScheme.onSurface.copy(alpha = if (isDark) 0.16f else 0.15f)
            val deck1 = if (isDark) colorScheme.surfaceContainer else lerp(defaultSurface, colorScheme.onSurface, 0.04f)
            val deck2 = if (isDark) colorScheme.surfaceContainerLow else lerp(defaultSurface, colorScheme.onSurface, 0.08f)
            MiniPlayerResolvedColors(
                containerSurface = defaultSurface,
                gradientColors = null,
                borderColor = border,
                deckLayer1Color = deck1,
                deckLayer2Color = deck2,
                titleColor = colorScheme.onSurface,
                artistColor = colorScheme.onSurfaceVariant,
                controlColor = colorScheme.onSurface,
                progressColor = colorScheme.primary,
                progressTrackColor = colorScheme.primary.copy(alpha = if (isDark) 0.22f else 0.16f),
                progressFillAlpha = if (isDark) 0.24f else 0.16f,
            )
        }

        MiniPlayerBackground.COVER_COLOR -> {
            val palette = atmosphere?.playerPalette
            val stops = when {
                palette != null -> {
                    val base = palette.base.toneForMiniPlayer(isDark, glow = false)
                    val upper = palette.upper.toneForMiniPlayer(isDark, glow = true)
                    val lower = palette.lower.toneForMiniPlayer(isDark, glow = true)
                    val blend = if (isDark) 0.70f else 0.56f
                    val s0 = ensureReadableSurfaceLuminance(lerp(defaultSurface, base, blend), isDark)
                    val s1 = ensureReadableSurfaceLuminance(lerp(defaultSurface, upper, blend * 0.92f), isDark)
                    val s2 = ensureReadableSurfaceLuminance(lerp(defaultSurface, lower, blend), isDark)
                    listOf(s0, s1, s2)
                }

                artworkAccent != null -> {
                    val toned = artworkAccent.toneForMiniPlayer(isDark, glow = false)
                    val glow = artworkAccent.toneForMiniPlayer(isDark, glow = true)
                    val s0 = ensureReadableSurfaceLuminance(lerp(defaultSurface, toned, if (isDark) 0.68f else 0.52f), isDark)
                    val s1 = ensureReadableSurfaceLuminance(lerp(defaultSurface, glow, if (isDark) 0.54f else 0.42f), isDark)
                    listOf(s0, s1, s0)
                }

                else -> {
                    if (isDark) {
                        listOf(Color(0xFF242E3F), Color(0xFF332B29), Color(0xFF3A262D))
                    } else {
                        listOf(Color(0xFFDCE3EE), Color(0xFFF3E6DC), Color(0xFFECD2D0))
                    }
                }
            }
            val representative = stops[1]
            val preferredInk = if (isDark) Color(0xFFF7F8FA) else Color(0xFF15171C)
            val titleInk = contrastInk(representative, preferredInk)
            val artistInk = titleInk.copy(alpha = if (isDark) 0.80f else 0.76f)
            val progressAccent = resolveCoverProgressAccent(
                representativeSurface = representative,
                isDark = isDark,
                atmosphere = atmosphere,
                artworkAccent = artworkAccent,
                fallbackPrimary = colorScheme.primary,
            )
            val border = titleInk.copy(alpha = if (isDark) 0.18f else 0.14f)
            val deck1 = lerp(stops[0], if (isDark) Color.Black else Color.White, 0.16f)
            val deck2 = lerp(stops[0], if (isDark) Color.Black else Color.White, 0.30f)
            MiniPlayerResolvedColors(
                containerSurface = stops[0],
                gradientColors = stops,
                borderColor = border,
                deckLayer1Color = deck1,
                deckLayer2Color = deck2,
                titleColor = titleInk,
                artistColor = artistInk,
                controlColor = titleInk,
                progressColor = progressAccent,
                progressTrackColor = titleInk.copy(alpha = 0.18f),
                progressFillAlpha = if (isDark) 0.24f else 0.17f,
            )
        }

        MiniPlayerBackground.COVER_BLUR -> {
            val fallbackSurface = atmosphere?.playerPalette?.base?.toneForMiniPlayer(isDark, glow = false)
                ?: if (isDark) Color(0xFF1E222B) else Color(0xFFDCE0E6)
            val titleInk = if (isDark) Color(0xFFFFFDF7) else Color(0xFF14151A)
            val artistInk = titleInk.copy(alpha = if (isDark) 0.84f else 0.80f)
            val progressAccent = if (isDark) {
                atmosphere?.accent?.let { lerp(it, Color.White, 0.30f) } ?: colorScheme.primary
            } else {
                colorScheme.primary
            }
            val border = titleInk.copy(alpha = if (isDark) 0.20f else 0.18f)
            val deck1 = lerp(fallbackSurface, if (isDark) Color(0xFF0A0B0F) else Color.White, 0.24f)
            val deck2 = lerp(fallbackSurface, if (isDark) Color(0xFF0A0B0F) else Color.White, 0.42f)
            MiniPlayerResolvedColors(
                containerSurface = fallbackSurface,
                gradientColors = null,
                borderColor = border,
                deckLayer1Color = deck1,
                deckLayer2Color = deck2,
                titleColor = titleInk,
                artistColor = artistInk,
                controlColor = titleInk,
                progressColor = progressAccent,
                progressTrackColor = titleInk.copy(alpha = 0.20f),
                progressFillAlpha = if (isDark) 0.26f else 0.18f,
            )
        }
    }
}

private fun resolveCoverProgressAccent(
    representativeSurface: Color,
    isDark: Boolean,
    atmosphere: CoverAtmosphere?,
    artworkAccent: Color?,
    fallbackPrimary: Color,
): Color {
    val seed = when {
        artworkAccent != null -> artworkAccent
        atmosphere != null -> if (isDark) atmosphere.accent else atmosphere.playerPalette.base
        else -> fallbackPrimary
    }
    val tuned = if (isDark) {
        if (seed.luminance() < 0.35f) lerp(seed, Color.White, 0.35f) else seed
    } else {
        if (seed.luminance() > 0.25f) lerp(seed, Color(0xFF15171C), 0.42f) else seed
    }
    val a = maxOf(representativeSurface.luminance(), tuned.luminance()) + 0.05f
    val b = minOf(representativeSurface.luminance(), tuned.luminance()) + 0.05f
    return if (a / b >= 3.0f) tuned else contrastInk(representativeSurface, tuned)
}

private fun ensureReadableSurfaceLuminance(color: Color, isDark: Boolean): Color {
    val lum = color.luminance()
    return when {
        isDark && lum > 0.18f -> lerp(color, Color(0xFF14151A), ((lum - 0.18f) / 0.35f).coerceIn(0.20f, 0.62f))
        !isDark && lum < 0.52f -> lerp(color, Color(0xFFF6F7FA), ((0.52f - lum) / 0.42f).coerceIn(0.20f, 0.62f))
        else -> color
    }
}

private fun Color.toneForMiniPlayer(dark: Boolean, glow: Boolean): Color {
    val srgb = convert(ColorSpaces.Srgb)
    val r = srgb.red
    val g = srgb.green
    val b = srgb.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val hue = when {
        delta <= 1e-5f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val rawSat = if (max <= 1e-5f) 0f else delta / max
    val rawVal = max
    val saturated = rawSat >= 0.06f
    val saturation = if (!saturated) rawSat else if (dark) {
        (rawSat * 1.18f).coerceIn(0.16f, 0.88f)
    } else {
        (rawSat * 0.68f).coerceIn(0.22f, 0.58f)
    }
    val value = if (dark) {
        if (!saturated) {
            if (glow) rawVal.coerceIn(0.18f, 0.30f) else rawVal.coerceIn(0.14f, 0.24f)
        } else {
            if (glow) rawVal.coerceIn(0.28f, 0.52f) else rawVal.coerceIn(0.20f, 0.40f)
        }
    } else {
        if (!saturated) {
            if (glow) rawVal.coerceIn(0.84f, 0.94f) else rawVal.coerceIn(0.78f, 0.88f)
        } else {
            if (glow) rawVal.coerceIn(0.84f, 0.94f) else rawVal.coerceIn(0.80f, 0.90f)
        }
    }
    var result = Color.hsv(hue, saturation, value)
    if (!dark) {
        var guard = 0
        while (result.luminance() < 0.34f && guard < 4) {
            result = lerp(result, Color(0xFFFCFCFA), 0.22f)
            guard++
        }
    }
    return result
}
