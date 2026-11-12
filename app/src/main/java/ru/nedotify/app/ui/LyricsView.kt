package ru.nedotify.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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

internal val LocalLyricsBackdropProvided = compositionLocalOf { false }

private const val LyricsFocalRatio = 0.42f
private const val LyricsBrowsePauseMs = 4_000L
private const val LyricsIntroThresholdMs = 800L
private val SpotifyScrollEase = CubicBezierEasing(0.18f, 1f, 0.30f, 1f)
private val SpotifyInkEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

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
        val isRtl = layout.getParagraphDirection(visualLine) == ResolvedTextDirection.Rtl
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
                isRtl = isRtl,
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

/** Darkened blurred album cover backdrop tailored for crisp white Spotify-style lyrics. */
@Composable
internal fun LyricsCoverBackdrop(
    artwork: String,
    offline: Boolean,
    modifier: Modifier = Modifier,
) {
    val atmosphere = rememberCoverAtmosphere(artwork, offline)
    val accent = atmosphere?.accent ?: Color(0xFF3E4A60)
    Box(modifier.background(Color(0xFF0A0D12))) {
        Crossfade(
            targetState = atmosphere?.blurred,
            modifier = Modifier.fillMaxSize(),
            animationSpec = tween(480, easing = LiquidEase),
            label = "lyrics-cover-backdrop",
        ) { bitmap ->
            val image = remember(bitmap) { bitmap?.asImageBitmap() }
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alpha = 0.88f,
                    filterQuality = FilterQuality.Low,
                )
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        listOf(accent.copy(alpha = if (atmosphere != null) 0.16f else 0.12f), Color.Transparent)
                    )
                )
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.00f to Color(0xFF080A0F).copy(alpha = 0.62f),
                        0.38f to Color(0xFF080A0F).copy(alpha = 0.54f),
                        0.72f to Color(0xFF080A0F).copy(alpha = 0.68f),
                        1.00f to Color(0xFF080A0F).copy(alpha = 0.86f),
                    )
                )
        )
    }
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
    artwork: String = "",
) {
    val list = key(trackId) { rememberLazyListState() }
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
    val rawPosition = positionUpdates?.value ?: position
    val displayPosState = rememberLyricsDisplayPosition(
        trackId = trackId,
        authoritativePositionMs = rawPosition,
        playing = playing,
        playbackSpeed = playbackSpeed,
        durationMs = duration,
        pendingSeekMs = pendingSeek,
    )

    val active by remember(lines, displayPosState) {
        derivedStateOf { activeLyricLine(lines, displayPosState.value) }
    }
    val reducedMotion = rememberReducedMotion()
    val page = when {
        current == null || current.loading -> LyricsPage.LOADING
        current.error != null -> LyricsPage.ERROR
        current.instrumental -> LyricsPage.INSTRUMENTAL
        lines.isEmpty() -> LyricsPage.PLAIN
        else -> LyricsPage.SYNCED
    }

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

    val density = LocalDensity.current
    val defaultLinePx = remember(density) { with(density) { 56.dp.toPx() } }
    val viewportHeight by remember(list) { derivedStateOf { list.layoutInfo.viewportSize.height } }

    LaunchedEffect(targetItemIndex, list, browsing, dragging, autoScroll, page, reducedMotion, viewportHeight) {
        if (!autoScroll || browsing || dragging || page != LyricsPage.SYNCED || viewportHeight <= 0 || lines.isEmpty()) {
            return@LaunchedEffect
        }
        val layout = snapshotFlow { list.layoutInfo }.first {
            it.totalItemsCount > targetItemIndex && it.viewportSize.height > 0
        }
        val focalY = layout.viewportStartOffset + layout.viewportSize.height * LyricsFocalRatio
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
        val snap = reducedMotion || !hasFocused
        if (visible != null) {
            val delta = visible.offset + visible.size / 2f - focalY
            if (abs(delta) > 1f) {
                if (snap) list.scrollBy(delta)
                else list.animateScrollBy(delta, tween(durationMillis = 480, easing = SpotifyScrollEase))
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
                list.animateScrollBy(estimatedCenter - focalY, tween(durationMillis = 460, easing = SpotifyScrollEase))
                val settledLayout = list.layoutInfo
                val settled = settledLayout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
                if (settled != null) {
                    val fineFocal = settledLayout.viewportStartOffset + settledLayout.viewportSize.height * LyricsFocalRatio
                    val fineDelta = settled.offset + settled.size / 2f - fineFocal
                    if (abs(fineDelta) > 1.5f) {
                        list.animateScrollBy(fineDelta, tween(durationMillis = 180, easing = SpotifyScrollEase))
                    }
                }
            } else {
                val half = (avgSize / 2f).roundToInt()
                list.scrollToItem(targetItemIndex, half)
                val afterLayout = snapshotFlow { list.layoutInfo }.first {
                    it.visibleItemsInfo.any { item -> item.index == targetItemIndex }
                }
                val settled = afterLayout.visibleItemsInfo.firstOrNull { it.index == targetItemIndex }
                if (settled != null) {
                    val fineFocal = afterLayout.viewportStartOffset + afterLayout.viewportSize.height * LyricsFocalRatio
                    val fineDelta = settled.offset + settled.size / 2f - fineFocal
                    if (abs(fineDelta) > 1f) list.scrollBy(fineDelta)
                }
            }
        }
        hasFocused = true
    }

    val needsOwnBackdrop = !LocalLyricsBackdropProvided.current &&
        (artwork.isNotBlank() || MaterialTheme.colorScheme.background.luminance() >= 0.5f)
    val surfaceModifier = if (needsOwnBackdrop) modifier.clip(RoundedCornerShape(22.dp)) else modifier

    Box(surfaceModifier) {
        if (needsOwnBackdrop) {
            LyricsCoverBackdrop(artwork, LocalOffline.current, Modifier.fillMaxSize())
        }
        LiquidSwap(page, Modifier.fillMaxSize(), label = "lyrics-state") { shown ->
            Box(Modifier.fillMaxSize()) {
                when (shown) {
                    LyricsPage.LOADING -> {
                        Column(
                            Modifier.fillMaxSize().padding(vertical = 28.dp, horizontal = 12.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator(color = Color.White)
                            Spacer(Modifier.height(14.dp))
                            Text("Ищем текст…", color = Color.White.copy(alpha = 0.72f))
                        }
                    }

                    LyricsPage.ERROR -> {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 14.dp)) {
                            EmptyState("Текст недоступен", current?.error.orEmpty(), "Повторить", onRetry)
                        }
                    }

                    LyricsPage.INSTRUMENTAL -> {
                        Column(Modifier.padding(top = 14.dp)) {
                            EmptyState("Без слов", "У этого трека инструментальная версия")
                        }
                    }

                    LyricsPage.PLAIN -> {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val plain = current?.plain.orEmpty()
                            if (plain.isBlank()) {
                                Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 14.dp)) {
                                    EmptyState("Текст не найден", "Для этого трека пока нет текста", "Повторить поиск", onRetry)
                                }
                            } else {
                                val fontSize = if (maxWidth < 310.dp) 20.sp else if (maxWidth >= 520.dp) 25.sp else 22.sp
                                val lineHeight = if (maxWidth < 310.dp) 29.sp else if (maxWidth >= 520.dp) 36.sp else 32.sp
                                val horizontalPad = if (maxWidth < 310.dp) 6.dp else if (maxWidth >= 520.dp) 18.dp else 8.dp
                                Column(
                                    Modifier
                                        .fillMaxSize()
                                        .lyricsEdgeFade()
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = horizontalPad, vertical = 22.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Column(Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
                                        Text(
                                            "Текст без синхронизации",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.56f),
                                        )
                                        Text(
                                            plain,
                                            fontFamily = FontFamily.SansSerif,
                                            fontSize = fontSize,
                                            lineHeight = lineHeight,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = (-0.25).sp,
                                            color = Color.White.copy(alpha = 0.92f),
                                            modifier = Modifier.padding(top = 14.dp),
                                        )
                                        current?.source?.takeIf { it.isNotBlank() }?.let { src ->
                                            LyricsSourceFooter(src, Modifier.padding(top = 28.dp, bottom = 12.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LyricsPage.SYNCED -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        val isNarrow = maxWidth < 310.dp
                        val isWide = maxWidth >= 520.dp
                        val fontSize = when {
                            isNarrow -> 22.sp
                            isWide -> 31.sp
                            else -> 26.sp
                        }
                        val lineHeight = when {
                            isNarrow -> 30.sp
                            isWide -> 41.sp
                            else -> 34.sp
                        }
                        val horizontalPad = when {
                            isNarrow -> 6.dp
                            isWide -> 16.dp
                            else -> 8.dp
                        }
                        val baseTextStyle = remember(fontSize, lineHeight) {
                            TextStyle(
                                fontFamily = FontFamily.SansSerif,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.35).sp,
                                textAlign = TextAlign.Start,
                            )
                        }
                        val halfLineDp = with(density) { (lineHeight / 2).toDp() }
                        val focalTopPadding = (maxHeight * LyricsFocalRatio - halfLineDp - 10.dp).coerceAtLeast(16.dp)
                        val focalBottomPadding = (maxHeight * (1f - LyricsFocalRatio)).coerceAtLeast(24.dp)
                        val sourceName = current?.source.orEmpty()

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .lyricsEdgeFade()
                                .nestedScroll(manualScroll),
                            state = list,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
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
                                        animationSpec = if (reducedMotion) snap() else tween(280, easing = SpotifyInkEase),
                                        label = "intro-dots-alpha",
                                    )
                                    Box(
                                        Modifier
                                            .widthIn(max = 680.dp)
                                            .fillMaxWidth()
                                            .padding(horizontal = horizontalPad, vertical = 10.dp)
                                            .graphicsLayer { alpha = introAlpha },
                                    ) {
                                        InstrumentalDots(
                                            active = introActive,
                                            playing = playing,
                                            reducedMotion = reducedMotion,
                                            tint = Color.White,
                                        )
                                    }
                                }
                            }

                            itemsIndexed(lines, key = { index, line -> "$index:${line.timeMs}" }) { index, line ->
                                val selected = index == active
                                val isPast = active >= 0 && index < active
                                val targetAlpha = when {
                                    selected -> 1f
                                    isPast -> 0.28f
                                    else -> 0.48f
                                }
                                val lineAlpha by animateFloatAsState(
                                    targetValue = targetAlpha,
                                    animationSpec = if (reducedMotion) snap() else tween(300, easing = SpotifyInkEase),
                                    label = "lyric-line-alpha",
                                )
                                val glowStrength by animateFloatAsState(
                                    targetValue = if (selected) 1f else 0f,
                                    animationSpec = if (reducedMotion) snap() else tween(300, easing = SpotifyInkEase),
                                    label = "lyric-line-glow",
                                )

                                val rowModifier = Modifier
                                    .widthIn(max = 680.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = duration > 0 && line.timeMs <= duration) {
                                        val target = line.timeMs.coerceIn(0, duration)
                                        pendingSeek = target
                                        browsing = false
                                        onSeek(target)
                                    }
                                    .semantics {
                                        this.selected = selected
                                        stateDescription = if (selected) "Текущая строка" else ""
                                    }
                                    .padding(horizontal = horizontalPad, vertical = 10.dp)

                                if (line.text.isBlank()) {
                                    Box(rowModifier) {
                                        InstrumentalDots(
                                            active = selected,
                                            playing = playing,
                                            reducedMotion = reducedMotion,
                                            tint = Color.White.copy(alpha = lineAlpha),
                                        )
                                    }
                                } else if (selected && line.words.isNotEmpty()) {
                                    WordSyncedLyricText(
                                        line = line,
                                        textStyle = baseTextStyle,
                                        positionProvider = { displayPosState.value },
                                        mutedAlpha = 0.42f,
                                        modifier = rowModifier,
                                    )
                                } else {
                                    val style = if (glowStrength > 0.01f) {
                                        baseTextStyle.copy(
                                            color = Color.White.copy(alpha = lineAlpha),
                                            shadow = Shadow(
                                                color = Color.White.copy(alpha = 0.24f * glowStrength),
                                                blurRadius = 18f,
                                            ),
                                        )
                                    } else {
                                        baseTextStyle.copy(color = Color.White.copy(alpha = lineAlpha))
                                    }
                                    Text(
                                        text = line.text,
                                        style = style,
                                        modifier = rowModifier,
                                    )
                                }
                            }

                            if (sourceName.isNotBlank()) {
                                item(key = "lyrics-source") {
                                    LyricsSourceFooter(
                                        source = sourceName,
                                        modifier = Modifier
                                            .widthIn(max = 680.dp)
                                            .fillMaxWidth()
                                            .padding(horizontal = horizontalPad, vertical = 18.dp),
                                    )
                                }
                            }
                        }

                        LiquidReveal(
                            visible = autoScroll && browsing,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                        ) {
                            FilledTonalButton(onClick = { browsing = false }) {
                                Icon(LiquidIcons.Lyrics, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("К текущей строке")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WordSyncedLyricText(
    line: LrcLine,
    textStyle: TextStyle,
    positionProvider: () -> Long,
    mutedAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val wordRanges = remember(line) { alignWordsToLine(line) }
    var textLayout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val strips = remember(textLayout, wordRanges) {
        val layout = textLayout
        if (layout == null || wordRanges.isEmpty()) emptyList() else buildVisualLineStrips(layout, wordRanges)
    }

    val activeColor = Color.White
    val mutedColor = Color.White.copy(alpha = mutedAlpha)
    val density = LocalDensity.current
    val maxFeatherPx = remember(density) { with(density) { 12.dp.toPx() } }

    val paintModifier = if (strips.isNotEmpty()) {
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val pos = positionProvider()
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
                                val rawP = wordHighlightProgress(seg.timeMs, seg.endTimeMs, pos)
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
                                        val feather = minOf(maxFeatherPx, segWidth * 0.42f)
                                        val brush = if (!seg.isRtl) {
                                            val fillX = seg.left + segWidth * p
                                            val gStart = (fillX - feather * 0.5f).coerceIn(seg.left, seg.right)
                                            val gEnd = (fillX + feather * 0.5f).coerceIn(gStart + 0.5f, seg.right + 0.5f)
                                            Brush.horizontalGradient(
                                                colors = listOf(activeColor, mutedColor),
                                                startX = gStart,
                                                endX = gEnd,
                                            )
                                        } else {
                                            val fillX = seg.right - segWidth * p
                                            val gStart = (fillX - feather * 0.5f).coerceIn(seg.left - 0.25f, seg.right - 0.25f)
                                            val gEnd = (fillX + feather * 0.5f).coerceIn(gStart + 0.25f, seg.right + 0.25f)
                                            Brush.horizontalGradient(
                                                colors = listOf(mutedColor, activeColor),
                                                startX = gStart,
                                                endX = gEnd,
                                            )
                                        }
                                        drawRect(
                                            brush = brush,
                                            topLeft = Offset(seg.left, strip.top),
                                            size = Size(segWidth, height),
                                            blendMode = BlendMode.SrcIn,
                                        )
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
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = Color.White.copy(alpha = 0.14f))
        Text(
            text = "Источник: $source",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.45f),
        )
    }
}

private fun Modifier.lyricsEdgeFade(): Modifier =
    this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color.Transparent,
                    0.10f to Color.Black,
                    0.84f to Color.Black,
                    1.00f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
