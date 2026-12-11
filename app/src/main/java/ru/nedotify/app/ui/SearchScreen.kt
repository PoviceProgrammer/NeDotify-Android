package ru.nedotify.app.ui

import android.content.ClipData
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.nedotify.app.data.CatalogHit
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.extraTrackPage
import ru.nedotify.app.data.youtubeWatchPage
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
    onOpenPlaylist: (MusicSearchHit.Playlist) -> Unit = {},
) {
    val query by model.query.collectAsStateWithLifecycle()
    val lyricsOnly by model.lyricsOnly.collectAsStateWithLifecycle()
    val result by model.search.collectAsStateWithLifecycle()
    val history by model.searchHistory.collectAsStateWithLifecycle()
    val offline by model.offline.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val downloadStates by downloads.downloadStates.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val openExternalPage = rememberExternalTrackPageOpener()
    val listState = rememberLazyListState()
    val discoveries = remember(tracks, offline, downloadStates) {
        tracks.asSequence().filter { track ->
            track.localUri.isNotBlank() || downloadStates[track.id] == "complete" || !offline && track.source != "local"
        }.sortedByDescending { it.favorite }.distinctBy { it.id }.take(4).toList()
    }
    val normalizedQuery = query.trim()
    val reducedMotion = LocalReduceMotion.current
    var previousQuery by rememberSaveable { mutableStateOf(normalizedQuery) }
    LaunchedEffect(normalizedQuery) {
        if (previousQuery != normalizedQuery) {
            previousQuery = normalizedQuery
            if (reducedMotion) listState.scrollToItem(0) else listState.animateScrollToItem(0)
        }
    }
    fun closeKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun play(track: Track, queue: List<Track>, verifyBeforeSave: Boolean = false) {
        if (query.isNotBlank()) model.rememberSearch(query)
        closeKeyboard()
        playback.play(track, queue, verifyBeforeSave)
    }
    LiquidSearchContent(
        LiquidSearchState(query = query, section = section, result = result, history = history, offline = offline,
            discoveries = discoveries, lyricsOnly = lyricsOnly),
        LiquidSearchActions(
            query = model::setQuery,
            selectLyrics = model::setLyricsOnly,
            submit = {
                model.rememberSearch(it)
                model.search(it)
                closeKeyboard()
            },
            clearHistory = model::clearSearchHistory,
            removeHistory = model::removeSearch,
            play = { track, queue -> play(track, queue) },
            playUnverified = { track, queue -> play(track, queue, verifyBeforeSave = true) },
            openCatalog = {
                model.rememberSearch(query)
                closeKeyboard()
                onOpen(it)
            },
            showMore = {
                model.rememberSearch(query)
                closeKeyboard()
                onShowMore(it)
                model.loadMore(it)
            },
            openPlaylist = {
                model.rememberSearch(query)
                closeKeyboard()
                onOpenPlaylist(it)
            },
            loadMore = model::loadMore,
            openDiscovery = {
                play(it, discoveries)
                onOpenPlayer()
            },
            retry = model::retrySearch,
            searchOriginal = model::searchOriginal,
            openSource = { track ->
                val page = extraTrackPage(track.source, track.sourceId, track.sourceUrl)
                if (page.isNotBlank()) {
                    model.rememberSearch(query)
                    closeKeyboard()
                    openExternalPage(page)
                }
            },
        ),
        listState = listState,
        trackRow = { track, queue, promoted, status, onPlay ->
            LibraryTrackRow(track, library, downloads, playback, queue, onPlay = onPlay,
                showDuration = true, promoted = promoted, status = status)
        },
    )
}

@Composable
internal fun rememberYouTubeTrackOpener(trackId: String): (() -> Unit)? {
    val page = youtubeWatchPage(trackId) ?: return null
    val open = rememberExternalTrackPageOpener()
    return { open(page) }
}

@Composable
internal fun rememberExternalTrackPageOpener(): (String) -> Unit {
    val browser = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var unavailablePage by remember { mutableStateOf<String?>(null) }
    unavailablePage?.let { page ->
        LiquidAlertDialog(
            onDismissRequest = { unavailablePage = null },
            title = { Text("Не удалось открыть браузер") },
            text = { SelectionContainer { Text(page) } },
            confirmButton = {
                WindowAction({
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Ссылка на трек", page)))
                        unavailablePage = null
                    }
                }) { Text("Скопировать ссылку") }
            },
            dismissButton = { WindowAction({ unavailablePage = null }) { Text("Закрыть") } },
        )
    }
    return { page -> if (!browser.tryOpenTrackPage(page)) unavailablePage = page }
}

private fun UriHandler.tryOpenTrackPage(page: String): Boolean = try {
    openUri(page)
    true
} catch (_: IllegalArgumentException) {
    false
} catch (_: SecurityException) {
    false
}
