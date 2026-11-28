package ru.nedotify.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.SearchViewModel
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton

@Composable
internal fun albumColumns(width: Dp): Int {
    val readableWidth = width.value / LocalDensity.current.fontScale.coerceAtLeast(1f)
    return when {
        readableWidth >= 720 -> 3
        readableWidth >= 340 -> 2
        else -> 1
    }
}

internal fun LazyListScope.albumResultRows(
    albums: List<CatalogAlbum>,
    columns: Int,
    cover: @Composable (String, Modifier) -> Unit,
    onOpen: (CatalogAlbum) -> Unit,
) {
    items(albums.chunked(columns), key = { "albums:${it.first().key}" }) { row ->
        Row(
            Modifier.fillMaxWidth().animateItem(LiquidItemIn, LiquidPlacement, LiquidItemOut).padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            row.forEach { album ->
                Surface(
                    onClick = { onOpen(album) },
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .62f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        Modifier.heightIn(min = 112.dp).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        cover(album.artwork, Modifier.width(if (columns == 1) 76.dp else 50.dp)
                            .aspectRatio(1f).clip(MaterialTheme.shapes.medium))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(album.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            MetadataLine(album.artistLabel)
                            MetadataLine(album.metadata(), maxLines = 2)
                            SourceLabel(album.key.source)
                        }
                    }
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun ArtistScreen(
    key: CatalogKey, model: SearchViewModel, library: LibraryViewModel, downloads: DownloadsViewModel,
    playback: PlaybackConnection, onSearch: () -> Unit, onAlbum: (CatalogKey) -> Unit,
) {
    val profile = rememberCatalogLoad(key) { model.artist(key) }
    var showAlbums by rememberSaveable { mutableStateOf(false) }
    var bioOpen by rememberSaveable { mutableStateOf(false) }
    var expandedTracks by rememberSaveable { mutableStateOf(false) }
    val page = profile.data
    val releases = if (showAlbums && page != null) rememberCatalogLoad(key) { model.artistReleases(key) } else null
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = albumColumns(maxWidth)
        LazyColumn(
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp + chromeBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search") { CatalogSearchLink(onSearch) }
            if (page == null) item(key = "loading") { CatalogStatus(profile, "Не удалось открыть исполнителя") }
            else {
                item(key = "hero") { ArtistHero(page.artist, page.tracks, playback) }
                if (page.description.isNotBlank()) item(key = "about") {
                    Surface(onClick = { bioOpen = true }, shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .65f)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Об исполнителе", style = MaterialTheme.typography.titleMedium)
                                Text(page.description, style = MaterialTheme.typography.bodyMedium, maxLines = 3,
                                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            AnimatedIcon(AppIcons.Chevron, "Подробнее", Modifier.padding(start = 8.dp).size(24.dp))
                        }
                    }
                }
                item(key = "tabs") {
                    SecondaryTabRow(selectedTabIndex = if (showAlbums) 1 else 0, containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .2f)) {
                        Tab(!showAlbums, { showAlbums = false }, text = { Text("Треки") })
                        Tab(showAlbums, { showAlbums = true }, text = { Text("Альбомы") })
                    }
                }
                if (showAlbums && releases != null) {
                    val albums = releases.data
                    when {
                        albums == null -> item(key = "releases-load") { CatalogStatus(releases, "Не удалось загрузить релизы") }
                        albums.isEmpty() -> item(key = "releases-empty") { EmptyState("Альбомы не найдены", "В источнике нет доступных релизов.") }
                        else -> albumResultRows(albums, columns, { url, modifier -> Cover(url, modifier) }) { onAlbum(it.key) }
                    }
                } else {
                    val preview = key.source != "local" && page.tracks.size > 5 && !expandedTracks
                    item(key = "heading") {
                        LiquidSectionHeading(if (key.source == "local") "Треки на устройстве" else "Популярные треки",
                            action = "Показать больше".takeIf { preview }, onAction = { expandedTracks = true })
                    }
                    catalogTrackRows(page.tracks, library, downloads, playback, if (preview) page.tracks.take(5) else page.tracks)
                }
            }
        }
    }
    if (bioOpen && page != null) LiquidAlertDialog(onDismissRequest = { bioOpen = false },
        title = { Text("Об исполнителе") },
        text = { Text(page.description) },
        confirmButton = { WindowAction({ bioOpen = false }) { Text("Закрыть") } })
}

@Composable
internal fun AlbumScreen(
    key: CatalogKey, model: SearchViewModel, library: LibraryViewModel, downloads: DownloadsViewModel,
    playback: PlaybackConnection, onSearch: () -> Unit, onArtist: (CatalogKey) -> Unit,
) {
    val load = rememberCatalogLoad(key) { model.album(key) }
    val page = load.data
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp + chromeBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "search") { CatalogSearchLink(onSearch) }
        if (page == null) item(key = "loading") { CatalogStatus(load, "Не удалось открыть альбом") }
        else {
            item(key = "album") { AlbumHeader(page, playback, onArtist) }
            item(key = "heading") { LiquidSectionHeading("Треки") }
            catalogTrackRows(page.tracks, library, downloads, playback)
        }
    }
}

@Composable
private fun CatalogSearchLink(onSearch: () -> Unit) {
    Surface(onClick = onSearch, modifier = Modifier.fillMaxWidth(), shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .56f),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimatedIcon(AppIcons.Search, null, Modifier.size(20.dp))
            Text("Поиск в NeDotify", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ArtistHero(artist: CatalogArtist, tracks: List<Track>, playback: PlaybackConnection) {
    val background = MaterialTheme.colorScheme.background
    Column {
        Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge)) {
            if (artist.artwork.isNotBlank()) {
                Cover(artist.artwork, Modifier.fillMaxWidth().heightIn(max = 360.dp).aspectRatio(1.65f))
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(background.copy(alpha = 0f),
                    background.copy(alpha = .16f), background))))
            }
            Row(Modifier.align(Alignment.BottomStart).padding(horizontal = 12.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(artist.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onBackground)
                if (artist.verified) VerifiedArtist(24.dp)
            }
        }
        CatalogPlaybackButtons("Слушать", tracks, playback)
    }
}

@Composable
private fun AlbumHeader(page: AlbumPage, playback: PlaybackConnection, onArtist: (CatalogKey) -> Unit) {
    val album = page.album
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val coverWidth = (maxWidth * .3f).coerceIn(80.dp, 168.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(album.artwork, Modifier.width(coverWidth).aspectRatio(1f).clip(MaterialTheme.shapes.large),
                    "Обложка ${album.title}")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(album.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                    album.artists.forEach { artist ->
                        val key = artist.key
                        if (key == null) Text(artist.name, style = MaterialTheme.typography.titleMedium)
                        else Text(artist.name, Modifier.clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button, onClickLabel = "Открыть исполнителя") { onArtist(key) }
                            .padding(vertical = 5.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    MetadataLine(album.metadata(), maxLines = 2)
                    SourceLabel(album.key.source)
                }
            }
        }
        CatalogPlaybackButtons(if (album.type == ReleaseType.SINGLE || album.type == ReleaseType.EP) "Слушать релиз" else "Слушать альбом",
            page.tracks, playback)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogPlaybackButtons(label: String, tracks: List<Track>, playback: PlaybackConnection) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BrandedButton({ playback.playCollection(tracks) }, enabled = tracks.isNotEmpty()) {
            AnimatedIcon(AppIcons.Play, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label)
        }
        // Secondary action: outlined keeps the filled/outlined hierarchy without a tonal variant.
        BrandedOutlinedButton({ playback.playCollection(tracks, shuffled = true) }, enabled = tracks.size > 1) {
            AnimatedIcon(AppIcons.Shuffle, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Перемешать")
        }
    }
}

private fun LazyListScope.catalogTrackRows(tracks: List<Track>, library: LibraryViewModel,
    downloads: DownloadsViewModel, playback: PlaybackConnection, visible: List<Track> = tracks) {
    if (tracks.isEmpty()) item(key = "no-tracks") { EmptyState("Треки недоступны", "В источнике нет записей для воспроизведения.") }
    itemsIndexed(visible, key = { _, track -> "track:${track.id}" }) { index, track ->
        LiquidListItem {
            LibraryTrackRow(track, library, downloads, playback, tracks, number = index + 1, showDuration = true)
        }
    }
}

@Composable
internal fun VerifiedArtist(size: Dp) = AnimatedIcon(AppIcons.CheckCircle, "Подтверждённый исполнитель",
    Modifier.size(size), tint = MaterialTheme.colorScheme.primary)

@Composable
private fun MetadataLine(value: String, maxLines: Int = 1) {
    if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun SourceLabel(source: String) {
    val label = when (source) {
        "youtube" -> "YouTube Music"
        "soundcloud" -> "SoundCloud"
        else -> "Устройство"
    }
    Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

internal fun CatalogAlbum.metadata() = listOfNotNull(year?.let { "$it г." }, trackCount?.let(::trackCountLabel),
    when (type) {
        ReleaseType.ALBUM -> "Альбом".takeIf { trackCount == null }
        ReleaseType.SINGLE -> "Сингл"
        ReleaseType.EP -> "EP"
        null -> null
    }).joinToString(" · ")

private data class CatalogLoad<T>(val data: T? = null, val error: String? = null, val retry: () -> Unit = {})

@Composable
private fun <T> rememberCatalogLoad(key: CatalogKey, load: suspend () -> T): CatalogLoad<T> {
    val offline = LocalOffline.current
    var attempt by remember(key) { mutableIntStateOf(0) }
    var state by remember(key, offline) { mutableStateOf(CatalogLoad<T>()) }
    LaunchedEffect(key, offline, attempt) {
        state = CatalogLoad()
        try {
            state = CatalogLoad(data = load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            state = CatalogLoad(error = error.message ?: "Источник недоступен", retry = { attempt++ })
        }
    }
    return state
}

@Composable
private fun CatalogStatus(load: CatalogLoad<*>, title: String) {
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        if (load.error != null) EmptyState(title, load.error, "Повторить", load.retry)
        else BrandedLinearProgress(null, Modifier.fillMaxWidth())
    }
}
