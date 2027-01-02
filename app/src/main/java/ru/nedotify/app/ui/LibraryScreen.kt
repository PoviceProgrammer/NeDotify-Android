package ru.nedotify.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.controls.*
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

@Composable
fun LibraryScreen(model:LibraryViewModel,downloadsModel:DownloadsViewModel,playback:PlaybackConnection,
    onImport:()->Unit,onCreate:()->Unit,onOpenPlaylist:(String)->Unit={model.openPlaylist(it)},
    onFilter:(String)->Unit={model.setLibraryFilter(it)},onBack:()->Unit={onFilter("playlists")},destination:AppDestination?=null,
    artworkBackground: Boolean = true, playlistHeader: (@Composable () -> Unit)? = null,
    onOpenSmartPlaylist: ((String) -> Unit)? = null, destinationActive: Boolean = true,
    restoreScroll: Boolean = destinationActive) = WithTrackRowSources(model, downloadsModel, playback) {
    val branded = LocalUiStyle.current == UiStyle.Branded
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val covers by model.playlistCovers.collectAsStateWithLifecycle()
    val loaded by model.playlistsLoaded.collectAsStateWithLifecycle()
    val selection by model.playlistSelection.collectAsStateWithLifecycle()
    val modelSelectedId by model.selectedPlaylistId.collectAsStateWithLifecycle()
    val selectedId=if(destination?.page==AppPage.COLLECTION)destination.itemId else modelSelectedId
    val matchedSelection=selection.takeIf {it.id==selectedId}
    val selected=matchedSelection?.tracks
    val playlistAvailability=matchedSelection?.availability.orEmpty()
    val modelFilter by model.libraryFilter.collectAsStateWithLifecycle()
    val filter=when(destination?.page) {
        AppPage.COLLECTION -> "playlist"
        AppPage.DOWNLOADS -> "downloads"
        AppPage.LIBRARY, AppPage.LIBRARY_SECTION -> destination.filter.ifEmpty { "playlists" }
        else -> modelFilter
    }
    val collection = if (branded) LibraryTrackCollection.forFilter(filter) else null
    val downloads=if(filter=="downloads")downloadsModel.downloads.collectAsStateWithLifecycle().value else emptyList()
    val downloadStates by downloadsModel.downloadStates.collectAsStateWithLifecycle()
    val availabilityStates by model.availabilityStates.collectAsStateWithLifecycle()
    val playlistSummaries by model.playlistAvailabilitySummaries.collectAsStateWithLifecycle()
    val offline = LocalOffline.current
    val sort by model.sort.collectAsStateWithLifecycle()
    val now by remember(playback) {
        playback.playback.map { current ->
            NowPlaying(id = current.id, artwork = current.artwork, playing = current.playing, shuffle = current.shuffle)
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(NowPlaying())
    val playingTrackId: () -> String? = { playback.snapshotForScroll()?.id }
    val smartPlaylists by model.discovery.smartPlaylists.collectAsStateWithLifecycle()
    val modelSmartId by model.discovery.selectedSmartId.collectAsStateWithLifecycle()
    val smartState by model.discovery.smartTrackState.collectAsStateWithLifecycle()
    val routeSmartId = destination?.itemId?.takeIf { filter == "smart" && it.isNotBlank() }
    val smartId = routeSmartId ?: modelSmartId.takeIf { onOpenSmartPlaylist == null }
    val openSmart = onOpenSmartPlaylist ?: model.discovery::openSmart
    LaunchedEffect(routeSmartId, destinationActive) {
        if (destinationActive) routeSmartId?.let(model.discovery::openSmart)
    }
    var grid by rememberSaveable {mutableStateOf(true)}
    var catalogQuery by rememberSaveable(filter) { mutableStateOf("") }
    var creatingSmart by rememberSaveable {mutableStateOf(false)}
    var editingSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var deletingSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var smartSort by rememberSaveable(smartId) {mutableStateOf("recent")}
    var contextSmart by rememberSaveable {mutableStateOf<String?>(null)}
    var editing by rememberSaveable {mutableStateOf<String?>(null)}
    var deleting by rememberSaveable {mutableStateOf<String?>(null)}
    var contextPlaylist by rememberSaveable {mutableStateOf<String?>(null)}
    var hideUnavailable by rememberSaveable(selectedId) { mutableStateOf(false) }
    var addTracksTo by rememberSaveable {mutableStateOf<String?>(null)}
    var nameDraft by rememberSaveable {mutableStateOf("")}
    var sortMenu by remember {mutableStateOf(false)}
    val ready=remember(downloads){downloads.filter {it.download.state=="complete"}.map {it.track}}
    val selectedPlaylist=playlists.firstOrNull {it.playlist.id==selectedId}
    val effectiveSort=if(filter=="smart")smartSort else sort
    val collectionDefaultSort = if (filter == "downloads") "Недавние загрузки" else "Недавно добавленные"
    val playlistSortLabel = when (effectiveSort) {
        "title" -> "По названию"
        "artist" -> "По исполнителю"
        else -> if (collection != null) collectionDefaultSort else "По порядку"
    }
    val visible=remember(tracks,selected,filter,effectiveSort) {
        val rows=when(filter){"favorites"->tracks.filter {it.favorite};"local"->tracks.filter {it.source=="local" || it.localUri.isNotBlank()};"playlist"->selected.orEmpty();else->tracks}
        when(effectiveSort){"title"->rows.sortedBy {it.title.lowercase()};"artist"->rows.sortedWith(compareBy({it.artist.lowercase()},{it.title.lowercase()}));else->rows}
    }
    val missing=filter=="playlist" && selectedId.isNotBlank() && loaded && selectedPlaylist==null
    val content: @Composable (String?) -> Unit = { displayedSmartId ->
    when {
        missing->Column(Modifier.fillMaxSize().padding(top = chromeTopPadding()).padding(18.dp)) {EmptyState("Плейлист недоступен","Он мог быть удалён. Вернитесь к другим плейлистам.","Все плейлисты",onBack)}
        filter=="playlist"->{
            val selectedTrackIds = remember(selected) { selected?.map(Track::id) }
            var probeJob by remember(selectedId) { mutableStateOf<Job?>(null) }
            LaunchedEffect(selectedId, selectedTrackIds, offline) {
                val rows = selected
                if (selectedId.isNotBlank() && !rows.isNullOrEmpty()) {
                    probeJob = model.probePlaylistAvailability(selectedId, rows)
                }
            }
            DisposableEffect(selectedId) {
                onDispose {
                    if (selectedId.isNotBlank()) model.cancelAvailabilityScope("playlist:$selectedId", probeJob)
                }
            }
            fun playlistOverrideFor(trackId: String): TrackAvailability? =
                playlistAvailability[trackId]?.takeIf { availabilityStates[trackId] == null }
            fun effectiveFor(track: Track): TrackAvailability? = resolveEffectiveTrackAvailability(
                track, offline, downloadStates[track.id], availabilityStates[track.id], playlistOverrideFor(track.id),
            ).first
            val summary = remember(visible, offline, downloadStates, availabilityStates, playlistAvailability) {
                summarizeAvailability(
                    visible,
                    { effectiveFor(it) ?: TrackAvailability.UNKNOWN },
                    { track ->
                        downloadStates[track.id] == "complete" ||
                            (track.localUri.isNotBlank() && effectiveFor(track) != TrackAvailability.UNAVAILABLE)
                    },
                )
            }
            val playableVisible = remember(visible, offline, downloadStates, availabilityStates, playlistAvailability) {
                visible.filter { effectiveFor(it)?.isPlayable != false }
            }
            val displayed = remember(visible, playableVisible, hideUnavailable) {
                if (hideUnavailable) playableVisible else visible
            }
            val downloadable=remember(playableVisible,downloadStates){playableVisible.filter {track->canScheduleDownload(track, downloadStates[track.id])}}
            val downloadAction:(()->Unit)?=if(downloadable.isEmpty())null else ({downloadsModel.downloadAll(downloadable)})
            val queue = playableVisible.ifEmpty { visible }
            LiquidPlaylistContent(
                LiquidPlaylistState(selectedPlaylist?.playlist?.name?:"Плейлист",displayed,
                    if (branded) "" else covers[selectedId].orEmpty().ifBlank { visible.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() },
                    now.id, loading=selected==null,shuffled=now.shuffle, artworkTracks=selected.orEmpty(),
                    currentArtwork=now.artwork, artworkBackground=artworkBackground, sortLabel=playlistSortLabel,
                    availabilitySummary = summary.label(offline), playEnabled = playableVisible.isNotEmpty()),
                LiquidPlaylistActions(onBack,{contextPlaylist=selectedId},
                    {playback.playCollection(playableVisible)},
                    {if(playableVisible.isNotEmpty()){if(!now.shuffle)playback.shuffle();playback.play(playableVisible.random(),playableVisible)}},
                    downloadAction,{sortMenu=true},{playback.play(it,queue)},
                    edit=selectedPlaylist?.let { item -> { nameDraft=item.playlist.name;editing=selectedId } },
                    addTracks=selectedPlaylist?.takeIf { selected != null }?.let { { addTracksTo=selectedId } }),
                trackRow={track,index->LibraryTrackRow(track,model,downloadsModel,playback,queue,
                    onRemoveFromPlaylist=if(selectedId.isNotBlank())({model.removeFromPlaylist(selectedId,track)}) else null,
                    allowDelete=true,number=index+1, playlistLayout=branded,
                    availabilityOverride = playlistOverrideFor(track.id),
                    playlistId = selectedId.takeIf { it.isNotBlank() })},
                restoreScroll = restoreScroll, playingTrackId = playingTrackId,
            )
        }
        filter=="smart" && displayedSmartId!=null-> key(displayedSmartId) {
            val smartId = displayedSmartId
            val smart=smartPlaylists.firstOrNull {it.id==smartId}
            val current = smartState.takeIf { it.playlistId == smartId }
            var lastShown by remember { mutableStateOf(current) }
            SideEffect { current?.let { lastShown = it } }
            val shown = current ?: lastShown
            val smartTracks = shown?.tracks.orEmpty()
            val smartTrackIds = remember(smartTracks) { smartTracks.map(Track::id) }
            var smartProbeJob by remember(smartId) { mutableStateOf<Job?>(null) }
            LaunchedEffect(smartId, smartTrackIds, offline) {
                if (smartTracks.isNotEmpty()) smartProbeJob = model.probeTrackList("smart:$smartId", smartTracks)
            }
            DisposableEffect(smartId) {
                onDispose { model.cancelAvailabilityScope("smart:$smartId", smartProbeJob) }
            }
            val visible = remember(smartTracks, effectiveSort) {
                when(effectiveSort) {
                    "title" -> smartTracks.sortedBy { it.title.lowercase() }
                    "artist" -> smartTracks.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
                    else -> smartTracks
                }
            }
            val summary = remember(visible, offline, downloadStates, availabilityStates) {
                val effectiveFor: (Track) -> TrackAvailability = { track ->
                    resolveEffectiveTrackAvailability(track, offline, downloadStates[track.id], availabilityStates[track.id]).first
                        ?: TrackAvailability.UNKNOWN
                }
                summarizeAvailability(
                    visible,
                    effectiveFor,
                    { track ->
                        downloadStates[track.id] == "complete" ||
                            (track.localUri.isNotBlank() && effectiveFor(track) != TrackAvailability.UNAVAILABLE)
                    },
                )
            }
            val playableVisible = remember(visible, offline, downloadStates, availabilityStates) {
                visible.filter { resolveEffectiveTrackAvailability(it, offline, downloadStates[it.id], availabilityStates[it.id]).first?.isPlayable != false }
            }
            val queue = playableVisible.ifEmpty { visible }
            val downloadable=remember(playableVisible,downloadStates){playableVisible.filter {canScheduleDownload(it, downloadStates[it.id])}}
            LiquidPlaylistContent(
                LiquidPlaylistState(smart?.name?:"Умный плейлист",visible,
                    if (branded) "" else visible.firstOrNull {it.coverUrl.isNotBlank()}?.coverUrl.orEmpty(),now.id,
                    smart=true,loading=shown?.loading != false,shuffled=now.shuffle,
                    artworkTracks=smartTracks, currentArtwork=now.artwork, artworkBackground=artworkBackground, sortLabel=playlistSortLabel,
                    availabilitySummary = summary.label(offline), playEnabled = playableVisible.isNotEmpty()),
                LiquidPlaylistActions({if (routeSmartId != null) onBack() else model.discovery.closeSmart()},{contextSmart=smartId},
                    {playback.playCollection(playableVisible)},
                    {if(playableVisible.isNotEmpty()){if(!now.shuffle)playback.shuffle();playback.play(playableVisible.random(),playableVisible)}},
                    if(downloadable.isEmpty())null else ({downloadsModel.downloadAll(downloadable)}),{sortMenu=true},{playback.play(it,queue)},
                    edit=smart?.let { { editingSmart=smartId } }),
                trackRow={track,index->LibraryTrackRow(track,model,downloadsModel,playback,queue,allowDelete=true,number=index+1,playlistLayout=branded)},
                restoreScroll = restoreScroll && smartId == (routeSmartId ?: modelSmartId), playingTrackId = playingTrackId)
        }
        collection != null -> key(collection) {
            val isDownloads = collection == LibraryTrackCollection.DOWNLOADS
            val orderedDownloads = remember(downloads, effectiveSort) {
                when (effectiveSort) {
                    "title" -> downloads.sortedBy { it.track.title.lowercase() }
                    "artist" -> downloads.sortedWith(compareBy({ it.track.artist.lowercase() }, { it.track.title.lowercase() }))
                    else -> downloads
                }
            }
            val downloadsByTrack = remember(orderedDownloads) { orderedDownloads.associateBy { it.track.id } }
            val list = if (isDownloads) remember(orderedDownloads) { orderedDownloads.map { it.track } } else visible
            if (!isDownloads) {
                LaunchedEffect(filter, list, offline) {
                    model.verifyLocalLibraryFiles(list)
                }
            }
            val summary = if (!isDownloads) remember(list, offline, downloadStates, availabilityStates) {
                val effectiveFor: (Track) -> TrackAvailability = { track ->
                    resolveEffectiveTrackAvailability(track, offline, downloadStates[track.id], availabilityStates[track.id]).first
                        ?: TrackAvailability.UNKNOWN
                }
                summarizeAvailability(
                    list,
                    effectiveFor,
                    { track ->
                        downloadStates[track.id] == "complete" ||
                            (track.localUri.isNotBlank() && effectiveFor(track) != TrackAvailability.UNAVAILABLE)
                    },
                )
            } else null
            val playableList = if (!isDownloads) remember(list, offline, downloadStates, availabilityStates) {
                list.filter { resolveEffectiveTrackAvailability(it, offline, downloadStates[it.id], availabilityStates[it.id]).first?.isPlayable != false }
            } else list
            val queue = if (isDownloads) remember(orderedDownloads) {
                orderedDownloads.filter { it.download.state == "complete" }.map { it.track }
            } else playableList
            val downloadable = remember(collection, playableList, downloadStates) {
                if (collection.offersDownloads) playableList.filter { canScheduleDownload(it, downloadStates[it.id]) } else emptyList()
            }
            val storage = if (isDownloads && queue.isNotEmpty()) remember(downloads, queue.size) {
                val bytes = downloads.filter { it.download.state == "complete" }.sumOf { it.download.bytes.coerceAtLeast(0) }
                "Скачано ${queue.size} · ${downloadSize(bytes)}"
            } else null
            BrandedPlaylistPage(
                state = LiquidPlaylistState(librarySectionTitle(filter), list, "", now.id,
                    shuffled = now.shuffle, artworkTracks = if (isDownloads) queue else list,
                    currentArtwork = now.artwork, artworkBackground = artworkBackground, sortLabel = playlistSortLabel),
                actions = LiquidPlaylistActions(
                    back = onBack, more = {},
                    play = { playback.playCollection(queue) },
                    shuffle = {
                        if (queue.isNotEmpty()) {
                            if (!now.shuffle) playback.shuffle()
                            playback.play(queue.random(), queue)
                        }
                    },
                    download = if (downloadable.isEmpty()) null else ({ downloadsModel.downloadAll(downloadable) }),
                    sort = { sortMenu = true }, playTrack = { playback.play(it, queue) },
                    addTracks = onImport.takeIf { collection.canImport },
                ),
                modifier = Modifier,
                cover = { url, modifier -> Cover(url, modifier, placeholder = collection.icon) },
                trackRow = { track, index ->
                    if (isDownloads) {
                        val row = downloadsByTrack.getValue(track.id)
                        val effectiveAvailability = resolveEffectiveTrackAvailability(
                            track = track,
                            offline = offline,
                            downloadState = row.download.state,
                            stored = availabilityStates[track.id],
                        ).first
                        DownloadCard(row, downloadsModel, playback, queue, number = index + 1,
                            active = row.download.state == "complete" && track.id == now.id, playing = now.playing,
                            onFavorite = { model.favorite(track) },
                            availability = effectiveAvailability)
                    } else LibraryTrackRow(track, model, downloadsModel, playback, queue,
                        allowDelete = true, number = index + 1, playlistLayout = true)
                },
                collection = collection, playEnabled = queue.isNotEmpty(),
                additionalInfo = storage ?: summary?.label(offline),
                restoreScroll = restoreScroll, playingTrackId = playingTrackId,
            )
        }
        filter=="playlists"->{
            val ordered = remember(playlists, covers, playlistSummaries, sort) {
                val cards = playlists.map {
                    val summary = playlistSummaries[it.playlist.id]
                    LiquidPlaylistCard(it.playlist.id, it.playlist.name, it.count, covers[it.playlist.id].orEmpty(),
                        unavailableCount = summary?.unavailableCount ?: 0,
                        offlineCount = summary?.offlineCount ?: 0)
                }
                if (sort == "title") cards.sortedBy { it.title.lowercase() } else cards
            }
            if (branded) {
                val search = catalogQuery.trim()
                val filtered = remember(ordered, search) { ordered.filter { it.title.contains(search, ignoreCase = true) } }
                Column(Modifier.fillMaxSize()) {
                    LibraryCatalogBack(onBack)
                    LiquidLibraryContent(
                        LiquidLibraryState(filtered, if(sort=="title") "По названию" else "Недавно созданные", grid),
                        LiquidLibraryActions(onOpenPlaylist, onCreate, { sortMenu = true }, { grid = !grid }, { contextPlaylist = it }),
                        header = {
                            LibraryCatalogHeading("Плейлисты", catalogQuery, { catalogQuery = it }, "Создать плейлист", onCreate)
                            playlistHeader?.invoke()
                        },
                        onClearSearch = if (search.isEmpty()) null else ({ catalogQuery = "" }),
                        showCreateFooter = false,
                    )
                }
            } else {
                LiquidLibraryContent(LiquidLibraryState(ordered,if(sort=="title")"По названию" else "Недавно созданные",grid),
                    LiquidLibraryActions(onOpenPlaylist,onCreate,{sortMenu=true},{grid=!grid},{contextPlaylist=it}), header = playlistHeader)
            }
        }
        filter == "smart" && branded -> {
            val search = catalogQuery.trim()
            val filtered = remember(smartPlaylists, search) {
                smartPlaylists.filter { it.name.contains(search, ignoreCase = true) }
            }
            Column(Modifier.fillMaxSize()) {
                LibraryCatalogBack(onBack)
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp,
                    bottom = 24.dp + chromeBottomPadding())) {
                    item(key = "smart-heading") {
                        LibraryCatalogHeading("Умные плейлисты", catalogQuery, { catalogQuery = it }, "Создать умный плейлист") {
                            creatingSmart = true
                        }
                    }
                    if (filtered.isEmpty()) item(key = "smart-empty") {
                        if (search.isNotEmpty()) LibraryCatalogNoResults { catalogQuery = "" }
                        else EmptyState("Музыка по вашим правилам", "Выберите любимые, скачанные или давно не прослушанные записи.",
                            "Создать по правилам") { creatingSmart = true }
                    }
                    items(filtered, key = { it.id }) { playlist ->
                        LiquidListItem {
                            SmartPlaylistRow(playlist, onOpen = { openSmart(playlist.id) },
                                onEdit = { editingSmart = playlist.id }, onDelete = { deletingSmart = playlist.id }, compact = true)
                        }
                    }
                }
            }
        }
        else -> {
            val list = key(filter) { rememberLazyListState() }
            val bottom = chromeBottomPadding()
            val scroll = Modifier.restorePlayingRow(list, restoreScroll && filter != "smart", 60.dp, bottom) {
                playingTrackId()?.let { id ->
                    val index = if (filter == "downloads") downloads.indexOfFirst { it.track.id == id }
                        else visible.indexOfFirst { it.id == id }
                    if (index >= 0) index + 1 else -1
                }
            }
            val playableClassic = if (filter != "downloads") remember(visible, offline, downloadStates, availabilityStates) {
                visible.filter {
                    resolveEffectiveTrackAvailability(it, offline, downloadStates[it.id], availabilityStates[it.id]).first?.isPlayable != false
                }
            } else emptyList()
            val classicQueue = playableClassic.ifEmpty { visible }
            LazyColumn(Modifier.fillMaxSize().then(scroll), state = list,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 24.dp + bottom),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if(filter=="downloads") {
                item(key="download-heading") {
                    BrowseHeading("Загрузки",if(ready.isEmpty())null else "Слушать всё"){playback.playCollection(ready)}
                    Text("Скачано ${ready.size} треков · ${downloadSize(downloads.filter {it.download.state=="complete"}.sumOf {it.download.bytes.coerceAtLeast(0)})}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(downloads.isEmpty())item(key="downloads-empty") {EmptyState("Пока нет загрузок","Скачайте запись через меню трека. Завершённая музыка останется рядом без интернета.")}
                items(downloads,key={"download:${it.download.trackId}"}) { row ->
                    val effectiveAvailability = resolveEffectiveTrackAvailability(
                        track = row.track,
                        offline = offline,
                        downloadState = row.download.state,
                        stored = availabilityStates[row.track.id],
                    ).first
                    LiquidListItem { DownloadCard(row,downloadsModel,playback,ready,onFavorite = { model.favorite(row.track) },
                        availability = effectiveAvailability) }
                }
            } else {
                if(filter=="smart") {
                    item(key="smart-heading") {BrowseHeading("По вашим правилам","Создать"){creatingSmart=true}}
                    if(smartPlaylists.isEmpty())item(key="smart-empty") {EmptyState("Музыка по вашим правилам","Выберите любимые, скачанные или давно не прослушанные записи.","Создать по правилам"){creatingSmart=true}}
                    items(smartPlaylists,key={"smart:${it.id}"}) { playlist ->
                        LiquidListItem { SmartPlaylistRow(playlist,onOpen={openSmart(playlist.id)},
                            onEdit={editingSmart=playlist.id},onDelete={deletingSmart=playlist.id}) }
                    }
                }
                if(filter!="smart" || displayedSmartId!=null) {
                    item(key="tracks-heading") {
                        Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
                            PlaylistHeading("Библиотека", librarySectionTitle(filter),
                                playlistSummary(visible), Modifier.weight(1f))
                            BrandedIconButton({sortMenu=true},Modifier.size(48.dp),contentDescription="Сортировка треков"){AnimatedIcon(AppIcons.Sort,null)}
                            if(visible.isNotEmpty())BrandedIconButton({playback.playCollection(playableClassic)},Modifier.size(48.dp),enabled=playableClassic.isNotEmpty(),contentDescription="Воспроизвести список"){AnimatedIcon(AppIcons.Play,null)}
                        }
                    }
                    if(visible.isEmpty())item(key="tracks-empty") {EmptyState(when(filter){"favorites"->"Здесь будут любимые треки";"smart"->"Нет подходящих треков";else->"Пока нет музыки"},
                        when(filter){"favorites"->"Нажмите сердечко в плеере или выберите «В избранное» в меню трека.";"smart"->"Измените правила или добавьте подходящую музыку.";else->"Добавьте файлы с устройства или найдите музыку в поиске."},
                        if(filter in setOf("favorites","smart"))null else "Добавить файлы",onImport)}
                    items(visible,key={"track:${it.id}"}) {track->LiquidListItem {LibraryTrackRow(track,model,downloadsModel,playback,classicQueue,allowDelete=true)}}
                    if(filter in setOf("local","all"))item(key="import") {BrandedOutlinedButton(onImport,Modifier.fillMaxWidth().heightIn(min=48.dp)){AnimatedIcon(AppIcons.Plus,null);Spacer(Modifier.width(8.dp));Text("Добавить аудиофайлы")}}
                }
            }
        }
            }
        }
    }
    if (filter == "smart" && onOpenSmartPlaylist == null) {
        val smartScreens = rememberSaveableStateHolder()
        LiquidSwap(routeSmartId ?: smartId, Modifier.fillMaxSize(), label = "smart-playlist",
            direction = { _, target -> if (target == null) -1 else 1 },
            motion = { _, _ -> LiquidTransition.Page }) { id ->
            if (id == null) smartScreens.SaveableStateProvider("smart-catalog") { content(null) }
            else content(id)
        }
    } else content(routeSmartId)
    if(sortMenu)LiquidAlertDialog(onDismissRequest={sortMenu=false},title={LiquidMenuHeader("Сортировка", icon = AppIcons.Sort)},text={Column {
        val choices=if(filter=="playlists")listOf("recent" to "Недавно созданные","title" to "По названию")
            else listOf("recent" to if(filter in setOf("playlist","smart"))"Порядок плейлиста" else collectionDefaultSort,"title" to "По названию","artist" to "По исполнителю")
        choices.forEach {(id,title)->LiquidMenuAction(title, {
            if(filter=="smart" && smartId!=null)smartSort=id else model.setSort(id)
            sortMenu=false
        }, selected = effectiveSort==id, closeOnClick = true)}
    }},confirmButton={WindowAction({sortMenu=false}, closeOnClick = true){Text("Закрыть")}})
    contextSmart?.let {id->smartPlaylists.firstOrNull {it.id==id}?.let {item->
        LiquidAlertDialog(onDismissRequest={contextSmart=null},title={LiquidMenuHeader(item.name, "Умный плейлист", icon = AppIcons.Sparkles)},text={Column {
            LiquidMenuAction("Обновить подборку", {model.discovery.refreshSmart();contextSmart=null}, AppIcons.Refresh, closeOnClick = true)
            LiquidMenuAction("Изменить правила", {editingSmart=id;contextSmart=null}, AppIcons.Edit, closeOnClick = true)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить умный плейлист", {deletingSmart=id;contextSmart=null}, AppIcons.Delete, destructive = true, closeOnClick = true)
        }},confirmButton={WindowAction({contextSmart=null}, closeOnClick = true){Text("Закрыть")}})
    }}
    contextPlaylist?.let {id->playlists.firstOrNull {it.playlist.id==id}?.let {item->
        LiquidAlertDialog(onDismissRequest={contextPlaylist=null},title={LiquidMenuHeader(item.playlist.name, trackCountLabel(item.count),
            artwork = covers[id]?.takeIf { it.isNotBlank() }, icon = AppIcons.Library)},text={Column {
            if (filter == "playlist" && selectedId == id && selected != null) {
                LiquidMenuAction("Проверить доступность треков", {
                    model.probePlaylistAvailability(id, selected, force = true)
                    contextPlaylist = null
                }, AppIcons.Refresh, closeOnClick = true)
                LiquidMenuAction(if (hideUnavailable) "Показать недоступные" else "Скрыть недоступные", {
                    hideUnavailable = !hideUnavailable
                    contextPlaylist = null
                }, if (hideUnavailable) AppIcons.Check else AppIcons.Remove, closeOnClick = true)
                LiquidMenuDivider()
            }
            LiquidMenuAction("Переименовать", {nameDraft=item.playlist.name;editing=id;contextPlaylist=null}, AppIcons.Edit, closeOnClick = true)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить плейлист", {deleting=id;contextPlaylist=null}, AppIcons.Delete, destructive = true, closeOnClick = true)
        }},confirmButton={WindowAction({contextPlaylist=null}, closeOnClick = true){Text("Закрыть")}})
    }}
    if(creatingSmart)SmartPlaylistDialog(onDismiss={creatingSmart=false},onSave={name,rules->model.discovery.createSmart(name,rules);creatingSmart=false;onFilter("smart")})
    editingSmart?.let {id->smartPlaylists.firstOrNull {it.id==id}?.let {playlist->SmartPlaylistDialog(playlist,onDismiss={editingSmart=null},onSave={name,rules->model.discovery.editSmart(id,name,rules);editingSmart=null})}}
    deletingSmart?.let {id->LiquidAlertDialog(onDismissRequest={deletingSmart=null},title={Text("Удалить умный плейлист?")},text={Text("Правила будут удалены. Музыка останется в библиотеке.")},
        confirmButton={WindowAction({model.discovery.deleteSmart(id);deletingSmart=null}, destructive = true, closeOnClick = true){Text("Удалить")}},dismissButton={WindowAction({deletingSmart=null}){Text("Отмена")}})}
    editing?.let {id->LiquidAlertDialog(onDismissRequest={editing=null},title={Text("Название плейлиста")},text={BrandedField(nameDraft,{nameDraft=it.take(120)},singleLine=true,label={Text("Название")})},
        confirmButton={WindowAction({model.renamePlaylist(id,nameDraft);editing=null},enabled=nameDraft.isNotBlank(), closeOnClick = true){Text("Сохранить")}},dismissButton={WindowAction({editing=null}){Text("Отмена")}})}
    deleting?.let {id->LiquidAlertDialog(onDismissRequest={deleting=null},title={Text("Удалить плейлист?")},text={Text("Треки останутся в вашей библиотеке.")},
        confirmButton={WindowAction({model.deletePlaylist(id);deleting=null;if(filter=="playlist")onBack()}, destructive = true, closeOnClick = true){Text("Удалить")}},dismissButton={WindowAction({deleting=null}){Text("Отмена")}})}
    if (addTracksTo == selectedId && selected != null && selectedPlaylist != null) {
        val existing = remember(selected) { selected.mapTo(hashSetOf()) { it.id } }
        val candidates = remember(tracks, existing) { tracks.filterNot { it.id in existing } }
        AddPlaylistTrackDialog(candidates, onDismiss = { addTracksTo = null }) { track ->
            model.addToPlaylist(selectedId, track)
            addTracksTo = null
        }
    }
}

@Composable
private fun LibraryCatalogBack(onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BrandedIconButton(onBack, Modifier.size(48.dp), contentDescription = "Назад") {
            AnimatedIcon(LiquidIcons.Back, null)
        }
    }
}

@Composable
private fun LibraryCatalogHeading(
    title: String, query: String, onQueryChange: (String) -> Unit, createLabel: String, onCreate: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Библиотека", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        CollectionHeading(title)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PlaylistFilterField(query, onQueryChange, "Найти плейлист", Modifier.weight(1f))
            PlaylistActionButton(LiquidIcons.Plus, createLabel, onCreate)
        }
    }
}

@Composable
internal fun LibraryCatalogNoResults(onClear: () -> Unit) {
    EmptyState("Плейлисты не найдены", "Проверьте название.", "Очистить поиск", onClear)
}

@Composable
private fun AddPlaylistTrackDialog(tracks: List<Track>, onDismiss: () -> Unit, onAdd: (Track) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val normalized = query.trim()
    val candidates = remember(tracks, normalized) { tracks.filter { playlistTrackMatches(it, normalized) } }
    LiquidAlertDialog(onDismissRequest = onDismiss, title = { Text("Добавить треки") }, text = {
        if (tracks.isNotEmpty()) PlaylistFilterField(query, { query = it }, "Найти в библиотеке")
        val exit = LocalWindowExit.current
        val sizeMotion = if (LocalReduceMotion.current) Modifier else Modifier.animateContentSize(tween(245, easing = LiquidEase))
        LazyColumn(sizeMotion.fillMaxWidth().heightIn(max = 272.dp)) {
            if (candidates.isEmpty()) item(key = "empty-candidates") {
                LiquidListItem {
                    Text(if (tracks.isEmpty()) "В библиотеке нет треков, которых ещё нет в плейлисте." else "Треки не найдены")
                }
            }
            items(candidates, key = { "candidate:${it.id}" }) { track ->
                Row(liquidItemMotion().fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button,
                    onClickLabel = "Добавить трек") {
                        if (exit != null) exit { onAdd(track) } else onAdd(track)
                    }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Cover(track.coverUrl, Modifier.size(36.dp))
                    Column(Modifier.weight(1f)) {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                        Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    AnimatedIcon(LiquidIcons.Plus, null, Modifier.size(18.dp))
                }
            }
        }
    }, confirmButton = { WindowAction(onDismiss, closeOnClick = true) { Text("Закрыть") } })
}

/** Compatibility seam for existing controls; no fixture artwork enters production. */
@Composable
fun LibraryTile(title:String,count:String,icon:ImageVector,modifier:Modifier=Modifier,onClick:()->Unit) {
    Column(modifier.heightIn(min=92.dp).glass(12.dp).clickable(role=Role.Button,onClick=onClick).padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        AnimatedIcon(icon,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(25.dp));Text(title,style=MaterialTheme.typography.labelLarge);Text(count,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun LibraryPlaylistRow(item:PlaylistWithCount,onOpen:()->Unit,onRename:()->Unit,onDelete:()->Unit) {
    var more by remember {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().heightIn(min=68.dp).clickable(role=Role.Button,onClick=onOpen),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh,androidx.compose.foundation.shape.RoundedCornerShape(9.dp)),contentAlignment=Alignment.Center){AnimatedIcon(AppIcons.Library,null)}
        Column(Modifier.weight(1f).padding(horizontal=12.dp)){Text(item.playlist.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium);Text(trackCountLabel(item.count),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        Box {BrandedIconButton({more=true},Modifier.size(48.dp),contentDescription="Действия с плейлистом ${item.playlist.name}"){AnimatedIcon(AppIcons.More,null)};LiquidMenu(more,{more=false}) {
            LiquidMenuHeader(item.playlist.name, trackCountLabel(item.count), icon = AppIcons.Library)
            LiquidMenuAction("Переименовать", {more=false;onRename()}, AppIcons.Edit)
            LiquidMenuDivider()
            LiquidMenuAction("Удалить", {more=false;onDelete()}, AppIcons.Delete, destructive = true)
        }}
    }
}
