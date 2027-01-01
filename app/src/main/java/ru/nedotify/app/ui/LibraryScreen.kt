package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.PlaylistWithCount
import ru.nedotify.app.ui.state.*

@Composable
fun LibraryScreen(model:LibraryViewModel,downloadsModel:DownloadsViewModel,playback:PlaybackConnection,
    onImport:()->Unit,onCreate:()->Unit,onOpenPlaylist:(String)->Unit={model.openPlaylist(it)},
    onFilter:(String)->Unit={model.setLibraryFilter(it)},onBack:()->Unit={onFilter("playlists")},destination:AppDestination?=null,
    playlistHeader: (@Composable () -> Unit)? = null) {
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val covers by model.playlistCovers.collectAsStateWithLifecycle()
    val loaded by model.playlistsLoaded.collectAsStateWithLifecycle()
    val selection by model.playlistSelection.collectAsStateWithLifecycle()
    val modelSelectedId by model.selectedPlaylistId.collectAsStateWithLifecycle()
    val selectedId=if(destination?.page==AppPage.COLLECTION)destination.itemId else modelSelectedId
    val selected=selection.takeIf {it.id==selectedId}?.tracks
    val modelFilter by model.libraryFilter.collectAsStateWithLifecycle()
    val filter=when(destination?.page) {
        AppPage.COLLECTION -> "playlist"
        AppPage.DOWNLOADS -> "downloads"
        AppPage.LIBRARY, AppPage.LIBRARY_SECTION -> destination.filter.ifEmpty { "playlists" }
        else -> modelFilter
    }
    val downloads=if(filter=="downloads")downloadsModel.downloads.collectAsStateWithLifecycle().value else emptyList()
    val downloadStates by downloadsModel.downloadStates.collectAsStateWithLifecycle()
    val sort by model.sort.collectAsStateWithLifecycle()
    val now by playback.playback.collectAsStateWithLifecycle()
    val smartPlaylists by model.discovery.smartPlaylists.collectAsStateWithLifecycle()
    val smartId by model.discovery.selectedSmartId.collectAsStateWithLifecycle()
    val smartState by model.discovery.smartTrackState.collectAsStateWithLifecycle()
    var grid by rememberSaveable {mutableStateOf(true)}
    var creatingSmart by rememberSaveable {mutableStateOf(false)}
    var editingSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var deletingSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var smartSort by rememberSaveable(smartId) {mutableStateOf("recent")}
    var contextSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var editing by rememberSaveable {mutableStateOf<String?>(null)}
    var deleting by rememberSaveable {mutableStateOf<String?>(null)}
    var contextPlaylist by rememberSaveable {mutableStateOf<String?>(null)}
    var nameDraft by rememberSaveable {mutableStateOf("")}
    var sortMenu by remember {mutableStateOf(false)}
    val ready=remember(downloads){downloads.filter {it.download.state=="complete"}.map {it.track}}
    val selectedPlaylist=playlists.firstOrNull {it.playlist.id==selectedId}
    val smartTracks=if(smartState.playlistId==smartId)smartState.tracks else emptyList()
    val effectiveSort=if(filter=="smart" && smartId!=null)smartSort else sort
    val visible=remember(tracks,selected,smartTracks,filter,effectiveSort) {
        val rows=when(filter){"favorites"->tracks.filter {it.favorite};"local"->tracks.filter {it.source=="local" || it.localUri.isNotBlank()};"playlist"->selected.orEmpty();"smart"->smartTracks;else->tracks}
        when(effectiveSort){"title"->rows.sortedBy {it.title.lowercase()};"artist"->rows.sortedWith(compareBy({it.artist.lowercase()},{it.title.lowercase()}));else->rows}
    }
    val missing=filter=="playlist" && selectedId.isNotBlank() && loaded && selectedPlaylist==null
    when {
        missing->Column(Modifier.fillMaxSize().padding(18.dp)) {EmptyState("Плейлист недоступен","Он мог быть удалён. Вернитесь к другим плейлистам.","Все плейлисты",onBack)}
        filter=="playlist"->{
            val downloadable=remember(visible,downloadStates){visible.filter {track->track.source!="local" && track.localUri.isBlank() && downloadStates[track.id] !in setOf("complete","queued","preparing","downloading","removing")}}
            val downloadAction:(()->Unit)?=if(downloadable.isEmpty())null else ({downloadable.forEach {downloadsModel.download(it)}})
            LiquidPlaylistContent(
                LiquidPlaylistState(selectedPlaylist?.playlist?.name?:"Плейлист",visible,covers[selectedId].orEmpty().ifBlank {visible.firstOrNull {it.coverUrl.isNotBlank()}?.coverUrl.orEmpty()},now.id,loading=selected==null,shuffled=now.shuffle),
                LiquidPlaylistActions(onBack,{contextPlaylist=selectedId},
                    {visible.firstOrNull()?.let {playback.play(it,visible)}},
                    {if(visible.isNotEmpty()){if(!now.shuffle)playback.shuffle();playback.play(visible.random(),visible)}},
                    downloadAction,{sortMenu=true},{playback.play(it,visible)}),
                trackRow={track,index->LibraryTrackRow(track,model,downloadsModel,playback,visible,
                    onRemoveFromPlaylist=if(selectedId.isNotBlank())({model.removeFromPlaylist(selectedId,track)}) else null,allowDelete=true,number=index+1)}
            )
        }
        filter=="smart" && smartId!=null->{
            val smart=smartPlaylists.firstOrNull {it.id==smartId}
            val downloadable=remember(visible,downloadStates){visible.filter {it.source!="local" && it.localUri.isBlank() && downloadStates[it.id] !in setOf("complete","queued","preparing","downloading","removing")}}
            LiquidPlaylistContent(
                LiquidPlaylistState(smart?.name?:"Умный плейлист",visible,visible.firstOrNull {it.coverUrl.isNotBlank()}?.coverUrl.orEmpty(),now.id,
                    smart=true,loading=smartState.playlistId!=smartId || smartState.loading,shuffled=now.shuffle),
                LiquidPlaylistActions({model.discovery.closeSmart()},{contextSmart=smartId},
                    {visible.firstOrNull()?.let {playback.play(it,visible)}},
                    {if(visible.isNotEmpty()){if(!now.shuffle)playback.shuffle();playback.play(visible.random(),visible)}},
                    if(downloadable.isEmpty())null else ({downloadable.forEach {downloadsModel.download(it)}}),{sortMenu=true},{playback.play(it,visible)}),
                trackRow={track,index->LibraryTrackRow(track,model,downloadsModel,playback,visible,allowDelete=true,number=index+1)})
        }
        filter=="playlists"->{
            val cards=playlists.map {LiquidPlaylistCard(it.playlist.id,it.playlist.name,it.count,covers[it.playlist.id].orEmpty())}
            val ordered=if(sort=="title")cards.sortedBy {it.title.lowercase()} else cards
            LiquidLibraryContent(LiquidLibraryState(ordered,if(sort=="title")"По названию" else "Недавно созданные",grid),
                LiquidLibraryActions(onOpenPlaylist,onCreate,{sortMenu=true},{grid=!grid},{contextPlaylist=it}), header = playlistHeader)
        }
        else->LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=24.dp+LocalDockBottomPadding.current),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(filter=="downloads") {
                item(key="download-heading") {
                    BrowseHeading("Загрузки",if(ready.isEmpty())null else "Слушать всё"){ready.firstOrNull()?.let {playback.play(it,ready)}}
                    Text("Скачано ${ready.size} треков · ${downloadSize(downloads.filter {it.download.state=="complete"}.sumOf {it.download.bytes.coerceAtLeast(0)})}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(downloads.isEmpty())item(key="downloads-empty") {EmptyState("Пока нет загрузок","Скачайте запись через меню трека. Завершённая музыка останется рядом без интернета.")}
                items(downloads,key={"download:${it.download.trackId}"}) {LiquidListItem {DownloadCard(it,downloadsModel,playback,ready)}}
            } else {
                if(filter=="smart") {
                    item(key="smart-heading") {BrowseHeading("По вашим правилам","Создать"){creatingSmart=true}}
                    if(smartPlaylists.isEmpty())item(key="smart-empty") {EmptyState("Музыка по вашим правилам","Выберите любимые, скачанные или давно не прослушанные записи.","Создать по правилам"){creatingSmart=true}}
                    items(smartPlaylists,key={"smart:${it.id}"}) { playlist ->
                        LiquidListItem { SmartPlaylistRow(playlist,onOpen={model.discovery.openSmart(playlist.id)},
                            onEdit={editingSmart=playlist.id},onDelete={deletingSmart=playlist.id}) }
                    }
                }
                if(filter!="smart" || smartId!=null) {
                    item(key="tracks-heading") {
                        Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(when(filter){"favorites"->"Любимые треки";"local"->"На устройстве";"smart"->smartPlaylists.firstOrNull {it.id==smartId}?.name?:"Умный плейлист";else->"Треки"},style=MaterialTheme.typography.titleMedium)
                                Text(trackCountLabel(visible.size),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton({sortMenu=true},Modifier.size(48.dp)){Icon(LiquidIcons.Sort,"Сортировка треков")}
                            if(visible.isNotEmpty())IconButton({playback.play(visible.first(),visible)},Modifier.size(48.dp)){Icon(LiquidIcons.Play,"Воспроизвести список")}
                        }
                    }
                    if(visible.isEmpty())item(key="tracks-empty") {EmptyState(when(filter){"favorites"->"Здесь будут любимые треки";"smart"->"Нет подходящих треков";else->"Пока нет музыки"},
                        when(filter){"favorites"->"Нажмите сердечко в плеере или выберите «В избранное» в меню трека.";"smart"->"Измените правила или добавьте подходящую музыку.";else->"Добавьте файлы с устройства или найдите музыку в поиске."},
                        if(filter in setOf("favorites","smart"))null else "Добавить файлы",onImport)}
                    items(visible,key={"track:${it.id}"}) {track->LiquidListItem {LibraryTrackRow(track,model,downloadsModel,playback,visible,allowDelete=true)}}
                    if(filter in setOf("local","all"))item(key="import") {OutlinedButton(onImport,Modifier.fillMaxWidth().heightIn(min=48.dp)){Icon(LiquidIcons.Plus,null);Spacer(Modifier.width(8.dp));Text("Добавить аудиофайлы")}}
                }
            }
        }
    }
    if(sortMenu)LiquidAlertDialog(onDismissRequest={sortMenu=false},title={LiquidMenuHeader("Сортировка", icon = LiquidIcons.Sort)},text={Column {
        val choices=if(filter=="playlists")listOf("recent" to "Недавно созданные","title" to "По названию")
            else listOf("recent" to if(filter in setOf("playlist","smart"))"Порядок плейлиста" else "Недавно добавленные","title" to "По названию","artist" to "По исполнителю")
        choices.forEach {(id,title)->LiquidMenuAction(title, {
            if(filter=="smart" && smartId!=null)smartSort=id else model.setSort(id)
            sortMenu=false
        }, selected = effectiveSort==id)}
    }},confirmButton={TextButton({sortMenu=false}){Text("Закрыть")}})
    contextSmart?.let {id->smartPlaylists.firstOrNull {it.id==id}?.let {item->
        LiquidAlertDialog(onDismissRequest={contextSmart=null},title={LiquidMenuHeader(item.name, "Умный плейлист", icon = Icons.Outlined.AutoAwesome)},text={Column {
            LiquidMenuAction("Обновить подборку", {model.discovery.refreshSmart();contextSmart=null}, Icons.Outlined.Refresh)
            LiquidMenuAction("Изменить правила", {editingSmart=id;contextSmart=null}, Icons.Outlined.Edit)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить умный плейлист", {deletingSmart=id;contextSmart=null}, Icons.Outlined.DeleteOutline, destructive = true)
        }},confirmButton={TextButton({contextSmart=null}){Text("Закрыть")}})
    }}
    contextPlaylist?.let {id->playlists.firstOrNull {it.playlist.id==id}?.let {item->
        LiquidAlertDialog(onDismissRequest={contextPlaylist=null},title={LiquidMenuHeader(item.playlist.name, trackCountLabel(item.count),
            artwork = covers[id]?.takeIf { it.isNotBlank() }, icon = LiquidIcons.Library)},text={Column {
            LiquidMenuAction("Переименовать", {nameDraft=item.playlist.name;editing=id;contextPlaylist=null}, Icons.Outlined.Edit)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить плейлист", {deleting=id;contextPlaylist=null}, Icons.Outlined.DeleteOutline, destructive = true)
        }},confirmButton={TextButton({contextPlaylist=null}){Text("Закрыть")}})
    }}
    if(creatingSmart)SmartPlaylistDialog(onDismiss={creatingSmart=false},onSave={name,rules->model.discovery.createSmart(name,rules);creatingSmart=false;onFilter("smart")})
    editingSmart?.let {id->smartPlaylists.firstOrNull {it.id==id}?.let {playlist->SmartPlaylistDialog(playlist,onDismiss={editingSmart=null},onSave={name,rules->model.discovery.editSmart(id,name,rules);editingSmart=null})}}
    deletingSmart?.let {id->LiquidAlertDialog(onDismissRequest={deletingSmart=null},title={Text("Удалить умный плейлист?")},text={Text("Правила будут удалены. Музыка останется в библиотеке.")},
        confirmButton={TextButton({model.discovery.deleteSmart(id);deletingSmart=null}){Text("Удалить")}},dismissButton={TextButton({deletingSmart=null}){Text("Отмена")}})}
    editing?.let {id->LiquidAlertDialog(onDismissRequest={editing=null},title={Text("Название плейлиста")},text={OutlinedTextField(nameDraft,{nameDraft=it.take(120)},singleLine=true,label={Text("Название")})},
        confirmButton={TextButton({model.renamePlaylist(id,nameDraft);editing=null},enabled=nameDraft.isNotBlank()){Text("Сохранить")}},dismissButton={TextButton({editing=null}){Text("Отмена")}})}
    deleting?.let {id->LiquidAlertDialog(onDismissRequest={deleting=null},title={Text("Удалить плейлист?")},text={Text("Треки останутся в вашей библиотеке.")},
        confirmButton={TextButton({model.deletePlaylist(id);deleting=null;if(filter=="playlist")onBack()}){Text("Удалить")}},dismissButton={TextButton({deleting=null}){Text("Отмена")}})}
}

/** Compatibility seam for existing controls; no fixture artwork enters production. */
@Composable
fun LibraryTile(title:String,count:String,icon:ImageVector,modifier:Modifier=Modifier,onClick:()->Unit) {
    Column(modifier.heightIn(min=92.dp).glass(12.dp).clickable(role=Role.Button,onClick=onClick).padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Icon(icon,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(25.dp));Text(title,style=MaterialTheme.typography.labelLarge);Text(count,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LibraryPlaylistRow(item:PlaylistWithCount,onOpen:()->Unit,onRename:()->Unit,onDelete:()->Unit) {
    var more by remember {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().heightIn(min=68.dp).clickable(role=Role.Button,onClick=onOpen),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh,androidx.compose.foundation.shape.RoundedCornerShape(9.dp)),contentAlignment=Alignment.Center){Icon(LiquidIcons.Library,null)}
        Column(Modifier.weight(1f).padding(horizontal=12.dp)){Text(item.playlist.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium);Text(trackCountLabel(item.count),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        Box {IconButton({more=true},Modifier.size(48.dp)){Icon(LiquidIcons.More,"Действия с плейлистом ${item.playlist.name}")};LiquidMenu(more,{more=false}) {
            LiquidMenuHeader(item.playlist.name, trackCountLabel(item.count), icon = LiquidIcons.Library)
            LiquidMenuAction("Переименовать", {more=false;onRename()}, Icons.Outlined.Edit)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить", {more=false;onDelete()}, Icons.Outlined.DeleteOutline, destructive = true)
        }}
    }
}
