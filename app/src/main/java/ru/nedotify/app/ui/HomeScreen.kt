package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.downloads.canScheduleDownload
import ru.nedotify.app.ui.state.*
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle

/** Native Liquid Music content is driven only by the device's real library and sources. */
@Composable
fun HomeScreen(model:HomeViewModel,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    onImport:()->Unit,onSearch:()->Unit,onLibrary:(String)->Unit,onOpenPlaylist:(String)->Unit={library.openPlaylist(it)},
    onOpenPlayer: () -> Unit = {}, artworkBackground: Boolean = false, handleBack: Boolean = true,
    openedMixId: String? = null, onMixChange: (String?) -> Unit = {}, playlistOwner: String = "") =
    WithTrackRowSources(library, downloads, playback) {
    val data by model.homeLibrary.collectAsStateWithLifecycle()
    val covers by library.playlistCovers.collectAsStateWithLifecycle()
    val recommendations by model.discovery.recommendation.collectAsStateWithLifecycle()

    var mixSort by rememberSaveable(openedMixId) {mutableStateOf("recent")}
    var mixSortMenu by remember {mutableStateOf(false)}
    LaunchedEffect(model.discovery) {model.discovery.loadRecommendations()}
    val openedMix=openedMixId?.let {id->recommendations.dailyMixes.firstOrNull {it.id==id}}
    val screenState = rememberSaveableStateHolder()
    val motion = rememberLiquidBackTransition(openedMix, null, handleBack, "home-mix", onBack = { onMixChange(null) })
    motion.LiquidSwap(openedMix, Modifier.fillMaxSize(),
        contentKey = { it?.id }, direction = { _, target -> if (target == null) -1 else 1 },
        motion = { _, _ -> LiquidTransition.Page }) { openedMix ->
    screenState.SaveableStateProvider(openedMix?.id?.let { "mix:$it" } ?: "home") {
    if(openedMix!=null) {
        val downloadsState by downloads.downloadStates.collectAsStateWithLifecycle()
        val now by playback.playback.collectAsStateWithLifecycle()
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
                download=if(downloadable.isEmpty())null else ({downloads.downloadAll(downloadable)}),
                sort={mixSortMenu=true},
                playTrack={playback.play(it,mixTracks)}
            ),
            trackRow={track,index->LibraryTrackRow(track,library,downloads,playback,mixTracks,allowDelete=false,number=index+1)},
            restoreScroll = handleBack && openedMix.id == openedMixId,
            playingTrackId = { playback.snapshotForScroll()?.id },
        )
        if(mixSortMenu && openedMix.id == openedMixId)LiquidAlertDialog(onDismissRequest={mixSortMenu=false},title={LiquidMenuHeader("Сортировка", openedMix.title, icon = AppIcons.Sort)},text={Column {
            listOf("recent" to "Порядок микса","title" to "По названию","artist" to "По исполнителю").forEach {(id,title)->
                LiquidMenuAction(title, {mixSort=id;mixSortMenu=false}, selected = mixSort==id, closeOnClick = true)
            }
        }},confirmButton={WindowAction({mixSortMenu=false}, closeOnClick = true){Text("Закрыть")}})
    } else {
        val branded = LocalUiStyle.current == UiStyle.Branded
        val tracks = data?.tracks.orEmpty()
        val recent = data?.recent.orEmpty()
        val favorites = remember(tracks) { tracks.filter { it.favorite } }
        val playlists = remember(data?.playlists, covers) {
            data?.playlists.orEmpty().map {
                LiquidPlaylistCard(it.playlist.id, it.playlist.name, it.count, covers[it.playlist.id].orEmpty())
            }
        }
        val current = if (branded) null else playback.playback.collectAsStateWithLifecycle().value.takeIf { it.id.isNotBlank() }
        val state = LiquidHomeState(recent.firstOrNull(), recent, playlists, favorites,
            recommendations = recommendations.tracks, recommendationLoading = recommendations.loading,
            recommendationError = recommendations.error, dailyMixes = recommendations.dailyMixes,
            recommendationDescription = recommendations.description, recommendationTitle = recommendations.title, currentTrack = current,
            emptyLibrary = tracks.isEmpty(), artworkBackground = artworkBackground)
        val actions = LiquidHomeActions(playback::play, onOpenPlaylist, onLibrary, onImport, onSearch, playback::startFlow,
            model.discovery::refreshRecommendations, { onMixChange(it.id) },
            openCurrent = onOpenPlayer, resumeCurrent = playback::toggle, startWave = playback::startWave)
        if (branded) {
            BrandedHomeContent(state, actions, libraryLoaded = data != null, playlistOwner = playlistOwner,
                onShuffleFavorites = { playback.playCollection(favorites, shuffled = true) },
                trackRow = { track -> LibraryTrackRow(track, library, downloads, playback, recent, coverSize = 54.dp) })
        } else {
            LiquidHomeContent(state, actions)
        }
    }
    }
    }
}
