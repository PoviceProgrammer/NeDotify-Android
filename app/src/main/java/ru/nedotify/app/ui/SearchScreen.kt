package ru.nedotify.app.ui

import android.content.ClipData
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import ru.nedotify.app.data.SearchHistoryEntry
import ru.nedotify.app.data.SearchHistoryKind
import ru.nedotify.app.data.SearchPlaybackHints
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.TrackAvailability
import ru.nedotify.app.data.extraTrackPage
import ru.nedotify.app.data.isAvailabilityRecordFresh
import ru.nedotify.app.data.resolveEffectiveTrackAvailability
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
    val historyEntries by model.searchEntries.collectAsStateWithLifecycle()
    val offline by model.offline.collectAsStateWithLifecycle()
    val tracks by library.tracks.collectAsStateWithLifecycle()
    val downloadStates by downloads.downloadStates.collectAsStateWithLifecycle()
    val availabilityStates by library.availabilityStates.collectAsStateWithLifecycle()
    val tracksById = remember(tracks) { tracks.associateBy(Track::id) }
    val unavailableTrackIds = remember(tracksById, downloadStates, availabilityStates) {
        val now = System.currentTimeMillis()
        buildSet {
            for ((id, record) in availabilityStates) {
                if (downloadStates[id] == "complete") continue
                val track = tracksById[id]
                if (track != null) {
                    if (resolveEffectiveTrackAvailability(track, false, downloadStates[id], record, now = now).first == TrackAvailability.UNAVAILABLE) {
                        add(id)
                    }
                } else {
                    val isLocal = record.isLocal || id.startsWith("local:") || id.startsWith("document:")
                    if (record.status == TrackAvailability.UNAVAILABLE && (isLocal || isAvailabilityRecordFresh(record, now))) {
                        add(id)
                    }
                }
            }
            for (track in tracksById.values) {
                if (track.id in this || downloadStates[track.id] == "complete") continue
                if (resolveEffectiveTrackAvailability(track, false, downloadStates[track.id], availabilityStates[track.id], now = now).first == TrackAvailability.UNAVAILABLE) {
                    add(track.id)
                }
            }
        }
    }
    val offlineReadyTrackIds = remember(tracks, downloadStates, unavailableTrackIds) {
        buildSet {
            downloadStates.forEach { (id, state) -> if (state == "complete") add(id) }
            tracks.forEach { track ->
                if (track.localUri.isNotBlank() && track.id !in unavailableTrackIds) add(track.id)
            }
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val openExternalPage = rememberExternalTrackPageOpener()
    val listState = rememberLazyListState()
    val localYandexIds = remember(tracks, downloadStates) {
        tracks.filter {
            it.source in SearchPlaybackHints.yandexSources &&
                (it.localUri.isNotBlank() || downloadStates[it.id] == "complete")
        }.mapTo(hashSetOf(), Track::id)
    }
    val visibleHistory = remember(historyEntries, localYandexIds) {
        historyEntries.mapNotNull { entry ->
            when {
                entry.source !in SearchPlaybackHints.yandexSources -> entry.copy(artwork = ru.nedotify.app.data.SearchSourcePolicy.artwork(entry.artwork))
                entry.kind != SearchHistoryKind.TRACK || entry.toTrack()?.id !in localYandexIds -> null
                else -> entry.copy(artwork = entry.artwork.takeUnless { it.startsWith("http", ignoreCase = true) }.orEmpty(),
                    externalOnly = false)
            }
        }
    }
    val discoveries = remember(tracks, offline, downloadStates, localYandexIds, unavailableTrackIds) {
        tracks.asSequence().filter { track ->
            track.id !in unavailableTrackIds && if (track.source in SearchPlaybackHints.yandexSources) track.id in localYandexIds
            else track.localUri.isNotBlank() || downloadStates[track.id] == "complete" || !offline && track.source != "local"
        }.sortedByDescending { it.favorite }.distinctBy { it.id }.take(4).map {
            if (it.source in SearchPlaybackHints.yandexSources && it.coverUrl.startsWith("http", ignoreCase = true))
                it.copy(coverUrl = "") else it.copy(coverUrl = ru.nedotify.app.data.SearchSourcePolicy.artwork(it.coverUrl))
        }.toList()
    }
    // No scroll-to-top on every query change: refinements keep the user's position
    // and the previous rows until the new session's first batch arrives.
    fun closeKeyboard() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun play(track: Track, queue: List<Track>, verifyBeforeSave: Boolean = false, recordEntity: Boolean = false) {
        if (query.isNotBlank()) model.rememberSearch(query)
        if (recordEntity) model.rememberTrack(track)
        closeKeyboard()
        playback.playFromSearch(track, queue, verifyBeforeSave)
    }
    fun isHistoryEntryBlocked(entry: SearchHistoryEntry): Boolean {
        if (entry.kind == SearchHistoryKind.QUERY) return false
        val trackId = if (entry.kind == SearchHistoryKind.TRACK) entry.toTrack()?.id else null
        val unavailable = trackId != null && trackId in unavailableTrackIds
        val offlineBlocked = offline &&
            entry.source.isNotBlank() &&
            entry.source != "local" &&
            (entry.kind != SearchHistoryKind.TRACK || trackId !in offlineReadyTrackIds)
        return unavailable || offlineBlocked
    }
    // A history row reopens its entity: record the selection first (moves it
    // to the front), then navigate. Deleted or unavailable entities fail in
    // the existing screens/playback paths exactly like a fresh selection.
    fun openHistoryEntry(entry: SearchHistoryEntry) {
        if (isHistoryEntryBlocked(entry)) return
        when (entry.kind) {
            SearchHistoryKind.QUERY -> {
                model.rememberSearch(entry.title)
                model.search(entry.title)
                closeKeyboard()
            }
            SearchHistoryKind.TRACK -> {
                model.rememberSearchEntry(entry)
                closeKeyboard()
                entry.toTrack()?.let { track ->
                    // External-only selections opened the provider page when
                    // first chosen; repeat that instead of attempting playback.
                    val isExternal = entry.externalOnly || track.source == "hitmos"
                    val page = if (isExternal && track.source !in SearchPlaybackHints.yandexSources) {
                        extraTrackPage(track.source, track.sourceId, track.sourceUrl)
                    } else ""
                    if (page.isNotBlank()) openExternalPage(page)
                    else if (track.source != "hitmos") playback.playFromSearch(track, listOf(track))
                }
            }
            SearchHistoryKind.ARTIST, SearchHistoryKind.ALBUM -> {
                model.rememberSearchEntry(entry)
                closeKeyboard()
                entry.toCatalogHit()?.let(onOpen)
            }
            SearchHistoryKind.PLAYLIST -> {
                model.rememberSearchEntry(entry)
                closeKeyboard()
                entry.toPlaylistHit()?.let(onOpenPlaylist)
            }
        }
    }
    WithTrackRowSources(library, downloads, playback) {
    LiquidSearchContent(
        LiquidSearchState(query = query, section = section, result = result, history = history,
            historyEntries = visibleHistory, offline = offline,
            discoveries = discoveries, lyricsOnly = lyricsOnly,
            unavailableTrackIds = unavailableTrackIds, offlineReadyTrackIds = offlineReadyTrackIds),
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
            removeHistoryEntry = model::removeSearchEntry,
            onHistoryEntry = ::openHistoryEntry,
            play = { track, queue -> play(track, queue, recordEntity = true) },
            playUnverified = { track, queue -> play(track, queue, verifyBeforeSave = true, recordEntity = true) },
            openCatalog = {
                model.rememberSearch(query)
                model.rememberCatalog(it)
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
                model.rememberPlaylist(it)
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
                    model.rememberTrack(track, externalOnly = true)
                    closeKeyboard()
                    openExternalPage(page)
                }
            },
        ),
        listState = listState,
        trackRowWithAvailability = { track, queue, promoted, status, availabilityOverride, onPlay ->
            LibraryTrackRow(track, library, downloads, playback, queue, onPlay = onPlay,
                showDuration = true, promoted = promoted, status = status, availabilityOverride = availabilityOverride)
        },
    )
    }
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
