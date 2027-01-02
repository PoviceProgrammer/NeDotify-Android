package ru.nedotify.app.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*

@OptIn(ExperimentalCoroutinesApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LibraryViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    val tracks=repository.dao.observeTracks().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val trackIndex=tracks.map {rows->rows.associateBy {it.id}}.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyMap())
    private val _playlistsLoaded=MutableStateFlow(false)
    val playlistsLoaded:StateFlow<Boolean> = _playlistsLoaded.asStateFlow()
    val playlists=repository.dao.playlists().onEach {_playlistsLoaded.value=true}
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val favoriteCount=repository.dao.observeFavoriteCount().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),0)
    val waveBlocked = repository.dao.observeWaveBlocked()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val playlistCovers=repository.dao.playlistCovers().map {rows->rows.associate {it.playlistId to it.coverUrl}}
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyMap())
    val availabilityStates: StateFlow<Map<String, TrackAvailabilityRecord>> = repository.availability.statuses
    val playlistAvailabilitySummaries: StateFlow<Map<String, PlaylistAvailabilitySummaryRow>> =
        repository.dao.observePlaylistAvailabilitySummaries()
            .map { rows -> rows.associateBy(PlaylistAvailabilitySummaryRow::playlistId) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val selectedPlaylistId=savedState.getStateFlow("playlist","")
    val libraryFilter=savedState.getStateFlow("library_filter","playlists")
    val sort=savedState.getStateFlow("library_sort","recent")
    val discovery=DiscoveryController(repository,viewModelScope)
    val playlistSelection=selectedPlaylistId.flatMapLatest {id->
        if (id.isBlank()) flowOf(PlaylistSelection(id))
        else combine(
            repository.dao.observePlaylist(id),
            repository.dao.observePlaylistAvailability(id),
        ) { tracks, rows ->
            val availability = rows.mapNotNull { row ->
                TrackAvailability.fromWire(row.availability)
                    ?.takeIf { it == TrackAvailability.AVAILABLE || it == TrackAvailability.UNAVAILABLE }
                    ?.let { row.trackId to it }
            }.toMap()
            PlaylistSelection(id, tracks, availability)
        }
    }.stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),PlaylistSelection(""))
    init {
        savedState.get<String>("smart_playlist")?.takeIf {it.isNotBlank()}?.let(discovery::openSmart)
        viewModelScope.launch {discovery.selectedSmartId.collect {savedState["smart_playlist"]=it.orEmpty()}}
        viewModelScope.launch {discovery.message.collect {value->if(value!=null){events.postMessage(value);discovery.clearMessage()}}}
    }
    fun setSort(value:String) {if(value in setOf("recent","title","artist"))savedState["library_sort"]=value}
    fun selectLocalFile(track:Track) {if(track.source=="local")events.requestLocalFile.tryEmit(track.id)}
    fun favorite(track:Track)=task {repository.dao.favorite(track)}
    fun dislikeForWave(track: Track) = task {
        repository.dao.dislikeForWave(track, System.currentTimeMillis())
        events.postMessage("Трек добавлен в «Заблокированное»")
    }
    fun undoWaveDislike(id: Long) = task { repository.dao.undoWaveDislike(id, System.currentTimeMillis()) }
    fun deleteTrack(track:Track)=task {
        app.playbackConnection.prepareForRemoval(track.id)
        app.downloads.deleteTrack(track.id)
        releaseDocumentIfUnused(track.localUri)
        events.postMessage("Трек удалён из библиотеки")
    }
    fun createPlaylist(name:String)=task {repository.createPlaylist(name)}
    fun addToPlaylist(id:String,track:Track)=task {repository.dao.addToPlaylist(id,track)}
    fun removeFromPlaylist(id:String,track:Track)=task {repository.dao.removeFromPlaylist(id,track.id)}
    fun setLibraryFilter(value:String) {if(value in setOf("all","favorites","local","downloads","playlist","playlists","smart"))savedState["library_filter"]=value}
    fun openPlaylist(id:String) {savedState["playlist"]=id;setLibraryFilter("playlist")}
    fun playPlaylist(id: String) = task {
        val items = repository.dao.playlistTracks(id)
        if (items.isEmpty()) {
            events.postMessage("В плейлисте пока нет треков")
            return@task
        }
        val playable = repository.filterAvailableTracks(items)
        if (playable.isEmpty()) events.postMessage("В плейлисте нет доступных треков")
        else app.playbackConnection.playCollection(playable)
    }
    fun probePlaylistAvailability(playlistId: String, tracks: List<Track>, force: Boolean = false): Job? {
        if (playlistId.isBlank() || tracks.isEmpty()) return null
        return repository.availability.probeTracks("playlist:$playlistId", tracks, playlistId = playlistId, force = force)
    }
    fun probeAlbumAvailability(page: AlbumPage, force: Boolean = false): Job? {
        if (page.trackAvailability.isNotEmpty()) {
            repository.availability.seedProviderStatuses(page.trackAvailability, "Недоступен в источнике")
        }
        return repository.availability.probeTracks("album:${page.album.key}", page.tracks, force = force)
    }
    fun probeTrackList(scopeKey: String, tracks: List<Track>, force: Boolean = false): Job? {
        if (scopeKey.isBlank() || tracks.isEmpty()) return null
        return repository.availability.probeTracks(scopeKey, tracks, force = force)
    }
    fun cancelAvailabilityScope(scopeKey: String, job: Job? = null) {
        repository.availability.cancelScope(scopeKey, job)
    }
    fun recheckTrackAvailability(track: Track, playlistId: String? = null) {
        repository.availability.recheckTrack(track, playlistId = playlistId)
    }
    fun verifyLocalLibraryFiles(tracks: List<Track>) {
        repository.availability.verifyLocalTracks("library-local", tracks)
    }
    fun reportUnavailableTrack(track: Track, reason: String?) {
        val msg = reason?.takeIf(String::isNotBlank) ?: "Трек недоступен: ${track.title}"
        events.postMessage(msg)
    }
    fun renamePlaylist(id:String,name:String)=task {
        if(name.isBlank())throw SourceFailure("Введите название плейлиста")
        repository.dao.renamePlaylist(id,name.trim().take(120))
    }
    fun deletePlaylist(id:String)=task {repository.dao.deletePlaylist(id);if(savedState.get<String>("playlist")==id)savedState["playlist"]=""}
}

data class PlaylistSelection(
    val id: String,
    val tracks: List<Track>? = null,
    val availability: Map<String, TrackAvailability> = emptyMap(),
)
