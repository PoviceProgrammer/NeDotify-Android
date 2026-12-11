package ru.nedotify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import ru.nedotify.app.data.LrcLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class LyricsPage { LOADING, ERROR, INSTRUMENTAL, PLAIN, SYNCED }

private const val LyricsFocalRatio = 0.45f
private const val LyricsBrowsePauseMs = 4_000L
private const val LyricsIntroThresholdMs = 800L
private val LyricsEase = CubicBezierEasing(0.16f, 1f, 0.30f, 1f)

internal data class WordCharRange(
    val startChar: Int,
    val endChar: Int,
    val timeMs: Long,
    val endTimeMs: Long,
)

internal data class VisualWordSegment(
    val left: Float,
    val right: Float,
    val timeMs: Long,
    val endTimeMs: Long,
    val partStartFraction: Float,
    val partEndFraction: Float,
    val isRtl: Boolean,
)

internal data class VisualLineStrip(
    val top: Float,
    val bottom: Float,
    val segments: List<VisualWordSegment>,
)

private class PositionAnchor(
    var posMs: Long,
    var frameNanos: Long = 0L,
    var lastAuthMs: Long = posMs,
    var lastPendingMs: Long? = null,
    var wasPaused: Boolean = true,
)

/**
 * Pure progress calculation for a word given explicit timestamps.
 * Never invents a duration when `endTimeMs <= timeMs`.
 */
internal fun wordHighlightProgress(timeMs: Long, endTimeMs: Long, positionMs: Long): Float {
    if (positionMs < timeMs) return 0f
    if (endTimeMs <= timeMs || positionMs >= endTimeMs) return 1f
    return ((positionMs - timeMs).toFloat() / (endTimeMs - timeMs)).coerceIn(0f, 1f)
}

internal fun alignWordsToLine(line: LrcLine): List<WordCharRange> {
    if (line.words.isEmpty() || line.text.isEmpty()) return emptyList()
    val joined = buildString(line.text.length) { line.words.forEach { append(it.text) } }
    if (joined == line.text) {
        var cursor = 0
        return line.words.mapNotNull { word ->
            val end = cursor + word.text.length
            val item = if (end > cursor) WordCharRange(cursor, end, word.timeMs, word.endTimeMs) else null
            cursor = end
            item
        }
    }
    var cursor = 0
    val ranges = ArrayList<WordCharRange>(line.words.size)
    for (word in line.words) {
        if (word.text.isEmpty()) continue
        val index = line.text.indexOf(word.text, cursor)
        if (index < 0) return emptyList()
        ranges += WordCharRange(index, index + word.text.length, word.timeMs, word.endTimeMs)
        cursor = index + word.text.length
    }
    return ranges
}

private fun buildVisualLineStrips(layout: TextLayoutResult, ranges: List<WordCharRange>): List<VisualLineStrip> {
    if (layout.lineCount == 0 || ranges.isEmpty()) return emptyList()
    val strips = ArrayList<VisualLineStrip>(layout.lineCount)
    var previousBottom = 0f
    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        val rawTop = layout.getLineTop(visualLine)
        val stripTop = if (visualLine == 0) 0f else maxOf(rawTop, previousBottom)
        val rawBottom = layout.getLineBottom(visualLine)
        val stripBottom = if (visualLine == layout.lineCount - 1) {
            maxOf(layout.size.height.toFloat(), rawBottom)
        } else {
            maxOf(stripTop, rawBottom)
        }
        previousBottom = stripBottom
        val lineSegments = ArrayList<VisualWordSegment>()
        for (range in ranges) {
            val segStart = maxOf(range.startChar, lineStart)
            val segEnd = minOf(range.endChar, lineEnd)
            if (segStart >= segEnd) continue
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            for (c in segStart until segEnd) {
                val box = layout.getBoundingBox(c)
                if (box.right > box.left) {
                    if (box.left < left) left = box.left
                    if (box.right > right) right = box.right
                }
            }
            if (!left.isFinite() || !right.isFinite() || right <= left) continue
            val totalChars = (range.endChar - range.startChar).coerceAtLeast(1).toFloat()
            val partStart = (segStart - range.startChar) / totalChars
            val partEnd = (segEnd - range.startChar) / totalChars
            lineSegments += VisualWordSegment(
                left = left,
                right = right,
                timeMs = range.timeMs,
                endTimeMs = range.endTimeMs,
                partStartFraction = partStart,
                partEndFraction = partEnd,
                isRtl = layout.getBidiRunDirection(segStart) == ResolvedTextDirection.Rtl,
            )
        }
        lineSegments.sortBy { it.left }
        strips += VisualLineStrip(stripTop, stripBottom, lineSegments)
    }
    return strips
}

/**
 * Single frame-accurate playback clock derived exclusively from PlaybackConnection's
 * authoritative `(position, playing, playbackSpeed)` state. Freezes immediately on pause,
 * snaps on seeks/track changes, and scales with playback speed.
 */
@Composable
internal fun rememberLyricsDisplayPosition(
    trackId: String,
    authoritativePositionMs: Long,
    playing: Boolean,
    playbackSpeed: Float,
    durationMs: Long,
    pendingSeekMs: Long? = null,
): State<Long> {
    val speed = playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
    val clampedAuth = authoritativePositionMs.coerceAtLeast(0L).let {
        if (durationMs > 0L) it.coerceAtMost(durationMs) else it
    }
    val displayPos = remember(trackId) { mutableLongStateOf(pendingSeekMs ?: clampedAuth) }
    val anchor = remember(trackId) { PositionAnchor(pendingSeekMs ?: clampedAuth) }

    SideEffect {
        if (pendingSeekMs != null) {
            if (anchor.lastPendingMs != pendingSeekMs) {
                anchor.lastPendingMs = pendingSeekMs
                anchor.posMs = pendingSeekMs
                anchor.frameNanos = 0L
                displayPos.longValue = pendingSeekMs
            }
            anchor.wasPaused = !playing
            return@SideEffect
        }
        anchor.lastPendingMs = null
        if (!playing) {
            anchor.posMs = clampedAuth
            anchor.lastAuthMs = clampedAuth
            anchor.frameNanos = 0L
            anchor.wasPaused = true
            displayPos.longValue = clampedAuth
        } else {
            val drift = clampedAuth - displayPos.longValue
            if (anchor.wasPaused || clampedAuth != anchor.lastAuthMs) {
                anchor.lastAuthMs = clampedAuth
                if (anchor.wasPaused || abs(drift) > 350L) {
                    anchor.posMs = clampedAuth
                    anchor.frameNanos = 0L
                    displayPos.longValue = clampedAuth
                } else if (clampedAuth >= displayPos.longValue) {
                    anchor.posMs = clampedAuth
                    anchor.frameNanos = 0L
                    displayPos.longValue = clampedAuth
                } else {
                    // Gently hold rather than flickering backwards on sub-350ms poll jitter.
                    anchor.posMs = clampedAuth
                    anchor.frameNanos = 0L
                }
            }
            anchor.wasPaused = false
        }
    }

    LaunchedEffect(trackId, playing, speed, durationMs) {
        if (!playing) return@LaunchedEffect
        // Re-anchor smoothly from current rendered position if speed changes mid-flight.
        anchor.posMs = maxOf(anchor.posMs, displayPos.longValue)
        anchor.frameNanos = 0L
        val maxAhead = maxOf(600L, (450f * speed).toLong())
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (anchor.lastPendingMs != null) return@withFrameNanos
                if (anchor.frameNanos == 0L) {
                    anchor.frameNanos = frameNanos
                } else {
                    val elapsedWallMs = (frameNanos - anchor.frameNanos).coerceAtLeast(0L) / 1_000_000.0
                    val rawTarget = (anchor.posMs + (elapsedWallMs * speed).toLong()).coerceAtLeast(0L)
                    val capped = rawTarget.coerceAtMost(anchor.lastAuthMs + maxAhead)
                    val bounded = if (durationMs > 0L) capped.coerceAtMost(durationMs) else capped
                    if (bounded > displayPos.longValue) {
                        displayPos.longValue = bounded
                    }
                }
            }
        }
    }

    return displayPos
}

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
) {
    val list = key(trackId) { rememberLazyListState() }
    val jumpOpacity = remember(trackId) { Animatable(1f) }
    var browsing by remember(trackId) { mutableStateOf(false) }
    var pendingSeek by remember(trackId) { mutableStateOf<Long?>(null) }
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
    val rawPosition = if (synced) positionUpdates?.value ?: position else position
    val displayPosState = rememberLyricsDisplayPosition(
        trackId = trackId,
        authoritativePositionMs = rawPosition,
        playing = playing && synced,
        playbackSpeed = playbackSpeed,
        durationMs = duration,
        pendingSeekMs = pendingSeek,
    )

    val active by remember(lines, displayPosState) {
        derivedStateOf { activeLyricLine(lines, displayPosState.value) }
    }
    val reducedMotion = LocalReduceMotion.current
    val powerSave = LocalPowerSave.current
    val scrollDuration = if (powerSave) 320 else 650
    val focusDuration = if (powerSave) 250 else 550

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
    LaunchedEffect(pendingSeek, positionUpdates, position) {
        val target = pendingSeek ?: return@LaunchedEffect
        withTimeoutOrNull(1_500) {
            snapshotFlow { positionUpdates?.value ?: position }.first { abs(it - target) <= 350 }
        }
        pendingSeek = null
    }

    val hasIntroDots = lines.isNotEmpty() && lines.first().timeMs > LyricsIntroThresholdMs
    val lineOffset = if (hasIntroDots) 1 else 0
    val targetItemIndex = if (lines.isEmpty()) 0
    else if (active < 0) 0
    else (active + lineOffset).coerceIn(0, lines.lastIndex + lineOffset)
    val focalRatio = LyricsFocalRatio

    val density = LocalDensity.current
    val defaultLinePx = remember(density) { with(density) { 68.dp.toPx() } }
    val viewportHeight by remember(list) { derivedStateOf { list.layoutInfo.viewportSize.height } }

    LaunchedEffect(targetItemIndex, focalRatio, list, browsing, dragging, autoScroll, page, reducedMotion, scrollDuration, viewportHeight) {
        jumpOpacity.snapTo(1f)
        if (!autoScroll || browsing || dragging || page != LyricsPage.SYNCED || viewportHeight <= 0 || lines.isEmpty()) {
            return@LaunchedEffect
        }
        val layout = snapshotFlow { list.layoutInfo }.first {
            it.totalItemsCount > targetItemIndex && it.viewportSize.height > 0
        }
        val focalY = layout.viewportStartOffset + layout.viewportSize.height * focalRatio
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
        val snap = reducedMotion || !hasFocused
        if (visible != null) {
            val delta = visible.offset + visible.size / 2f - focalY
            if (abs(delta) > 1f) {
                if (snap) list.scrollBy(delta)
                else list.animateScrollBy(delta, tween(durationMillis = scrollDuration, easing = LyricsEase))
            }
        } else {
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
                val anchor = if (targetItemIndex < firstVisible) layout.visibleItemsInfo.first()
                else layout.visibleItemsInfo.last()
                val estimatedCenter = anchor.offset + anchor.size / 2f + (targetItemIndex - anchor.index) * avgSize
                list.animateScrollBy(estimatedCenter - focalY, tween(durationMillis = scrollDuration, easing = LyricsEase))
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
                if (!snap) jumpOpacity.animateTo(.12f, tween(85, easing = LyricsEase))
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
                if (!snap) jumpOpacity.animateTo(1f, tween(180, easing = LyricsEase))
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
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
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
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .lyricsEdgeFade()
                                    .verticalScroll(rememberScrollState())
                                    .padding(vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Column(Modifier.widthIn(max = LyricsMeasure).fillMaxWidth().padding(horizontal = 24.dp)) {
                                    Text(
                                        "Текст без синхронизации",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        plain,
                                        fontSize = fontSize,
                                        lineHeight = lineHeight,
                                        fontWeight = FontWeight.Medium,
                                        color = LyricsInk,
                                        modifier = Modifier.padding(top = 16.dp),
                                    )
                                    current?.source?.takeIf { it.isNotBlank() }?.let { src ->
                                        LyricsSourceFooter(src, Modifier.padding(top = 32.dp, bottom = 12.dp))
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
                        isNarrow -> 28.sp
                        isWide -> 38.sp
                        else -> 32.sp
                    }
                    val lineHeight = when {
                        isNarrow -> 36.sp
                        isWide -> 48.sp
                        else -> 40.sp
                    }
                    val baseTextStyle = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = fontSize,
                            lineHeight = lineHeight,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.sp,
                            textAlign = TextAlign.Center,
                    )
                    val accent = MaterialTheme.colorScheme.primary
                    val halfLineDp = with(density) { (lineHeight / 2).toDp() }
                    val focalTopPadding = (maxHeight * focalRatio - halfLineDp - 12.dp).coerceAtLeast(16.dp)
                    val focalBottomPadding = (maxHeight * (1f - LyricsFocalRatio)).coerceAtLeast(24.dp)
                    val sourceName = current?.source.orEmpty()
                    val blurSteps = remember(density) {
                        with(density) { (1..8).map { step ->
                            val radius = (step * .25f).dp.toPx()
                            BlurEffect(radius, radius, TileMode.Decal)
                        } }
                    }
                    val glowRadius = with(density) { 18.dp.toPx() }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = jumpOpacity.value }
                            .lyricsEdgeFade()
                            .nestedScroll(manualScroll),
                        state = list,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        contentPadding = PaddingValues(
                            top = if (autoScroll) focalTopPadding else 16.dp,
                            bottom = if (autoScroll) focalBottomPadding else 28.dp,
                        ),
                    ) {
                        if (hasIntroDots) {
                            item(key = "intro-dots") {
                                val introActive = active < 0
                                val introAlpha by animateFloatAsState(
                                    targetValue = if (introActive) 1f else 0f,
                                    animationSpec = if (reducedMotion) snap() else tween(240, easing = LyricsEase),
                                    label = "intro-dots-alpha",
                                )
                                Box(
                                    Modifier
                                        .widthIn(max = LyricsMeasure)
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 12.dp)
                                        .graphicsLayer { alpha = introAlpha },
                                ) {
                                    InstrumentalDots(
                                        active = introActive,
                                        playing = playing,
                                        reducedMotion = reducedMotion,
                                        tint = accent,
                                        modifier = Modifier.align(Alignment.Center).semantics { contentDescription = "Вступление" },
                                    )
                                }
                            }
                        }

                        itemsIndexed(lines, key = { index, line -> "$index:${line.timeMs}" }) { index, line ->
                            val selected = index == active
                            val isPast = active >= 0 && index < active
                            val readable = browsing || reducedMotion
                            val targetAlpha = when {
                                selected -> 1f
                                readable -> if (isPast) .54f else .71f
                                isPast -> .08f
                                else -> .32f
                            }
                            val lineMotion = if (reducedMotion) snap() else tween<Float>(focusDuration, easing = LyricsEase)
                            val lineAlpha = animateFloatAsState(targetAlpha, lineMotion, label = "lyric-line-alpha")
                            val focus = animateFloatAsState(if (selected) 1f else 0f, lineMotion, label = "lyric-line-focus")
                            val past = animateFloatAsState(if (isPast) 1f else 0f, lineMotion, label = "lyric-line-past")

                            val rowModifier = Modifier
                                .widthIn(max = LyricsMeasure)
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(
                                    enabled = duration > 0 && line.timeMs in 0..duration,
                                    onClickLabel = "К этой строке",
                                ) {
                                    val target = line.timeMs.coerceIn(0, duration)
                                    pendingSeek = target
                                    browsing = false
                                    onSeek(target)
                                }
                                .semantics {
                                    this.selected = selected
                                    if (selected) stateDescription = "Текущая строка"
                                    if (line.text.isBlank()) contentDescription = "Инструментальный фрагмент"
                                }
                                .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp)

                            Box(rowModifier, contentAlignment = Alignment.Center) {
                                val ink = Modifier.graphicsLayer {
                                    val progress = focus.value
                                    alpha = lineAlpha.value
                                    if (!reducedMotion) {
                                        val restingScale = .95f - .01f * past.value
                                        scaleX = restingScale + (1.06f - restingScale) * progress
                                        scaleY = scaleX
                                        val blurStep = ((8f - 2f * past.value) * (1f - progress)).roundToInt()
                                        renderEffect = if (readable || powerSave) null else blurSteps.getOrNull(blurStep - 1)
                                    }
                                }
                                if (line.text.isBlank()) {
                                    InstrumentalDots(
                                        active = selected,
                                        playing = playing,
                                        reducedMotion = reducedMotion,
                                        tint = accent,
                                        modifier = ink,
                                    )
                                } else if (selected && line.words.isNotEmpty()) {
                                    WordSyncedLyricText(
                                        line = line,
                                        textStyle = baseTextStyle,
                                        positionProvider = { displayPosState.value },
                                        reducedMotion = reducedMotion,
                                        modifier = Modifier.fillMaxWidth().then(ink),
                                    )
                                } else {
                                    val glow = if (!readable && !powerSave && line.words.isEmpty()) focus.value else 0f
                                    Text(
                                        text = line.text,
                                        style = baseTextStyle.copy(shadow = if (glow > 0f) {
                                            Shadow(accent.copy(alpha = .32f * glow), blurRadius = glowRadius)
                                        } else null),
                                        color = LyricsInk,
                                        modifier = Modifier.fillMaxWidth().then(ink),
                                    )
                                }
                            }
                        }

                        if (sourceName.isNotBlank()) {
                            item(key = "lyrics-source") {
                                LyricsSourceFooter(
                                    source = sourceName,
                                    modifier = Modifier
                                        .widthIn(max = LyricsMeasure)
                                        .fillMaxWidth()
                                        .padding(start = 40.dp, end = 24.dp, top = 24.dp, bottom = 16.dp),
                                )
                            }
                        }
                    }

                    LiquidReveal(
                        visible = autoScroll && browsing,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { browsing = false },
                            colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                                containerColor = accent, contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        ) {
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
            if (onRetry != null) TextButton(onRetry) { Text("Повторить поиск") }
        }
    }
}

@Composable
private fun WordSyncedLyricText(
    line: LrcLine,
    textStyle: TextStyle,
    positionProvider: () -> Long,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val wordRanges = remember(line) { alignWordsToLine(line) }
    var textLayout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val strips = remember(textLayout, wordRanges) {
        val layout = textLayout
        if (layout == null || wordRanges.isEmpty()) emptyList() else buildVisualLineStrips(layout, wordRanges)
    }

    val activeColor = LyricsInk

    val paintModifier = if (strips.isNotEmpty()) {
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val pos = positionProvider()
                val mutedColor = LyricsInk.copy(alpha = .38f)
                for (strip in strips) {
                    if (strip.bottom <= strip.top) continue
                    clipRect(0f, strip.top, size.width, strip.bottom) {
                        val height = strip.bottom - strip.top
                        val segs = strip.segments
                        if (segs.isEmpty()) {
                            drawRect(mutedColor, Offset(0f, strip.top), Size(size.width, height), blendMode = BlendMode.SrcIn)
                        } else {
                            var cursorX = 0f
                            var prevCompleted = false
                            var lastCompleted = false
                            for (index in segs.indices) {
                                val seg = segs[index]
                                val rawP = if (reducedMotion && pos >= seg.timeMs) 1f
                                    else wordHighlightProgress(seg.timeMs, seg.endTimeMs, pos)
                                val span = (seg.partEndFraction - seg.partStartFraction).coerceAtLeast(1e-4f)
                                val p = ((rawP - seg.partStartFraction) / span).coerceIn(0f, 1f)
                                if (seg.left > cursorX) {
                                    val gapColor = if (index == 0) {
                                        if (p > 0f && !seg.isRtl) activeColor else mutedColor
                                    } else {
                                        if (prevCompleted && p > 0f) activeColor else mutedColor
                                    }
                                    drawRect(
                                        color = gapColor,
                                        topLeft = Offset(cursorX, strip.top),
                                        size = Size(seg.left - cursorX, height),
                                        blendMode = BlendMode.SrcIn,
                                    )
                                }
                                val segWidth = (seg.right - seg.left).coerceAtLeast(0.5f)
                                when {
                                    p <= 0f -> drawRect(
                                        color = mutedColor,
                                        topLeft = Offset(seg.left, strip.top),
                                        size = Size(segWidth, height),
                                        blendMode = BlendMode.SrcIn,
                                    )
                                    p >= 1f -> drawRect(
                                        color = activeColor,
                                        topLeft = Offset(seg.left, strip.top),
                                        size = Size(segWidth, height),
                                        blendMode = BlendMode.SrcIn,
                                    )
                                    else -> {
                                        val filledWidth = segWidth * p
                                        val unfilledWidth = segWidth - filledWidth
                                        val activeX = if (seg.isRtl) seg.left + unfilledWidth else seg.left
                                        val mutedX = if (seg.isRtl) seg.left else seg.left + filledWidth
                                        drawRect(activeColor, Offset(activeX, strip.top), Size(filledWidth, height),
                                            blendMode = BlendMode.SrcIn)
                                        drawRect(mutedColor, Offset(mutedX, strip.top), Size(unfilledWidth, height),
                                            blendMode = BlendMode.SrcIn)
                                    }
                                }
                                cursorX = maxOf(cursorX, seg.right)
                                prevCompleted = p >= 1f
                                lastCompleted = p >= 1f
                            }
                            if (cursorX < size.width) {
                                drawRect(
                                    color = if (lastCompleted) activeColor else mutedColor,
                                    topLeft = Offset(cursorX, strip.top),
                                    size = Size(size.width - cursorX, height),
                                    blendMode = BlendMode.SrcIn,
                                )
                            }
                        }
                    }
                }
            }
    } else {
        modifier
    }

    Text(
        text = line.text,
        style = textStyle.copy(color = activeColor),
        onTextLayout = { textLayout = it },
        modifier = paintModifier,
    )
}

@Composable
private fun InstrumentalDots(
    active: Boolean,
    playing: Boolean,
    reducedMotion: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val phase = remember { Animatable(0f) }
    LaunchedEffect(active, playing, reducedMotion) {
        if (!active || !playing || reducedMotion) return@LaunchedEffect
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
        val progress = phase.value
        for (i in 0 until 3) {
            val wave = if (active && playing && !reducedMotion) {
                val shifted = ((progress - i * 0.22f) % 1f + 1f) % 1f
                (0.5f + 0.5f * sin(shifted * 2f * PI.toFloat())).coerceIn(0f, 1f)
            } else {
                0.7f
            }
            val dotAlpha = if (active) (0.36f + 0.64f * wave) * tint.alpha else tint.alpha
            val scale = if (active && playing && !reducedMotion) 0.90f + 0.22f * wave else 1f
            drawCircle(
                color = tint.copy(alpha = dotAlpha.coerceIn(0f, 1f)),
                radius = baseRadius * scale,
                center = Offset(startX + i * spacing, cy),
            )
        }
    }
}

@Composable
private fun LyricsSourceFooter(source: String, modifier: Modifier = Modifier) {
    Text(
        text = "Источник · $source",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

private fun Modifier.lyricsEdgeFade(): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color.Transparent,
                    0.15f to Color.Black,
                    0.85f to Color.Black,
                    1.00f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
