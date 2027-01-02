package ru.nedotify.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.controls.*

internal enum class LibraryTrackCollection(
    val filter: String, val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val emptyTitle: String, val emptyMessage: String,
) {
    FAVORITES("favorites", LiquidIcons.Favorite, "Здесь будут любимые треки", "Нажмите сердечко рядом с треком, чтобы добавить его сюда."),
    FILES("local", LiquidIcons.FolderOpen, "Пока нет файлов", "Добавьте аудиофайлы с устройства."),
    ALL("all", LiquidIcons.Music, "Пока нет музыки", "Добавьте файлы с устройства или найдите музыку в поиске."),
    DOWNLOADS("downloads", LiquidIcons.Download, "Пока нет загрузок", "Сохраните трек для офлайна через его меню.");

    val canImport get() = this == FILES || this == ALL
    val offersDownloads get() = this == FAVORITES || this == ALL

    companion object {
        fun forFilter(filter: String) = entries.firstOrNull { it.filter == filter }
    }
}

internal fun playlistTrackMatches(track: Track, query: String): Boolean =
    ru.nedotify.app.data.matchesLocalSearch(query, track.title, track.artist, track.album)

private val PlaylistBarHeight = 56.dp
private val PlaylistHeroBodyMinHeight = 228.dp
private val PlaylistHeroFadeTail = 52.dp
private val PlaylistCompactRadius = 20.dp
private val PlaylistMinCollapseRange = 120.dp
private const val PlaylistToolsIndex = 2

private fun smoothstep(progress: Float, from: Float, to: Float): Float {
    val t = ((progress - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

@Composable
private fun playlistStatusTopPadding(): Dp {
    val chromeTop = chromeTopPadding()
    val statusBarsTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return maxOf(chromeTop, statusBarsTop)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun BrandedPlaylistPage(
    state: LiquidPlaylistState,
    actions: LiquidPlaylistActions,
    modifier: Modifier,
    cover: @Composable (String, Modifier) -> Unit,
    trackRow: (@Composable (Track, Int) -> Unit)?,
    collection: LibraryTrackCollection? = null,
    playEnabled: Boolean = state.tracks.isNotEmpty(),
    additionalInfo: String? = null,
    restoreScroll: Boolean = true,
    playingTrackId: () -> String? = { state.currentTrackId },
) {
    val palette = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val statusTop = playlistStatusTopPadding()
    val barTotalHeight = statusTop + PlaylistBarHeight
    val barTotalHeightPx = with(density) { barTotalHeight.toPx() }
    val minCollapseRangePx = with(density) { PlaylistMinCollapseRange.toPx() }
    var heroHeightPx by remember(density, statusTop) {
        mutableIntStateOf(with(density) { (statusTop + PlaylistHeroBodyMinHeight).roundToPx() })
    }
    val collapseProgress = remember(listState, reduced, barTotalHeightPx, minCollapseRangePx) {
        derivedStateOf {
            val range = (heroHeightPx - barTotalHeightPx).coerceAtLeast(minCollapseRangePx)
            val raw = if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset.toFloat() / range).coerceIn(0f, 1f)
            if (reduced) { if (raw >= .5f) 1f else 0f } else raw
        }
    }
    val compactForA11y by remember(collapseProgress) {
        derivedStateOf { collapseProgress.value > .6f }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val trimmed = query.trim()
    val entries = remember(state.tracks, trimmed) {
        state.tracks.withIndex().filter { trimmed.isEmpty() || playlistTrackMatches(it.value, trimmed) }
    }
    val bottom = chromeBottomPadding()
    val scroll = Modifier.restorePlayingRow(listState, restoreScroll, barTotalHeight, bottom, stickyHeaderKey = "tools") {
        val id = playingTrackId()
        if (state.loading || id == null) null
        else entries.indexOfFirst { it.value.id == id }.let { if (it >= 0) it + 3 else -1 }
    }
    fun updateQuery(value: String) {
        // Keep the filter field anchored right below the compact top bar while its result set changes.
        if (listState.firstVisibleItemIndex >= PlaylistToolsIndex) {
            listState.requestScrollToItem(PlaylistToolsIndex, -barTotalHeightPx.roundToInt())
        }
        query = value
    }
    // One fixed backdrop source: the first two distinct covers, in playlist order.
    // It never follows the currently playing track.
    val covers = remember(state.coverUrl, state.artworkTracks) {
        (listOf(state.coverUrl) + state.artworkTracks.map { it.coverUrl })
            .map { it.trim() }.filter(String::isNotEmpty).distinct().take(2)
    }
    val artworkEnabled = state.artworkBackground && !LocalPowerSave.current
    val backdropCover = if (artworkEnabled) covers.firstOrNull() else null
    val hasArtwork = backdropCover != null
    val ink = if (hasArtwork) Color.White else palette.onBackground
    val translucentBlurredBar = collection == LibraryTrackCollection.DOWNLOADS
    val glassStyle = LocalGlassStyle.current
    val contentVisible = LocalChromeContentVisible.current
    val topBarBlurEnabled = translucentBlurredBar && LocalGlass.current && glassStyle.enabled && glassStyle.tier != "none" && !LocalPowerSave.current && contentVisible
    val topBarHaze = remember { HazeState() }
    val searchFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    fun focusSearch() {
        scope.launch {
            try {
                if (reduced) listState.scrollToItem(PlaylistToolsIndex, -barTotalHeightPx.roundToInt())
                else listState.animateScrollToItem(PlaylistToolsIndex, -barTotalHeightPx.roundToInt())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The field may already be at the top; focusing proceeds regardless.
            }
            runCatching { searchFocus.requestFocus() }
        }
    }
    // Report artwork status bar contrast to MusicApp so overlapping transitions never clobber system icons.
    val statusBarHost = LocalRouteStatusBar.current
    if (statusBarHost != null) {
        val owner = remember { Any() }
        val routeKey = remember { statusBarHost.routeKey }
        SideEffect { statusBarHost.report(owner, routeKey, hasArtwork) }
        DisposableEffect(owner) {
            onDispose { statusBarHost.clear(owner) }
        }
    }
    Box(modifier.fillMaxSize()) {
        if (hasArtwork) {
            PlaylistBackdrop(
                covers = covers,
                progress = collapseProgress,
                compactHeight = barTotalHeight,
                expandedHeight = with(density) { heroHeightPx.toDp() } + PlaylistHeroFadeTail,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        LazyColumn(
            Modifier
                .fillMaxSize()
                .then(if (topBarBlurEnabled) Modifier.hazeSource(topBarHaze) else Modifier)
                .testTag("playlist-tracks")
                .then(scroll),
            state = listState,
            contentPadding = PaddingValues(bottom = 20.dp + bottom),
        ) {
            item(key = "hero", contentType = "hero") {
                Box(Modifier.fillMaxWidth()
                    .heightIn(min = statusTop + PlaylistHeroBodyMinHeight)
                    .onGloballyPositioned { positioned ->
                        val height = positioned.size.height
                        if (height > 0 && height != heroHeightPx) heroHeightPx = height
                    }
                    .padding(top = barTotalHeight)
                    .testTag("playlist-hero")) {
                    PlaylistHeroContent(
                        state = state, onEdit = actions.edit, progress = collapseProgress,
                        hasArtwork = hasArtwork, ink = ink, additionalInfo = additionalInfo,
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                }
            }
            item(key = "actions", contentType = "actions") { PlaylistActions(state, actions, collection, playEnabled) }
            item(key = "tools", contentType = "tools") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlaylistFilterField(query, ::updateQuery,
                            if (collection == null) "Найти в плейлисте" else "Найти в разделе",
                            Modifier.weight(1f), focusRequester = searchFocus)
                        PlaylistActionButton(LiquidIcons.Sort, "Сортировка треков", actions.sort)
                    }
                    val largeText = LocalDensity.current.fontScale >= 1.6f && LocalUiStyle.current == UiStyle.Branded
                    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center,
                        maxItemsInEachRow = if (largeText) 2 else 3) {
                        Text("Композиции", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                        Text(if (trimmed.isEmpty()) state.tracks.size.toString() else "${entries.size} из ${state.tracks.size}",
                            style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant,
                            maxLines = 1, modifier = (if (largeText) Modifier else Modifier.weight(1f)).testTag("playlist-track-count"))
                        Text(state.sortLabel, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant)
                    }
                }
            }
            if (state.loading) item(key = "loading") {
                Column(liquidItemMotion().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrandedLinearProgress(null, Modifier.fillMaxWidth())
                    Text(if (state.smart) "Подбираем треки…" else "Загружаем плейлист…", style = MaterialTheme.typography.bodySmall)
                }
            } else if (entries.isEmpty()) item(key = "empty") {
                Column(liquidItemMotion().padding(16.dp)) {
                    when {
                        trimmed.isNotEmpty() -> EmptyState("Треки не найдены", "Проверьте название или имя исполнителя.", "Очистить поиск", { updateQuery("") })
                        collection != null -> EmptyState(collection.emptyTitle, collection.emptyMessage)
                        state.smart -> EmptyState("Нет подходящих треков", "Измените правила или обновите подборку.")
                        else -> EmptyState("В плейлисте пока нет треков", "Добавьте музыку из библиотеки.")
                    }
                }
            }
            items(entries, key = { it.value.id }, contentType = { "track" }) { (index, track) ->
                Box(liquidItemMotion().fillMaxWidth().padding(horizontal = 16.dp)) {
                    if (trackRow != null) trackRow(track, index)
                    else LiquidTrackListRow(track, state.currentTrackId == track.id, index + 1, { actions.playTrack(track) },
                        actions.trackMore?.let { callback -> { callback(track) } }, cover)
                }
            }
            if (trimmed.isNotEmpty() && entries.size < 6) item(key = "search-clearance") {
                Spacer(Modifier.fillParentMaxHeight(.86f))
            }
        }
        PlaylistTopBar(
            state = state, actions = actions, collection = collection, hasArtwork = hasArtwork,
            backdropCover = backdropCover, ink = ink, statusTop = statusTop,
            progress = collapseProgress, compactForA11y = compactForA11y, playEnabled = playEnabled,
            onSearch = ::focusSearch,
            translucentBlurred = translucentBlurredBar,
            hazeState = if (topBarBlurEnabled) topBarHaze else null,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/**
 * Scroll-driven expanded backdrop behind the list: the first two covers split
 * diagonally and smoothly collapse in height while sweeping into the first
 * cover alone, handing off seamlessly to the pinned compact top bar.
 */
@Composable
private fun PlaylistBackdrop(
    covers: List<String>,
    progress: State<Float>,
    compactHeight: Dp,
    expandedHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val pageBackground = MaterialTheme.colorScheme.background
    val compactHeightPx = with(LocalDensity.current) { compactHeight.toPx() }
    val fadeToPage = remember(pageBackground) {
        Brush.verticalGradient(
            0f to Color.Transparent, .52f to Color.Transparent,
            .78f to pageBackground.copy(alpha = .72f),
            .94f to pageBackground.copy(alpha = .96f),
            1f to pageBackground,
        )
    }
    val bottomShade = remember {
        Brush.verticalGradient(.40f to Color.Transparent, .78f to Color.Black.copy(alpha = .36f), 1f to Color.Black.copy(alpha = .44f))
    }
    val topScrim = remember {
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .44f), .36f to Color.Black.copy(alpha = .14f),
            .58f to Color.Transparent,
        )
    }
    Box(
        modifier.fillMaxWidth().height(expandedHeight)
            .drawWithContent {
                val p = progress.value
                if (p >= 0.98f) return@drawWithContent
                val visibleBottom = lerp(size.height, compactHeightPx.coerceAtMost(size.height), p)
                clipRect(0f, 0f, size.width, visibleBottom) {
                    this@drawWithContent.drawContent()
                }
            }
            .graphicsLayer { alpha = 1f - smoothstep(progress.value, .65f, .98f) }
    ) {
        DiagonalBackdrop(covers, progress, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().drawBehind {
                drawRect(bottomShade)
                drawRect(fadeToPage)
                drawRect(topScrim)
            },
        )
    }
}

/**
 * Full-bleed pair: second cover framed on the right, first cover clipped on the
 * left of a diagonal seam that sweeps smoothly across as the header collapses.
 */
@Composable
private fun DiagonalBackdrop(covers: List<String>, progress: State<Float>, modifier: Modifier) {
    val first = covers.first()
    val second = covers.getOrNull(1)
    val clipPath = remember { Path() }
    Box(modifier) {
        if (second != null) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(.62f).align(Alignment.TopEnd)
                    .graphicsLayer { alpha = 1f - smoothstep(progress.value, .10f, .75f) }
            ) {
                PlaylistBackdropArtwork(second, Modifier.fillMaxSize())
            }
            Box(
                Modifier.fillMaxSize().drawWithContent {
                    val sweep = smoothstep(progress.value, .05f, .85f)
                    val topX = lerp(size.width * .62f, size.width * 1.25f, sweep)
                    val bottomX = lerp(size.width * .40f, size.width * 1.03f, sweep)
                    clipPath.rewind()
                    clipPath.moveTo(0f, 0f)
                    clipPath.lineTo(topX, 0f)
                    clipPath.lineTo(bottomX, size.height)
                    clipPath.lineTo(0f, size.height)
                    clipPath.close()
                    clipPath(clipPath) {
                        this@drawWithContent.drawContent()
                    }
                }
            ) {
                PlaylistBackdropArtwork(
                    first,
                    Modifier.fillMaxSize().graphicsLayer {
                        val shift = 1f - smoothstep(progress.value, .05f, .85f)
                        val scale = 1f + .18f * shift
                        scaleX = scale
                        scaleY = scale
                        translationX = -size.width * .09f * shift
                    },
                )
            }
        } else {
            PlaylistBackdropArtwork(first, Modifier.fillMaxSize())
        }
    }
}

/**
 * Sharp full-bleed artwork at a fixed request size, so the same cached bitmap
 * is reused at every backdrop size and scrolling never reloads or flickers it.
 */
@Composable
private fun PlaylistBackdropArtwork(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val model = rememberArtworkModel(url, LocalOffline.current)
    val reduced = LocalReduceMotion.current
    val request = remember(model, context, reduced) {
        model?.let {
            ImageRequest.Builder(context).data(it)
                .crossfade(if (reduced) 0 else BrandedMotion.CoverCrossfade)
                .size(1024, 1024)
                .build()
        }
    }
    if (request != null) {
        AsyncImage(request, null, modifier = modifier, contentScale = ContentScale.Crop)
    }
}

@Composable
private fun PlaylistHeroContent(
    state: LiquidPlaylistState,
    onEdit: (() -> Unit)?,
    progress: State<Float>,
    hasArtwork: Boolean,
    ink: Color,
    additionalInfo: String?,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReduceMotion.current
    val palette = MaterialTheme.colorScheme
    val summary = playlistSummary(state.tracks, additionalInfo)
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
        .graphicsLayer {
            if (!reduced) {
                val value = progress.value
                alpha = 1f - smoothstep(value, .05f, .62f)
                translationY = 8.dp.toPx() * value
            }
        }) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            CollectionHeading(state.name, 36.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(summary, style = MaterialTheme.typography.bodyMedium,
            color = if (hasArtwork) Color.White.copy(alpha = .88f) else palette.onSurfaceVariant)
        if (onEdit != null) {
            BrandedTextButton(onEdit) {
                AnimatedIcon(AppIcons.Edit, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Изменить")
            }
        }
    }
}

/**
 * Bar pinned above the scrolling list. In the expanded state it is transparent
 * (the playlist menu sits at the far right); as the list collapses, the menu
 * fades out and the bar fills with the first playlist cover under a light
 * scrim, with rounded bottom corners.
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
private fun PlaylistTopBar(
    state: LiquidPlaylistState,
    actions: LiquidPlaylistActions,
    collection: LibraryTrackCollection?,
    hasArtwork: Boolean,
    backdropCover: String?,
    ink: Color,
    statusTop: Dp,
    progress: State<Float>,
    compactForA11y: Boolean,
    playEnabled: Boolean,
    onSearch: () -> Unit,
    translucentBlurred: Boolean = false,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier,
) {
    val palette = MaterialTheme.colorScheme
    val glassStyle = LocalGlassStyle.current
    val moreVisible by remember(progress) { derivedStateOf { progress.value < .55f } }
    val shuffleEnabled = playEnabled && !state.loading
    val stripScrim = remember {
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .30f), .55f to Color.Black.copy(alpha = .08f),
            1f to Color.Black.copy(alpha = .18f),
        )
    }
    @Composable fun tintedIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = true) {
        val tint = if (hasArtwork) Color.White.copy(alpha = if (enabled) 1f else .38f)
        else LocalContentColor.current
        AnimatedIcon(icon, null, Modifier.size(24.dp), tint = tint)
    }
    val compactShape = remember {
        RoundedCornerShape(bottomStart = PlaylistCompactRadius, bottomEnd = PlaylistCompactRadius)
    }
    val topBarVisible by remember(progress) {
        derivedStateOf { smoothstep(progress.value, .55f, .92f) > 0.005f }
    }
    Box(modifier.fillMaxWidth().height(statusTop + PlaylistBarHeight)) {
        Box(
            Modifier.fillMaxSize()
                .drawWithContent {
                    if (smoothstep(progress.value, .55f, .92f) <= 0.005f) return@drawWithContent
                    drawContent()
                }
                .graphicsLayer {
                    alpha = smoothstep(progress.value, .55f, .92f)
                    shape = compactShape
                    clip = true
                }
                .background(
                    when {
                        translucentBlurred -> Color.Transparent
                        backdropCover == null -> palette.background
                        else -> Color.Transparent
                    },
                )
        ) {
            if (translucentBlurred) {
                if (hazeState != null && topBarVisible) {
                    val blurRadius = if (glassStyle.tier == "ultra") 22.dp else 16.dp
                    val hazeScale = if (glassStyle.tier == "ultra") HazeInputScale.Fixed(0.75f) else HazeInputScale.Fixed(0.45f)
                    val topBarHazeStyle = remember(palette.background, blurRadius) {
                        HazeStyle(
                            backgroundColor = palette.background,
                            tint = HazeTint(Color.Black.copy(alpha = 0.36f)),
                            blurRadius = blurRadius,
                            noiseFactor = 0f,
                            fallbackTint = HazeTint(palette.background.copy(alpha = 0.76f)),
                        )
                    }
                    Box(
                        Modifier
                            .matchParentSize()
                            .hazeEffect(
                                state = hazeState,
                                style = topBarHazeStyle,
                            ) {
                                inputScale = hazeScale
                            },
                    )
                } else if (hazeState == null) {
                    Box(Modifier.matchParentSize().background(palette.background.copy(alpha = 0.78f)))
                }
                if (backdropCover != null) {
                    PlaylistBackdropArtwork(
                        backdropCover,
                        Modifier.fillMaxSize().graphicsLayer { alpha = 0.46f },
                    )
                    Box(Modifier.fillMaxSize().background(stripScrim))
                }
            } else if (backdropCover != null) {
                PlaylistBackdropArtwork(backdropCover, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .34f)))
                Box(Modifier.fillMaxSize().background(stripScrim))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = statusTop).height(PlaylistBarHeight).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandedIconButton(actions.back, Modifier.size(48.dp), contentDescription = "Назад") {
                tintedIcon(LiquidIcons.Back)
            }
            Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                CompositionLocalProvider(LocalContentColor provides ink) {
                    Text(state.name, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("playlist-compact-title")
                            .then(if (!compactForA11y) Modifier.semantics { hideFromAccessibility() }
                            else Modifier.semantics { heading() }))
                }
            }
            BrandedIconButton(onSearch, Modifier.size(48.dp), contentDescription = "Поиск") {
                tintedIcon(LiquidIcons.Search)
            }
            BrandedIconButton(actions.shuffle, Modifier.size(48.dp), enabled = shuffleEnabled,
                contentDescription = "Слушать вперемешку") {
                tintedIcon(LiquidIcons.Shuffle, shuffleEnabled)
            }
            if (collection == null) {
                Box(
                    Modifier
                        .graphicsLayer {
                            val reveal = (1f - smoothstep(progress.value, .25f, .65f)).coerceIn(0f, 1f)
                            alpha = reveal
                            val scale = lerp(0.85f, 1f, reveal)
                            scaleX = scale
                            scaleY = scale
                        }
                        .then(if (!moreVisible) Modifier.semantics { hideFromAccessibility() } else Modifier)
                ) {
                    BrandedIconButton(actions.more, Modifier.size(48.dp), enabled = moreVisible,
                        contentDescription = "Действия с плейлистом") {
                        tintedIcon(LiquidIcons.More, moreVisible)
                    }
                }
            } else Spacer(Modifier.width(8.dp))
        }
    }
}

@Composable
internal fun PlaylistHeading(
    category: String,
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
    titleSize: androidx.compose.ui.unit.TextUnit = 34.sp,
    actions: @Composable () -> Unit = {},
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(category, style = MaterialTheme.typography.bodyMedium, color = secondary)
        CollectionHeading(title, titleSize)
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = secondary)
        actions()
    }
}

@Composable
internal fun CollectionHeading(title: String, size: androidx.compose.ui.unit.TextUnit = 34.sp) {
    val branded = LocalUiStyle.current == UiStyle.Branded
    val headlineSize = if (branded) size * .85f else size
    val style = if (branded) MaterialTheme.typography.headlineLarge.copy(fontSize = headlineSize, lineHeight = 1.24.em)
    else MaterialTheme.typography.titleLarge.copy(fontSize = size, lineHeight = size * 1.04f,
        fontWeight = FontWeight.ExtraBold, letterSpacing = (-.7).sp)
    Text(title, style = style, modifier = Modifier.semantics { heading() }, maxLines = if (branded) 5 else 3,
        overflow = TextOverflow.Ellipsis, autoSize = sonethHeadingAutoSize(headlineSize))
}

@Composable
internal fun playlistSummary(tracks: List<Track>, additionalInfo: String? = null): String =
    remember(tracks, additionalInfo) {
        val duration = tracks.sumOf { it.durationMs.coerceAtLeast(0) }
        listOfNotNull(trackCountLabel(tracks.size), duration.takeIf { it > 0 }?.let(::playlistDuration), additionalInfo)
            .joinToString(" · ")
    }

private fun playlistDuration(milliseconds: Long): String {
    val hours = milliseconds / 3_600_000
    val minutes = milliseconds / 60_000 % 60
    return when {
        hours > 0 -> "$hours ч $minutes мин"
        minutes > 0 -> "$minutes мин"
        else -> "${milliseconds / 1000} с"
    }
}

@Composable
private fun PlaylistActions(state: LiquidPlaylistState, actions: LiquidPlaylistActions, collection: LibraryTrackCollection?, playEnabled: Boolean) {
    val usable = playEnabled && !state.loading
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)) {
        val showPlayIcon = maxWidth >= 304.dp
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BrandedButton(actions.play, Modifier.weight(1f).heightIn(min = 48.dp), enabled = usable) {
                if (showPlayIcon) {
                    AnimatedIcon(LiquidIcons.Play, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text("Слушать", maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            PlaylistActionButton(LiquidIcons.Shuffle, "Слушать вперемешку", actions.shuffle, usable, state.shuffled)
            if (collection == null || collection.offersDownloads) PlaylistActionButton(
                LiquidIcons.Download, if (collection == null) "Скачать доступные треки плейлиста" else "Скачать доступные треки",
                { actions.download?.invoke() }, actions.download != null,
            )
            actions.addTracks?.let { PlaylistActionButton(LiquidIcons.Plus,
                if (collection?.canImport == true) "Добавить аудиофайлы" else "Добавить треки", it) }
        }
    }
}

@Composable
internal fun PlaylistActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, onClick: () -> Unit,
    enabled: Boolean = true, selected: Boolean = false,
    containerColor: Color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
) {
    val colors = MaterialTheme.colorScheme
    BrandedIconButton(onClick, Modifier.size(48.dp).background(containerColor, RoundedCornerShape(8.dp)),
        enabled = enabled, contentDescription = title) {
        AnimatedIcon(icon, null, Modifier.size(20.dp), tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
    }
}

@Composable
internal fun PlaylistFilterField(
    value: String, onValueChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    focusRequester: FocusRequester? = null,
) {
    val palette = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val fieldModifier = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier
    BasicTextField(value, { onValueChange(it.take(120)) }, fieldModifier.semantics { contentDescription = hint },
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.onSurface), singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        cursorBrush = SolidColor(palette.primary),
        decorationBox = { input ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(containerColor, RoundedCornerShape(8.dp))
                .padding(start = 12.dp, end = if (value.isEmpty()) 12.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedIcon(LiquidIcons.Search, null, Modifier.size(18.dp), tint = palette.onSurfaceVariant)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
                if (value.isNotEmpty()) BrandedIconButton({ onValueChange("") }, Modifier.size(48.dp), contentDescription = "Очистить поиск") {
                    AnimatedIcon(LiquidIcons.Close, null, Modifier.size(18.dp))
                }
            }
        })
}
