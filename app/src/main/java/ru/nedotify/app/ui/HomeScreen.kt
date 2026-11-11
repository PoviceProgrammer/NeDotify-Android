package ru.nedotify.app.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.ui.state.*

/** Native Liquid Music content is driven only by the device's real library and sources. */
@Composable
fun HomeScreen(model:HomeViewModel,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection,
    onImport:()->Unit,onSearch:()->Unit,onLibrary:(String)->Unit,onOpenPlaylist:(String)->Unit={library.openPlaylist(it)}) {
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val recent by model.recent.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val covers by library.playlistCovers.collectAsStateWithLifecycle()
    val downloadsState by downloads.downloads.collectAsStateWithLifecycle()
    val now by playback.playback.collectAsStateWithLifecycle()
    val recommendations by model.discovery.recommendation.collectAsStateWithLifecycle()
    LaunchedEffect(model.discovery) {model.discovery.loadRecommendations()}
    val favorites=remember(tracks){tracks.filter {it.favorite}}
    val hero=tracks.firstOrNull {it.id==now.id}?:recent.firstOrNull()?:favorites.firstOrNull()?:tracks.firstOrNull()
    LiquidHomeContent(
        LiquidHomeState(hero,recent,playlists.map {LiquidPlaylistCard(it.playlist.id,it.playlist.name,it.count,covers[it.playlist.id].orEmpty())},
            favorites,downloadsState.count {it.download.state=="complete"},tracks.count {it.source=="local" || it.localUri.isNotBlank()},recommendations.tracks,recommendations.loading,recommendations.error),
        LiquidHomeActions(playback::play,onOpenPlaylist,onLibrary,onImport,onSearch,playback::startFlow,model.discovery::refreshRecommendations)
    )
}
