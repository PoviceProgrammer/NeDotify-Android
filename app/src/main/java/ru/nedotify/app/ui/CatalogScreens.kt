package ru.nedotify.app.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.state.SearchViewModel
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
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
    offline: Boolean = false,
    albumAvailability: Map<CatalogKey, TrackAvailability> = emptyMap(),
) {
    items(albums.chunked(columns), key = { "albums:${it.first().key}" }) { row ->
        Row(
            liquidItemMotion().fillMaxWidth().padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            row.forEach { album ->
                val status = albumAvailability[album.key] ?: album.availability
                val unavailable = status == TrackAvailability.UNAVAILABLE
                val offlineBlocked = offline && album.key.source != "local"
                val availabilityNote = when {
                    unavailable -> "Недоступен"
                    offlineBlocked -> "Нужен интернет"
                    album.availableTrackCount != null && album.trackCount != null && album.unavailableTrackCount > 0 ->
                        "Доступно ${album.availableTrackCount} из ${album.trackCount}"
                    else -> null
                }
                Surface(
                    onClick = { onOpen(album) },
                    modifier = Modifier.weight(1f).graphicsLayer { alpha = if (unavailable || offlineBlocked) 0.58f else 1f },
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
                            availabilityNote?.let { note ->
                                Text(note, style = MaterialTheme.typography.labelSmall,
                                    color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
internal fun AlbumScreen(
    key: CatalogKey, model: SearchViewModel, library: LibraryViewModel, downloads: DownloadsViewModel,
    playback: PlaybackConnection, onSearch: () -> Unit, onArtist: (CatalogKey) -> Unit,
) {
    val load = rememberCatalogLoad(key) { model.album(key) }
    val page = load.data
    val downloadStates by downloads.downloadStates.collectAsStateWithLifecycle()
    val availabilityStates by library.availabilityStates.collectAsStateWithLifecycle()
    val offline = LocalOffline.current
    val albumTrackIds = remember(page?.tracks) { page?.tracks?.map(Track::id) }
    var probeJob by remember(key) { mutableStateOf<Job?>(null) }
    LaunchedEffect(page?.album?.key, albumTrackIds, offline) {
        if (page != null) probeJob = library.probeAlbumAvailability(page)
    }
    DisposableEffect(key) {
        onDispose { library.cancelAvailabilityScope("album:$key", probeJob) }
    }
    val effectiveFor: (Track) -> TrackAvailability = { track ->
        resolveEffectiveTrackAvailability(
            track = track,
            offline = offline,
            downloadState = downloadStates[track.id],
            stored = availabilityStates[track.id],
            override = page?.trackAvailability?.get(track.id),
        ).first ?: TrackAvailability.UNKNOWN
    }
    val summary = remember(page, downloadStates, availabilityStates, offline) {
        page?.let {
            summarizeAvailability(it.tracks, effectiveFor) { track ->
                downloadStates[track.id] == "complete" ||
                    (track.localUri.isNotBlank() && effectiveFor(track) != TrackAvailability.UNAVAILABLE)
            }
        }
    }
    val playableTracks = remember(page, downloadStates, availabilityStates, offline) {
        page?.tracks.orEmpty().filter { effectiveFor(it).isPlayable }
    }
    WithTrackRowSources(library, downloads, playback) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp + chromeBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "search", contentType = "search-link") { CatalogSearchLink(onSearch) }
            if (page == null) item(key = "loading", contentType = "status") { LiquidListItem { CatalogStatus(load, "Не удалось открыть альбом") } }
            else {
                item(key = "album", contentType = "album-header") {
                    LiquidListItem {
                        AlbumHeader(page, playableTracks, summary, offline, playback, downloads, downloadStates, onArtist)
                    }
                }
                item(key = "heading", contentType = "heading") { LiquidListItem { LiquidSectionHeading("Треки") } }
                catalogTrackRows(page.tracks, playableTracks, page.trackAvailability, library, downloads, playback)
            }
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
private fun AlbumHeader(
    page: AlbumPage,
    playableTracks: List<Track>,
    summary: CollectionAvailabilitySummary?,
    offline: Boolean,
    playback: PlaybackConnection,
    downloads: DownloadsViewModel,
    downloadStates: Map<String, String>,
    onArtist: (CatalogKey) -> Unit,
) {
    val album = page.album
    val downloadable = remember(playableTracks, downloadStates) {
        playableTracks.filter { track -> canScheduleDownload(track, downloadStates[track.id]) }
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AlbumIdentity(album, onArtist, summary?.label(offline, entityKind = "альбом"), summary?.allUnavailable == true)
        CatalogPlaybackButtons(
            label = if (album.type == ReleaseType.SINGLE || album.type == ReleaseType.EP) "Слушать релиз" else "Слушать альбом",
            tracks = playableTracks,
            playback = playback,
            onDownload = if (downloadable.isEmpty()) null else ({ downloads.downloadAll(downloadable) }),
        )
    }
}

@Composable
internal fun AlbumIdentity(
    album: CatalogAlbum,
    onArtist: (CatalogKey) -> Unit,
    availabilityLabel: String? = null,
    allUnavailable: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val largeText = LocalUiStyle.current == UiStyle.Branded && LocalDensity.current.fontScale >= 1.6f
        val coverWidth = if (largeText) 68.dp else (maxWidth * .3f).coerceIn(80.dp, 168.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(album.artwork, Modifier.width(coverWidth).aspectRatio(1f).clip(MaterialTheme.shapes.large),
                "Обложка ${album.title}")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val branded = LocalUiStyle.current == UiStyle.Branded
                val heading = if (branded) MaterialTheme.typography.headlineMedium.copy(lineHeight = 1.28.em)
                else MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold)
                val artistStyle = if (branded) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium
                Text(album.title, style = heading, maxLines = if (branded) 4 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                    autoSize = sonethHeadingAutoSize(heading.fontSize, 15.sp))
                album.artists.forEach { artist ->
                    val key = artist.key
                    if (key == null) Text(artist.name, style = artistStyle)
                    else Text(artist.name, Modifier.clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button, onClickLabel = "Открыть исполнителя") { onArtist(key) }
                        .padding(vertical = 5.dp), style = artistStyle, color = MaterialTheme.colorScheme.primary)
                }
                MetadataLine(album.metadata(), maxLines = 2)
                SourceLabel(album.key.source)
                availabilityLabel?.let { note ->
                    Text(
                        note,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (allUnavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogPlaybackButtons(
    label: String,
    tracks: List<Track>,
    playback: PlaybackConnection,
    onDownload: (() -> Unit)? = null,
) {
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
        if (onDownload != null) {
            BrandedOutlinedButton(onDownload) {
                AnimatedIcon(AppIcons.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Скачать альбом")
            }
        }
    }
}

private fun LazyListScope.catalogTrackRows(
    tracks: List<Track>,
    queue: List<Track>,
    trackAvailability: Map<String, TrackAvailability>,
    library: LibraryViewModel,
    downloads: DownloadsViewModel,
    playback: PlaybackConnection,
    visible: List<Track> = tracks,
) {
    if (tracks.isEmpty()) item(key = "no-tracks", contentType = "empty") { EmptyState("Треки недоступны", "В источнике нет записей для воспроизведения.") }
    itemsIndexed(visible, key = { _, track -> "track:${track.id}" }, contentType = { _, _ -> "track" }) { index, track ->
        LiquidListItem {
            LibraryTrackRow(
                track, library, downloads, playback, queue,
                number = index + 1, showDuration = true,
                availabilityOverride = trackAvailability[track.id],
            )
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
    val label = CommonSourceUtils.sourceLabel(source)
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

internal data class CatalogLoad<T>(val data: T? = null, val error: String? = null, val retry: () -> Unit = {})

@Composable
internal fun <T> rememberCatalogLoad(key: CatalogKey, enabled: Boolean = true, load: suspend () -> T): CatalogLoad<T> {
    val offline = LocalOffline.current
    var attempt by remember(key) { mutableIntStateOf(0) }
    var state by remember(key, offline) { mutableStateOf(CatalogLoad<T>()) }
    LaunchedEffect(key, offline, attempt, enabled) {
        if (!enabled) return@LaunchedEffect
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
internal fun CatalogStatus(load: CatalogLoad<*>, title: String) {
    LiquidSwap(load.error, Modifier.fillMaxWidth(), label = "catalog-status",
        motion = { _, _ -> LiquidTransition.Fade }, resize = true) { error ->
        if (error != null) EmptyState(title, error, "Повторить", load.retry)
        else BrandedLinearProgress(null, Modifier.fillMaxWidth())
    }
}
