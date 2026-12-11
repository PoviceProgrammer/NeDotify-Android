package ru.nedotify.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.sp
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedIconButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import ru.nedotify.app.ui.style.rememberBrandedIndication
import ru.nedotify.app.ui.tokens.DesignTokens

@Composable
internal fun BrandedHomeContent(
    state: LiquidHomeState,
    actions: LiquidHomeActions,
    libraryLoaded: Boolean,
    playlistOwner: String,
    onShuffleFavorites: () -> Unit,
    trackRow: @Composable (Track) -> Unit,
) {
    val gutter = DesignTokens.Spacing.lg.dp
    val listState = rememberLazyListState()
    var allRecent by rememberSaveable { mutableStateOf(false) }
    val recent = state.continueTracks
    val playlists = state.quickPlaylists
    val owner = playlistOwner.ifBlank { "Мой плейлист" }
    val quickCards = remember(recent, playlists, owner) {
        val quickPlaylists = playlists.take(maxOf(2, 4 - recent.size))
        quickPlaylists.map { HomeQuickCard("playlist:${it.id}", it.title, owner, it.coverUrl, playlistId = it.id) } +
            recent.take(4 - quickPlaylists.size).map {
                HomeQuickCard("track:${it.id}", it.title, it.artist, it.coverUrl, track = it)
            }
    }
    val cover: @Composable (String, Modifier) -> Unit = { url, modifier -> Cover(url, modifier) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val contentWidth = (maxWidth - gutter * 2).coerceAtLeast(0.dp)
        val columns = if (contentWidth < 272.dp || LocalDensity.current.fontScale >= 1.45f) 1 else 2
        val tileWidth = (contentWidth - 8.dp * (columns - 1)) / columns
        val quickCoverSize = if (tileWidth < 156.dp) 58.dp else 64.dp
        LazyColumn(
            Modifier.fillMaxSize().testTag("branded-home"),
            state = listState,
            contentPadding = PaddingValues(start = gutter, end = gutter, top = 8.dp, bottom = 24.dp + chromeBottomPadding()),
        ) {
            actions.startWave?.let { start -> item(key = "my-wave") { WaveStartButton(start) } }
            item(key = "likes") {
                HomeLikesCard(state.favorites.isNotEmpty(), { actions.openLibrary("favorites") }, onShuffleFavorites)
            }
            if (!libraryLoaded) {
                item(key = "loading-library") {
                    BrandedLinearProgress(null, Modifier.fillMaxWidth().padding(top = 16.dp))
                }
            } else {
                val quickRows = quickCards.chunked(columns)
                items(quickRows.size, key = { "quick-row:$it" }) { index ->
                    Row(
                        liquidItemMotion().fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        quickRows[index].forEach { card ->
                            key(card.key) {
                                HomeQuickTile(card, quickCoverSize, Modifier.width(tileWidth)) {
                                    card.track?.let { actions.play(it, recent) }
                                        ?: card.playlistId?.let(actions.openPlaylist)
                                }
                            }
                        }
                    }
                }
                if (playlists.isNotEmpty()) {
                    item(key = "playlists-heading") {
                        LiquidListItem {
                            HomeSectionHeading("Плейлисты", "Все", "Все плейлисты") { actions.openLibrary("playlists") }
                        }
                    }
                    item(key = "playlists") {
                        LazyRow(liquidItemMotion().testTag("home-playlists"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(playlists, key = { it.id }) { playlist ->
                                HomePlaylistTile(playlist, liquidItemMotion()) { actions.openPlaylist(playlist.id) }
                            }
                        }
                    }
                }
                if (recent.isEmpty() && state.emptyLibrary) {
                    item(key = "empty-library") {
                        Column(Modifier.padding(top = 16.dp)) {
                            EmptyState("Ваша музыка", "Найдите треки или добавьте музыку с устройства.", "Найти музыку", actions.onSearch)
                            BrandedTextButton(actions.onImport, Modifier.heightIn(min = 48.dp)) { Text("Импортировать файлы") }
                        }
                    }
                }
                homeDiscovery(state, actions, cover, showFavoriteFallback = false,
                    mixCoverSize = 188.dp, trackCoverSize = DpSize(196.dp, 196.dp))
                if (recent.isNotEmpty()) {
                    item(key = "tracks-heading") {
                        val action = if (recent.size <= 5) null else if (allRecent) "Свернуть" else "Все"
                        HomeSectionHeading("Треки", action, if (allRecent) "Свернуть список треков" else "Все недавние треки") {
                            allRecent = !allRecent
                        }
                    }
                    items(if (allRecent) recent else recent.take(5), key = { "recent:${it.id}" }) { track ->
                        Box(liquidItemMotion().fillMaxWidth()) { trackRow(track) }
                    }
                } else if (!state.emptyLibrary) {
                    item(key = "no-recent-tracks") {
                        Column {
                            HomeSectionHeading("Треки")
                            EmptyState("Здесь будут недавние треки", "Откройте медиатеку и включите музыку.",
                                "Открыть медиатеку") { actions.openLibrary("all") }
                        }
                    }
                }
            }
        }
    }
}

private data class HomeQuickCard(
    val key: String,
    val title: String,
    val subtitle: String,
    val artwork: String,
    val playlistId: String? = null,
    val track: Track? = null,
)

@Composable
private fun HomeQuickTile(card: HomeQuickCard, coverSize: Dp, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = if (card.track != null) "Слушать ${card.title}" else "Открыть плейлист ${card.title}"
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(colors.surfaceContainerHigh)
            .testTag("home-quick-${card.key}")
            .clickable(remember { MutableInteractionSource() }, rememberBrandedIndication(),
                role = Role.Button, onClickLabel = label, onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Cover(card.artwork, Modifier.size(coverSize),
            placeholder = if (card.track == null) LiquidIcons.Queue else LiquidIcons.Music)
        HomeTileLabels(card.title, card.subtitle, Modifier.weight(1f))
    }
}

@Composable
private fun HomePlaylistTile(playlist: LiquidPlaylistCard, modifier: Modifier, open: () -> Unit) {
    Column(
        modifier.width(172.dp).testTag("home-playlist-${playlist.id}").clickable(
            remember { MutableInteractionSource() }, rememberBrandedIndication(),
            role = Role.Button, onClickLabel = "Открыть плейлист ${playlist.title}", onClick = open,
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Cover(playlist.coverUrl, Modifier.fillMaxWidth().aspectRatio(1f), placeholder = LiquidIcons.Queue)
        HomeTileLabels(playlist.title, trackCountLabel(playlist.trackCount))
    }
}

@Composable
private fun HomeTileLabels(title: String, subtitle: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotBlank()) {
            Text(subtitle, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HomeSectionHeading(title: String, action: String? = null, label: String = "", onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        if (action != null) {
            BrandedTextButton(onAction, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) {
                Text(action)
                AnimatedIcon(LiquidIcons.Chevron, null, Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun HomeLikesCard(hasFavorites: Boolean, open: () -> Unit, shuffle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduced = LocalReduceMotion.current
    val scale = animateFloatAsState(if (pressed && !reduced) BrandedMotion.PressScale else 1f,
        BrandedMotion.press(reduced), label = "home-likes-press")
    val tint = colors.primary.copy(alpha = .31f).compositeOver(colors.surface)
    val shape = RoundedCornerShape(13.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 78.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape).drawWithCache {
                val brush = Brush.linearGradient(
                    listOf(tint, colors.surface), Offset.Zero, Offset(size.width * .84f, size.height),
                )
                onDrawBehind { drawRect(brush) }
            }
            .testTag("home-likes")
            .clickable(interaction, rememberBrandedIndication(), role = Role.Button, onClick = open)
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(78.dp).layeredHomeHeart(colors.primary, colors.surfaceContainerLowest))
        Text("Лайки", Modifier.weight(1f).padding(end = 4.dp), color = contrastInk(tint, colors.onSurface),
            style = MaterialTheme.typography.headlineSmall.copy(fontSize = 27.sp, fontWeight = FontWeight.Bold),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        BrandedIconButton(shuffle, Modifier.size(48.dp).clip(CircleShape).background(colors.surfaceContainerLowest),
            enabled = hasFavorites, contentDescription = "Перемешать любимые треки") {
            AnimatedIcon(LiquidIcons.Shuffle, null, Modifier.size(24.dp))
        }
    }
}

private fun Modifier.layeredHomeHeart(accent: Color, surface: Color) = drawWithCache {
    val unit = size.minDimension / 100f
    val paths = (4 downTo 0).map { layer ->
        val x = (13f - layer * 1.3f) * unit
        val y = (10f + layer * 4.9f) * unit
        Path().apply {
            moveTo(x + 35f * unit, y + 65f * unit)
            cubicTo(x + 17f * unit, y + 53f * unit, x, y + 35f * unit, x, y + 21f * unit)
            cubicTo(x, y + 1f * unit, x + 23f * unit, y - 5f * unit, x + 35f * unit, y + 12f * unit)
            cubicTo(x + 50f * unit, y - 6f * unit, x + 72f * unit, y + 1f * unit, x + 72f * unit, y + 21f * unit)
            cubicTo(x + 72f * unit, y + 35f * unit, x + 53f * unit, y + 53f * unit, x + 35f * unit, y + 65f * unit)
            close()
        }
    }
    onDrawBehind {
        val stroke = Stroke(width = 1.55.dp.toPx())
        paths.forEachIndexed { index, path ->
            if (index == paths.lastIndex) drawPath(path, surface)
            drawPath(path, accent.copy(alpha = .38f + index * .155f), style = stroke)
        }
    }
}

internal fun Modifier.homeHeaderWave(accent: Color) = drawWithCache {
    val w = size.width
    val h = size.height
    val wave = Path().apply {
        moveTo(w * .33f, 0f)
        cubicTo(w * .53f, h * .04f, w * .60f, h * .92f, w * .79f, h * .66f)
        cubicTo(w * .89f, h * .52f, w * .94f, h * .10f, w, h * .14f)
    }
    val tint = Path().apply {
        addPath(wave)
        lineTo(w, 0f)
        close()
    }
    onDrawBehind {
        drawPath(tint, accent.copy(alpha = .075f))
        drawPath(wave, accent.copy(alpha = .25f), style = Stroke(width = 1.dp.toPx()))
    }
}
