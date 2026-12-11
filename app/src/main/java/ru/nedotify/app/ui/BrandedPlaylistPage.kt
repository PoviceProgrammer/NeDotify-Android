package ru.nedotify.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalFoundationApi::class)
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
    val listState = rememberLazyListState()
    val collapsed by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val collapseProgress = remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else {
                val height = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }?.size ?: 0
                if (height == 0) 0f else (listState.firstVisibleItemScrollOffset.toFloat() / height).coerceIn(0f, 1f)
            }
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    val trimmed = query.trim()
    val entries = remember(state.tracks, trimmed) {
        state.tracks.withIndex().filter { trimmed.isEmpty() || playlistTrackMatches(it.value, trimmed) }
    }
    val bottom = chromeBottomPadding()
    val scroll = Modifier.restorePlayingRow(listState, restoreScroll, 56.dp, bottom, stickyHeaderKey = "tools") {
        val id = playingTrackId()
        if (state.loading || id == null) null
        else entries.indexOfFirst { it.value.id == id }.let { if (it >= 0) it + 3 else -1 }
    }
    fun updateQuery(value: String) {
        // While the toolbar is pinned, keep it at the top even when its old row anchor is filtered out.
        if (listState.firstVisibleItemIndex >= 2) listState.requestScrollToItem(2)
        query = value
    }
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BrandedIconButton(actions.back, Modifier.size(48.dp), contentDescription = "Назад") {
                AnimatedIcon(LiquidIcons.Back, null)
            }
            Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(state.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("playlist-compact-title")
                        .graphicsLayer {
                            val progress = collapseProgress.value
                            alpha = if (reduced) if (progress >= .5f) 1f else 0f
                                else ((progress - .28f) * 1.65f).coerceIn(0f, 1f)
                            if (!reduced) translationY = 7.dp.toPx() * (1f - alpha)
                        }
                        .then(if (!collapsed) Modifier.semantics { hideFromAccessibility() } else Modifier.semantics { heading() }))
            }
            if (collection == null) BrandedIconButton(actions.more, Modifier.size(48.dp), contentDescription = "Действия с плейлистом") {
                AnimatedIcon(LiquidIcons.More, null)
            } else Spacer(Modifier.width(8.dp))
        }

        LazyColumn(Modifier.fillMaxSize().testTag("playlist-tracks").then(scroll), state = listState,
            contentPadding = PaddingValues(bottom = 20.dp + bottom)) {
            item(key = "hero") { PlaylistHero(state, actions.edit, cover, collapseProgress, collection, additionalInfo) }
            item(key = "actions") { PlaylistActions(state, actions, collection, playEnabled) }
            stickyHeader(key = "tools") {
                val panelColor = if (collection == null) palette.background.copy(alpha = .88f) else palette.background
                val controlColor = if (collection == null) palette.surfaceContainer.copy(alpha = .64f) else palette.surfaceContainer
                Column(Modifier.fillMaxWidth().background(panelColor).padding(horizontal = 16.dp)) {
                    HorizontalDivider(color = palette.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlaylistFilterField(query, ::updateQuery,
                            if (collection == null) "Найти в плейлисте" else "Найти в разделе",
                            Modifier.weight(1f), containerColor = controlColor)
                        PlaylistActionButton(LiquidIcons.Sort, "Сортировка треков", actions.sort, containerColor = controlColor)
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Композиции", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
                        Text(if (trimmed.isEmpty()) state.tracks.size.toString() else "${entries.size} из ${state.tracks.size}",
                            style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant,
                            modifier = Modifier.weight(1f).testTag("playlist-track-count"))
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
            items(entries, key = { it.value.id }) { (index, track) ->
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
    }
}

@Composable
private fun PlaylistHero(
    state: LiquidPlaylistState,
    onEdit: (() -> Unit)?,
    cover: @Composable (String, Modifier) -> Unit,
    collapseProgress: State<Float>,
    collection: LibraryTrackCollection?,
    additionalInfo: String?,
) {
    val reduced = LocalReduceMotion.current
    val covers = remember(state.artworkTracks, state.coverUrl) {
        if (state.coverUrl.isNotBlank()) listOf(state.coverUrl)
        else state.artworkTracks.asSequence().map { it.coverUrl.trim() }.filter(String::isNotEmpty).distinct().take(4).toList()
    }
    val background = remember(state.artworkTracks, state.currentTrackId, state.currentArtwork) {
        val playing = state.artworkTracks.firstOrNull { it.id == state.currentTrackId }
        val current = playing?.let { state.currentArtwork.ifBlank { it.coverUrl } }.orEmpty()
        current.ifBlank { state.artworkTracks.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() }
    }
    val summary = playlistSummary(state.tracks, additionalInfo)
    Box(Modifier.fillMaxWidth().testTag("playlist-hero")) {
        if (background.isNotBlank() && state.artworkBackground && !LocalPowerSave.current && !LocalReduceMotion.current) {
            Box(Modifier.matchParentSize().graphicsLayer { alpha = 1f - collapseProgress.value }) {
                PlaylistCornerArtwork(background, Modifier.align(AbsoluteAlignment.TopRight)
                    .fillMaxWidth(.48f).fillMaxHeight())
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val artworkSize = when {
                maxWidth >= 384.dp -> 128.dp
                maxWidth >= 284.dp -> 120.dp
                else -> (maxWidth * .38f).coerceAtMost(108.dp)
            }
            val titleSize = if (maxWidth < 320.dp) 28.sp else 36.sp
            Row(Modifier.fillMaxWidth().graphicsLayer {
                if (!reduced) {
                    val progress = collapseProgress.value
                    val shrink = 1f - .10f * progress
                    scaleX = shrink
                    scaleY = shrink
                    translationY = 9.dp.toPx() * progress
                    alpha = 1f - .68f * progress
                }
            }, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PlaylistArtwork(covers, cover, Modifier.size(artworkSize))
                PlaylistHeading(
                    category = if (collection != null) "Библиотека" else if (state.smart) "Умный плейлист" else "Плейлист",
                    title = state.name,
                    summary = summary,
                    modifier = Modifier.weight(1f),
                    titleSize = titleSize,
                ) {
                    if (onEdit != null) BrandedTextButton(onEdit) {
                        AnimatedIcon(AppIcons.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Изменить")
                    }
                }
            }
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
    Text(title, style = MaterialTheme.typography.titleLarge.copy(
        fontSize = size, lineHeight = size * 1.04f, fontWeight = FontWeight.ExtraBold, letterSpacing = (-.7).sp,
    ), modifier = Modifier.semantics { heading() }, maxLines = 3, overflow = TextOverflow.Ellipsis)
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
private fun PlaylistArtwork(covers: List<String>, cover: @Composable (String, Modifier) -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (covers.size == 4) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                repeat(2) { row ->
                    Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        repeat(2) { column ->
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                cover(covers[row * 2 + column], Modifier.matchParentSize())
                            }
                        }
                    }
                }
            }
        } else cover(covers.firstOrNull().orEmpty(), Modifier.matchParentSize())
    }
}

@Composable
private fun PlaylistCornerArtwork(url: String, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val model = rememberArtworkModel(url, LocalOffline.current)
    // Keep the preceding bitmap until the new cover has decoded so a track change cannot flash the base color.
    var atmosphere by remember(context, LocalOffline.current) { mutableStateOf<CoverAtmosphere?>(null) }
    LaunchedEffect(model) { atmosphere = model?.let { CoverAtmospheres.load(context, it, radius = 14) } }
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    Box(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val across = Brush.horizontalGradient(0f to Color.Transparent, .42f to Color.Black, 1f to Color.Black)
            val down = Brush.verticalGradient(
                0f to Color.Transparent, .16f to Color.Black, .30f to Color.Black, 1f to Color.Transparent,
            )
            onDrawWithContent {
                drawContent()
                drawRect(across, blendMode = BlendMode.DstIn)
                drawRect(down, blendMode = BlendMode.DstIn)
            }
        }) {
        Crossfade(atmosphere?.blurred, modifier = Modifier.fillMaxSize(),
            animationSpec = tween(240, easing = LiquidEase), label = "playlist-cover-change") { bitmap ->
            if (bitmap != null) {
                val image = remember(bitmap) { bitmap.asImageBitmap() }
                Image(image, null, Modifier.fillMaxSize(), alpha = if (dark) .29f else .18f,
                    contentScale = ContentScale.Crop)
            }
        }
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
) {
    val palette = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    BasicTextField(value, { onValueChange(it.take(120)) }, modifier.semantics { contentDescription = hint },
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
