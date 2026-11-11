package ru.nedotify.app.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.ui.state.*

@Composable
fun SearchScreen(model:SearchViewModel,library:LibraryViewModel,downloads:DownloadsViewModel,playback:PlaybackConnection) {
    val query by model.query.collectAsStateWithLifecycle()
    val source by model.source.collectAsStateWithLifecycle()
    val category by model.category.collectAsStateWithLifecycle()
    val group by model.selectedGroupKey.collectAsStateWithLifecycle()
    val result by model.search.collectAsStateWithLifecycle()
    val history by model.searchHistory.collectAsStateWithLifecycle()
    val offline by model.offline.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val now by playback.playback.collectAsStateWithLifecycle()
    val keyboard=LocalSoftwareKeyboardController.current
    val listState=rememberLazyListState()
    var previousCategory by rememberSaveable {mutableStateOf(category)}
    var previousGroup by rememberSaveable {mutableStateOf(group)}
    DisposableEffect(model) {model.onActive(true);onDispose {model.onActive(false)}}
    LaunchedEffect(category,group) {
        if(previousCategory!=category || previousGroup!=group) {previousCategory=category;previousGroup=group;listState.scrollToItem(0)}
    }
    fun submit(value:String) {model.setQuery(value);if(value.isNotBlank())model.rememberSearch(value);model.search(value,source);keyboard?.hide()}
    LiquidSearchContent(
        LiquidSearchState(query,source,category,group,result,history,offline,tracks,now.id),
        LiquidSearchActions(model::setQuery,::submit,model::setSource,model::setCategory,model::selectGroup,model::clearSearchHistory,model::removeSearch,
            {track,queue->model.rememberSearch(query);keyboard?.hide();playback.play(track,queue)}),
        listState=listState,
        trackRow={track,queue->LibraryTrackRow(track,library,downloads,playback,queue,onPlay={model.rememberSearch(query);keyboard?.hide();playback.play(track,queue)})}
    )
}
