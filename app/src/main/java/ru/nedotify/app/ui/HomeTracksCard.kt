package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.artworkModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.brandedContourColor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val HomeTracksPerPage = 5
private val TrackGlowXFactors = floatArrayOf(0.24f, 0.62f, 0.28f, 0.68f, 0.26f)

@Composable
internal fun HomeTracksCard(
    tracks: List<Track>,
    trackRow: @Composable (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pages = remember(tracks) { tracks.chunked(HomeTracksPerPage) }
    val pager = rememberPagerState(pageCount = { pages.size })
    val palette = MaterialTheme.colorScheme
    val dark = palette.background.luminance() < 0.5f
    val amoled = dark && palette.background == Color.Black
    val containerColor = palette.surfaceContainerLow.copy(alpha = if (dark) 0.55f else 0.72f)
    val neutralGlow = remember(palette.surfaceContainerHigh, palette.onSurfaceVariant, dark) {
        lerp(palette.surfaceContainerHigh, palette.onSurfaceVariant, if (dark) 0.14f else 0.10f)
    }
    val contour = brandedContourColor()
    val reducedMotion = LocalReduceMotion.current
    val shape = RoundedCornerShape(20.dp)

    val context = LocalContext.current.applicationContext
    val offline = LocalOffline.current
    val extractedColors = remember(context, offline) { mutableStateMapOf<String, Color>() }
    val failedCovers = remember(context, offline) { mutableSetOf<String>() }

    val activeCoverUrls by remember(pages, pager) {
        derivedStateOf {
            if (pages.isEmpty()) emptyList()
            else {
                val current = pager.currentPage.coerceIn(0, pages.lastIndex)
                val first = (current - 1).coerceAtLeast(0)
                val last = (current + 1).coerceAtMost(pages.lastIndex)
                buildList {
                    for (pageIndex in first..last) {
                        for (track in pages[pageIndex]) {
                            val url = track.coverUrl.trim()
                            if (url.isNotEmpty()) add(url)
                        }
                    }
                }.distinct()
            }
        }
    }

    LaunchedEffect(context, offline, activeCoverUrls) {
        activeCoverUrls.forEach { url ->
            if (url in extractedColors || url in failedCovers) return@forEach
            launch {
                val model = withContext(Dispatchers.IO) {
                    artworkModel(url, offline, context.filesDir)
                }
                if (model == null) {
                    failedCovers.add(url)
                    return@launch
                }
                val atmosphere = CoverAtmospheres.cached(model) ?: CoverAtmospheres.load(context, model)
                if (atmosphere != null) {
                    extractedColors[url] = atmosphere.playerPalette.base
                } else {
                    failedCovers.add(url)
                }
            }
        }
    }

    val pageHeights = remember { mutableStateMapOf<Int, Int>() }
    LaunchedEffect(pages.size) {
        pageHeights.keys.removeAll { it >= pages.size }
    }
    val animatedHeight = remember { Animatable(0f) }
    val hasMeasuredHeight = remember { mutableStateOf(false) }

    LaunchedEffect(pages.size, pager, reducedMotion) {
        snapshotFlow {
            val target = interpolatePageHeightPx(
                pageHeights = pageHeights,
                pageCount = pages.size,
                currentPage = pager.currentPage,
                currentPageOffsetFraction = pager.currentPageOffsetFraction,
            )
            target to pager.isScrollInProgress
        }.collectLatest { (target, scrolling) ->
            if (target == null) return@collectLatest
            if (!hasMeasuredHeight.value || reducedMotion || scrolling) {
                hasMeasuredHeight.value = true
                animatedHeight.snapTo(target.toFloat())
            } else {
                animatedHeight.animateTo(target.toFloat(), BrandedMotion.runner())
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Треки", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            HomeTrackPageIndicator(pager)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(containerColor),
        ) {
            HomeTracksGlowBackground(
                pages = pages,
                pager = pager,
                extractedColors = extractedColors,
                neutralGlow = neutralGlow,
                dark = dark,
                amoled = amoled,
                reducedMotion = reducedMotion,
                modifier = Modifier.matchParentSize(),
            )
            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home-tracks-pager")
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minHeight = 0))
                        val height = if (hasMeasuredHeight.value) {
                            constraints.constrainHeight(animatedHeight.value.roundToInt().coerceAtLeast(1))
                        } else {
                            placeable.height
                        }
                        layout(placeable.width, height) {
                            placeable.placeRelative(0, 0)
                        }
                    },
                userScrollEnabled = pages.size > 1,
                beyondViewportPageCount = if (pages.size > 1) 1 else 0,
                verticalAlignment = Alignment.Top,
                flingBehavior = PagerDefaults.flingBehavior(
                    state = pager,
                    snapAnimationSpec = if (reducedMotion) snap() else BrandedMotion.runner(),
                ),
            ) { page ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            if (size.height > 0 && pageHeights[page] != size.height) {
                                pageHeights[page] = size.height
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    pages[page].forEach { track -> key(track.id) { trackRow(track) } }
                }
            }
            Box(Modifier.matchParentSize().border(1.dp, contour, shape))
        }
    }
}

@Composable
private fun HomeTracksGlowBackground(
    pages: List<List<Track>>,
    pager: PagerState,
    extractedColors: Map<String, Color>,
    neutralGlow: Color,
    dark: Boolean,
    amoled: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val chromaticAlpha = when {
        amoled -> 0.20f
        dark -> 0.28f
        else -> 0.16f
    }
    val neutralAlpha = when {
        amoled -> 0.08f
        dark -> 0.12f
        else -> 0.08f
    }
    val colorSpec = BrandedMotion.palette<Color>(reducedMotion)
    val slotColorForPage: (Int, Int) -> Color? = { pageIndex, slot ->
        val pageTracks = pages.getOrNull(pageIndex)
        val track = pageTracks?.getOrNull(slot)
        if (track == null) {
            null
        } else {
            val raw = track.coverUrl.trim().takeIf { it.isNotEmpty() }?.let { extractedColors[it] }
            if (raw == null) {
                neutralGlow.copy(alpha = neutralAlpha)
            } else {
                val tuned = mutedTrackGlowColor(raw, neutralGlow, dark)
                val alpha = if (tuned == neutralGlow) neutralAlpha else chromaticAlpha
                tuned.copy(alpha = alpha)
            }
        }
    }
    val animatedSlots = Array(HomeTracksPerPage) { slot ->
        val target by remember(pages, pager, extractedColors, neutralGlow, dark, amoled, slot) {
            derivedStateOf {
                interpolatePageGlowSlot(
                    pageCount = pages.size,
                    currentPage = pager.currentPage,
                    currentPageOffsetFraction = pager.currentPageOffsetFraction,
                    colorAt = { pageIndex -> slotColorForPage(pageIndex, slot) },
                    fallback = neutralGlow.copy(alpha = 0f),
                )
            }
        }
        animateColorAsState(target, colorSpec, label = "tracks-glow-$slot")
    }
    val effectiveRowCount by remember(pages, pager) {
        derivedStateOf {
            interpolatePageRowCount(pages, pager.currentPage, pager.currentPageOffsetFraction)
        }
    }

    val glowCache = remember {
        object {
            var width = -1
            var height = -1
            var count = -1f
            val colors = LongArray(HomeTracksPerPage) { -1L }
            var bitmap: ImageBitmap? = null
            val drawScope = CanvasDrawScope()
        }
    }

    Box(
        modifier.drawBehind {
            val count = effectiveRowCount.coerceAtLeast(1f)
            val targetW = (size.width * 0.35f).roundToInt().coerceIn(1, 512)
            val targetH = (size.height * 0.35f).roundToInt().coerceIn(1, 512)
            var dirty = glowCache.bitmap == null ||
                glowCache.width != targetW ||
                glowCache.height != targetH ||
                glowCache.count != count
            for (slot in 0 until HomeTracksPerPage) {
                val cVal = animatedSlots[slot].value.value.toLong()
                if (glowCache.colors[slot] != cVal) {
                    glowCache.colors[slot] = cVal
                    dirty = true
                }
            }
            if (dirty) {
                val bmp = if (glowCache.bitmap != null && glowCache.width == targetW && glowCache.height == targetH) {
                    glowCache.bitmap!!
                } else {
                    ImageBitmap(targetW, targetH, ImageBitmapConfig.Argb8888).also {
                        glowCache.bitmap = it
                        glowCache.width = targetW
                        glowCache.height = targetH
                    }
                }
                glowCache.count = count
                val canvas = ComposeCanvas(bmp)
                val bw = targetW.toFloat()
                val bh = targetH.toFloat()
                val radius = maxOf(bw * 0.74f, (bh / count) * 2.4f)
                glowCache.drawScope.draw(this, layoutDirection, canvas, Size(bw, bh)) {
                    drawRect(Color.Transparent, blendMode = BlendMode.Clear)
                    for (slot in 0 until HomeTracksPerPage) {
                        val color = animatedSlots[slot].value
                        if (color.alpha <= 0.004f) continue
                        val center = Offset(
                            x = bw * TrackGlowXFactors[slot],
                            y = ((slot + 0.5f) / count) * bh,
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.0f to color,
                                0.36f to color.copy(alpha = color.alpha * 0.60f),
                                0.68f to color.copy(alpha = color.alpha * 0.20f),
                                1.0f to color.copy(alpha = 0f),
                                center = center,
                                radius = radius,
                            ),
                            radius = radius,
                            center = center,
                        )
                    }
                }
            }
            glowCache.bitmap?.let { bmp ->
                drawImage(
                    image = bmp,
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
                    filterQuality = FilterQuality.Medium,
                )
            }
        },
    )
}

internal fun mutedTrackGlowColor(raw: Color, neutral: Color, dark: Boolean): Color {
    val r = raw.red.coerceIn(0f, 1f)
    val g = raw.green.coerceIn(0f, 1f)
    val b = raw.blue.coerceIn(0f, 1f)
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val saturation = if (max > 0f) delta / max else 0f
    if (saturation <= 0.12f) return neutral

    val hue = when {
        delta == 0f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }

    val targetSat = saturation.coerceAtMost(if (dark) 0.72f else 0.56f)
    val targetVal = if (dark) max.coerceIn(0.36f, 0.78f) else max.coerceIn(0.42f, 0.84f)
    val tuned = hsvToColor(hue, targetSat, targetVal)
    return lerp(neutral, tuned, if (dark) 0.86f else 0.72f)
}

private fun hsvToColor(hue: Float, saturation: Float, value: Float): Color {
    val c = value * saturation
    val x = c * (1f - abs((hue / 60f) % 2f - 1f))
    val m = value - c
    val (r1, g1, b1) = when {
        hue < 60f -> Triple(c, x, 0f)
        hue < 120f -> Triple(x, c, 0f)
        hue < 180f -> Triple(0f, c, x)
        hue < 240f -> Triple(0f, x, c)
        hue < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(r1 + m, g1 + m, b1 + m, 1f)
}

internal fun interpolatePageHeightPx(
    pageHeights: Map<Int, Int>,
    pageCount: Int,
    currentPage: Int,
    currentPageOffsetFraction: Float,
): Int? {
    if (pageCount <= 0) return null
    val position = (currentPage + currentPageOffsetFraction).coerceIn(0f, (pageCount - 1).toFloat())
    val leftPage = floor(position).toInt().coerceIn(0, pageCount - 1)
    val rightPage = ceil(position).toInt().coerceIn(0, pageCount - 1)
    val fraction = (position - leftPage).coerceIn(0f, 1f)
    val left = pageHeights[leftPage]
    val right = pageHeights[rightPage]
    return when {
        left != null && right != null -> (left + (right - left) * fraction).roundToInt()
        else -> left ?: right
    }
}

internal fun interpolatePageGlowSlot(
    pageCount: Int,
    currentPage: Int,
    currentPageOffsetFraction: Float,
    colorAt: (Int) -> Color?,
    fallback: Color,
): Color {
    if (pageCount <= 0) return fallback
    val position = (currentPage + currentPageOffsetFraction).coerceIn(0f, (pageCount - 1).toFloat())
    val leftPage = floor(position).toInt().coerceIn(0, pageCount - 1)
    val rightPage = ceil(position).toInt().coerceIn(0, pageCount - 1)
    val fraction = (position - leftPage).coerceIn(0f, 1f)
    val left = colorAt(leftPage)
    val right = colorAt(rightPage)
    return when {
        left != null && right != null -> lerp(left, right, fraction)
        left != null -> lerp(left, left.copy(alpha = 0f), fraction)
        right != null -> lerp(right.copy(alpha = 0f), right, fraction)
        else -> fallback
    }
}

internal fun interpolatePageRowCount(
    pages: List<List<Track>>,
    currentPage: Int,
    currentPageOffsetFraction: Float,
): Float {
    if (pages.isEmpty()) return 1f
    val position = (currentPage + currentPageOffsetFraction).coerceIn(0f, (pages.size - 1).toFloat())
    val leftPage = floor(position).toInt().coerceIn(0, pages.lastIndex)
    val rightPage = ceil(position).toInt().coerceIn(0, pages.lastIndex)
    val fraction = (position - leftPage).coerceIn(0f, 1f)
    val left = pages[leftPage].size.coerceAtLeast(1)
    val right = pages[rightPage].size.coerceAtLeast(1)
    return left + (right - left) * fraction
}

@Composable
private fun HomeTrackPageIndicator(pager: PagerState) {
    val count = pager.pageCount
    val dot = 6.dp
    val capsule = 18.dp
    val spacing = 7.dp
    val width = capsule + (dot + spacing) * (count - 1).coerceAtLeast(0)
    val ink = MaterialTheme.colorScheme.onBackground
    val muted = ink.copy(alpha = .25f)
    Canvas(
        Modifier.size(width, 24.dp).testTag("home-tracks-page-indicator").semantics {
            stateDescription = "Страница ${(pager.settledPage + 1).coerceAtMost(count)} из $count"
        },
    ) {
        // The signed page offset stays continuous when Compose changes the closest page.
        val position = pager.currentPage + pager.currentPageOffsetFraction
        val diameter = dot.toPx()
        val radius = CornerRadius(diameter / 2)
        val top = center.y - diameter / 2
        var start = 0f
        for (page in 0 until count) {
            val focus = (1f - abs(position - page)).coerceIn(0f, 1f)
            val length = diameter + (capsule.toPx() - diameter) * focus
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - start - length else start
            drawRoundRect(lerp(muted, ink, focus), Offset(left, top), Size(length, diameter), radius)
            start += length + spacing.toPx()
        }
    }
}
