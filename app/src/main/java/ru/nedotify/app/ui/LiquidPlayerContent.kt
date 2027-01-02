package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.Image as CoilImage
import coil3.compose.asPainter
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.GestureAction
import ru.nedotify.app.data.PlayerCustomizationState
import ru.nedotify.app.data.GestureSlot
import ru.nedotify.app.data.PlayerQueueStyle
import ru.nedotify.app.data.PlayerStyle
import ru.nedotify.app.data.PlayerTitleAlignment
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.data.WaveSettings
import ru.nedotify.app.data.WaveStatus
import ru.nedotify.app.data.artworkModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.tokens.DesignTokens

internal fun playerTrackDirection(from: NowPlaying, to: NowPlaying): Int {
    if (from.activeIndex < 0 || to.activeIndex < 0 || from.id == to.id) return 0
    if (from.queue == to.queue && from.queue.size > 2 && to.repeat == 2) {
        if (from.activeIndex == from.queue.lastIndex && to.activeIndex == 0) return 1
        if (from.activeIndex == 0 && to.activeIndex == from.queue.lastIndex) return -1
    }
    return if (from.queue == to.queue) to.activeIndex.compareTo(from.activeIndex) else 0
}

/**
 * Upcoming tracks after [NowPlaying.activeIndex], wrapping around when repeat-all is active.
 */
internal fun upcomingQueueRows(now: NowPlaying): List<IndexedValue<QueueRow>> {
    if (now.queue.size <= 1) return emptyList()
    val currentIndex = now.activeIndex
    if (currentIndex !in now.queue.indices) {
        return now.queue.mapIndexed { index, row -> IndexedValue(index, row) }
    }
    val after = (currentIndex + 1 until now.queue.size).map { idx -> IndexedValue(idx, now.queue[idx]) }
    return if (now.repeat == 2 && currentIndex > 0) {
        after + (0 until currentIndex).map { idx -> IndexedValue(idx, now.queue[idx]) }
    } else {
        after
    }
}

/** Real player content, with data/callbacks and a leaf timeline slot for isolated native fixtures. */
@Composable
internal fun LiquidPlayerContent(
    now: NowPlaying,
    favorite: Boolean?,
    onLike: (() -> Unit)?,
    onShuffle: () -> Unit,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
    onQueue: () -> Unit,
    onLyrics: () -> Unit,
    onClose: () -> Unit,
    timeline: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    artworkPainter: Painter? = null,
    sourceLabel: String? = null,
    onSwipePrevious: () -> Unit = onPrevious,
    trackActions: TrackActions = TrackActions(favorite == true, onLike),
    downloaded: Boolean = false,
    onSound: (() -> Unit)? = null,
    active: Boolean = true,
    customization: PlayerCustomizationState = PlayerCustomizationState(),
    contentInsets: PaddingValues = PaddingValues(0.dp),
    onSelectQueueIndex: ((Int) -> Unit)? = null,
    onOpenPlayerSettings: (() -> Unit)? = null,
    source: String? = null,
    resolveSourceLabel: Boolean = false,
    waveActive: Boolean = false,
    waveSettings: WaveSettings = WaveSettings(),
    waveStatus: WaveStatus = WaveStatus.IDLE,
    waveStatusMessage: String? = null,
    onOpenWaveSettings: (() -> Unit)? = null,
    onRetryWave: (() -> Unit)? = null,
    availability: TrackAvailability? = null,
) {
    val frost = LocalPlayerFrost.current
    val offline = LocalOffline.current
    val downloadAllowed = !isDownloadActionBlocked(availability ?: trackActions.availability, offline)
    val resolvedSourceLabel = if (resolveSourceLabel) playerSourceLabel(source, now.id, frost != null) else sourceLabel
    val reduced = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val layoutDirection = LocalLayoutDirection.current
    val menu = remember { MutableTransitionState(false) }
    LaunchedEffect(active) { if (!active) menu.targetState = false }
    val menuPresent = menu.currentState || menu.targetState
    val openYouTube = rememberYouTubeTrackOpener(now.id)
    val upcoming = remember(now.queue, now.activeIndex, now.repeat) { upcomingQueueRows(now) }
    val topInset = contentInsets.calculateTopPadding()
    val bottomInset = contentInsets.calculateBottomPadding()
    val startInset = contentInsets.calculateStartPadding(layoutDirection)
    val endInset = contentInsets.calculateEndPadding(layoutDirection)

    BackHandler(enabled = active && menu.targetState) { menu.targetState = false }

    val styleSpring = if (reduced) snap<Float>() else BrandedMotion.runner<Float>()
    val largeProgressState = animateFloatAsState(
        targetValue = if (customization.style == PlayerStyle.LARGE) 1f else 0f,
        animationSpec = styleSpring,
        label = "player-style-large-morph",
    )
    val vinylProgressState = animateFloatAsState(
        targetValue = if (customization.style == PlayerStyle.VINYL) 1f else 0f,
        animationSpec = styleSpring,
        label = "player-style-vinyl-morph",
    )
    val vinylAngle = rememberVinylRotationAngle(
        enabled = active && customization.style == PlayerStyle.VINYL && now.id.isNotBlank(),
        playing = active && now.playing && !now.buffering,
        saveKey = "player-vinyl-angle",
    )

    val gestures = LocalGestureSettings.current
    val gestureActions = if (active && !menuPresent) playerGestureActions(now, onSwipePrevious, onNext, onToggle, onLike)
        else emptyMap()
    val swipe = rememberActionSwipe(now.id, gestures[GestureSlot.FULL_LEFT], gestures[GestureSlot.FULL_RIGHT], gestureActions,
        retainOffsetOnTargetChange = true)
    var artworkTapCue by remember { mutableStateOf<Pair<Long, ImageVector>?>(null) }
    var artworkTapSeq by remember { mutableLongStateOf(0L) }
    LaunchedEffect(artworkTapCue?.first) {
        val id = artworkTapCue?.first ?: return@LaunchedEffect
        delay(480L)
        if (artworkTapCue?.first == id) artworkTapCue = null
    }
    val artworkTaps = if (active && !menuPresent) rememberArtworkTaps(now.id, gestureActions, onPerformed = { action ->
        val icon = when (action) {
            GestureAction.FAVORITE -> if (favorite == true) LiquidIcons.Favorite else AppIcons.FavoriteFilled
            GestureAction.TOGGLE -> if (now.playing) LiquidIcons.Pause else LiquidIcons.Play
            else -> gestureActionIcon(action)
        }
        artworkTapSeq++
        artworkTapCue = artworkTapSeq to icon
    }) else Modifier
    BoxWithConstraints(modifier.fillMaxSize().then(swipe.modifier).testTag("liquid-full-player")) {
        val wide = maxWidth >= 440.dp && maxWidth > maxHeight
        val compact = maxHeight < 570.dp || maxWidth < 350.dp
        val gutter = (maxWidth * .06f).coerceIn(12.dp, 26.dp)
        val spacing = ((maxHeight - 440.dp) * .075f).coerceIn(4.dp, 20.dp)
        val extraCompact = compact && LocalDensity.current.fontScale >= 1.5f

        val details: @Composable () -> Unit = {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
                PlayerDetails(
                    now = now,
                    favorite = favorite,
                    onLike = onLike?.let { like ->
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            like()
                        }
                    },
                    onArtistClick = trackActions.onArtist,
                    compact = compact,
                    titleAlignment = customization.titleAlignment,
                    coverInCover = customization.coverInCover,
                    vinylStyle = customization.style == PlayerStyle.VINYL,
                    artworkPainter = artworkPainter,
                    active = active,
                )
                now.error?.let { message ->
                    Text(
                        message,
                        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val availabilityBadge = when {
                    availability == TrackAvailability.UNAVAILABLE -> "Трек недоступен"
                    availability == TrackAvailability.OFFLINE_UNAVAILABLE -> "Нет офлайн-копии"
                    downloaded && LocalOffline.current -> "Офлайн"
                    else -> null
                }
                if (availabilityBadge != null && now.error == null) {
                    val isErrorBadge = availability == TrackAvailability.UNAVAILABLE || availability == TrackAvailability.OFFLINE_UNAVAILABLE
                    Text(
                        availabilityBadge,
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        color = if (availability == TrackAvailability.UNAVAILABLE) MaterialTheme.colorScheme.error
                        else if (isErrorBadge) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val showWaveStatus = waveActive &&
                    (waveStatus == WaveStatus.TEMPORARY_ERROR || waveStatus == WaveStatus.EXHAUSTED) &&
                    now.error == null
                if (showWaveStatus) {
                    val waveErrorMessage = waveStatusMessage?.takeIf { it.isNotBlank() }
                        ?: if (waveStatus == WaveStatus.EXHAUSTED) {
                            "Нет доступных треков для продолжения волны"
                        } else {
                            "Временная ошибка подбора треков"
                        }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .testTag("player-wave-status")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        FrostText(
                            text = waveErrorMessage,
                            colorState = frost?.inkState,
                            fallbackColor = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (onRetryWave != null) TextAlign.Start else TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (onRetryWave != null) {
                            FrostTextButton(
                                text = "Повторить",
                                colorState = frost?.activeState,
                                fallbackColor = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onRetryWave()
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(if (compact) 2.dp else 8.dp))
                timeline()
                val showQueueBlock = upcoming.isNotEmpty() ||
                    (customization.queueStyle == PlayerQueueStyle.EXPANDED && now.queue.isNotEmpty())
                if (showQueueBlock) {
                    Spacer(Modifier.height(if (extraCompact) 2.dp else if (compact) 4.dp else 8.dp))
                    PlayerQueueSection(
                        queueStyle = customization.queueStyle,
                        upcoming = upcoming,
                        compact = compact,
                        extraCompact = extraCompact,
                        onOpenQueue = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onQueue()
                        },
                        onSelectQueueIndex = onSelectQueueIndex?.let { select ->
                            { idx ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                select(idx)
                            }
                        },
                    )
                }
                Spacer(Modifier.height(if (compact) 2.dp else 8.dp))
                FullPlayerTransport(
                    now = now,
                    onShuffle = onShuffle,
                    onPrevious = onPrevious,
                    onToggle = onToggle,
                    onNext = onNext,
                    onRepeat = onRepeat,
                    compact = compact,
                    playButtonShape = customization.playButtonShape,
                )
            }
        }

        val rootAccessibility = if (menuPresent) Modifier.semantics { hideFromAccessibility() } else Modifier
        val onCloseWithHaptic: () -> Unit = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClose()
        }
        val onMenuWithHaptic: () -> Unit = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            menu.targetState = true
        }
        val onOpenWaveSettingsWithHaptic: (() -> Unit)? = onOpenWaveSettings?.let { open ->
            {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                open()
            }
        }

        if (!wide) {
            val maxArt = if (customization.queueStyle == PlayerQueueStyle.EXPANDED) {
                if (frost != null) 340.dp else 300.dp
            } else {
                if (frost != null) 460.dp else 360.dp
            }
            val largeRatio = if (customization.queueStyle == PlayerQueueStyle.EXPANDED) 0.38f else 0.47f
            // Stable decode targets: Coil must not restart for every frame of the artwork's spring morph.
            val standardDecodeSize = minOf(maxWidth, maxArt)
            val largeDecodeSize = maxOf(
                maxWidth,
                (maxHeight * largeRatio).coerceIn(170.dp, 460.dp).coerceAtMost(maxHeight),
            )
            PortraitMorphingPlayerLayout(
                largeProgressState = largeProgressState,
                topInset = topInset,
                bottomInset = bottomInset,
                startInset = startInset,
                endInset = endInset,
                gutter = gutter,
                spacing = spacing,
                maxArt = maxArt,
                largeRatio = largeRatio,
                modifier = Modifier.fillMaxSize().then(rootAccessibility),
                artwork = {
                    PlayerMorphingArtwork(
                        now = now,
                        painter = artworkPainter,
                        modifier = Modifier.fillMaxSize(),
                        decodeSize = if (customization.style == PlayerStyle.LARGE) largeDecodeSize else standardDecodeSize,
                        style = customization.style,
                        largeProgressState = largeProgressState,
                        vinylProgressState = vinylProgressState,
                        vinylAngle = vinylAngle,
                        swipeOffset = swipe.offset,
                        artworkTaps = artworkTaps,
                        tapFeedbackIcon = artworkTapCue?.second,
                    )
                },
                topScrim = {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = largeProgressState.value.coerceIn(0f, 1f) }
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = 0.44f),
                                    1f to Color.Transparent,
                                ),
                            ),
                    )
                },
                header = {
                    PlayerHeader(
                        onCloseWithHaptic,
                        onMenu = onMenuWithHaptic,
                        sourceLabel = resolvedSourceLabel,
                        waveActive = waveActive,
                        waveSettings = waveSettings,
                        onOpenWaveSettings = onOpenWaveSettingsWithHaptic,
                    )
                },
                details = {
                    Box(Modifier.fillMaxWidth().padding(horizontal = gutter), contentAlignment = Alignment.Center) {
                        details()
                    }
                },
                capsules = {
                    PlayerActionCapsules(
                        now.id.isNotBlank(), trackActions.onAddToPlaylist, onQueue, trackActions.onDownload,
                        downloaded, onLyrics, onSound, compact,
                        Modifier.padding(start = gutter, end = gutter, top = spacing, bottom = if (compact) 6.dp else 12.dp),
                        downloadAllowed = downloadAllowed,
                    )
                },
            )
        } else {
            Column(
                Modifier.fillMaxSize().padding(contentInsets).then(rootAccessibility),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerHeader(
                    onCloseWithHaptic,
                    onMenu = onMenuWithHaptic,
                    sourceLabel = resolvedSourceLabel,
                    waveActive = waveActive,
                    waveSettings = waveSettings,
                    onOpenWaveSettings = onOpenWaveSettingsWithHaptic,
                )
                Row(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = gutter),
                    horizontalArrangement = Arrangement.spacedBy(gutter),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BoxWithConstraints(
                        Modifier.weight(.85f).fillMaxHeight().padding(vertical = spacing),
                        contentAlignment = Alignment.Center,
                    ) {
                        val artSize = minOf(maxHeight, maxWidth, if (frost != null) 460.dp else 360.dp)
                        if (artSize > 0.dp) {
                            PlayerMorphingArtwork(
                                now = now,
                                painter = artworkPainter,
                                modifier = Modifier.size(artSize),
                                decodeSize = artSize,
                                style = customization.style,
                                largeProgressState = largeProgressState,
                                vinylProgressState = vinylProgressState,
                                vinylAngle = vinylAngle,
                                swipeOffset = swipe.offset,
                                artworkTaps = artworkTaps,
                                tapFeedbackIcon = artworkTapCue?.second,
                            )
                        }
                    }
                    Box(Modifier.weight(1.15f), contentAlignment = Alignment.Center) { details() }
                }
                PlayerActionCapsules(
                    now.id.isNotBlank(), trackActions.onAddToPlaylist, onQueue, trackActions.onDownload,
                    downloaded, onLyrics, onSound, compact,
                    Modifier.padding(start = gutter, end = gutter, top = spacing, bottom = if (compact) 6.dp else 12.dp),
                    downloadAllowed = downloadAllowed,
                )
            }
        }

        TrackActionSheet(
            visibility = menu,
            now = now,
            actions = trackActions,
            onShuffle = onShuffle,
            onRepeat = onRepeat,
            onClosePlayer = onClose,
            onQueue = onQueue,
            onOpenYouTube = openYouTube.takeIf { now.error != null },
            onPlayerSettings = onOpenPlayerSettings,
        )
    }
}

/**
 * Single-pass portrait layout that continuously morphs the artwork's bounds and Y position between
 * centered square/vinyl (`largeProgress = 0f`) and full-bleed top hero (`largeProgress = 1f`)
 * without ever unmounting the cover or overlapping controls at high font scales.
 */
@Composable
private fun PortraitMorphingPlayerLayout(
    largeProgressState: State<Float>,
    topInset: Dp,
    bottomInset: Dp,
    startInset: Dp,
    endInset: Dp,
    gutter: Dp,
    spacing: Dp,
    maxArt: Dp,
    largeRatio: Float,
    modifier: Modifier = Modifier,
    artwork: @Composable () -> Unit,
    topScrim: @Composable () -> Unit,
    header: @Composable () -> Unit,
    details: @Composable () -> Unit,
    capsules: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            Box { artwork() }
            Box { topScrim() }
            Box { header() }
            Box { details() }
            Box { capsules() }
        },
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val topInsetPx = topInset.roundToPx()
        val bottomInsetPx = bottomInset.roundToPx()
        val startInsetPx = startInset.roundToPx()
        val endInsetPx = endInset.roundToPx()
        val gutterPx = gutter.roundToPx()
        val spacingPx = spacing.roundToPx()
        val maxArtPx = maxArt.roundToPx()
        val contentW = (maxW - startInsetPx - endInsetPx).coerceAtLeast(0)
        val availableH = (maxH - topInsetPx - bottomInsetPx).coerceAtLeast(0)

        val sectionConstraints = Constraints(
            minWidth = contentW,
            maxWidth = contentW,
            minHeight = 0,
            maxHeight = availableH,
        )
        val headerPlaceable = measurables[2].measure(sectionConstraints)
        val capsulesPlaceable = measurables[4].measure(sectionConstraints)
        val remainingForDetails = (availableH - headerPlaceable.height - capsulesPlaceable.height).coerceAtLeast(0)
        val detailsPlaceable = measurables[3].measure(
            Constraints(
                minWidth = contentW,
                maxWidth = contentW,
                minHeight = 0,
                maxHeight = remainingForDetails,
            ),
        )

        val slotTop = topInsetPx + headerPlaceable.height
        val slotBottom = (maxH - bottomInsetPx - capsulesPlaceable.height - detailsPlaceable.height).coerceAtLeast(slotTop)
        val slotHeight = (slotBottom - slotTop).coerceAtLeast(0)

        val standardSize = minOf(
            (slotHeight - 2 * spacingPx).coerceAtLeast(0),
            ((contentW - 2 * gutterPx) * 0.88f).roundToInt().coerceAtLeast(0),
            maxArtPx,
        ).coerceAtLeast(0)
        val standardTop = slotTop + (slotHeight - standardSize) / 2

        val minLargePx = 170.dp.roundToPx().coerceAtMost(maxH)
        val maxLargePx = 460.dp.roundToPx().coerceAtMost(maxH)
        val largeHeight = (maxH * largeRatio).roundToInt().coerceIn(minLargePx, maxOf(minLargePx, maxLargePx))

        val lp = largeProgressState.value.coerceIn(0f, 1f)
        val morphedW = (standardSize + (maxW - standardSize) * lp).roundToInt().coerceAtLeast(0)
        val morphedH = (standardSize + (largeHeight - standardSize) * lp).roundToInt().coerceAtLeast(0)
        val morphedTop = (standardTop * (1f - lp)).roundToInt()
        val morphedLeft = (maxW - morphedW) / 2

        val artworkPlaceable = measurables[0].measure(Constraints.fixed(morphedW, morphedH))
        val scrimH = (topInsetPx + headerPlaceable.height + 16.dp.roundToPx()).coerceAtMost(maxH)
        val topScrimPlaceable = measurables[1].measure(Constraints.fixed(maxW, scrimH))

        layout(maxW, maxH) {
            artworkPlaceable.placeRelative(morphedLeft, morphedTop)
            topScrimPlaceable.placeRelative(0, 0)
            headerPlaceable.placeRelative(startInsetPx, topInsetPx)
            val capsulesY = (maxH - bottomInsetPx - capsulesPlaceable.height).coerceAtLeast(0)
            val detailsY = (capsulesY - detailsPlaceable.height).coerceAtLeast(slotTop)
            detailsPlaceable.placeRelative(startInsetPx, detailsY)
            capsulesPlaceable.placeRelative(startInsetPx, capsulesY)
        }
    }
}

@Composable
private fun PlayerHeader(
    onClose: () -> Unit,
    onMenu: () -> Unit,
    sourceLabel: String?,
    waveActive: Boolean = false,
    waveSettings: WaveSettings = WaveSettings(),
    onOpenWaveSettings: (() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        PlayerHeaderRow(
            onClose,
            onMenu,
            sourceLabel,
            maxWidth < 350.dp,
            waveActive = waveActive,
            waveSettings = waveSettings,
            onOpenWaveSettings = onOpenWaveSettings,
        )
    }
}

@Composable
private fun PlayerHeaderRow(
    onClose: () -> Unit,
    onMenu: () -> Unit,
    sourceLabel: String?,
    narrow: Boolean,
    waveActive: Boolean = false,
    waveSettings: WaveSettings = WaveSettings(),
    onOpenWaveSettings: (() -> Unit)? = null,
) {
    val frost = LocalPlayerFrost.current
    val padding = if (frost == null) 8.dp else if (narrow) 12.dp else 16.dp
    val largeText = LocalDensity.current.fontScale >= 1.55f
    Row(
        Modifier.fillMaxWidth().padding(horizontal = padding).heightIn(min = if (frost == null) 56.dp else 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (frost == null) {
            PlayerIconButton(onClose) { AnimatedIcon(AppIcons.KeyboardArrowDown, "Свернуть плеер", Modifier.size(28.dp)) }
        } else {
            BrandedPlayerIconButton(onClose) { AnimatedIcon(AppIcons.Back, "Свернуть плеер", Modifier.size(24.dp)) }
        }
        Column(
            Modifier.weight(1f).padding(horizontal = if (frost == null) 0.dp else if (narrow) 4.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val titleSize = if (frost == null) MaterialTheme.typography.titleMedium.fontSize else if (largeText) 16.sp else 19.sp
            FrostText(
                text = if (waveActive) "Моя волна" else "Сейчас играет",
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                fontSize = titleSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                autoSize = if (largeText) sonethHeadingAutoSize(titleSize, 12.sp) else null,
                colorState = frost?.inkState,
                fallbackColor = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
            )
            if (waveActive) {
                val modeCaption = waveModeCaption(waveSettings)
                val fallbackInk = MaterialTheme.colorScheme.onSurface
                val clickMod = if (onOpenWaveSettings != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = "Настроить «Мою волну»",
                        onClick = onOpenWaveSettings,
                    )
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .testTag("player-wave-mode-pill")
                        .heightIn(min = 32.dp)
                        .clip(CircleShape)
                        .drawFrostSurface(
                            frost = frost,
                            fallbackInk = fallbackInk,
                            fillAlpha = if (frost != null) 0.14f else 0.08f,
                            borderAlpha = 0.22f,
                        )
                        .then(clickMod)
                        .semantics { contentDescription = "Режим волны: $modeCaption" }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    FrostIcon(
                        imageVector = LiquidIcons.Wave,
                        modifier = Modifier.size(12.dp),
                        colorState = frost?.inkState,
                        fallbackColor = fallbackInk,
                    )
                    FrostText(
                        text = modeCaption,
                        style = MaterialTheme.typography.labelMedium,
                        colorState = frost?.inkState,
                        fallbackColor = fallbackInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            } else if (LocalShowPlatforms.current) {
                sourceLabel?.takeIf { it.isNotBlank() }?.let {
                    FrostText(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        colorState = frost?.mutedState,
                        fallbackColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (frost == null) {
            PlayerIconButton(onMenu) { AnimatedIcon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
        } else {
            BrandedPlayerIconButton(onMenu) { AnimatedIcon(LiquidIcons.More, "Действия с текущим треком", Modifier.size(23.dp)) }
        }
    }
}

@Composable
internal fun PlayerIconButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    IconButton(
        onClick,
        Modifier.size(48.dp),
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        content = content,
    )
}

private fun morphCornerRadiusPx(
    minSpanPx: Float,
    standardCornerPx: Float,
    largeProgress: Float,
    vinylProgress: Float,
): Float {
    val lp = largeProgress.coerceIn(0f, 1f)
    val vp = vinylProgress.coerceIn(0f, 1f)
    val standardWeight = (1f - lp - vp).coerceIn(0f, 1f)
    return (standardCornerPx * standardWeight + (minSpanPx / 2f) * vp).coerceAtLeast(0f)
}

private fun DrawScope.drawMorphBorder(widthPx: Float, color: Color, cornerRadiusPx: Float) {
    if (widthPx <= 0f || color.alpha <= 0.001f) return
    val inset = widthPx / 2f
    val innerWidth = (size.width - widthPx).coerceAtLeast(0f)
    val innerHeight = (size.height - widthPx).coerceAtLeast(0f)
    if (innerWidth <= 0f || innerHeight <= 0f) return
    drawRoundRect(
        color = color,
        topLeft = Offset(inset, inset),
        size = Size(innerWidth, innerHeight),
        cornerRadius = CornerRadius((cornerRadiusPx - inset).coerceAtLeast(0f)),
        style = Stroke(width = widthPx),
    )
}

private class CachedCornerShape {
    private var radiusPx = Float.NaN
    private var shape = RoundedCornerShape(0f)

    fun get(newRadiusPx: Float): RoundedCornerShape {
        if (radiusPx.isNaN() || kotlin.math.abs(newRadiusPx - radiusPx) > 0.1f) {
            radiusPx = newRadiusPx
            shape = RoundedCornerShape(newRadiusPx)
        }
        return shape
    }
}

private class CachedLargeFadeBrush {
    private var lp = Float.NaN
    private var brush: Brush? = null

    fun get(newLp: Float): Brush {
        val current = brush
        if (current != null && !lp.isNaN() && kotlin.math.abs(newLp - lp) <= 0.001f) {
            return current
        }
        lp = newLp
        return Brush.verticalGradient(
            0f to Color.Black,
            0.56f to Color.Black,
            0.82f to Color.Black.copy(alpha = 1f - 0.58f * newLp),
            1f to Color.Black.copy(alpha = 1f - newLp),
        ).also { brush = it }
    }
}

/**
 * Single continuous morphing artwork view for STANDARD ↔ VINYL ↔ LARGE:
 * morphs corner radius, elevation, bottom gradient fade, vinyl groove/spindle overlay,
 * and inertial turntable rotation seamlessly without unmounting the image.
 * Spring progress is read only in layer/draw phases so morphing does not recompose the artwork.
 */
@Composable
private fun PlayerMorphingArtwork(
    now: NowPlaying,
    painter: Painter?,
    modifier: Modifier,
    decodeSize: Dp,
    style: PlayerStyle,
    largeProgressState: State<Float>,
    vinylProgressState: State<Float>,
    vinylAngle: State<Float>,
    swipeOffset: State<Float>,
    artworkTaps: Modifier,
    tapFeedbackIcon: ImageVector? = null,
) {
    val frost = LocalPlayerFrost.current
    val reduced = LocalReduceMotion.current
    val standardCorner = if (frost == null) 24.dp else 28.dp
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val fallbackBorderInk = MaterialTheme.colorScheme.onSurface
    val baseBorderAlpha = if (frost == null) .18f else .30f
    val cornerShapeCache = remember { CachedCornerShape() }
    val largeFadeBrushCache = remember { CachedLargeFadeBrush() }
    val shadowModifier = if (frost != null && !frost.lightweight) {
        Modifier.graphicsLayer {
            val lp = largeProgressState.value.coerceIn(0f, 1f)
            val vp = vinylProgressState.value.coerceIn(0f, 1f)
            shape = cornerShapeCache.get(
                morphCornerRadiusPx(size.minDimension, standardCorner.toPx(), lp, vp),
            )
            clip = false
            shadowElevation = ((1f - lp) * 10f).dp.toPx()
        }
    } else {
        Modifier
    }
    val showVinyl by remember(style, vinylProgressState) {
        derivedStateOf { style == PlayerStyle.VINYL || vinylProgressState.value > 0.01f }
    }

    val artworkBoxModifier = modifier
        .then(artworkTaps)
        .testTag("liquid-full-artwork")
        .sharedPlayerArtwork(now.id)
        .then(shadowModifier)
        .graphicsLayer {
            val lp = largeProgressState.value.coerceIn(0f, 1f)
            val vp = vinylProgressState.value.coerceIn(0f, 1f)
            shape = cornerShapeCache.get(
                morphCornerRadiusPx(size.minDimension, standardCorner.toPx(), lp, vp),
            )
            clip = true
            compositingStrategy = if (lp > 0.001f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .drawWithContent {
            drawContent()
            val lp = largeProgressState.value.coerceIn(0f, 1f)
            val vp = vinylProgressState.value.coerceIn(0f, 1f)
            val cornerRadiusPx = morphCornerRadiusPx(size.minDimension, standardCorner.toPx(), lp, vp)
            drawMorphBorder(
                // Matches Modifier.border: Dp.Hairline is one physical pixel, not 0.dp.
                widthPx = 1f,
                color = (frost?.inkState?.value ?: fallbackBorderInk).copy(alpha = baseBorderAlpha * (1f - lp) * (1f - vp)),
                cornerRadiusPx = cornerRadiusPx,
            )
            drawMorphBorder(
                widthPx = 2.dp.toPx() * vp,
                color = Color.Black.copy(alpha = 0.30f * vp),
                cornerRadiusPx = cornerRadiusPx,
            )
            if (lp > 0.001f) {
                drawRect(
                    brush = largeFadeBrushCache.get(lp),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
        .background(surfaceColor)
        .semantics { if (now.title.isNotBlank()) contentDescription = now.title }

    val imageMotion = Modifier.fillMaxSize().graphicsLayer {
        val vp = vinylProgressState.value.coerceIn(0f, 1f)
        translationX = swipeOffset.value * .82f
        rotationZ = if (vp > 0.01f) vinylAngle.value * vp else 0f
    }

    Box(artworkBoxModifier, contentAlignment = Alignment.Center) {
        if (style == PlayerStyle.LARGE) {
            Box(Modifier.matchParentSize().testTag("player-style-large-artwork"))
        }
        if (painter == null) {
            PlayerCoverImage(now, decodeSize, imageMotion)
        } else {
            LiquidSwap(
                now,
                Modifier.fillMaxSize(),
                label = "player-cover",
                direction = ::playerTrackDirection,
                contentKey = { it.id },
                motion = { from, to -> if (playerTrackDirection(from, to) == 0) LiquidTransition.Fade else LiquidTransition.Page },
            ) {
                Image(painter, null, imageMotion, contentScale = ContentScale.Crop)
            }
        }
        if (showVinyl) {
            VinylDiscOverlay(
                progress = vinylProgressState,
                forceFull = style == PlayerStyle.VINYL && reduced,
                modifier = Modifier.fillMaxSize(),
            )
        }
        AnimatedVisibility(
            visible = tapFeedbackIcon != null,
            enter = if (reduced) EnterTransition.None else fadeIn(BrandedMotion.press(false)) + scaleIn(BrandedMotion.menu(false), initialScale = .78f),
            exit = if (reduced) ExitTransition.None else fadeOut(BrandedMotion.state(false)) + scaleOut(BrandedMotion.state(false), targetScale = .92f),
        ) {
            var lastIcon by remember { mutableStateOf(tapFeedbackIcon) }
            if (tapFeedbackIcon != null) lastIcon = tapFeedbackIcon
            lastIcon?.let { icon ->
                Box(
                    Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                        .testTag("artwork-tap-feedback"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, Modifier.size(28.dp), tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun VinylDiscOverlay(
    progress: State<Float>,
    forceFull: Boolean,
    modifier: Modifier = Modifier,
) {
    val surface = MaterialTheme.colorScheme.surface
    Box(
        modifier
            .graphicsLayer {
                val p = (if (forceFull) 1f else progress.value).coerceIn(0f, 1f)
                alpha = p
                val s = 0.72f + 0.28f * p
                scaleX = s
                scaleY = s
            }
            .testTag("player-style-vinyl-spindle"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f
            drawCircle(
                color = Color.White.copy(alpha = 0.14f),
                radius = radius * 0.86f,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.09f),
                radius = radius * 0.72f,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = Color.Black.copy(alpha = 0.28f),
                radius = radius * 0.17f,
            )
            val spindlePx = (size.minDimension * 0.105f).coerceIn(18.dp.toPx(), 30.dp.toPx())
            val spindleRadius = spindlePx / 2f
            drawCircle(color = Color(0xFFF3F4F6), radius = spindleRadius)
            val borderWidth = 1.5.dp.toPx()
            drawCircle(
                color = surface.copy(alpha = 0.55f),
                radius = (spindleRadius - borderWidth / 2f).coerceAtLeast(0f),
                style = Stroke(width = borderWidth),
            )
        }
    }
}

private data class LoadedPlayerCover(
    val snapshot: NowPlaying,
    val image: CoilImage?,
)

@Composable
private fun PlayerCoverImage(now: NowPlaying, size: Dp, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val offline = LocalOffline.current
    val reduced = LocalReduceMotion.current
    val density = LocalDensity.current
    val pixels = with(density) { size.roundToPx().coerceAtLeast(1) }
    // A decode may finish after the title has settled. Keep the last cover in
    // place and blend the newly decoded pixels without starting another slide.
    val displayed by produceState(LoadedPlayerCover(now, null), now.id, now.artwork, pixels, context, offline) {
        val model = withContext(Dispatchers.IO) { artworkModel(now.artwork, offline, context.filesDir) }
        val result = model?.let {
            context.imageLoader.execute(
                ImageRequest.Builder(context).data(it).size(pixels, pixels).scale(Scale.FILL).build(),
            )
        }
        value = LoadedPlayerCover(now, (result as? SuccessResult)?.image)
    }
    AnimatedContent(
        displayed,
        modifier,
        contentKey = { Triple(it.snapshot.id, it.snapshot.artwork, it.image != null) },
        label = "player-loaded-cover",
        transitionSpec = {
            if (reduced) {
                (fadeIn(snap()) togetherWith fadeOut(snap())).using(null)
            } else {
                (fadeIn(tween(BrandedMotion.CoverCrossfade, easing = LiquidEase)) togetherWith ExitTransition.KeepUntilTransitionsFinished)
                    .apply { targetContentZIndex = 1f }.using(null)
            }
        },
    ) { state ->
        val image = state.image
        if (image != null) {
            val painter = remember(image, context) { image.asPainter(context) }
            Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                AnimatedIcon(LiquidIcons.Music, null, Modifier.size(38.dp))
            }
        }
    }
}

@Composable
private fun PlayerMiniCover(
    artwork: String,
    painter: Painter?,
    size: Dp,
    shape: Shape,
    modifier: Modifier = Modifier,
) {
    val frost = LocalPlayerFrost.current
    val fallbackInk = MaterialTheme.colorScheme.onSurface
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .drawWithContent {
                drawContent()
                val ink = frost?.inkState?.value ?: fallbackInk
                val outline = shape.createOutline(this.size, layoutDirection, this)
                drawOutline(outline, color = ink.copy(alpha = 0.22f), style = Stroke(width = 2f))
            },
        contentAlignment = Alignment.Center,
    ) {
        if (painter != null) {
            Image(painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (artwork.isNotBlank()) {
            Cover(artwork, Modifier.fillMaxSize())
        } else {
            AnimatedIcon(LiquidIcons.Music, null, Modifier.size(size * 0.55f))
        }
    }
}

/**
 * Single-line marquee with soft fading left/right edges when the text overflows its container.
 * Respects [LocalReduceMotion] (renders static ellipsized text when reduced motion is active).
 */
@Composable
private fun PlayerMarqueeText(
    text: String,
    style: TextStyle,
    fallbackColor: Color,
    colorState: State<Color>?,
    alignmentBias: Float,
    fallbackLines: Int,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    active: Boolean = true,
) {
    val reduced = LocalReduceMotion.current
    val lifecycleStarted = rememberLifecycleStarted()
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var textWidthPx by remember(text) { mutableIntStateOf(0) }
    val overflows = !reduced && containerWidthPx > 0 && textWidthPx > containerWidthPx

    val fadeModifier = if (overflows) {
        Modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithCache {
                val fadePx = 18.dp.toPx().coerceAtMost(size.width * 0.22f)
                val leftBrush = if (fadePx > 1f) {
                    Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color.Black),
                        startX = 0f,
                        endX = fadePx,
                    )
                } else null
                val rightBrush = if (fadePx > 1f) {
                    Brush.horizontalGradient(
                        colors = listOf(Color.Black, Color.Transparent),
                        startX = size.width - fadePx,
                        endX = size.width,
                    )
                } else null
                onDrawWithContent {
                    drawContent()
                    if (leftBrush != null && rightBrush != null) {
                        drawRect(
                            brush = leftBrush,
                            topLeft = Offset.Zero,
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                        drawRect(
                            brush = rightBrush,
                            topLeft = Offset(size.width - fadePx, 0f),
                            size = Size(fadePx, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
            }
    } else {
        Modifier
    }

    val marqueeModifier = if (!reduced) {
        Modifier.basicMarquee(
            iterations = if (active && lifecycleStarted) Int.MAX_VALUE else 0,
            repeatDelayMillis = 2200,
            initialDelayMillis = 1400,
            velocity = 34.dp,
        )
    } else {
        Modifier
    }

    val textAlign = when {
        alignmentBias < -0.33f -> TextAlign.Start
        alignmentBias > 0.33f -> TextAlign.End
        else -> TextAlign.Center
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { containerWidthPx = it.width }
            .then(fadeModifier),
        contentAlignment = BiasAlignment(alignmentBias, 0f),
    ) {
        FrostText(
            text = text,
            style = style,
            fontWeight = fontWeight,
            colorState = colorState,
            fallbackColor = fallbackColor,
            textAlign = textAlign,
            maxLines = if (reduced) fallbackLines else 1,
            overflow = if (reduced) TextOverflow.Ellipsis else TextOverflow.Clip,
            onTextLayout = { textWidthPx = it.size.width },
            modifier = marqueeModifier,
        )
    }
}

@Composable
private fun PlayerDetails(
    now: NowPlaying,
    favorite: Boolean?,
    onLike: (() -> Unit)?,
    onArtistClick: (() -> Unit)?,
    compact: Boolean,
    titleAlignment: PlayerTitleAlignment = PlayerTitleAlignment.CENTER,
    coverInCover: Boolean = false,
    vinylStyle: Boolean = false,
    artworkPainter: Painter? = null,
    active: Boolean = true,
) {
    val frost = LocalPlayerFrost.current
    val reduced = LocalReduceMotion.current
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val title = if (frost == null) typography.titleLarge else typography.titleLarge.copy(
        fontSize = if (compact) 22.sp else 28.sp,
        lineHeight = if (compact) 26.sp else 32.sp,
    )
    val artist = if (frost == null) typography.bodyMedium else typography.bodyMedium.copy(
        fontSize = if (compact) 14.sp else 17.sp,
        lineHeight = if (compact) 18.sp else 22.sp,
    )
    val enlargedTitle = LocalUiStyle.current == UiStyle.Branded && LocalDensity.current.fontScale >= 1.6f
    val titleLines = if (compact && !enlargedTitle) 1 else 2
    val artistGap = if (frost == null) 4.dp else 2.dp
    // Keep room for wrapped titles so changing the track cannot resize the cover.
    val minHeight = with(LocalDensity.current) {
        title.lineHeight.toDp() * titleLines + artist.lineHeight.toDp() + artistGap
    }.coerceAtLeast(48.dp)

    val alignSpring = if (reduced) snap<Float>() else BrandedMotion.runner<Float>()
    val paddingSpring = if (reduced) snap<Dp>() else BrandedMotion.runner<Dp>()

    val alignmentBias by animateFloatAsState(
        targetValue = when (titleAlignment) {
            PlayerTitleAlignment.START -> -1f
            PlayerTitleAlignment.CENTER -> 0f
            PlayerTitleAlignment.END -> 1f
        },
        animationSpec = alignSpring,
        label = "player-title-align-bias",
    )
    val startPad by animateDpAsState(
        targetValue = when (titleAlignment) {
            PlayerTitleAlignment.START -> 0.dp
            PlayerTitleAlignment.CENTER -> if (onLike != null) 52.dp else 8.dp
            PlayerTitleAlignment.END -> if (onLike != null) 52.dp else 0.dp
        },
        animationSpec = paddingSpring,
        label = "player-title-pad-start",
    )
    val endPad by animateDpAsState(
        targetValue = when (titleAlignment) {
            PlayerTitleAlignment.START -> if (onLike != null) 52.dp else 0.dp
            PlayerTitleAlignment.CENTER -> if (onLike != null) 52.dp else 8.dp
            PlayerTitleAlignment.END -> 0.dp
        },
        animationSpec = paddingSpring,
        label = "player-title-pad-end",
    )
    val likeBias by animateFloatAsState(
        targetValue = if (titleAlignment == PlayerTitleAlignment.END) -1f else 1f,
        animationSpec = alignSpring,
        label = "player-like-bias",
    )

    val showMiniCover = coverInCover && now.id.isNotBlank()
    val miniShape = if (vinylStyle) CircleShape else RoundedCornerShape(8.dp)
    val miniEnter = if (reduced) EnterTransition.None else {
        fadeIn(BrandedMotion.screen(false)) +
            scaleIn(BrandedMotion.damped(), initialScale = 0.65f) +
            expandHorizontally(BrandedMotion.damped())
    }
    val miniExit = if (reduced) ExitTransition.None else {
        fadeOut(BrandedMotion.menu(false)) +
            scaleOut(BrandedMotion.state(false), targetScale = 0.65f) +
            shrinkHorizontally(BrandedMotion.dialog(false))
    }

    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .testTag("player-details-${titleAlignment.storageKey}"),
        contentAlignment = Alignment.Center,
    ) {
        LiquidSwap(
            now,
            Modifier
                .fillMaxWidth()
                .padding(start = startPad, end = endPad)
                .sharedPlayerTitle(now.id),
            label = "player-track",
            direction = ::playerTrackDirection,
            contentKey = { it.id },
            motion = { from, to -> if (playerTrackDirection(from, to) == 0) LiquidTransition.Fade else LiquidTransition.Page },
        ) { track ->
            val miniPainter = artworkPainter.takeIf { track.id == now.id }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = showMiniCover && titleAlignment == PlayerTitleAlignment.START,
                    enter = miniEnter,
                    exit = miniExit,
                ) {
                    Row {
                        PlayerMiniCover(
                            artwork = track.artwork,
                            painter = miniPainter,
                            size = if (compact) 36.dp else 42.dp,
                            shape = miniShape,
                            modifier = Modifier.testTag("player-cover-in-cover"),
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = BiasAlignment.Horizontal(alignmentBias),
                ) {
                    PlayerMarqueeText(
                        text = track.title.ifBlank { "Выберите трек" },
                        style = title,
                        fontWeight = FontWeight.SemiBold,
                        fallbackColor = colors.onBackground,
                        colorState = frost?.inkState,
                        alignmentBias = alignmentBias,
                        fallbackLines = titleLines,
                        active = active,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = artistGap + if (showMiniCover && titleAlignment == PlayerTitleAlignment.CENTER) 2.dp else 0.dp),
                        horizontalArrangement = Arrangement.aligned(BiasAlignment.Horizontal(alignmentBias)),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AnimatedVisibility(
                            visible = showMiniCover && titleAlignment == PlayerTitleAlignment.CENTER,
                            enter = miniEnter,
                            exit = miniExit,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PlayerMiniCover(
                                    artwork = track.artwork,
                                    painter = miniPainter,
                                    size = if (compact) 20.dp else 24.dp,
                                    shape = if (vinylStyle) CircleShape else RoundedCornerShape(6.dp),
                                    modifier = Modifier.testTag("player-cover-in-cover"),
                                )
                                if (track.artist.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                }
                            }
                        }
                        if (track.artist.isNotBlank()) {
                            FrostText(
                                text = track.artist,
                                style = artist,
                                colorState = frost?.mutedState,
                                fallbackColor = colors.onSurfaceVariant,
                                textAlign = when (titleAlignment) {
                                    PlayerTitleAlignment.START -> TextAlign.Start
                                    PlayerTitleAlignment.CENTER -> TextAlign.Center
                                    PlayerTitleAlignment.END -> TextAlign.End
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.playerArtistClick(track, now, onArtistClick),
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showMiniCover && titleAlignment == PlayerTitleAlignment.END,
                    enter = miniEnter,
                    exit = miniExit,
                ) {
                    Row {
                        Spacer(Modifier.width(12.dp))
                        PlayerMiniCover(
                            artwork = track.artwork,
                            painter = miniPainter,
                            size = if (compact) 36.dp else 42.dp,
                            shape = miniShape,
                            modifier = Modifier.testTag("player-cover-in-cover"),
                        )
                    }
                }
            }
        }
        if (onLike != null) {
            FavoriteButton(
                favorite == true,
                onLike,
                Modifier.align(BiasAlignment(likeBias, 0f)),
                unselectedTint = colors.onSurfaceVariant,
                selectedTint = colors.primary,
                unselectedIcon = LiquidIcons.Favorite,
                selectedIcon = AppIcons.MaterialFavoriteFilled,
                gentle = frost != null,
                trackKey = now.id,
                unselectedTintState = frost?.inkState,
                selectedTintState = frost?.activeState,
            )
        }
    }
}

@Composable
private fun PlayerQueueSection(
    queueStyle: PlayerQueueStyle,
    upcoming: List<IndexedValue<QueueRow>>,
    compact: Boolean,
    extraCompact: Boolean,
    onOpenQueue: () -> Unit,
    onSelectQueueIndex: ((Int) -> Unit)?,
) {
    val frost = LocalPlayerFrost.current
    val reduced = LocalReduceMotion.current
    val colors = MaterialTheme.colorScheme
    val fallbackInk = colors.onSurface
    val fallbackMuted = colors.onSurfaceVariant
    val fallbackActive = colors.primary

    Box(
        Modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = if (reduced) snap() else BrandedMotion.damped(),
            ),
    ) {
        AnimatedContent(
            targetState = queueStyle,
            label = "player-queue-style-transition",
            transitionSpec = {
                if (reduced) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(tween(DesignTokens.MotionBranded.screen, delayMillis = 40, easing = LiquidEase)) togetherWith
                        fadeOut(BrandedMotion.menu(false))
                }
            },
        ) { currentStyle ->
            when (currentStyle) {
                PlayerQueueStyle.COMPACT -> {
                    val next = upcoming.firstOrNull()?.value
                    if (next != null) {
                        val label = buildString {
                            append(next.title.ifBlank { "Следующий трек" })
                            if (next.artist.isNotBlank()) {
                                append(" — ")
                                append(next.artist)
                            }
                        }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Row(
                                Modifier
                                    .heightIn(min = if (extraCompact) 26.dp else 32.dp)
                                    .clip(CircleShape)
                                    .drawFrostSurface(
                                        frost = frost,
                                        fallbackInk = fallbackInk,
                                        fillAlpha = 0.13f,
                                        borderAlpha = 0.18f,
                                    )
                                    .clickable(role = Role.Button, onClickLabel = "Открыть очередь", onClick = onOpenQueue)
                                    .padding(
                                        horizontal = if (extraCompact) 8.dp else 10.dp,
                                        vertical = if (extraCompact) 3.dp else 5.dp,
                                    )
                                    .testTag("player-queue-compact"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Cover(next.artwork, Modifier.size(if (extraCompact) 16.dp else 20.dp).clip(RoundedCornerShape(5.dp)))
                                FrostText(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = if (extraCompact) 11.sp else 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    colorState = frost?.inkState,
                                    fallbackColor = fallbackInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                PlayerQueueStyle.EXPANDED -> {
                    val visibleItems = remember(upcoming) { upcoming.take(5) }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .drawFrostSurface(
                                frost = frost,
                                fallbackInk = fallbackInk,
                                fillAlpha = 0.085f,
                                borderAlpha = 0.12f,
                                cornerRadius = 18.dp,
                            )
                            .padding(horizontal = 12.dp, vertical = if (compact) 6.dp else 8.dp)
                            .testTag("player-queue-expanded"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            FrostText(
                                text = if (upcoming.isNotEmpty()) "Далее в очереди" else "Очередь",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                colorState = frost?.mutedState,
                                fallbackColor = fallbackMuted,
                                maxLines = 1,
                            )
                            FrostText(
                                text = if (upcoming.isNotEmpty()) "Все (${upcoming.size})" else "Открыть",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                colorState = frost?.activeState,
                                fallbackColor = fallbackActive,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClick = onOpenQueue)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (visibleItems.isEmpty()) {
                            FrostText(
                                text = "Больше треков в очереди нет",
                                style = MaterialTheme.typography.bodySmall,
                                colorState = frost?.mutedState,
                                fallbackColor = fallbackMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = if (compact) 76.dp else 118.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                visibleItems.forEach { indexed ->
                                    val row = indexed.value
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(role = Role.Button, onClickLabel = "Слушать ${row.title}") {
                                                onSelectQueueIndex?.invoke(indexed.index) ?: onOpenQueue()
                                            }
                                            .padding(horizontal = 4.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Cover(row.artwork, Modifier.size(30.dp).clip(RoundedCornerShape(7.dp)))
                                        Column(Modifier.weight(1f)) {
                                            FrostText(
                                                text = row.title.ifBlank { "Без названия" },
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                                colorState = frost?.inkState,
                                                fallbackColor = fallbackInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (row.artist.isNotBlank()) {
                                                FrostText(
                                                    text = row.artist,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    colorState = frost?.mutedState,
                                                    fallbackColor = fallbackMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.playerArtistClick(track: NowPlaying, now: NowPlaying, onClick: (() -> Unit)?): Modifier =
    if (onClick != null && track.id == now.id && track.artist == now.artist) {
        clickable(role = Role.Button, onClickLabel = "Открыть профиль исполнителя", onClick = onClick)
    } else this

@Composable
private fun PlayerActionCapsules(
    hasTrack: Boolean,
    onAddToPlaylist: (() -> Unit)?,
    onQueue: () -> Unit,
    onDownload: (() -> Unit)?,
    downloaded: Boolean,
    onLyrics: () -> Unit,
    onSound: (() -> Unit)?,
    compact: Boolean,
    modifier: Modifier,
    downloadAllowed: Boolean = true,
) {
    val frost = LocalPlayerFrost.current
    val fallbackInk = MaterialTheme.colorScheme.onSurface
    val capsule = Modifier
        .drawBehind {
            val radius = size.minDimension / 2f
            drawRoundRect(
                color = (frost?.inkState?.value ?: fallbackInk).copy(alpha = .085f),
                cornerRadius = CornerRadius(radius, radius),
            )
        }
        .padding(horizontal = 4.dp)
    BoxWithConstraints(modifier.widthIn(max = 488.dp).fillMaxWidth()) {
        val buttonWidth = ((maxWidth - 24.dp) / 5).coerceIn(0.dp, 48.dp)
        val buttonHeight = if (compact) 48.dp else 54.dp
        Row(Modifier.fillMaxWidth().testTag("liquid-player-action-capsules"), horizontalArrangement = Arrangement.SpaceBetween) {
            Row(capsule, verticalAlignment = Alignment.CenterVertically) {
                PlayerActionIcon(
                    "Добавить в плейлист", LiquidIcons.Plus, { onAddToPlaylist?.invoke() },
                    enabled = onAddToPlaylist != null, width = buttonWidth, height = buttonHeight,
                )
                PlayerActionIcon(
                    "Открыть очередь", LiquidIcons.Queue, onQueue,
                    enabled = true, width = buttonWidth, height = buttonHeight,
                )
                val canInvokeDownload = onDownload != null && (downloaded || downloadAllowed)
                PlayerActionIcon(
                    if (downloaded) "Скачано на устройство" else "Скачать для офлайн",
                    if (downloaded) LiquidIcons.Check else LiquidIcons.Download, { if (canInvokeDownload) onDownload?.invoke() },
                    enabled = canInvokeDownload, width = buttonWidth, height = buttonHeight,
                )
            }
            Row(capsule, verticalAlignment = Alignment.CenterVertically) {
                PlayerActionIcon(
                    "Текст песни", LiquidIcons.LyricsLetter, onLyrics, enabled = hasTrack,
                    width = buttonWidth, height = buttonHeight,
                )
                PlayerActionIcon(
                    "Настройки звука", LiquidIcons.LyricsSettings, { onSound?.invoke() },
                    enabled = onSound != null, width = buttonWidth, height = buttonHeight,
                )
            }
        }
    }
}

private fun Modifier.drawFrostSurface(
    frost: PlayerFrostColors?,
    fallbackInk: Color,
    fillAlpha: Float,
    borderAlpha: Float = 0f,
    cornerRadius: Dp? = null,
): Modifier = this
    .drawBehind {
        val ink = frost?.inkState?.value ?: fallbackInk
        drawRect(ink.copy(alpha = fillAlpha))
    }
    .let { mod ->
        if (borderAlpha <= 0f) mod
        else mod.drawWithContent {
            drawContent()
            val ink = frost?.inkState?.value ?: fallbackInk
            val radiusPx = cornerRadius?.toPx() ?: (size.minDimension / 2f)
            drawMorphBorder(widthPx = 1f, color = ink.copy(alpha = borderAlpha), cornerRadiusPx = radiusPx)
        }
    }

@Composable
private fun FrostText(
    text: String,
    colorState: State<Color>?,
    fallbackColor: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    autoSize: TextAutoSize? = null,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    Text(
        text = text,
        modifier = modifier,
        color = colorState?.value ?: fallbackColor,
        fontSize = fontSize,
        fontWeight = fontWeight,
        textAlign = textAlign,
        overflow = overflow,
        maxLines = maxLines,
        autoSize = autoSize,
        onTextLayout = onTextLayout,
        style = style,
    )
}

@Composable
private fun FrostIcon(
    imageVector: ImageVector,
    colorState: State<Color>?,
    fallbackColor: Color,
    modifier: Modifier = Modifier,
) {
    AnimatedIcon(
        imageVector = imageVector,
        contentDescription = null,
        modifier = modifier,
        tint = colorState?.value ?: fallbackColor,
    )
}

@Composable
private fun FrostTextButton(
    text: String,
    colorState: State<Color>?,
    fallbackColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        colors = ButtonDefaults.textButtonColors(
            contentColor = colorState?.value ?: fallbackColor,
        ),
    ) {
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
