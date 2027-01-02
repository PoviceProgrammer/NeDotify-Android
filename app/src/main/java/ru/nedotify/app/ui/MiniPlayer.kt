package ru.nedotify.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val MiniControlSize = 48.dp
private const val MiniArtworkFadeMs = BrandedMotion.CoverCrossfade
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
    scrubEnabled: Boolean = true,
) {
    if (now.id.isBlank()) return
    val position = model.positionMs.collectAsStateWithLifecycle()
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue, { position.value }, model::seek,
        config, model::previous, model::next, onSwipePrevious = model::previousTrack, scrubEnabled = scrubEnabled)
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
    scrubEnabled: Boolean = true,
) {
    if (now.id.isBlank()) return
    MiniPlayerLayout(now, favorite, onOpen, onToggle, onLike, onQueue, { position }, onSeek,
        config, onPrevious, onNext, modifier, artworkPainter, artworkAccent, scrubEnabled = scrubEnabled)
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
    scrubEnabled: Boolean = true,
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
    val canScrub = scrubEnabled && now.duration > 0L
    val seekStrip = if (canScrub) 16 else 0
    val swipe = rememberActionSwipe(now.id, gestures[GestureSlot.MINI_LEFT], gestures[GestureSlot.MINI_RIGHT], gestureActions,
        seekStrip, retainOffsetOnTargetChange = true)
    val onQuickSwipeAction: (TrackSwipeDirection) -> Unit = { direction ->
        val slot = if (direction == TrackSwipeDirection.NEXT) GestureSlot.MINI_LEFT else GestureSlot.MINI_RIGHT
        val assigned = gestures[slot]
        val action = gestureActions[assigned]
        when {
            action != null -> action()
            assigned == ru.nedotify.app.data.GestureAction.NEXT -> onNext()
            assigned == ru.nedotify.app.data.GestureAction.PREVIOUS -> onSwipePrevious()
        }
    }
    val coverTaps = rememberArtworkTaps(now.id, gestureActions, onSingle = onOpen, onLongPress = { menuOpen = true })
    val progressFraction: () -> Float = {
        if (now.duration > 0) {
            ((seek.overridePosition ?: displayPosition.value).toDouble() / now.duration)
                .coerceIn(0.0, 1.0).toFloat()
        } else 0f
    }
    if (LocalVerticalMiniPlayer.current) {
        VerticalMiniPlayerLayout(
            now = now,
            favorite = favorite,
            onOpen = onOpen,
            onToggle = onToggle,
            onLike = onLike,
            onQueue = onQueue,
            onSeek = onSeek,
            seek = seek,
            displayPosition = displayPosition,
            progressFraction = progressFraction,
            config = config,
            palette = palette,
            accent = accent,
            isDark = isDark,
            cover = cover,
            atmosphere = atmosphere,
            artworkPainter = artworkPainter,
            canScrub = canScrub,
            onQuickSwipeAction = onQuickSwipeAction,
            modifier = modifier,
        )
        return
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
                    stripHeightDp = if (swipe.available) seekStrip else 0,
                    scrubEnabled = canScrub,
                    onQuickSwipeAction = onQuickSwipeAction)) {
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
                    val lineHeight by animateDpAsState(
                        targetValue = if (seek.preview != null) 6.dp else metrics.bottomLineHeight,
                        animationSpec = tween(140, easing = FastOutSlowInEasing),
                        label = "mini-bottom-line-height",
                    )
                    MiniPlayerProgressStrip(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(lineHeight)
                        .background(palette.progressTrackColor).testTag("liquid-mini-progress-bottom"),
                        { palette.progressColor }, progressFraction)
                }
            }
            seek.preview?.let { previewMs ->
                ScrubTimeBadge(
                    label = clock(previewMs.coerceIn(0L, now.duration.coerceAtLeast(0L))),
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
    onLike: (() -> Unit)?,
    onQueue: (() -> Unit)?,
    onSeek: (Long) -> Unit,
    seek: PlaybackSeekState,
    displayPosition: State<Long>,
    progressFraction: () -> Float,
    config: MiniPlayerConfig,
    palette: MiniPlayerResolvedColors,
    accent: State<Color>,
    isDark: Boolean,
    cover: MiniArtwork?,
    atmosphere: CoverAtmosphere?,
    artworkPainter: Painter?,
    canScrub: Boolean,
    onQuickSwipeAction: (TrackSwipeDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val shape = RoundedCornerShape(26.dp)
    var menuOpen by remember(now.id) { mutableStateOf(false) }
    var swipeVisualOffset by remember(now.id) { mutableFloatStateOf(0f) }
    val maxVisualOffsetPx = with(LocalDensity.current) { 24.dp.toPx() }
    val onSwipeOffsetChange: (Float) -> Unit = { rawDelta ->
        swipeVisualOffset = if (reduced) 0f else (rawDelta * 0.35f).coerceIn(-maxVisualOffsetPx, maxVisualOffsetPx)
    }
    val onSwipeFinish: (TrackSwipeDirection?) -> Unit = { direction ->
        swipeVisualOffset = 0f
        if (direction != null) onQuickSwipeAction(direction)
    }
    val reversed = LocalSwapDockBars.current
    val reverseProgress by animateFloatAsState(
        targetValue = if (reversed) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.84f, stiffness = 360f),
        label = "vertical-mini-order",
    )
    val latestSeek by rememberUpdatedState(onSeek)
    val shownSecond by remember(displayPosition, seek, now.duration) {
        derivedStateOf { (seek.overridePosition ?: displayPosition.value).coerceIn(0L, now.duration.coerceAtLeast(0L)) / 1000 }
    }
    val scrubbing = seek.preview != null
    val barThickness by animateDpAsState(
        targetValue = if (scrubbing) 8.dp else 4.dp,
        animationSpec = tween(140, easing = FastOutSlowInEasing),
        label = "vertical-mini-progress-thickness",
    )

    BoxWithConstraints(
        modifier.fillMaxSize()
            .graphicsLayer { translationY = swipeVisualOffset }
            .testTag("liquid-mini-player")
            .clip(shape),
    ) {
        MiniPlayerSurface(
            config.background,
            shape,
            palette,
            isDark,
            atmosphere,
            artworkPainter,
            Modifier.matchParentSize().testTag("liquid-mini-surface"),
        )
        val compact = maxHeight < 185.dp
        val artSize = if (maxWidth >= 56.dp) 48.dp else 44.dp
        val progressSemantics = Modifier.testTag("liquid-mini-progress").semantics {
            contentDescription = "Прогресс воспроизведения"
            if (now.duration > 0L) {
                val shown = (shownSecond * 1000L).coerceAtMost(now.duration)
                progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..now.duration.toFloat())
                stateDescription = clock(shown) + " из " + clock(now.duration)
                setProgress { value ->
                    if (!value.isFinite()) return@setProgress false
                    seek.commit(value.toLong(), now.duration, latestSeek)
                    true
                }
            } else {
                disabled()
                stateDescription = "Длительность неизвестна"
            }
        }
        val middleModifier = if (canScrub) {
            Modifier.fillMaxSize()
                .testTag("liquid-mini-scrub-zone")
                .then(progressSemantics)
                .semantics { onClick(label = "Открыть плеер") { onOpen(); true } }
                .holdToScrub(
                    key = now.id,
                    vertical = true,
                    onTap = onOpen,
                    onScrubStart = { fraction ->
                        seek.preview = scrubPositionMs(fraction, now.duration)
                    },
                    onScrubUpdate = { fraction ->
                        seek.preview = scrubPositionMs(fraction, now.duration)
                    },
                    onScrubEnd = { fraction ->
                        val target = scrubPositionMs(fraction, now.duration)
                        seek.preview = null
                        seek.commit(target, now.duration, latestSeek)
                    },
                    onScrubCancel = { seek.preview = null },
                    onQuickSwipeOffset = onSwipeOffsetChange,
                    onQuickSwipeFinish = onSwipeFinish,
                )
        } else {
            Modifier.fillMaxSize()
                .testTag("liquid-mini-scrub-zone")
                .then(progressSemantics)
                .quickTrackSwipe(
                    key = now.id,
                    vertical = true,
                    onSwipeOffset = onSwipeOffsetChange,
                    onSwipeFinish = onSwipeFinish,
                )
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = rememberBrandedIndication(),
                    role = Role.Button,
                    onClickLabel = "Открыть плеер",
                    onLongClickLabel = "Действия с текущим треком",
                    onLongClick = { menuOpen = true },
                    onClick = onOpen,
                )
        }
        Layout(
            modifier = Modifier.fillMaxSize().padding(vertical = 8.dp, horizontal = 4.dp),
            content = {
                // 0: Artwork
                Box(
                    Modifier.size(artSize)
                        .testTag("liquid-mini-open")
                        .semantics {
                            contentDescription = "${now.title.ifBlank { "Без названия" }} — ${now.artist}"
                        }
                        .clip(RoundedCornerShape(14.dp))
                        .quickTrackSwipe(
                            key = now.id,
                            vertical = true,
                            onSwipeOffset = onSwipeOffsetChange,
                            onSwipeFinish = onSwipeFinish,
                        )
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = rememberBrandedIndication(),
                            role = Role.Button,
                            onClickLabel = "Открыть плеер",
                            onLongClickLabel = "Действия с текущим треком",
                            onLongClick = { menuOpen = true },
                            onClick = onOpen,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.fillMaxSize().sharedPlayerArtwork(now.id).testTag("liquid-mini-artwork")) {
                        MiniCover(cover, artworkPainter, Modifier.fillMaxSize())
                    }
                    MiniTrackMenu(now, favorite, menuOpen, { menuOpen = false }, onOpen, onLike, onQueue)
                }
                // 1: Vertical progress + scrub zone
                Box(middleModifier, contentAlignment = Alignment.Center) {
                    val trackColor = if (config.background == MiniPlayerBackground.DEFAULT) {
                        scheme.onSurface.copy(alpha = .24f)
                    } else {
                        palette.progressTrackColor
                    }
                    val fillColor = if (config.background == MiniPlayerBackground.DEFAULT) {
                        accent.value
                    } else {
                        palette.progressColor
                    }
                    Canvas(Modifier.padding(vertical = 4.dp).width(barThickness).fillMaxHeight()) {
                        val drawn = progressFraction().coerceIn(0f, 1f)
                        val radius = CornerRadius(size.width / 2f, size.width / 2f)
                        drawRoundRect(trackColor, cornerRadius = radius)
                        if (drawn > 0f) {
                            drawRoundRect(fillColor, size = Size(size.width, size.height * drawn), cornerRadius = radius)
                        }
                        if (scrubbing) {
                            val centerY = (size.height * drawn).coerceIn(0f, size.height)
                            drawCircle(scheme.surface, radius = 6.dp.toPx(), center = Offset(size.width / 2f, centerY))
                            drawCircle(fillColor, radius = 4.5.dp.toPx(), center = Offset(size.width / 2f, centerY))
                        }
                    }
                    seek.preview?.let { previewMs ->
                        ScrubTimeBadge(
                            label = clock(previewMs.coerceIn(0L, now.duration.coerceAtLeast(0L))),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                // 2: Favorite button (hidden when compact)
                if (!compact) {
                    FavoriteButton(
                        selected = favorite,
                        onToggle = { onLike?.invoke() },
                        modifier = Modifier.size(44.dp).testTag("liquid-mini-favorite"),
                        enabled = onLike != null,
                        unselectedTint = palette.controlColor,
                        unselectedIcon = LiquidIcons.Favorite,
                        gentle = true,
                    )
                } else {
                    Spacer(Modifier.size(0.dp))
                }
                // 3: Play/Pause button
                MiniPlayPause(now, onToggle, palette.controlColor, 24.dp)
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
                constraints.copy(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth, minHeight = progH, maxHeight = progH),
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
    scrubEnabled: Boolean = true,
    onQuickSwipeAction: ((TrackSwipeDirection) -> Unit)? = null,
): Modifier {
    val latestSeek by rememberUpdatedState(onSeek)
    val latestQuickSwipe by rememberUpdatedState(onQuickSwipeAction)
    val haptic = LocalHapticFeedback.current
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
    val minSwipePx = with(LocalDensity.current) { 40.dp.toPx() }
    val base = timeline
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
    if (!scrubEnabled) return base
    return base
        .then(region.placement)
        .pointerInput(seek, duration, rtl, stripHeightDp, region) {
            val touchSlop = viewConfiguration.touchSlop
            val swipeThresholdPx = maxOf(minSwipePx, touchSlop * 2f)
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!region.accepts(down.position) ||
                        (stripHeightDp > 0 && down.position.y < size.height - stripHeightDp.dp.toPx())
                    ) return@awaitEachGesture
                    var lastPosition = down.position
                    var endedEarly = false
                    var movedEarly = false
                    val waitResult = withTimeoutOrNull(MINI_SCRUB_HOLD_MS) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: continue
                            if (!change.pressed) {
                                endedEarly = true
                                return@withTimeoutOrNull Unit
                            }
                            lastPosition = change.position
                            if ((lastPosition - down.position).getDistance() > touchSlop) {
                                movedEarly = true
                                endedEarly = true
                                return@withTimeoutOrNull Unit
                            }
                        }
                    }
                    if (endedEarly || waitResult != null) {
                        if (movedEarly && latestQuickSwipe != null) {
                            var total = lastPosition - down.position
                            var primaryDelta = total.x
                            var crossDelta = total.y
                            var swiping = abs(primaryDelta) > abs(crossDelta)
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    total = change.position - down.position
                                    primaryDelta = total.x
                                    crossDelta = total.y
                                    if (!swiping && abs(primaryDelta) > abs(crossDelta)) swiping = true
                                    if (swiping) change.consume()
                                    if (!change.pressed) break
                                }
                            } finally {
                                val direction = if (swiping) detectQuickTrackSwipe(primaryDelta, crossDelta, swipeThresholdPx) else null
                                if (direction != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    latestQuickSwipe?.invoke(direction)
                                }
                            }
                        }
                        return@awaitEachGesture
                    }
                    fun preview(x: Float) {
                        val fraction = scrubFractionFromOffset(x, size.width.coerceAtLeast(1).toFloat())
                        seek.preview = (duration * (if (rtl) 1.0 - fraction else fraction.toDouble())).roundToLong()
                    }
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    preview(lastPosition.x)
                    val released = horizontalDrag(down.id) { change ->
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
