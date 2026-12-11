package ru.nedotify.app.ui.state

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow

/** Process-wide delivery of platform requests and notices; contains no feature data. */
class BufferedUiRequest<T>(private val channel:Channel<T> = Channel(Channel.BUFFERED)):Flow<T> by channel.receiveAsFlow() {
    suspend fun emit(value:T) {channel.send(value)}
    fun tryEmit(value:T):Boolean=channel.trySend(value).isSuccess
}

class UiEvents {
    val message = MutableStateFlow<String?>(null)
    val requestedRoute = MutableStateFlow<String?>(null)
    val requestNotifications = BufferedUiRequest<Unit>()
    val requestLocalFile = BufferedUiRequest<String>()
    val requestPlaylistFile = BufferedUiRequest<String>()
    val requestAvatar = BufferedUiRequest<Unit>()
    val openExternalUrl = BufferedUiRequest<String>()
    internal val openYouTubeOriginal = MutableSharedFlow<String>(extraBufferCapacity = 1)
    fun postMessage(text: String) { message.value = text }
    fun acknowledgeMessage(text: String) { message.compareAndSet(text, null) }
}
