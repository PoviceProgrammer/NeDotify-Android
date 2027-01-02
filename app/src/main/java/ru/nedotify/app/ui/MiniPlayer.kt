package ru.nedotify.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.data.GestureSlot
import ru.nedotify.app.data.artworkModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.rememberBrandedIndication
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val MiniControlSize = 48.dp
private const val MiniArtworkFadeMs = BrandedMotion.CoverCrossfade

/** Artwork and transport don't observe playback position ticks. */
@Composable
internal fun MiniPlayer(
    model: PlaybackConnection,
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: (() -> Unit)?,
    onQueue: () -> Unit,
    config: MiniPlayerConfig,
) {
    if (now.id.isBlank()) return
    val position = model.positionMs.collectAsStateWithLifecycle()
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue, { position.value }, model::seek,
        config, model::previous, model::next, onSwipePrevious = model::previousTrack)
}

/** The same layout drives native interaction and screenshot fixtures. */
@Composable
internal fun MiniPlayerBar(
    now: NowPlaying,
    position: Long,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    onSeek: (Long) -> Unit = {},
    onQueue: (() -> Unit)? = null,
    artworkAccent: Color? = null,
    config: MiniPlayerConfig = MiniPlayerConfig(),
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue, { position }, onSeek,
        config, onPrevious, onNext, modifier, artworkPainter, artworkAccent)
}

@Composable
private fun MiniPlayerLayout(
    now: NowPlaying,
    favorite: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onLike: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    position: () -> Long,
    onSeek: (Long) -> Unit,
    config: MiniPlayerConfig,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    artworkAccent: Color? = null,
    onSwipePrevious: () -> Unit = onPrevious,
) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.background.luminance() < 0.5f
    val reduced = LocalReduceMotion.current
    val compact = LocalScrollChromeProgress.current
    val metrics = miniPlayerMetrics(config.style, compact = false, live = true)
    val cardHeight = metrics.cardHeight.coerceAtLeast(52.dp)
    val collapsibleHeight = (cardHeight - MiniControlSize).coerceAtMost(10.dp)
    val cover = rememberMiniArtwork(if (artworkPainter == null) now.artwork else "", metrics.coverSize)
    val atmosphere = cover?.atmosphere
    val dominant = artworkAccent ?: atmosphere?.accent ?: scheme.primary
    val palette = remember(config.background, scheme, isDark, atmosphere, artworkAccent) {
        resolveMiniPlayerColors(config.background, scheme, isDark, atmosphere, artworkAccent)
    }
    val colorMotion = if (reduced) snap() else tween<Color>(MiniArtworkFadeMs, easing = LiquidEase)
    val accent = animateColorAsState(dominant, colorMotion, label = "mini-progress-accent")
    val shape = miniPlayerContainerShape(config.cornerRadius)
    val coverVisible = config.coverShape != MiniPlayerCoverShape.HIDDEN
    val deck = config.style == MiniPlayerStyle.DECK
    val seek = remember(now.id) { PlaybackSeekState() }
    ObservePlaybackSeek(seek, position)
    val displayPosition = rememberPlaybackDisplayPosition(
        now.id,
        position,
        now.playing && !now.buffering,
        now.playbackSpeed,
        now.duration,
        seek,
        active = LocalChromeContentVisible.current &&
            (config.progressIndicator != MiniPlayerProgressIndicator.NONE || seek.overridePosition != null),
    )
    val openInteraction = remember { MutableInteractionSource() }
    var menuOpen by remember(now.id) { mutableStateOf(false) }
    val gestures = LocalGestureSettings.current
    val gestureActions = playerGestureActions(now, onSwipePrevious, onNext, onToggle, onLike)
    val seekStrip = if (now.duration > 0) 16 else 0
    val swipe = rememberActionSwipe(now.id, gestures[GestureSlot.MINI_LEFT], gestures[GestureSlot.MINI_RIGHT], gestureActions,
        seekStrip, retainOffsetOnTargetChange = true)
    val coverTaps = rememberArtworkTaps(now.id, gestureActions, onSingle = onOpen, onLongPress = { menuOpen = true })
    val progressFraction: () -> Float = {
        if (now.duration > 0) {
            ((seek.overridePosition ?: displayPosition.value).toDouble() / now.duration)
                .coerceIn(0.0, 1.0).toFloat()
        } else 0f
    }
    // Keep the outer chrome height and Row/ChromeGlass measurement stable while visually collapsing from the top edge.
    val collapseClipPath = remember { Path() }
    val cornerShape = shape as? CornerBasedShape
    val collapseBorderColor = if (config.background == MiniPlayerBackground.DEFAULT) {
        scheme.onSurface.copy(alpha = if (isDark) .11f else .09f)
    } else {
        palette.borderColor
    }
    fun Modifier.collapseTopInset(borderColor: Color, borderWidth: Dp): Modifier =
        if (compact == null || cornerShape == null) {
            this
        } else {
            drawWithContent {
                val inset = (collapsibleHeight.toPx() * compact.value.coerceIn(0f, 1f))
                    .coerceIn(0f, (size.height - 1f).coerceAtLeast(0f))
                if (inset <= 0.5f) {
                    drawContent()
                    return@drawWithContent
                }
                val h = size.height - inset
                val maxR = (minOf(size.width, h) / 2f).coerceAtLeast(0f)
                val tl = cornerShape.topStart.toPx(size, this).coerceAtMost(maxR)
                val tr = cornerShape.topEnd.toPx(size, this).coerceAtMost(maxR)
                val br = cornerShape.bottomEnd.toPx(size, this).coerceAtMost(maxR)
                val bl = cornerShape.bottomStart.toPx(size, this).coerceAtMost(maxR)
                collapseClipPath.rewind()
                collapseClipPath.addRoundRect(
                    RoundRect(
                        left = 0f,
                        top = inset,
                        right = size.width,
                        bottom = size.height,
                        topLeftCornerRadius = CornerRadius(tl, tl),
                        topRightCornerRadius = CornerRadius(tr, tr),
                        bottomRightCornerRadius = CornerRadius(br, br),
                        bottomLeftCornerRadius = CornerRadius(bl, bl),
                    ),
                )
                clipPath(collapseClipPath) {
                    this@drawWithContent.drawContent()
                }
                val strokePx = borderWidth.toPx()
                val halfStroke = strokePx / 2f
                val borderMaxR = ((minOf(size.width, h) - strokePx) / 2f).coerceAtLeast(0f)
                collapseClipPath.rewind()
                collapseClipPath.addRoundRect(
                    RoundRect(
                        left = halfStroke,
                        top = inset + halfStroke,
                        right = size.width - halfStroke,
                        bottom = size.height - halfStroke,
                        topLeftCornerRadius = CornerRadius((tl - halfStroke).coerceIn(0f, borderMaxR)),
                        topRightCornerRadius = CornerRadius((tr - halfStroke).coerceIn(0f, borderMaxR)),
                        bottomRightCornerRadius = CornerRadius((br - halfStroke).coerceIn(0f, borderMaxR)),
                        bottomLeftCornerRadius = CornerRadius((bl - halfStroke).coerceIn(0f, borderMaxR)),
                    ),
                )
                drawPath(collapseClipPath, borderColor, style = Stroke(strokePx))
            }
        }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxWidth(if (config.style == MiniPlayerStyle.MINIMAL) 0.86f else 1f)
            .testTag("liquid-mini-player")) {
            if (deck) {
                Box(Modifier.matchParentSize().padding(start = metrics.deckInset2, end = metrics.deckInset2,
                    top = metrics.deckStep2).collapseTopInset(palette.borderColor, metrics.borderWidth)
                    .background(palette.deckLayer2Color, shape)
                    .border(metrics.borderWidth, palette.borderColor, shape).testTag("liquid-mini-deck-back"))
                Box(Modifier.matchParentSize().padding(start = metrics.deckInset1, end = metrics.deckInset1,
                    top = metrics.deckStep1, bottom = metrics.deckStep2 - metrics.deckStep1)
                    .collapseTopInset(palette.borderColor, metrics.borderWidth)
                    .background(palette.deckLayer1Color, shape).border(metrics.borderWidth, palette.borderColor, shape))
            }
            Box(Modifier.fillMaxWidth().padding(bottom = if (deck) metrics.deckStep2 else 0.dp)
                .collapseTopInset(collapseBorderColor, 1.dp)
                .clip(shape).then(swipe.modifier).miniPlayerSeek(now.duration, displayPosition, seek, onSeek,
                    stripHeightDp = if (swipe.available) seekStrip else 0)) {
                MiniPlayerSurface(config.background, shape, palette, isDark, atmosphere, artworkPainter,
                    Modifier.matchParentSize().testTag("liquid-mini-surface"))
                if (config.progressIndicator == MiniPlayerProgressIndicator.BACKGROUND_FILL) {
                    MiniPlayerProgressStrip(Modifier.matchParentSize().testTag("liquid-mini-progress-fill"),
                        { accent.value.copy(alpha = palette.progressFillAlpha) }, progressFraction)
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = cardHeight).graphicsLayer {
                        translationX = swipe.offset.value * .65f
                        translationY = if (compact == null) 0f else collapsibleHeight.toPx() * compact.value.coerceIn(0f, 1f) * .5f
                    }.padding(start = if (coverVisible) metrics.startPadding else metrics.startPaddingNoCover, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = MiniControlSize)
                            .clip(RoundedCornerShape(12.dp)).testTag("liquid-mini-open").combinedClickable(
                                interactionSource = openInteraction,
                                indication = rememberBrandedIndication(),
                                role = Role.Button,
                                onClickLabel = "Открыть плеер",
                                onLongClickLabel = "Действия с текущим треком",
                                onLongClick = { menuOpen = true },
                                onClick = onOpen,
                            ),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (coverVisible) {
                                val ring = config.progressIndicator == MiniPlayerProgressIndicator.COVER_RING
                                val radius = if (config.coverShape == MiniPlayerCoverShape.CIRCLE) metrics.coverSize / 2f
                                    else metrics.coverCornerRadius
                                val inset = if (ring) metrics.ringInset else 0.dp
                                val coverShape = if (config.coverShape == MiniPlayerCoverShape.CIRCLE) CircleShape
                                    else RoundedCornerShape((radius - inset).coerceAtLeast(0.dp))
                                Box(Modifier.size(metrics.coverSize)) {
                                    Box(Modifier.fillMaxSize().padding(inset).sharedPlayerArtwork(now.id)
                                        .clip(coverShape).then(coverTaps).testTag("liquid-mini-artwork")) {
                                        MiniCover(cover, artworkPainter, Modifier.fillMaxSize())
                                    }
                                    if (ring) {
                                        CoverProgressRing(radius, metrics.ringStrokeWidth, { 1f }, palette.progressColor,
                                            palette.progressTrackColor, progressFraction,
                                            Modifier.matchParentSize().testTag("liquid-mini-progress-ring"))
                                    }
                                }
                            }
                            LiquidSwap(now, Modifier.weight(1f).padding(start = if (coverVisible) metrics.contentGap else 0.dp, end = 4.dp)
                                .sharedPlayerTitle(now.id), label = "mini-track", direction = ::playerTrackDirection,
                                contentKey = { Triple(it.id, it.title, it.artist) },
                                motion = { from, to -> if (playerTrackDirection(from, to) == 0) LiquidTransition.Fade else LiquidTransition.Slide },
                                resize = true) { track ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("liquid-mini-metadata")) {
                                    Text(track.title.ifBlank { "Без названия" }, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium.copy(
                                            fontSize = metrics.titleSize, lineHeight = metrics.titleLineHeight),
                                        fontWeight = FontWeight.SemiBold, color = palette.titleColor)
                                    if (track.artist.isNotBlank()) {
                                        Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = metrics.artistSize, lineHeight = metrics.artistLineHeight), color = palette.artistColor)
                                    }
                                }
                            }
                        }
                        MiniTrackMenu(now, favorite, menuOpen, { menuOpen = false }, onOpen, onLike, onQueue)
                    }
                    if (config.style == MiniPlayerStyle.CAPSULE) {
                        FavoriteButton(favorite, { onLike?.invoke() }, Modifier.testTag("liquid-mini-favorite"), enabled = onLike != null,
                            unselectedTint = palette.controlColor, unselectedIcon = LiquidIcons.Favorite, gentle = true)
                    }
                    if (config.style == MiniPlayerStyle.STANDARD) {
                        IconButton(onPrevious, modifier = Modifier.size(MiniControlSize)) {
                            Icon(LiquidIcons.Previous, "Предыдущий трек", Modifier.size(metrics.skipIconSize), tint = palette.controlColor)
                        }
                    }
                    MiniPlayPause(now, onToggle, palette.controlColor, metrics.playIconSize)
                    if (config.style == MiniPlayerStyle.STANDARD || deck) {
                        IconButton(onNext, modifier = Modifier.size(MiniControlSize), enabled = now.canSkipNext) {
                            Icon(LiquidIcons.Next, "Следующий трек", Modifier.size(metrics.skipIconSize),
                                tint = palette.controlColor.copy(alpha = if (now.canSkipNext) 1f else .38f))
                        }
                    }
                }
                if (config.progressIndicator == MiniPlayerProgressIndicator.BOTTOM_LINE) {
                    MiniPlayerProgressStrip(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(metrics.bottomLineHeight)
                        .background(palette.progressTrackColor).testTag("liquid-mini-progress-bottom"),
                        { palette.progressColor }, progressFraction)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerSurface(
    background: MiniPlayerBackground,
    shape: Shape,
    palette: MiniPlayerResolvedColors,
    isDark: Boolean,
    atmosphere: CoverAtmosphere?,
    artworkPainter: Painter?,
    modifier: Modifier,
) {
    val glassStyle = LocalGlassStyle.current
    val glassOn = LocalGlass.current && glassStyle.enabled
    val scheme = MaterialTheme.colorScheme
    if (background == MiniPlayerBackground.DEFAULT) {
        ChromeGlass(0.dp, modifier, shape = shape) {}
    } else {
        val artPalette = atmosphere?.playerPalette
        val coverBlurOpaque = background == MiniPlayerBackground.COVER_BLUR &&
            (atmosphere?.blurred != null || artworkPainter != null)
        val blurred = rememberSoftBlurredBitmap(
            atmosphere?.blurred,
            extraRadius = if (background == MiniPlayerBackground.COVER_BLUR) 4 else 0,
        )
        Box(modifier.border(1.dp, palette.borderColor, shape)) {
            if (glassOn && !coverBlurOpaque) ChromeGlass(0.dp, Modifier.matchParentSize(), shape = shape) {}
            MiniPlayerBackgroundLayer(
                background = background,
                defaultSurfaceColor = scheme.surface,
                coverGradientColors = palette.gradientColors ?: listOf(palette.containerSurface, palette.containerSurface),
                blurFallbackSurface = palette.containerSurface,
                blurredImageBitmap = blurred,
                coverLuminance = artPalette?.let { maxOf(it.base.luminance(), it.upper.luminance(), it.lower.luminance()) }
                    ?: if (isDark) 0.25f else 0.72f,
                artworkPainter = artworkPainter,
                isDark = isDark,
                reducedMotion = LocalReduceMotion.current,
                powerSave = LocalPowerSave.current,
                modifier = Modifier.matchParentSize().alpha(
                    if (glassOn && !coverBlurOpaque) 1f - glassStyle.opacity * 0.003f else 1f,
                ),
            )
        }
    }
}

@Composable
private fun MiniPlayerProgressStrip(modifier: Modifier, color: () -> Color, progress: () -> Float) {
    Canvas(modifier) {
        val width = size.width * progress()
        if (width > 0f) {
            val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
            drawRect(color(), Offset(left, 0f), Size(width, size.height))
        }
    }
}

private data class MiniArtwork(val bitmap: Bitmap, val atmosphere: CoverAtmosphere)

@Composable
private fun rememberMiniArtwork(artwork: String, coverSize: Dp): MiniArtwork? {
    val context = LocalContext.current.applicationContext
    val offline = LocalOffline.current
    val pixels = with(LocalDensity.current) { coverSize.roundToPx().coerceAtLeast(1) }
    val cover by produceState<MiniArtwork?>(null, artwork, offline, pixels, context) {
        val model = withContext(Dispatchers.IO) { artworkModel(artwork, offline, context.filesDir) }
        val result = model?.let {
            context.imageLoader.execute(
                ImageRequest.Builder(context).data(it).size(pixels, pixels).scale(Scale.FILL)
                    .allowHardware(false).build(),
            )
        } as? SuccessResult
        // Publish the cover and its swatch together so their transitions start on the same frame.
        value = result?.let {
            withContext(Dispatchers.Default) {
                val bitmap = it.image.toBitmap()
                val key = it.request.data.toString()
                val atmosphere = CoverAtmospheres.cached(key)
                    ?: CoverAtmospheres.putIfAbsent(key, CoverAtmospheres.fromBitmap(bitmap))
                MiniArtwork(bitmap, atmosphere)
            }
        }
    }
    return cover
}

@Composable
private fun MiniCover(artwork: MiniArtwork?, painter: Painter?, modifier: Modifier) {
    if (painter != null) {
        Image(painter, null, modifier, contentScale = ContentScale.Crop)
        return
    }
    val reduced = LocalReduceMotion.current
    AnimatedContent(artwork, modifier, label = "mini-loaded-cover", transitionSpec = {
        (fadeIn(if (reduced) snap() else tween(MiniArtworkFadeMs, easing = LiquidEase)) togetherWith
            if (reduced) ExitTransition.None else ExitTransition.KeepUntilTransitionsFinished)
            .apply { targetContentZIndex = 1f }
    }) { cover ->
        if (cover != null) {
            val image = remember(cover) { cover.bitmap.asImageBitmap() }
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else Cover("", Modifier.fillMaxSize(), placeholder = LiquidIcons.Music)
    }
}

@Composable
private fun MiniPlayPause(now: NowPlaying, onToggle: () -> Unit, ink: Color, iconSize: Dp) {
    val pause = now.playing || now.buffering && now.playWhenReady
    Box(Modifier.size(MiniControlSize).clip(CircleShape).testTag("liquid-mini-toggle")
        .semantics {
            contentDescription = toggleLabel(now.playing, now.buffering, now.playWhenReady)
            stateDescription = if (now.buffering) "Буферизация" else if (pause) "Воспроизведение" else "На паузе"
        }.playerPress(onClick = onToggle),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).testTag("liquid-mini-toggle-shape"), contentAlignment = Alignment.Center) {
            TransportGlyph(pause, now.buffering, ink, iconSize, 32.dp,
                playIcon = LiquidIcons.Play, pauseIcon = LiquidIcons.Pause)
        }
    }
}

@Composable
private fun MiniTrackMenu(
    now: NowPlaying, favorite: Boolean, expanded: Boolean, dismiss: () -> Unit,
    onOpen: () -> Unit, onLike: (() -> Unit)?, onQueue: (() -> Unit)?,
) {
    val openYouTube = rememberYouTubeTrackOpener(now.id)
    LiquidMenu(expanded, dismiss) {
        LiquidMenuHeader(now.title, now.artist, artwork = now.artwork)
        LiquidMenuAction("Открыть плеер", { dismiss(); onOpen() }, AppIcons.Music, closeOnClick = true)
        onQueue?.let { openQueue ->
            LiquidMenuAction("Очередь", { dismiss(); openQueue() }, AppIcons.Queue, closeOnClick = true)
        }
        onLike?.let { toggle ->
            LiquidMenuAction(if (favorite) "Убрать из избранного" else "В избранное",
                { dismiss(); toggle() }, if (favorite) AppIcons.FavoriteFilled else AppIcons.Favorite)
        }
        openYouTube?.let { open ->
            LiquidMenuAction("Открыть в YouTube", { dismiss(); open() }, AppIcons.ExternalLink, closeOnClick = true)
        }
    }
}

@Composable
private fun Modifier.miniPlayerSeek(
    duration: Long,
    position: State<Long>,
    seek: PlaybackSeekState,
    onSeek: (Long) -> Unit,
    stripHeightDp: Int,
): Modifier {
    val latestSeek by rememberUpdatedState(onSeek)
    var seekFocused by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shownSecond by remember(position, seek, duration) {
        derivedStateOf { (seek.overridePosition ?: position.value).coerceIn(0L, duration.coerceAtLeast(0L)) / 1000 }
    }
    val timeline = testTag("liquid-mini-progress").semantics {
        contentDescription = "Прогресс воспроизведения"
        if (duration > 0L) {
            val shown = (shownSecond * 1000L).coerceAtMost(duration)
            progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..duration.toFloat())
            stateDescription = clock(shown) + " из " + clock(duration)
            setProgress { value ->
                if (!value.isFinite()) return@setProgress false
                seek.commit(value.toLong(), duration, latestSeek)
                true
            }
        } else {
            disabled()
            stateDescription = "Длительность неизвестна"
        }
    }
    if (duration <= 0L) return timeline
    val region = rememberGestureWindow()
    return timeline
        .onFocusChanged { seekFocused = it.isFocused }
        .onKeyEvent { event ->
            if (!seekFocused || event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val step = when (event.key) {
                Key.DirectionLeft -> if (rtl) 5_000L else -5_000L
                Key.DirectionRight -> if (rtl) -5_000L else 5_000L
                else -> return@onKeyEvent false
            }
            seek.commit((seek.overridePosition ?: position.value) + step, duration, latestSeek)
            true
        }
        .focusable()
        .then(region.placement)
        .pointerInput(seek, duration, rtl, stripHeightDp, region) {
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!region.accepts(down.position) ||
                        (stripHeightDp > 0 && down.position.y < size.height - stripHeightDp.dp.toPx())) return@awaitEachGesture
                    val start = awaitActionSwipe(down) { true } ?: return@awaitEachGesture
                    fun preview(x: Float) {
                        val fraction = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        seek.preview = (duration * (if (rtl) 1.0 - fraction else fraction.toDouble())).roundToLong()
                    }
                    preview(start.position.x)
                    val released = horizontalDrag(start.id) { change ->
                        preview(change.position.x)
                        change.consume()
                    }
                    if (released) seek.preview?.let { seek.commit(it, duration, latestSeek) }
                    seek.preview = null
                }
            } finally {
                seek.preview = null
            }
        }
}
