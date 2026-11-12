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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ru.nedotify.app.data.PlaylistWithCount
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.state.DownloadsViewModel
import ru.nedotify.app.ui.state.LibraryViewModel
import ru.nedotify.app.ui.state.PlaybackConnection
import ru.nedotify.app.ui.tokens.DesignTokens

data class TrackRowUiState(val track:Track,val active:Boolean=false,val playlists:List<PlaylistWithCount> = emptyList(),
    val downloadState:String?=null,val number:Int?=null,val showDuration:Boolean=false,val promoted:Boolean=false)
data class TrackRowActions(
    val play:()->Unit,val favorite:()->Unit,val addToPlaylist:(String)->Unit,
    val download:(()->Unit)?=null,val chooseLocalFile:(()->Unit)?=null,
    val removeFromPlaylist:(()->Unit)?=null,val delete:(()->Unit)?=null
)

/** Route adapter for library operations; the visible row only receives state and actions. */
@Composable
fun LibraryTrackRow(track:Track,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    queue:List<Track>,onPlay:(()->Unit)?=null,onRemoveFromPlaylist:(()->Unit)?=null,allowDelete:Boolean=false,number:Int?=null,
    showDuration:Boolean=false,promoted:Boolean=false) {
    val active by remember(playback,track.id) {playback.playback.map {it.id==track.id}.distinctUntilChanged()}.collectAsStateWithLifecycle(false)
    val favorite by remember(library,track.id,track.favorite) {
        library.trackIndex.map {rows->rows[track.id]?.favorite?:track.favorite}.distinctUntilChanged()
    }.collectAsStateWithLifecycle(track.favorite)
    val download by remember(downloads,track.id) {downloads.downloadStates.map {it[track.id]}.distinctUntilChanged()}.collectAsStateWithLifecycle(null)
    val playlists by library.playlists.collectAsStateWithLifecycle()
    val displayed=remember(track,favorite){track.copy(favorite=favorite)}
    TrackRowContent(TrackRowUiState(displayed,active,playlists,download,number,showDuration,promoted),TrackRowActions(
        play=onPlay?:{playback.play(track,queue)},favorite={library.favorite(track)},addToPlaylist={library.addToPlaylist(it,track)},
        download=if(track.source!="local" && track.localUri.isBlank())({downloads.download(track)}) else null,
        chooseLocalFile=if(track.source=="local")({library.selectLocalFile(track)}) else null,
        removeFromPlaylist=onRemoveFromPlaylist,delete=if(allowDelete)({library.deleteTrack(track)}) else null
    ))
}

@Composable
fun TrackRowContent(state:TrackRowUiState,actions:TrackRowActions) {
    val track=state.track
    var menu by remember {mutableStateOf(false)}
    var choosePlaylist by rememberSaveable(track.id) {mutableStateOf(false)}
    var confirmDelete by rememberSaveable(track.id) {mutableStateOf(false)}
    val highlight by animateColorAsState(MaterialTheme.colorScheme.onSurface.copy(alpha=if(state.active).065f else 0f),tween(250,easing=LiquidEase),label="track-highlight")
    val titleColor by animateColorAsState(if(state.active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,tween(250,easing=LiquidEase),label="track-title")
    val card = if (state.promoted) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .72f))
        .padding(start = 9.dp) else Modifier
    Row(Modifier.fillMaxWidth().heightIn(min=60.dp).clip(RoundedCornerShape(10.dp))
        .then(card).background(highlight),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min=60.dp).clickable(role=Role.Button,onClickLabel="Слушать ${track.title}",onClick=actions.play)
            .padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            state.number?.let {Text(it.toString(),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.width(26.dp))}
            Cover(track.coverUrl,Modifier.size(if (state.promoted) 64.dp else 44.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f).padding(start=10.dp,end=2.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(track.title,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false),
                        color=titleColor,fontSize=14.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold)
                    AnimatedVisibility(track.favorite,
                        enter=expandHorizontally(tween(300,easing=LiquidEase))+fadeIn(tween(200)),
                        exit=shrinkHorizontally(tween(235,easing=LiquidEase))+fadeOut(tween(130))) {
                        Icon(Icons.Filled.Favorite,"В избранном",Modifier.padding(start=6.dp).size(15.dp),tint=Blue)
                    }
                }
                Text(track.artist,maxLines=2,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp,lineHeight=18.sp)
                if (state.promoted) Text(if (track.durationMs > 0) "Трек · ${clock(track.durationMs)}" else "Трек",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LiquidReveal(state.downloadState=="complete") {Text("Скачано",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                if(track.source=="local" && track.localUri.isBlank())Text("Нужно выбрать аудиофайл",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.showDuration && !state.promoted && track.durationMs > 0) Text(clock(track.durationMs), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
        }
        Box {
            IconButton({menu=true},Modifier.size(48.dp)){Icon(LiquidIcons.More,"Действия с треком",Modifier.size(20.dp))}
            LiquidMenu(menu,{menu=false}) {
                LiquidMenuHeader(track.title, track.artist, artwork = track.coverUrl)
                LiquidMenuAction(if(track.favorite)"Убрать из избранного" else "В избранное", { actions.favorite();menu=false },
                    if(track.favorite)Icons.Filled.Favorite else LiquidIcons.Favorite)
                LiquidMenuAction("Добавить в плейлист", { choosePlaylist=true;menu=false }, Icons.AutoMirrored.Outlined.PlaylistAdd)
                actions.removeFromPlaylist?.let { remove ->
                    LiquidMenuAction("Убрать из плейлиста", { menu=false;remove() }, Icons.Outlined.RemoveCircleOutline)
                }
                val downloaded = state.downloadState == "complete"
                val download = actions.download?.takeIf { state.downloadState !in setOf("complete","queued","preparing","downloading","removing") }
                if (actions.chooseLocalFile != null || downloaded || download != null) LiquidMenuDivider()
                actions.chooseLocalFile?.let { choose ->
                    LiquidMenuAction("Указать файл", { choose();menu=false }, Icons.Outlined.FolderOpen)
                }
                if (downloaded) LiquidMenuAction("Скачано на устройство", {}, LiquidIcons.Check, enabled = false)
                download?.let { LiquidMenuAction("Скачать для офлайн", { it();menu=false }, LiquidIcons.Download) }
                if (actions.delete != null) {
                    LiquidMenuDivider()
                    LiquidMenuAction("Удалить из библиотеки", { menu=false;confirmDelete=true }, Icons.Outlined.DeleteOutline, destructive = true)
                }
            }
        }
    }
    if(confirmDelete)LiquidAlertDialog(onDismissRequest={confirmDelete=false},title={Text("Удалить трек из библиотеки?")},
        text={Text("${track.title} будет удалён из библиотеки, плейлистов, истории и очереди. Исходный аудиофайл останется на устройстве.")},
        confirmButton={TextButton({actions.delete?.invoke();confirmDelete=false}){Text("Удалить")}},dismissButton={TextButton({confirmDelete=false}){Text("Отмена")}})
    if(choosePlaylist)LiquidAlertDialog(onDismissRequest={choosePlaylist=false},title={Text("Выберите плейлист")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=380.dp).verticalScroll(rememberScrollState())) {
            if(state.playlists.isEmpty())Text("Создайте плейлист в библиотеке")
            state.playlists.forEach {item->
                LiquidMenuAction(item.playlist.name, {actions.addToPlaylist(item.playlist.id);choosePlaylist=false}, LiquidIcons.Library)
            }
        }
    },confirmButton={TextButton({choosePlaylist=false}){Text("Закрыть")}})
}
