package ru.nedotify.app.ui

import android.app.ActivityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.core.content.getSystemService
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.nedotify.app.R
import ru.nedotify.app.data.extractTranslatableLines
import ru.nedotify.app.ui.style.controls.BrandedSpinner
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class LyricsPage { LOADING, ERROR, INSTRUMENTAL, PLAIN, SYNCED }

private const val LyricsFocalRatio = .34f
private const val LyricsBrowsePauseMs = 4_000L
private const val LyricsIntroThresholdMs = 800L
private val LyricsEase = CubicBezierEasing(0.25f, .65f, .30f, 1f)
private val LyricsFollowEase = CubicBezierEasing(.24f, 0f, .22f, 1f)

@Composable
internal fun LyricsContent(
    state: LyricsState,
    trackId: String,
    position: Long,
    duration: Long,
    autoScroll: Boolean,
    modifier: Modifier = Modifier,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    positionUpdates: State<Long>? = null,
    playing: Boolean = false,
    playbackSpeed: Float = 1f,
    sharedSeek: PlaybackSeekState? = null,
    displayPosition: State<Long>? = null,
    showBrowseControl: Boolean = true,
    topChromeInset: Dp = 0.dp,
    bottomChromeInset: Dp = 0.dp,
    canSeekLine: () -> Boolean = { true },
    onDismissTranslationStatus: () -> Unit = {},
) {
    val list = key(trackId) { rememberLazyListState() }
    val jumpOpacity = remember(trackId) { Animatable(1f) }
    val lineLead = remember(trackId) { mutableFloatStateOf(0f) }
    var followedItem by remember(trackId) { mutableIntStateOf(-1) }
    var browsing by remember(trackId) { mutableStateOf(false) }
    var hasFocused by remember(trackId) { mutableStateOf(false) }

    val manualScroll = remember(trackId) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                return Offset.Zero
            }
        }
    }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val current = state.takeIf { it.trackId == trackId }
    val lines = current?.lines.orEmpty()
    val page = when {
        current == null || current.loading && !current.hasContent -> LyricsPage.LOADING
        current.error != null -> LyricsPage.ERROR
        current.instrumental -> LyricsPage.INSTRUMENTAL
        lines.isEmpty() -> LyricsPage.PLAIN
        else -> LyricsPage.SYNCED
    }
    val synced = page == LyricsPage.SYNCED
    val seek = sharedSeek ?: remember(trackId) { PlaybackSeekState() }
    if (sharedSeek == null) ObservePlaybackSeek(seek) { positionUpdates?.value ?: position }
    val scrubbing by remember(seek) { derivedStateOf { seek.preview != null } }
    val displayPosState = displayPosition ?: rememberPlaybackDisplayPosition(
        trackId = trackId,
        authoritativePosition = { positionUpdates?.value ?: position },
        playing = playing && synced,
        playbackSpeed = playbackSpeed,
        durationMs = duration,
        seek = seek,
    )

    val active by remember(lines, displayPosState) {
        derivedStateOf { activeLyricLine(lines, displayPosState.value) }
    }
    val reducedMotion = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val maxScrollDuration = if (powerSave) 300 else 560

    LaunchedEffect(dragging) { if (dragging) browsing = true }
    LaunchedEffect(list, browsing, dragging) {
        if (browsing && !dragging) {
            snapshotFlow { list.isScrollInProgress }.collectLatest { moving ->
                if (!moving) {
                    delay(LyricsBrowsePauseMs)
                    browsing = false
                }
            }
        }
    }
    LaunchedEffect(scrubbing) { if (scrubbing) browsing = false }

    val hasIntroDots = lines.isNotEmpty() && lines.first().timeMs > LyricsIntroThresholdMs
    val lineOffset = if (hasIntroDots) 1 else 0
    val targetItemIndex = if (lines.isEmpty()) 0
    else if (active < 0) 0
    else (active + lineOffset).coerceIn(0, lines.lastIndex + lineOffset)
    val focalRatio = LyricsFocalRatio

    val density = LocalDensity.current
    val defaultLinePx = remember(density) { with(density) { 68.dp.toPx() } }
    val viewportHeight by remember(list) { derivedStateOf { list.layoutInfo.viewportSize.height } }

    LaunchedEffect(targetItemIndex, focalRatio, list, browsing, dragging, scrubbing, autoScroll, page, reducedMotion,
        maxScrollDuration, playbackSpeed, lines, viewportHeight) {
        fun settleLineLead() {
            if (reducedMotion || powerSave) lineLead.floatValue = 0f
            else if (lineLead.floatValue != 0f) launch {
                animate(lineLead.floatValue, 0f, animationSpec = tween(130, easing = LyricsEase)) { value, _ ->
                    lineLead.floatValue = value
                }
            }
        }
        if (!autoScroll || browsing || dragging || scrubbing || page != LyricsPage.SYNCED || viewportHeight <= 0 || lines.isEmpty()) {
            settleLineLead()
            if (reducedMotion) jumpOpacity.snapTo(1f)
            else if (jumpOpacity.value < 1f) jumpOpacity.animateTo(1f, tween(150, easing = LyricsEase))
            return@LaunchedEffect
        }
        val layout = snapshotFlow { list.layoutInfo }.first {
            it.totalItemsCount > targetItemIndex && it.viewportSize.height > 0
        }
        val focalY = layout.viewportStartOffset + layout.viewportSize.height * focalRatio
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
        val snap = reducedMotion || !hasFocused
        val consecutive = followedItem >= 0 && abs(targetItemIndex - followedItem) == 1
        val nextTime = lines.getOrNull(active + 1)?.timeMs
        val speed = playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
        // A new line should reach its focal point before the next timestamp.
        // The small reserve also absorbs frame quantisation and sample delivery.
        val remainingMs = nextTime?.let { ((it - displayPosState.value).coerceAtLeast(0L) / speed).toInt() }
        val scrollDuration = if (consecutive && remainingMs != null) {
            (remainingMs * .8f).toInt().coerceIn(120, maxScrollDuration)
        } else maxScrollDuration
        val followEase = if (scrollDuration < maxScrollDuration) LyricsEase else LyricsFollowEase
        followedItem = targetItemIndex
        fun restoreOpacity() {
            if (jumpOpacity.value < 1f) launch {
                if (snap) jumpOpacity.snapTo(1f)
                else jumpOpacity.animateTo(1f, tween(150, easing = LyricsEase))
            }
        }
        if (visible != null) {
            restoreOpacity()
            val delta = visible.offset + visible.size / 2f - focalY
            if (!snap && !powerSave && consecutive && abs(delta) > 1f) {
                val maxLeadPx = with(density) { 10.dp.toPx() }
                val peakLead = (delta * -.12f).coerceIn(-maxLeadPx, maxLeadPx)
                val initialLead = lineLead.floatValue
                list.scroll {
                    var consumed = 0f
                    animate(0f, 1f, animationSpec = tween(scrollDuration, easing = LinearEasing)) { time, _ ->
                        val progress = followEase.transform(time)
                        consumed += scrollBy(delta * progress - consumed)
                        val remaining = 1f - progress
                        // The focused row leads early, then returns to its normal layout position.
                        val carry = (1f - time * 5f).coerceAtLeast(0f)
                        lineLead.floatValue = initialLead * carry + peakLead * 6.75f * progress * remaining * remaining
                    }
                }
            } else {
                settleLineLead()
                if (abs(delta) > 1f) {
                    if (snap) list.scrollBy(delta)
                    else list.animateScrollBy(delta, tween(durationMillis = scrollDuration, easing = followEase))
                }
            }
        } else {
            settleLineLead()
            val firstVisible = layout.visibleItemsInfo.firstOrNull()?.index ?: 0
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            val distanceItems = when {
                targetItemIndex < firstVisible -> firstVisible - targetItemIndex
                targetItemIndex > lastVisible -> targetItemIndex - lastVisible
                else -> 0
            }
            val avgSize = layout.visibleItemsInfo.takeIf { it.isNotEmpty() }
                ?.map { it.size }?.average()?.toFloat() ?: defaultLinePx
            if (!snap && distanceItems in 1..6 && layout.visibleItemsInfo.isNotEmpty()) {
                restoreOpacity()
                val anchor = if (targetItemIndex < firstVisible) layout.visibleItemsInfo.first()
                else layout.visibleItemsInfo.last()
                val estimatedCenter = anchor.offset + anchor.size / 2f + (targetItemIndex - anchor.index) * avgSize
                list.animateScrollBy(estimatedCenter - focalY, tween(durationMillis = scrollDuration, easing = followEase))
                val settledLayout = list.layoutInfo
                val settled = settledLayout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
                if (settled != null) {
                    val fineFocal = settledLayout.viewportStartOffset + settledLayout.viewportSize.height * focalRatio
                    val fineDelta = settled.offset + settled.size / 2f - fineFocal
                    if (abs(fineDelta) > 1.5f) {
                        list.animateScrollBy(fineDelta, tween(durationMillis = 160, easing = LyricsEase))
                    }
                }
            } else {
                if (!snap) jumpOpacity.animateTo(0f, tween(100, easing = LyricsEase))
                val half = (avgSize / 2f).roundToInt()
                list.scrollToItem(targetItemIndex, half)
                val afterLayout = snapshotFlow { list.layoutInfo }.first {
                    it.visibleItemsInfo.any { item -> item.index == targetItemIndex }
                }
                val settled = afterLayout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
                if (settled != null) {
                    val fineFocal = afterLayout.viewportStartOffset + afterLayout.viewportSize.height * focalRatio
                    val fineDelta = settled.offset + settled.size / 2f - fineFocal
                    if (abs(fineDelta) > 1f) list.scrollBy(fineDelta)
                }
                restoreOpacity()
            }
        }
        hasFocused = true
    }

    LiquidSwap(page, modifier, label = "lyrics-state", motion = { _, _ -> LiquidTransition.Fade }) { shown ->
        Box(Modifier.fillMaxSize()) {
            when (shown) {
                LyricsPage.LOADING -> {
                    Column(
                        Modifier.fillMaxSize().padding(vertical = 28.dp, horizontal = 12.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BrandedSpinner(28.dp)
                        Spacer(Modifier.height(16.dp))
                        Text("Ищем текст…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                LyricsPage.ERROR -> {
                    LyricsNotice("Текст недоступен", current?.error.orEmpty(), onRetry)
                }

                LyricsPage.INSTRUMENTAL -> {
                    LyricsNotice("Инструментальный трек")
                }

                LyricsPage.PLAIN -> {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val plain = current?.plain.orEmpty()
                        if (plain.isBlank()) {
                            LyricsNotice("Текст не найден", onRetry = onRetry)
                        } else {
                            val fontSize = if (maxWidth < 340.dp) 22.sp else if (maxWidth >= 520.dp) 28.sp else 24.sp
                            val lineHeight = if (maxWidth < 340.dp) 32.sp else if (maxWidth >= 520.dp) 40.sp else 34.sp
                            val plainLines = remember(plain) { extractTranslatableLines(plain, emptyList()) }
                            val showTranslation = current?.translationEnabled == true && current.translatedLines.isNotEmpty()
                            val translatedLines = if (showTranslation) current?.translatedLines.orEmpty() else emptyList()
                            val transStyle = sonethLyricsStyle(fontSize * .68f, lineHeight * .70f, synced = false)
                            LazyColumn(
                                Modifier
                                    .fillMaxSize()
                                    .lyricsEdgeFade(),
                                contentPadding = PaddingValues(top = 24.dp + topChromeInset, bottom = 24.dp + bottomChromeInset),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                item(key = "plain-header", contentType = "header") {
                                    Column(
                                        Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            "Текст без синхронизации",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        LyricsTranslationStatusBanner(
                                            current,
                                            Modifier.padding(top = 8.dp),
                                            onDismiss = onDismissTranslationStatus,
                                        )
                                    }
                                }
                                val plainGap = if (showTranslation) 10.dp else 4.dp
                                itemsIndexed(
                                    plainLines,
                                    key = { idx, _ -> "plain-$idx" },
                                    contentType = { _, orig -> if (orig.isBlank()) "blank" else "line" },
                                ) { idx, orig ->
                                    Box(
                                        Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = 24.dp, vertical = plainGap / 2),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (orig.isBlank()) {
                                            Spacer(Modifier.height(10.dp))
                                        } else {
                                            val tr = translatedLines.getOrNull(idx).orEmpty().trim()
                                            val showTr = showTranslation && tr.isNotEmpty() && !tr.equals(orig.trim(), ignoreCase = true)
                                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(
                                                    orig,
                                                    style = sonethLyricsStyle(fontSize, lineHeight, synced = false),
                                                    color = LyricsInk,
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                if (showTranslation || showTr) {
                                                    AnimatedVisibility(
                                                        visible = showTr,
                                                        enter = if (reducedMotion) EnterTransition.None else expandVertically(tween(200, easing = LyricsEase)) + fadeIn(tween(200, easing = LyricsEase)),
                                                        exit = if (reducedMotion) ExitTransition.None else shrinkVertically(tween(160, easing = LyricsEase)) + fadeOut(tween(140, easing = LyricsEase)),
                                                    ) {
                                                        Text(
                                                            tr,
                                                            style = transStyle,
                                                            color = LyricsInk.copy(alpha = .70f),
                                                            textAlign = TextAlign.Center,
                                                            modifier = Modifier.fillMaxWidth().padding(top = 3.dp).testTag("lyric-translation-plain-$idx"),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                current?.source?.takeIf { it.isNotBlank() }?.let { src ->
                                    item(key = "plain-footer", contentType = "footer") {
                                        Box(
                                            Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = 24.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            LyricsSourceFooter(src, current.isManual, Modifier.padding(top = 32.dp, bottom = 12.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LyricsPage.SYNCED -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    val isNarrow = maxWidth < 340.dp
                    val isWide = maxWidth >= 520.dp
                    val fontSize = when {
                        isNarrow -> 24.sp
                        isWide -> 34.sp
                        else -> 28.sp
                    }
                    val lineHeight = when {
                        isNarrow -> 31.sp
                        isWide -> 44.sp
                        else -> 36.sp
                    }
                    val baseTextStyle = sonethLyricsStyle(fontSize, lineHeight, synced = true).copy(textAlign = TextAlign.Start)
                    val translationTextStyle = sonethLyricsStyle(fontSize * .64f, lineHeight * .68f, synced = false).copy(textAlign = TextAlign.Start)
                    val showTranslation = current?.translationEnabled == true && current.translatedLines.isNotEmpty()
                    val translatedLines = if (showTranslation) current?.translatedLines.orEmpty() else emptyList()
                    val halfLineDp = with(density) { (lineHeight / 2).toDp() }
                    val focalTopPadding = (maxHeight * focalRatio - halfLineDp - 12.dp).coerceAtLeast(16.dp)
                    val focalBottomPadding = (maxHeight * (1f - LyricsFocalRatio)).coerceAtLeast(24.dp)
                    val sourceName = current?.source.orEmpty()
                    val isManualSource = current?.isManual == true
                    val context = LocalContext.current
                    val lowRam = remember(context) {
                        context.getSystemService<ActivityManager>()?.isLowRamDevice == true
                    }
                    val isScrolling by remember(list) { derivedStateOf { list.isScrollInProgress } }
                    val blurSteps = remember(density, lowRam) {
                        if (lowRam) emptyList()
                        else with(density) { (1..8).map { step ->
                            val radius = (step * .25f).dp.toPx()
                            BlurEffect(radius, radius, TileMode.Decal)
                        } }
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("lyrics-lines")
                            .lyricsEdgeFade { jumpOpacity.value }
                            .nestedScroll(manualScroll),
                        state = list,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(
                            top = if (autoScroll) focalTopPadding else 16.dp + topChromeInset,
                            bottom = if (autoScroll) focalBottomPadding else 28.dp + bottomChromeInset,
                        ),
                    ) {
                        if (hasIntroDots) {
                            item(key = "intro-dots") {
                                val introActive = active < 0
                                val introAlpha = animateFloatAsState(
                                    targetValue = when {
                                        introActive -> .66f
                                        active == 0 -> .24f
                                        else -> 0f
                                    },
                                    animationSpec = if (reducedMotion) snap() else tween(240, easing = LyricsEase),
                                    label = "intro-dots-alpha",
                                )
                                Box(
                                    Modifier
                                        .widthIn(max = LyricsMeasure)
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 12.dp)
                                        .graphicsLayer { alpha = introAlpha.value },
                                ) {
                                    InstrumentalDots(
                                        active = introActive,
                                        playing = playing,
                                        reducedMotion = reducedMotion,
                                        tint = LyricsInk,
                                        modifier = Modifier.align(Alignment.CenterStart)
                                            .then(if (introActive) Modifier.semantics { contentDescription = "Вступление" } else Modifier),
                                    )
                                }
                            }
                        }

                        itemsIndexed(lines, key = { index, line -> "$index:${line.timeMs}" }) { index, line ->
                            val selected = index == active
                            val isPast = active >= 0 && index < active
                            val readable = browsing || reducedMotion
                            val distance = abs(index - active)
                            val targetAlpha = when {
                                selected -> 1f
                                readable -> if (isPast) .54f else .71f
                                else -> when (distance) {
                                    1 -> .50f
                                    2 -> .36f
                                    3 -> .24f
                                    else -> (.20f - .02f * (distance - 4)).coerceAtLeast(.10f)
                                }
                            }
                            val lineMotion = when {
                                reducedMotion -> snap()
                                powerSave -> tween<Float>(150, easing = LyricsEase)
                                else -> spring(dampingRatio = 1f, stiffness = 520f, visibilityThreshold = .01f)
                            }
                            val fade = if (reducedMotion) snap() else tween<Float>(150, easing = LyricsEase)
                            val lineAlpha = animateFloatAsState(targetAlpha, fade, label = "lyric-line-alpha")
                            val leadWeight = animateFloatAsState(
                                if (selected) 1f else if (distance == 1) .18f else 0f,
                                fade, label = "lyric-line-lead",
                            )
                            val manualScrolling = (browsing || dragging) && isScrolling
                            val disableBlur = readable || powerSave || lowRam || manualScrolling
                            val blur = animateFloatAsState(
                                if (disableBlur) 0f else when (distance) {
                                    1 -> 1f
                                    2 -> 3f
                                    3 -> 6f
                                    4 -> 8f
                                    else -> 0f
                                },
                                if (manualScrolling || lowRam) snap() else lineMotion,
                                label = "lyric-line-blur",
                            )

                            val rowModifier = Modifier
                                .widthIn(max = LyricsMeasure)
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(
                                    enabled = duration > 0 && line.timeMs in 0..duration,
                                    onClickLabel = "К этой строке",
                                ) {
                                    if (canSeekLine()) {
                                        browsing = false
                                        seek.commit(line.timeMs, duration, onSeek)
                                    }
                                }
                                .semantics {
                                    this.selected = selected
                                    if (selected) stateDescription = "Текущая строка"
                                    if (line.text.isBlank()) contentDescription = "Инструментальный фрагмент"
                                }
                                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)

                            Box(rowModifier, contentAlignment = Alignment.CenterStart) {
                                val ink = Modifier.graphicsLayer {
                                    alpha = lineAlpha.value
                                    if (!reducedMotion && !powerSave) translationY = lineLead.floatValue * leadWeight.value
                                    renderEffect = if (lowRam || powerSave || manualScrolling || distance !in 1..4) {
                                        null
                                    } else {
                                        blurSteps.getOrNull(blur.value.roundToInt() - 1)
                                    }
                                }
                                if (line.text.isBlank()) {
                                    InstrumentalDots(
                                        active = selected,
                                        playing = playing,
                                        reducedMotion = reducedMotion,
                                        tint = LyricsInk,
                                        modifier = ink,
                                    )
                                } else {
                                    val tr = translatedLines.getOrNull(index).orEmpty().trim()
                                    val showTr = showTranslation && tr.isNotEmpty() && !tr.equals(line.text.trim(), ignoreCase = true)
                                    Column(Modifier.fillMaxWidth().then(ink)) {
                                        Text(
                                            text = line.text,
                                            style = baseTextStyle,
                                            color = LyricsInk,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        AnimatedVisibility(
                                            visible = showTr,
                                            enter = if (reducedMotion) EnterTransition.None else expandVertically(tween(200, easing = LyricsEase)) + fadeIn(tween(200, easing = LyricsEase)),
                                            exit = if (reducedMotion) ExitTransition.None else shrinkVertically(tween(160, easing = LyricsEase)) + fadeOut(tween(140, easing = LyricsEase)),
                                        ) {
                                            Text(
                                                text = tr,
                                                style = translationTextStyle,
                                                color = LyricsInk.copy(alpha = .72f),
                                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("lyric-translation-$index"),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (sourceName.isNotBlank()) {
                            item(key = "lyrics-source") {
                                LyricsSourceFooter(
                                    source = sourceName,
                                    isManual = isManualSource,
                                    modifier = Modifier
                                        .widthIn(max = LyricsMeasure)
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 16.dp),
                                )
                            }
                        }
                    }

                    LyricsTranslationStatusBanner(
                        current,
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp + topChromeInset, start = 16.dp, end = 16.dp),
                        onDismiss = onDismissTranslationStatus,
                    )

                    LiquidReveal(
                        visible = showBrowseControl && autoScroll && browsing,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp + bottomChromeInset),
                    ) {
                        BrandedTextButton(onClick = { browsing = false }) {
                            AnimatedIcon(AppIcons.Lyrics, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("К текущей строке")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsNotice(title: String, message: String = "", onRetry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedIcon(AppIcons.Lyrics, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleLarge, color = LyricsInk, textAlign = TextAlign.Center)
            if (message.isNotBlank()) Text(
                message, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            if (onRetry != null) BrandedTextButton(onRetry) { Text("Повторить поиск") }
        }
    }
}

@Composable
private fun InstrumentalDots(
    active: Boolean,
    playing: Boolean,
    reducedMotion: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val started = rememberLifecycleStarted()
    val powerSave = LocalPowerSave.current
    val animate = active && playing && !reducedMotion && !powerSave && started
    val phase = remember { Animatable(0f) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (isActive) {
            val current = phase.value % 1f
            val remainingMs = ((1f - current) * 1_350f).roundToInt().coerceAtLeast(16)
            phase.animateTo(1f, tween(durationMillis = remainingMs, easing = LinearEasing))
            phase.snapTo(0f)
        }
    }
    Canvas(modifier.height(28.dp).width(52.dp)) {
        val baseRadius = 4.5.dp.toPx()
        val cy = size.height / 2f
        val spacing = 14.dp.toPx()
        val startX = baseRadius + 2.dp.toPx()
        val progress = if (animate) phase.value else 0f
        for (i in 0 until 3) {
            val wave = if (animate) {
                val shifted = ((progress - i * 0.22f) % 1f + 1f) % 1f
                (0.5f + 0.5f * sin(shifted * 2f * PI.toFloat())).coerceIn(0f, 1f)
            } else {
                0.7f
            }
            val dotAlpha = if (active) (0.36f + 0.64f * wave) * tint.alpha else tint.alpha
            val scale = if (animate) 0.90f + 0.22f * wave else 1f
            drawCircle(
                color = tint.copy(alpha = dotAlpha.coerceIn(0f, 1f)),
                radius = baseRadius * scale,
                center = Offset(startX + i * spacing, cy),
            )
        }
    }
}

@Composable
private fun LyricsTranslationStatusBanner(
    state: LyricsState?,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit = {},
) {
    val loading = state?.translationLoading == true
    val notice = state?.translationNotice.orEmpty()
    val error = state?.translationError.orEmpty()
    val visible = loading || notice.isNotBlank() || error.isNotBlank()
    val reduced = LocalReduceMotion.current
    val shape = RoundedCornerShape(14.dp)
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (reduced) EnterTransition.None else fadeIn(tween(160, easing = LyricsEase)) + expandVertically(tween(180, easing = LyricsEase)),
        exit = if (reduced) ExitTransition.None else fadeOut(tween(140, easing = LyricsEase)) + shrinkVertically(tween(160, easing = LyricsEase)),
    ) {
        Row(
            Modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .94f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
                .then(if (!loading) Modifier.clickable(onClick = onDismiss) else Modifier)
                .padding(horizontal = 12.dp, vertical = 7.dp)
                .testTag("lyrics-translation-banner"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (loading) {
                BrandedSpinner(14.dp)
                Text(
                    stringResource(R.string.lyrics_translation_loading),
                    style = MaterialTheme.typography.labelMedium,
                    color = LyricsInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (error.isNotBlank()) {
                Text(
                    error,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (notice.isNotBlank()) {
                Text(
                    notice,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun LyricsSourceFooter(source: String, isManual: Boolean = false, modifier: Modifier = Modifier) {
    Text(
        text = if (isManual) {
            stringResource(R.string.lyrics_translation_source_banner_manual, source)
        } else {
            stringResource(R.string.lyrics_translation_source_banner, source)
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

private fun Modifier.lyricsEdgeFade(opacity: () -> Float = { 1f }): Modifier =
    this
        .graphicsLayer {
            alpha = opacity()
            compositingStrategy = CompositingStrategy.Offscreen
        }
        .drawWithCache {
            val fade = Brush.verticalGradient(
                0.00f to Color.Transparent,
                0.10f to Color.Black,
                0.80f to Color.Black,
                1.00f to Color.Transparent,
            )
            onDrawWithContent {
                drawContent()
                drawRect(fade, blendMode = BlendMode.DstIn)
            }
        }
