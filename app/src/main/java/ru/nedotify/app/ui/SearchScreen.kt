package ru.nedotify.app.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.CatalogHit
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.state.*

@Composable
fun SearchScreen(
    model: SearchViewModel,
    library: LibraryViewModel,
    downloads: DownloadsViewModel,
    playback: PlaybackConnection,
    section: SearchSection?,
    onShowMore: (SearchSection) -> Unit,
    onOpenPlayer: () -> Unit,
    onOpen: (CatalogHit) -> Unit,
) {
    val query by model.query.collectAsStateWithLifecycle()
    val result by model.search.collectAsStateWithLifecycle()
    val history by model.searchHistory.collectAsStateWithLifecycle()
    val offline by model.offline.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val downloadStates by downloads.downloadStates.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val listState = rememberLazyListState()
    val discoveries = remember(tracks, offline, downloadStates) {
        tracks.asSequence().filter { track ->
            track.localUri.isNotBlank() || downloadStates[track.id] == "complete" || !offline && track.source != "local"
        }.sortedByDescending { it.favorite }.distinctBy { it.id }.take(4).toList()
    }
    var previousQuery by rememberSaveable { mutableStateOf(query.trim()) }
    LaunchedEffect(query) {
        val current = query.trim()
        if (previousQuery != current) {
            previousQuery = current
            listState.scrollToItem(0)
        }
    }
    fun closeKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun play(track: Track, queue: List<Track>) {
        if (query.isNotBlank()) model.rememberSearch(query)
        closeKeyboard()
        playback.play(track, queue)
    }
    LiquidSearchContent(
        LiquidSearchState(query = query, section = section, result = result, history = history, offline = offline, discoveries = discoveries),
        LiquidSearchActions(
            query = model::setQuery,
            submit = {
                model.rememberSearch(it)
                model.search(it)
                closeKeyboard()
            },
            clearHistory = model::clearSearchHistory,
            removeHistory = model::removeSearch,
            play = ::play,
            openCatalog = {
                model.rememberSearch(query)
                closeKeyboard()
                onOpen(it)
            },
            showMore = {
                model.rememberSearch(query)
                closeKeyboard()
                onShowMore(it)
            },
            openDiscovery = {
                play(it, discoveries)
                onOpenPlayer()
            },
            retry = model::retrySearch,
        ),
        listState = listState,
        trackRow = { track, queue, promoted ->
            LibraryTrackRow(track, library, downloads, playback, queue, onPlay = { play(track, queue) },
                showDuration = true, promoted = promoted)
        },
    )
}
