package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import ru.nedotify.app.data.PlaylistWithCount
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.canDownloadTrack
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.tokens.DesignTokens
import kotlin.math.sin

data class TrackRowUiState(val track:Track,val active:Boolean=false,val playlists:List<PlaylistWithCount> = emptyList(),
    val downloadState:String?=null,val number:Int?=null,val showDuration:Boolean=false,val promoted:Boolean=false,
    val status: String? = null, val playlistLayout: Boolean = false, val playing: Boolean = false,
    val coverSize: Dp? = null, val downloadPercent: Float? = null,
    val explicit: Boolean = false, val verticalMenu: Boolean = false)
data class TrackRowActions(
    val play:()->Unit,val favorite:()->Unit,val addToPlaylist:(String)->Unit,
    val download:(()->Unit)?=null,val chooseLocalFile:(()->Unit)?=null,
    val removeFromPlaylist:(()->Unit)?=null,val delete:(()->Unit)?=null,
    val downloadFile:(()->Unit)?=null,val playNext:(()->Unit)?=null,
    val dislikeForWave: (() -> Unit)? = null,
    val addToQueue: (() -> Unit)? = null,
)

private class TrackRowSources(
    val playback: State<NowPlaying>,
    val tracks: State<Map<String, Track>>,
    val downloads: State<Map<String, String>>,
    val percentages: State<Map<String, Float>>,
)

private val LocalTrackRowSources = staticCompositionLocalOf<TrackRowSources?> { null }

@Composable
private fun trackRowSources(library: LibraryViewModel, downloads: DownloadsViewModel, playback: PlaybackConnection): TrackRowSources {
    val now = playback.playback.collectAsStateWithLifecycle()
    val tracks = library.trackIndex.collectAsStateWithLifecycle()
    val statuses = downloads.downloadStates.collectAsStateWithLifecycle()
    val percentages = downloads.downloadProgress.collectAsStateWithLifecycle()
    return remember(now, tracks, statuses, percentages) { TrackRowSources(now, tracks, statuses, percentages) }
}

@Composable
internal fun WithTrackRowSources(
    library: LibraryViewModel,
    downloads: DownloadsViewModel,
    playback: PlaybackConnection,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalTrackRowSources provides trackRowSources(library, downloads, playback), content = content)
}

/** Route adapter for library operations; the visible row only receives state and actions. */
@Composable
fun LibraryTrackRow(track:Track,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    queue:List<Track>,onPlay:(()->Unit)?=null,onRemoveFromPlaylist:(()->Unit)?=null,allowDelete:Boolean=false,number:Int?=null,
    showDuration:Boolean=false,promoted:Boolean=false,status: String? = null, playlistLayout: Boolean = false,
    coverSize: Dp? = null, swipeToQueue: Boolean = true, explicit: Boolean = false, verticalMenu: Boolean = false) {
    val sources = LocalTrackRowSources.current ?: trackRowSources(library, downloads, playback)
    val row by remember(sources, track, number, showDuration, promoted, status, playlistLayout, coverSize, explicit, verticalMenu) {
        derivedStateOf(structuralEqualityPolicy()) {
            val now = sources.playback.value
            val active = now.id == track.id
            val favorite = sources.tracks.value[track.id]?.favorite ?: track.favorite
            val download = sources.downloads.value[track.id]
            TrackRowUiState(
                if (favorite == track.favorite) track else track.copy(favorite = favorite),
                active, downloadState = download, number = number, showDuration = showDuration, promoted = promoted,
                status = status, playlistLayout = playlistLayout, playing = active && playlistLayout && now.playing,
                coverSize = coverSize, downloadPercent = if (download == "downloading") sources.percentages.value[track.id] else null,
                explicit = explicit, verticalMenu = verticalMenu,
            )
        }
    }
    TrackRowContent(row,TrackRowActions(
        play=onPlay?:{playback.play(track,queue)},favorite={library.favorite(track)},addToPlaylist={library.addToPlaylist(it,track)},
        download=if(canDownloadTrack(track))({downloads.download(track)}) else null,
        chooseLocalFile=if(track.source=="local")({library.selectLocalFile(track)}) else null,
        removeFromPlaylist=onRemoveFromPlaylist,delete=if(allowDelete)({library.deleteTrack(track)}) else null,
        downloadFile=if(canDownloadTrack(track))({downloads.downloadAudioFile(track)}) else null,
        playNext=if(track.source!="local" || track.localUri.isNotBlank()) ({playback.playNext(track)}) else null,
        dislikeForWave = { library.dislikeForWave(track) },
        addToQueue=if(track.source!="local" || track.localUri.isNotBlank()) ({playback.addToQueue(track)}) else null,
    ),playlistsFlow=library.playlists, swipeToQueue=swipeToQueue)
}

internal fun trackPlatformLabel(source: String): String? = when (source.lowercase()) {
    "youtube" -> "YouTube"
    "soundcloud" -> "SoundCloud"
    "yandex" -> "Яндекс"
    "vk" -> "VK"
    "spotify" -> "Spotify"
    "deezer" -> "Deezer"
    "local" -> "Устройство"
    else -> null
}

@Composable
fun TrackRowContent(state:TrackRowUiState,actions:TrackRowActions,
    playlistsFlow:StateFlow<List<PlaylistWithCount>>?=null, swipeToQueue: Boolean = true) {
    val track=state.track
    val openYouTube = rememberYouTubeTrackOpener(track.id)
    var menu by remember {mutableStateOf(false)}
    var choosePlaylist by rememberSaveable(track.id) {mutableStateOf(false)}
    var confirmDelete by rememberSaveable(track.id) {mutableStateOf(false)}
    val palette = MaterialTheme.colorScheme
    val duration = if (LocalReduceMotion.current) 0 else DesignTokens.Motion.fast
    val highlight by animateColorAsState(palette.onSurface.copy(alpha = if (state.active) .065f else 0f),
        tween(duration, easing = LiquidEase), label = "track-highlight")
    val titleColor by animateColorAsState(if (state.active) palette.primary else palette.onSurface,
        tween(duration, easing = LiquidEase), label = "track-title")
    val card = if (state.promoted) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .72f))
        .padding(start = 9.dp) else Modifier
    val minHeight = if (state.playlistLayout) 56.dp else 60.dp
    val coverSize = state.coverSize ?: when {
        state.promoted -> 64.dp
        state.playlistLayout -> 40.dp
        else -> 44.dp
    }
    val accentLine = if (state.active && state.playlistLayout) Modifier.drawBehind {
        val thickness = 2.dp.toPx()
        val lineHeight = minOf(size.height, 32.dp.toPx())
        val start = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - thickness
        drawRect(palette.primary, Offset(start, (size.height - lineHeight) / 2), Size(thickness, lineHeight))
    } else Modifier
    LibraryTrackSwipe(track.id, swipeToQueue, actions.playNext, actions.addToQueue, actions.favorite) {
        Row(Modifier.fillMaxWidth().heightIn(min=minHeight).clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
            .then(card).background(highlight).then(accentLine).semantics { if (state.active) selected = true },verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min=minHeight).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=actions.play)
                .padding(vertical=if (state.playlistLayout) 6.dp else 8.dp),verticalAlignment=Alignment.CenterVertically) {
                state.number?.let { number ->
                    Box(Modifier.width(if (state.playlistLayout) 32.dp else 24.dp),
                        contentAlignment = if (state.playlistLayout) Alignment.Center else Alignment.CenterStart) {
                        if (state.active && state.playlistLayout) PlaylistPlaybackMark(state.playing)
                        else if (state.active) AnimatedIcon(AppIcons.Wave, "Текущий трек", Modifier.size(18.dp), tint = palette.primary)
                        else Text(number.toString(), style = MaterialTheme.typography.labelMedium,
                            color = palette.onSurfaceVariant, maxLines = 1)
                    }
                }
                Cover(track.coverUrl,Modifier.size(coverSize)
                    .clip(RoundedCornerShape(if (state.playlistLayout) 6.dp else 8.dp)))
                Column(Modifier.weight(1f).padding(start=if (state.playlistLayout) 8.dp else 10.dp,end=2.dp),
                    verticalArrangement=Arrangement.spacedBy(if (state.playlistLayout) 2.dp else 4.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if (state.active && state.number == null) {
                            AnimatedIcon(AppIcons.Wave, "Текущий трек", Modifier.size(18.dp), tint = palette.primary)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(track.title, maxLines=if (state.playlistLayout) 1 else 2, overflow=TextOverflow.Ellipsis, modifier=Modifier.weight(1f,fill=false),
                            color=titleColor, style=MaterialTheme.typography.titleSmall)
                        if (!state.playlistLayout) AnimatedVisibility(track.favorite,
                            enter=expandHorizontally(tween(duration,easing=LiquidEase))+fadeIn(tween(duration)),
                            exit=shrinkHorizontally(tween(duration,easing=LiquidEase))+fadeOut(tween(duration))) {
                            AnimatedIcon(AppIcons.FavoriteFilled,"В избранном",Modifier.padding(start=6.dp).size(15.dp),tint=Blue)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (state.explicit) Text("E", Modifier.background(palette.surfaceContainerHigh, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp).semantics { contentDescription = "Ненормативная лексика" },
                            color = palette.onSurface, style = MaterialTheme.typography.labelSmall)
                        Text(track.artist, maxLines=if (state.playlistLayout) 1 else 2, overflow=TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                            color=palette.onSurfaceVariant, style=MaterialTheme.typography.bodySmall)
                        if (LocalShowPlatforms.current) {
                            trackPlatformLabel(track.source)?.let { platform ->
                                Text(
                                    platform,
                                    Modifier
                                        .background(palette.surfaceContainerHigh, RoundedCornerShape(5.dp))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                    color = palette.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant) }
                    if (state.promoted) Text(if (track.durationMs > 0) "Трек · ${clock(track.durationMs)}" else "Трек",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val downloadLabel = when (state.downloadState) {
                        "complete" -> "Скачано"
                        "queued" -> "В очереди"
                        "preparing" -> "Подготовка…"
                        "downloading" -> {
                            val pct = state.downloadPercent?.takeIf { it >= 0f }?.toInt()
                            if (pct != null) "Скачивается · $pct%" else "Скачивается…"
                        }
                        "paused" -> "На паузе"
                        "failed" -> "Ошибка загрузки"
                        "removing" -> "Удаление…"
                        "remove_failed" -> "Ошибка удаления"
                        else -> null
                    }
                    LiquidReveal(downloadLabel != null) {
                        Text(
                            downloadLabel.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.downloadState in setOf("failed", "remove_failed")) palette.error else palette.onSurfaceVariant,
                        )
                    }
                    if(track.source=="local" && track.localUri.isBlank())Text("Нужно выбрать аудиофайл",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.showDuration && !state.promoted && track.durationMs > 0) Text(clock(track.durationMs), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
            if (state.playlistLayout) {
                BrandedIconButton(actions.favorite, Modifier.size(48.dp).semantics { selected = track.favorite },
                    contentDescription = if (track.favorite) "Убрать из избранного" else "В избранное") {
                    AnimatedIcon(if (track.favorite) AppIcons.FavoriteFilled else LiquidIcons.Favorite, null,
                        Modifier.size(18.dp), tint = if (track.favorite) palette.primary else palette.onSurfaceVariant)
                }
            }
            Box {
                BrandedIconButton({menu=true},Modifier.size(48.dp),contentDescription="Действия с треком") {
                    AnimatedIcon(if (state.verticalMenu) LiquidIcons.MoreVertical else AppIcons.More, null, Modifier.size(20.dp))
                }
                LiquidMenu(menu,{menu=false}) {
                    LiquidMenuHeader(track.title, track.artist, artwork = track.coverUrl)
                    actions.playNext?.let { playNext ->
                        LiquidMenuAction(PLAY_NEXT_LABEL, { menu=false;playNext() }, AppIcons.AddToQueue)
                    }
                    LiquidMenuAction(if(track.favorite)"Убрать из избранного" else "В избранное", { actions.favorite();menu=false },
                        if(track.favorite)AppIcons.FavoriteFilled else AppIcons.Favorite)
                    LiquidMenuAction("Добавить в плейлист", { choosePlaylist=true;menu=false }, AppIcons.AddToQueue)
                    actions.dislikeForWave?.let { block ->
                        LiquidMenuAction("Не предлагать в Моей волне", { menu = false; block() }, AppIcons.Hide)
                    }
                    actions.removeFromPlaylist?.let { remove ->
                        LiquidMenuAction("Убрать из плейлиста", { menu=false;remove() }, AppIcons.Remove)
                    }
                    openYouTube?.let { open ->
                        LiquidMenuAction("Открыть в YouTube", { menu = false; open() }, AppIcons.ExternalLink)
                    }
                    val downloaded = state.downloadState == "complete"
                    val download = actions.download?.takeIf { canScheduleDownload(state.downloadState) }
                    if (actions.chooseLocalFile != null || downloaded || download != null || actions.downloadFile != null) LiquidMenuDivider()
                    actions.chooseLocalFile?.let { choose ->
                        LiquidMenuAction("Указать файл", { choose();menu=false }, AppIcons.FolderOpen)
                    }
                    if (downloaded) LiquidMenuAction("Скачано на устройство", {}, AppIcons.Check, enabled = false)
                    download?.let { LiquidMenuAction("Скачать для офлайн", { it();menu=false }, AppIcons.Download) }
                    if (state.downloadState !in setOf("removing", "remove_failed")) actions.downloadFile?.let {
                        LiquidMenuAction("Сохранить аудиофайл (M4A)", { menu=false;it() }, AppIcons.Export)
                    }
                    if (actions.delete != null) {
                        LiquidMenuDivider()
                        LiquidMenuAction("Удалить из библиотеки", { menu=false;confirmDelete=true }, AppIcons.Delete, destructive = true)
                    }
                }
            }
        }
    }
    if(confirmDelete)LiquidAlertDialog(onDismissRequest={confirmDelete=false},title={Text("Удалить трек из библиотеки?")},
        text={Text("${track.title} будет удалён из библиотеки, плейлистов, истории и очереди. Исходный аудиофайл останется на устройстве.")},
        confirmButton={WindowAction({actions.delete?.invoke();confirmDelete=false}, destructive = true, closeOnClick = true){Text("Удалить")}},dismissButton={WindowAction({confirmDelete=false}){Text("Отмена")}})
    if (choosePlaylist) {
        val playlists = playlistsFlow?.collectAsStateWithLifecycle()?.value ?: state.playlists
        TrackPlaylistPicker(playlists, onDismiss = { choosePlaylist = false }, onSelect = actions.addToPlaylist)
    }
}

@Composable
internal fun TrackPlaylistPicker(playlists: List<PlaylistWithCount>, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    LiquidAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выберите плейлист") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (playlists.isEmpty()) Text("Создайте плейлист в библиотеке")
                playlists.forEach { item ->
                    LiquidMenuAction(item.playlist.name, { onSelect(item.playlist.id); onDismiss() }, AppIcons.Library)
                }
            }
        },
        confirmButton = { WindowAction(onDismiss, closeOnClick = true) { Text("Закрыть") } },
    )
}
@Composable
internal fun PlaylistPlaybackMark(playing: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    val lifecycleStarted = rememberLifecycleStarted()
    if (!playing || !lifecycleStarted || LocalReduceMotion.current || LocalPowerSave.current) {
        AnimatedIcon(LiquidIcons.Soundwave, if (playing) "Воспроизводится" else "На паузе", Modifier.size(16.dp), tint = color)
        return
    }
    val transition = rememberInfiniteTransition(label = "playlist-track")
    val phase = transition.animateFloat(0f, 6.2831855f, infiniteRepeatable(tween(960, easing = LinearEasing)), label = "wave")
    Canvas(Modifier.size(16.dp).semantics { contentDescription = "Воспроизводится" }) {
        repeat(4) { bar ->
            val fraction = .49f + sin(phase.value + bar * 1.55f) * .29f
            val halfHeight = size.height * fraction / 2
            val x = size.width * (bar + .5f) / 4f
            val center = size.height / 2
            drawLine(color, Offset(x, center - halfHeight), Offset(x, center + halfHeight), 1.5.dp.toPx(), StrokeCap.Round)
        }
    }
}
