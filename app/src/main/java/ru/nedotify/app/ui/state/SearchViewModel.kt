package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.CatalogHit
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.SearchHistoryEntry
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.data.Track

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SearchViewModel(application: Application, savedState: SavedStateHandle) : FeatureViewModel(application, savedState) {
    private val requests = SearchRequestController(viewModelScope, savedState,
        { query, offline, originalOnly -> repository.searchEverywhere(query, offline, originalOnly) { app.downloads.storage.verifiedSearchBytes(it) } },
        repository.preferences.appearance.map { it.offline }, libraryChanges = repository.observeSearchLibrary(),
        providerChanges = repository.providers.status.map { it.spotifyRevision }.distinctUntilChanged().drop(1).map { Unit },
        fetchMore = { query, offline, originalOnly, cursors ->
            repository.searchEverywhere(query, offline, originalOnly, cursors) { app.downloads.storage.verifiedSearchBytes(it) }
        },
        fetchLocal = { query, originalOnly, offline ->
            repository.searchLocalResults(query, originalOnly, offline) { app.downloads.storage.verifiedSearchBytes(it) }
        },
        fetchLyrics = { query, offline ->
            repository.searchEverywhere(query, offline, originalOnly = false, lyricsOnly = true) { app.downloads.storage.verifiedSearchBytes(it) }
        })
    val query = requests.query
    val lyricsOnly = requests.lyricsOnly
    val search = requests.state
    val offline = repository.preferences.appearance.map { it.offline }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val searchHistory = repository.preferences.searchHistory.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val searchEntries = repository.preferences.searchEntries.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun onActive(value: Boolean) = requests.onActive(value)
    fun setQuery(value: String) = requests.setQuery(value)
    fun setLyricsOnly(value: Boolean) = requests.setLyricsOnly(value)
    fun search(query: String) = requests.submit(query)
    fun retrySearch() = requests.retry()
    fun searchOriginal() = requests.searchOriginal()
    fun loadMore(section: SearchSection) = requests.loadMore(section)
    suspend fun artist(key: CatalogKey) = repository.musicCatalog.artist(key)
    internal suspend fun artistKeyForTrack(trackId: String, name: String) =
        repository.musicCatalog.artistKeyForTrack(trackId, name)
    suspend fun artistReleases(key: CatalogKey) = repository.musicCatalog.artistReleases(key)
    suspend fun artistTracks(key: CatalogKey) = repository.musicCatalog.artistTracks(key)
    suspend fun artistTracksWithAvailability(key: CatalogKey) = repository.musicCatalog.artistTracksWithAvailability(key)
    suspend fun album(key: CatalogKey) = repository.musicCatalog.album(key)
    fun rememberSearch(query: String) = task { repository.preferences.rememberSearch(query) }
    fun removeSearch(query: String) = task { repository.preferences.removeSearch(query) }
    fun clearSearchHistory() = task { repository.preferences.clearSearchHistory() }
    fun rememberSearchEntry(entry: SearchHistoryEntry) = task { repository.preferences.rememberSearchEntry(entry) }
    fun rememberTrack(track: Track, externalOnly: Boolean = false) =
        task { repository.preferences.rememberSearchEntry(SearchHistoryEntry.fromTrack(track, externalOnly = externalOnly || track.source == "hitmos")) }
    fun rememberHit(hit: MusicSearchHit) = task { repository.preferences.rememberSearchEntry(SearchHistoryEntry.fromHit(hit)) }
    fun rememberCatalog(hit: CatalogHit) = task { repository.preferences.rememberSearchEntry(SearchHistoryEntry.fromCatalog(hit)) }
    fun rememberPlaylist(hit: MusicSearchHit.Playlist) = task { repository.preferences.rememberSearchEntry(SearchHistoryEntry.fromPlaylist(hit)) }
    fun removeSearchEntry(entry: SearchHistoryEntry) = task { repository.preferences.removeSearchEntry(entry) }
}
