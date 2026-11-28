package ru.nedotify.app.ui.state

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.*

class LyricsViewModel(application:Application,savedState:SavedStateHandle):FeatureViewModel(application,savedState) {
    private val playback get()=app.playbackConnection.playback
    private val _lyricsState=MutableStateFlow(LyricsState())
    val lyricsState=_lyricsState.asStateFlow()
    private var lyricsJob:Job?=null
    private var networkRequest:Job?=null
    init {
        viewModelScope.launch {playback.map {it.id}.distinctUntilChanged().collect {id->
            if(_lyricsState.value.trackId!=id) {
                lyricsJob?.cancel()
                _lyricsState.value=LyricsState(trackId=id)
            }
        }}
        viewModelScope.launch {repository.preferences.appearance.map {it.offline}.distinctUntilChanged().collect {offline->
            if(offline && networkRequest?.isActive == true) {
                networkRequest?.cancel()
                showFailure(_lyricsState.value.trackId, lyricsOfflineMessage)
            }
        }}
    }
    fun loadLyrics()=loadLyricsInternal(false)
    fun retryLyrics()=loadLyricsInternal(true)
    private fun loadLyricsInternal(forceRefresh:Boolean) {
        val id=playback.value.id
        val current=_lyricsState.value
        if(!forceRefresh && current.trackId==id && (current.loading || current.hasContent))return
        lyricsJob?.cancel()
        if(id.isBlank()) {_lyricsState.value=LyricsState();return}
        _lyricsState.value=current.takeIf {it.trackId==id && it.hasContent}?.copy(loading=true) ?: LyricsState(id,loading=true)
        lyricsJob=viewModelScope.launch {
            val request = currentCoroutineContext().job
            try {
                val stored=repository.track(id)?:throw SourceFailure("Трек отсутствует в библиотеке")
                val track=stored.copy(durationMs=stored.durationMs.takeIf {it>0}?:playback.value.duration)
                val cached=repository.lyrics.cached(track)
                if(cached!=null && !forceRefresh) {
                    showResult(id,cached)
                    return@launch
                }
                if(cached?.hasContent()==true && _lyricsState.value.trackId==id && !_lyricsState.value.hasContent) {
                    showResult(id,cached,loading=true)
                }
                if(repository.preferences.appearance.first().offline) {
                    showFailure(id, lyricsOfflineMessage)
                    return@launch
                }
                networkRequest = request
                val result=withTimeout(12_000) {repository.lyrics.lyrics(track,forceRefresh)}
                showResult(id,result)
            }
            catch(_:TimeoutCancellationException) {showFailure(id,"Источник текста не ответил. Повторите попытку")}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){showFailure(id,"Не удалось получить текст. Повторите попытку")}
            finally {if(networkRequest===request)networkRequest=null}
        }
    }

    private fun showResult(id: String, result: LyricsResult, loading: Boolean = false) {
        if(playback.value.id==id)_lyricsState.value=LyricsState(id,loading,plain=result.plain,lines=result.lines,
            instrumental=result.instrumental,source=result.source)
    }

    private fun showFailure(id: String, message: String) {
        if(playback.value.id!=id)return
        val current = _lyricsState.value
        _lyricsState.value = lyricsAfterRequestFailure(current,id,message)
        if(current.trackId==id && current.hasContent)events.postMessage(message)
    }
}

private const val lyricsOfflineMessage = "Для поиска текста нужно подключение к сети"

internal fun lyricsAfterRequestFailure(state: LyricsState, id: String, message: String): LyricsState =
    if(state.trackId==id && state.hasContent)state.copy(loading=false) else LyricsState(id,error=message)
