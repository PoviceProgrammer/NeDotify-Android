package ru.nedotify.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.*

/** Native Liquid Music content is driven only by the device's real library and sources. */
@Composable
fun HomeScreen(model:HomeViewModel,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    onImport:()->Unit,onSearch:()->Unit,onLibrary:(String)->Unit,onOpenPlaylist:(String)->Unit={library.openPlaylist(it)},
    onOpenPlayer: () -> Unit = {}, artworkBackground: Boolean = false, handleBack: Boolean = true,
    openedMixId: String? = null, onMixChange: (String?) -> Unit = {}) {
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val recent by model.recent.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val covers by library.playlistCovers.collectAsStateWithLifecycle()
    val downloadsState by downloads.downloadStates.collectAsStateWithLifecycle()
    val now by playback.playback.collectAsStateWithLifecycle()
    val recommendations by model.discovery.recommendation.collectAsStateWithLifecycle()

    var mixSort by rememberSaveable(openedMixId) {mutableStateOf("recent")}
    var mixSortMenu by remember {mutableStateOf(false)}
    LaunchedEffect(model.discovery) {model.discovery.loadRecommendations()}
    val openedMix=openedMixId?.let {id->recommendations.dailyMixes.firstOrNull {it.id==id}}
    if(openedMix!=null) {
        HomeMixBackHandler(handleBack) {onMixChange(null)}
        val mixTracks=remember(openedMix.tracks,mixSort) {
            when(mixSort) {
                "title"->openedMix.tracks.sortedBy {it.title.lowercase()}
                "artist"->openedMix.tracks.sortedWith(compareBy({it.artist.lowercase()},{it.title.lowercase()}))
                else->openedMix.tracks
            }
        }
        val downloadable=remember(mixTracks,downloadsState) {mixTracks.filter {track->canScheduleDownload(track, downloadsState[track.id])}}
        LiquidPlaylistContent(
            LiquidPlaylistState(openedMix.title,mixTracks,openedMix.coverUrls.firstOrNull().orEmpty(),now.id,smart=false,loading=false,shuffled=now.shuffle),
            LiquidPlaylistActions(
                back={onMixChange(null)},
                more={mixSortMenu=true},
                play={mixTracks.firstOrNull()?.let {playback.play(it,mixTracks)}},
                shuffle={if(mixTracks.isNotEmpty()){if(!now.shuffle)playback.shuffle();playback.play(mixTracks.random(),mixTracks)}},
                download=if(downloadable.isEmpty())null else ({downloadable.forEach {downloads.download(it)}}),
                sort={mixSortMenu=true},
                playTrack={playback.play(it,mixTracks)}
            ),
            trackRow={track,index->LibraryTrackRow(track,library,downloads,playback,mixTracks,allowDelete=false,number=index+1)}
        )
        if(mixSortMenu)LiquidAlertDialog(onDismissRequest={mixSortMenu=false},title={LiquidMenuHeader("Сортировка", openedMix.title, icon = AppIcons.Sort)},text={Column {
            listOf("recent" to "Порядок микса","title" to "По названию","artist" to "По исполнителю").forEach {(id,title)->
                LiquidMenuAction(title, {mixSort=id;mixSortMenu=false}, selected = mixSort==id)
            }
        }},confirmButton={WindowAction({mixSortMenu=false}){Text("Закрыть")}})
        return
    }
    val favorites=remember(tracks){tracks.filter {it.favorite}}
    val currentTrack = now.takeIf { it.id.isNotBlank() }
    LiquidHomeContent(
        LiquidHomeState(recent.firstOrNull(),recent,playlists.map {LiquidPlaylistCard(it.playlist.id,it.playlist.name,it.count,covers[it.playlist.id].orEmpty())},
            favorites,downloadsState.count {it.value=="complete"},tracks.count {it.source=="local" || it.localUri.isNotBlank()},
            recommendations.tracks,recommendations.loading,recommendations.error,recommendations.dailyMixes,recommendations.description,
            currentTrack = currentTrack, emptyLibrary = tracks.isEmpty(), artworkBackground = artworkBackground),
        LiquidHomeActions(playback::play,onOpenPlaylist,onLibrary,onImport,onSearch,playback::startFlow,
            model.discovery::refreshRecommendations,{onMixChange(it.id)},
            openCurrent = onOpenPlayer, resumeCurrent = playback::toggle)
    )
}

@Composable
internal fun HomeMixBackHandler(visible: Boolean, onClose: () -> Unit) {
    BackHandler(enabled = visible, onBack = onClose)
}
