package ru.nedotify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ru.nedotify.app.data.PlaylistWithCount
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.canDownloadTrack
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.tokens.DesignTokens

data class TrackRowUiState(val track:Track,val active:Boolean=false,val playlists:List<PlaylistWithCount> = emptyList(),
    val downloadState:String?=null,val number:Int?=null,val showDuration:Boolean=false,val promoted:Boolean=false,
    val status: String? = null)
data class TrackRowActions(
    val play:()->Unit,val favorite:()->Unit,val addToPlaylist:(String)->Unit,
    val download:(()->Unit)?=null,val chooseLocalFile:(()->Unit)?=null,
    val removeFromPlaylist:(()->Unit)?=null,val delete:(()->Unit)?=null,
    val downloadFile:(()->Unit)?=null,val playNext:(()->Unit)?=null
)

/** Route adapter for library operations; the visible row only receives state and actions. */
@Composable
fun LibraryTrackRow(track:Track,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    queue:List<Track>,onPlay:(()->Unit)?=null,onRemoveFromPlaylist:(()->Unit)?=null,allowDelete:Boolean=false,number:Int?=null,
    showDuration:Boolean=false,promoted:Boolean=false,status: String? = null) {
    val active by remember(playback,track.id) {playback.playback.map {it.id==track.id}.distinctUntilChanged()}.collectAsStateWithLifecycle(false)
    val favorite by remember(library,track.id,track.favorite) {
        library.trackIndex.map {rows->rows[track.id]?.favorite?:track.favorite}.distinctUntilChanged()
    }.collectAsStateWithLifecycle(track.favorite)
    val download by remember(downloads,track.id) {downloads.downloadStates.map {it[track.id]}.distinctUntilChanged()}.collectAsStateWithLifecycle(null)
    val displayed=remember(track,favorite){track.copy(favorite=favorite)}
    TrackRowContent(TrackRowUiState(displayed,active,downloadState=download,number=number,showDuration=showDuration,promoted=promoted,status=status),TrackRowActions(
        play=onPlay?:{playback.play(track,queue)},favorite={library.favorite(track)},addToPlaylist={library.addToPlaylist(it,track)},
        download=if(canDownloadTrack(track))({downloads.download(track)}) else null,
        chooseLocalFile=if(track.source=="local")({library.selectLocalFile(track)}) else null,
        removeFromPlaylist=onRemoveFromPlaylist,delete=if(allowDelete)({library.deleteTrack(track)}) else null,
        downloadFile=if(canDownloadTrack(track))({downloads.downloadAudioFile(track)}) else null,
        playNext=if(track.source!="local" || track.localUri.isNotBlank()) ({playback.playNext(track)}) else null,
    ),playlistsFlow=library.playlists)
}

@Composable
fun TrackRowContent(state:TrackRowUiState,actions:TrackRowActions,
    playlistsFlow:StateFlow<List<PlaylistWithCount>>?=null) {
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
    SwipeToPlayNext(actions.playNext) {
        Row(Modifier.fillMaxWidth().heightIn(min=60.dp).clip(RoundedCornerShape(DesignTokens.Radius.small.dp))
            .then(card).background(highlight).semantics { if (state.active) selected = true },verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min=60.dp).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=actions.play)
                .padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                state.number?.let { number ->
                    Box(Modifier.width(24.dp)) {
                        if (state.active) AnimatedIcon(AppIcons.Wave, "Текущий трек", Modifier.size(18.dp), tint = palette.primary)
                        else Text(number.toString(), style = MaterialTheme.typography.labelMedium, color = palette.onSurfaceVariant)
                    }
                }
                Cover(track.coverUrl,Modifier.size(if (state.promoted) 64.dp else 44.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(start=10.dp,end=2.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        if (state.active && state.number == null) {
                            AnimatedIcon(AppIcons.Wave, "Текущий трек", Modifier.size(18.dp), tint = palette.primary)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(track.title, maxLines=2, overflow=TextOverflow.Ellipsis, modifier=Modifier.weight(1f,fill=false),
                            color=titleColor, style=MaterialTheme.typography.titleSmall)
                        AnimatedVisibility(track.favorite,
                            enter=expandHorizontally(tween(duration,easing=LiquidEase))+fadeIn(tween(duration)),
                            exit=shrinkHorizontally(tween(duration,easing=LiquidEase))+fadeOut(tween(duration))) {
                            AnimatedIcon(AppIcons.FavoriteFilled,"В избранном",Modifier.padding(start=6.dp).size(15.dp),tint=Blue)
                        }
                    }
                    Text(track.artist, maxLines=2, overflow=TextOverflow.Ellipsis, color=palette.onSurfaceVariant,
                        style=MaterialTheme.typography.bodySmall)
                    state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = palette.onSurfaceVariant) }
                    if (state.promoted) Text(if (track.durationMs > 0) "Трек · ${clock(track.durationMs)}" else "Трек",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LiquidReveal(state.downloadState=="complete") {Text("Скачано",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    if(track.source=="local" && track.localUri.isBlank())Text("Нужно выбрать аудиофайл",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.showDuration && !state.promoted && track.durationMs > 0) Text(clock(track.durationMs), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
            }
            Box {
                BrandedIconButton({menu=true},Modifier.size(48.dp),contentDescription="Действия с треком"){AnimatedIcon(AppIcons.More,null,Modifier.size(20.dp))}
                LiquidMenu(menu,{menu=false}) {
                    LiquidMenuHeader(track.title, track.artist, artwork = track.coverUrl)
                    actions.playNext?.let { playNext ->
                        LiquidMenuAction(PLAY_NEXT_LABEL, { menu=false;playNext() }, AppIcons.AddToQueue)
                    }
                    LiquidMenuAction(if(track.favorite)"Убрать из избранного" else "В избранное", { actions.favorite();menu=false },
                        if(track.favorite)AppIcons.FavoriteFilled else AppIcons.Favorite)
                    LiquidMenuAction("Добавить в плейлист", { choosePlaylist=true;menu=false }, AppIcons.AddToQueue)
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
        confirmButton={WindowAction({actions.delete?.invoke();confirmDelete=false}, destructive = true){Text("Удалить")}},dismissButton={WindowAction({confirmDelete=false}){Text("Отмена")}})
    if(choosePlaylist)LiquidAlertDialog(onDismissRequest={choosePlaylist=false},title={Text("Выберите плейлист")},text={
        Column(Modifier.fillMaxWidth()) {
            val playlists=playlistsFlow?.collectAsStateWithLifecycle()?.value ?: state.playlists
            if(playlists.isEmpty())Text("Создайте плейлист в библиотеке")
            playlists.forEach {item->
                LiquidMenuAction(item.playlist.name, {actions.addToPlaylist(item.playlist.id);choosePlaylist=false}, AppIcons.Library)
            }
        }
    },confirmButton={WindowAction({choosePlaylist=false}){Text("Закрыть")}})
}
