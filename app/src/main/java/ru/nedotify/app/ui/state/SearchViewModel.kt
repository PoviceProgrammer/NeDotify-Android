package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.CatalogKey

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SearchViewModel(application: Application, savedState: SavedStateHandle) : FeatureViewModel(application, savedState) {
    private val requests = SearchRequestController(viewModelScope, savedState,
        { query, offline, originalOnly -> repository.searchEverywhere(query, offline, originalOnly) { app.downloads.storage.bytes(it) } },
        repository.preferences.appearance.map { it.offline }, libraryChanges = repository.observeSearchLibrary())
    val query = requests.query
    val search = requests.state
    val offline = repository.preferences.appearance.map { it.offline }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val searchHistory = repository.preferences.searchHistory.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun onActive(value: Boolean) = requests.onActive(value)
    fun setQuery(value: String) = requests.setQuery(value)
    fun search(query: String) = requests.submit(query)
    fun retrySearch() = requests.retry()
    fun searchOriginal() = requests.searchOriginal()
    suspend fun artist(key: CatalogKey) = repository.musicCatalog.artist(key)
    suspend fun artistReleases(key: CatalogKey) = repository.musicCatalog.artistReleases(key)
    suspend fun album(key: CatalogKey) = repository.musicCatalog.album(key)
    fun rememberSearch(query: String) = task { repository.preferences.rememberSearch(query) }
    fun removeSearch(query: String) = task { repository.preferences.removeSearch(query) }
    fun clearSearchHistory() = task { repository.preferences.clearSearchHistory() }
}
