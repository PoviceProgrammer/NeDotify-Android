package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*

class HomeViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    internal val homeLibrary = combine(repository.dao.observeTracks(), repository.dao.recent(), repository.dao.playlists(),
        ::HomeLibrary).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val discovery=DiscoveryController(repository,viewModelScope)
    val waveSettings: StateFlow<WaveSettings> = repository.preferences.waveSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), WaveSettings())
    init {viewModelScope.launch {discovery.message.collect {value->if(value!=null){events.postMessage(value);discovery.clearMessage()}}}}
}

internal data class HomeLibrary(val tracks: List<Track>, val recent: List<Track>, val playlists: List<PlaylistWithCount>)
