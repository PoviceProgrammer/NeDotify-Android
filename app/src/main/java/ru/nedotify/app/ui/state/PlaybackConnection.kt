package ru.nedotify.app.ui.state

import android.content.ComponentName
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.*
import ru.nedotify.app.player.PlaybackService
import ru.nedotify.app.player.playbackQueue
import ru.nedotify.app.player.trackMediaItem
import ru.nedotify.app.player.DETACH_OFFLINE_COMMAND
import ru.nedotify.app.player.OFFLINE_TRACK_ID
import ru.nedotify.app.player.REMOVE_TRACK_COMMAND
import ru.nedotify.app.player.PLAY_NEXT_COMMAND
import ru.nedotify.app.player.QUEUE_RECOVERY_NOTICE
import ru.nedotify.app.player.withPlaybackStartGeneration
import ru.nedotify.app.player.START_WAVE_COMMAND
import ru.nedotify.app.player.WAVE_ACTIVE
import ru.nedotify.app.player.WAVE_GENERATION
import ru.nedotify.app.ui.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class PlaybackConnectionState { CONNECTING, CONNECTED, DISCONNECTED }

/** One application-owned MediaController mirror. Runtime queue/decoders belong to the service. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackConnection(private val app:NeDotifyApp) {
    private val appContext=app
    private val repository get()=app.repository
    private val playbackStartIntent get()=app.playbackStartIntent
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val message get()=app.uiEvents.message
    private val _playback=MutableStateFlow(NowPlaying())
    val playback:StateFlow<NowPlaying> = _playback.asStateFlow()
    private val _waveActive = MutableStateFlow(false)
    val waveActive = _waveActive.asStateFlow()
    private val _positionMs=MutableStateFlow(0L)
    val positionMs:StateFlow<Long> = _positionMs.asStateFlow()
    private val _connection=MutableStateFlow(PlaybackConnectionState.CONNECTING)
    val connection:StateFlow<PlaybackConnectionState> = _connection.asStateFlow()
    private var controller:MediaController?=null
    private var cleared=false
    private val playerErrors=PlayerErrorState()
    private var shownMediaError:String?=null
    private var queueRecoveryNotice:String?=null
    private var flowJob:Job?=null
    private var selectionOwner:Any?=null
    private data class PreparedPlayback(
        val items:List<Track>,val startIndex:Int,val ordered:Boolean,val startGeneration:Long,
        val openYouTubeOnFailure: Boolean = false,
    )
    private var selectionGeneration=0L
    private val playRequests=PlaybackPreparation<PreparedPlayback>(scope)
    private val listener=object:Player.Listener {
        override fun onEvents(player:Player,events:Player.Events)=update(player,events.containsAny(Player.EVENT_TIMELINE_CHANGED,Player.EVENT_MEDIA_METADATA_CHANGED))
    }
    /**
     * The controller is built from the session token. The future is one-shot: a
     * disconnected controller can never play again, so a new one is built
     * (P3-108) — otherwise every playback entry point would be a silent no-op.
     */
    private val connector:ControllerConnector=ControllerConnector(
        build={
            val token=SessionToken(appContext,ComponentName(appContext,PlaybackService::class.java))
            MediaController.Builder(appContext,token).setListener(object:MediaController.Listener {
                override fun onExtrasChanged(controller:MediaController,extras:Bundle) {
                    if(this@PlaybackConnection.controller===controller)updateQueueRecovery(extras)
                }
                override fun onError(controller:MediaController,error:SessionError) {
                    // A null message must never clear the channel: the error is dropped then.
                    val text=sessionErrorMessage(error.message)
                    // A refused command (a play the gate declined) never reaches the
                    // player as a media error, so the player screen would stay silent.
                    // The refusal becomes player state and is rendered there.
                    playerErrors.onCommandRefused(_playback.value.id,text)
                    publishPlayerError()
                    message.value=text
                }
                override fun onDisconnected(controller:MediaController) {
                    if(cleared || this@PlaybackConnection.controller!==controller)return
                    this@PlaybackConnection.controller=null;_connection.value=PlaybackConnectionState.DISCONNECTED
                    connector.disconnect()
                    message.value="Плеер недоступен. Повторите попытку"
                    // The controller is dead: a new one takes its place.
                    scope.launch {delay(1000);if(cleared || this@PlaybackConnection.controller!=null)return@launch
                    try {
                        _connection.value=PlaybackConnectionState.CONNECTING
                        connector.connect()
                    } catch(_:Exception) {
                        _connection.value=PlaybackConnectionState.DISCONNECTED
                        message.value="Не удалось подключиться к плееру. Повторите действие"
                    }
                    }
                }
            }).buildAsync()
        },
        release={MediaController.releaseFuture(it)},
        onBuilt={built->built.addListener({
            if(cleared || connector.future!==built)return@addListener
            try {
                val created=built.get()
                if(cleared) {MediaController.releaseFuture(built);return@addListener}
                controller=created;_connection.value=PlaybackConnectionState.CONNECTED
                created.addListener(listener)
                updateQueueRecovery(created.sessionExtras)
                update(created,true)
            } catch(error:Exception) {
                if(cleared || connector.future!==built)return@addListener
                _connection.value=PlaybackConnectionState.DISCONNECTED;message.value="Не удалось подключиться к плееру"
            }
        },ContextCompat.getMainExecutor(appContext))})
    private fun connect() {
        if(cleared)return
        _connection.value=PlaybackConnectionState.CONNECTING
        try {connector.connect()}
        catch(_:Exception) {
            _connection.value=PlaybackConnectionState.DISCONNECTED
            message.value="Не удалось подключиться к плееру. Повторите действие"
        }
    }
    /** One deliberate retry; a pending or live connection is never rebuilt. */
    fun retryConnection() {scope.launch {
        if(!cleared && controller==null && _connection.value==PlaybackConnectionState.DISCONNECTED)connect()
    }}
    init {
        // The application lazy may first be requested by a background caller.
        // Building and mutating the MediaController always stays on its main looper.
        scope.launch {connect()}
        scope.launch {
            combine(_positionMs.subscriptionCount,playback.map {it.playing}.distinctUntilChanged()){count,playing->count>0 && playing}
                .collectLatest {poll->if(poll)while(currentCoroutineContext().isActive) {
                    controller?.let {_positionMs.value=it.currentPosition.coerceAtLeast(0)};delay(250)
                }}
        }
        task {repository.preferences.appearance.map {it.offline}.distinctUntilChanged().collectLatest {offline->
            if(offline) {
                val generation=cancelPendingPlaybackAndWait()
                if(generation!=selectionGeneration)return@collectLatest
                val id=_playback.value.id
                val needsNetwork=repository.dao.track(id)?.localUri.isNullOrBlank() && repository.dao.download(id)?.state!="complete"
                if(needsNetwork && !_waveActive.value && selectionGeneration==generation && _playback.value.id==id)controller?.let(::pause)
            }
        }}
    }
    private fun update(player:Player,rebuildQueue:Boolean=false) {
        val item=player.currentMediaItem
        val id=item?.mediaId.orEmpty()
        if(id!=_playback.value.id) {

            // A refusal of the previous track must not follow the user.
            playerErrors.onTrackChanged(id)
        }
        _positionMs.value=player.currentPosition.coerceAtLeast(0)
        val mediaError=player.playerError?.let {playbackFailureMessage(it)}
        val speed=player.playbackParameters.speed.takeIf {it.isFinite() && it>0f}?:1f
        _playback.value=playbackSnapshot(player,_playback.value,rebuildQueue,playerErrors.errorFor(id,mediaError) ?: queueRecoveryNotice,speed)
        playerErrorMessage(player.playerError,shownMediaError)?.let {message.value=it}
        shownMediaError=mediaError
    }
    /** Publish the player error without waiting for the next player event. */
    private fun publishPlayerError() {
        val id=_playback.value.id
        val error=playerErrors.errorFor(id,controller?.playerError?.let{playbackFailureMessage(it)}) ?: queueRecoveryNotice
        if(error!=_playback.value.error)_playback.value=_playback.value.copy(error=error)
    }
    private fun updateQueueRecovery(extras:Bundle) {
        _waveActive.value = extras.getBoolean(WAVE_ACTIVE)
        val notice=extras.getString(QUEUE_RECOVERY_NOTICE)
        if(notice==queueRecoveryNotice)return
        if(notice==null)playerErrors.onRetry()
        queueRecoveryNotice=notice
        if(notice!=null)message.value=notice
        publishPlayerError()
    }
    /**
     * The queue rows are reused between emissions: an unchanged row keeps its instance and
     * an unchanged queue keeps its list, so the mirror's equality check stays cheap.
     */
    fun play(track:Track,queue:List<Track>) {
        // A new selection supersedes the preparation that is running.
        commands.run(PlaybackCommand.SELECT) {playSelected(track,queue)}
    }
    fun play(track:Track,queue:List<Track>,verifyBeforeSave:Boolean) {
        // A new selection supersedes the preparation that is running.
        commands.run(PlaybackCommand.SELECT) {playSelected(track,queue,verifyBeforeSave=verifyBeforeSave)}
    }
    fun playCollection(tracks:List<Track>,shuffled:Boolean=false) {
        val queue = if (shuffled) tracks.shuffled() else tracks
        val start = queue.firstOrNull() ?: return
        commands.run(PlaybackCommand.SELECT) { playSelected(start, queue, ordered = true) }
    }
    private suspend fun preparePlayback(
        track:Track,queue:List<Track>,startGeneration:Long,ordered:Boolean=false,verifyBeforeSave:Boolean=false,
    ):PreparedPlayback {
        app.awaitUiBootstrap()
        val items = if (verifyBeforeSave) {
            repository.prepareVerifiedPlayback(playbackQueue(track, queue), track.id)
        } else {
            repository.preparePlayback(playbackQueue(track, queue), track.id)
        }
        val index=items.indexOfFirst {it.id==track.id}
        if(index<0)throw SourceFailure("Выбранный трек недоступен")
        awaitController()
        return PreparedPlayback(items,index,ordered,startGeneration)
    }
    private fun startPrepared(request:PreparedPlayback) {
        val player=controller?:throw SourceFailure("Плеер недоступен. Повторите действие")
        val items=request.items
        // The items are built by the shared factory: an item without a URI would
        // make the source factory throw. The service rebuilds them with the
        // resolved sources anyway.
        if (request.ordered) player.shuffleModeEnabled = false
        val mediaItems=items.map {trackMediaItem(it,null)}.withPlaybackStartGeneration(request.startGeneration)
        player.setMediaItems(mediaItems,request.startIndex,0)
        if(playbackStartIntent.permits(request.startGeneration)) {
            if (request.openYouTubeOnFailure) playbackStartIntent.armYouTubeFallback(items[request.startIndex].id)
            player.prepare()
            player.play()
        }
    }
    private fun playSelected(track:Track,queue:List<Track>,ordered:Boolean=false,verifyBeforeSave:Boolean=false) {
        val startGeneration=playbackStartIntent.generation
        playRequests.submit(
            load={preparePlayback(track,queue,startGeneration,ordered,verifyBeforeSave).copy(openYouTubeOnFailure = !ordered)},
            onReady=::startPrepared,
            onFailure={error->
                if (!ordered && error is YouTubeGuestAudioUnavailable) {
                    youtubeWatchPage(track.id)?.let { app.uiEvents.openYouTubeOriginal.tryEmit(it) }
                }
                message.value=error.message?:"Не удалось начать воспроизведение"
            },
        )
    }
    /**
     * Drop the pending preparation.
     *
     * Only a **new selection** may drop it: the track the user tapped is the
     * one that must play. A transport or queue command acts on the player that
     * is running and must not silently discard that selection (REG P2-65) —
     * the preparation is up to 20 s long for a catalogue track, and a cancel
     * there left the user with the previous track and no error.
     */
    private fun cancelPendingPlayback() {
        playbackStartIntent.clearYouTubeFallback()
        selectionGeneration++;selectionOwner=null;playRequests.cancel();flowJob?.cancel()
    }
    /** The one place that decides whether a command drops the pending preparation. */
    private val commands=PlaybackCommands {cancelPendingPlayback()}
    /**
     * Cancel the pending preparation and wait until it has really stopped.
     *
     * The preparation writes the track into the library. A delete that runs
     * while that write is still in flight would be undone by it: the track
     * would come back after the user removed it. The delete therefore waits
     * for the cancelled preparation to release the library.
     */
    private suspend fun cancelPendingPlaybackAndWait():Long {
        playbackStartIntent.clearYouTubeFallback()
        selectionGeneration++;selectionOwner=null
        val generation=selectionGeneration
        val flow=flowJob;flowJob=null
        flow?.cancelAndJoin();playRequests.cancelAndAwait()
        return generation
    }
    private suspend fun awaitController():MediaController {
        controller?.let {return it}
        if(cleared)throw SourceFailure("Плеер закрыт")
        connect()
        val built=connector.future?:throw SourceFailure("Не удалось подключиться к плееру")
        val created=suspendCancellableCoroutine<MediaController> {continuation->
            built.addListener({
                if(continuation.isActive) {
                    if(cleared || connector.future!==built)continuation.resumeWithException(SourceFailure("Подключение к плееру изменилось"))
                    else try {continuation.resume(built.get())}
                    catch(_:Exception){continuation.resumeWithException(SourceFailure("Не удалось подключиться к плееру"))}
                }
            },ContextCompat.getMainExecutor(appContext))
        }
        if(cleared || connector.future!==built)throw SourceFailure("Подключение к плееру изменилось")
        controller=created
        return created
    }
    fun toggle() {
        if(controller==null) {
            retryConnection()
            message.value="Плеер подключается. Повторите действие"
            return
        }
        // The user retries: a refusal of the previous attempt is no longer news.
        playerErrors.onRetry();publishPlayerError()
        commands.run(PlaybackCommand.TRANSPORT) {
        controller?.let {
        if(it.playerError!=null) {it.prepare();it.play()}
        else if(it.playbackState==Player.STATE_ENDED) {it.seekToDefaultPosition();it.play()}
        else if(it.playWhenReady && it.playbackSuppressionReason==Player.PLAYBACK_SUPPRESSION_REASON_NONE)pause(it)
        else {if(it.playbackState==Player.STATE_IDLE)it.prepare();it.play()}
    } } }
    private fun transport(command:PlaybackCommand=PlaybackCommand.TRANSPORT,block:(MediaController)->Unit) = task {
        val player=awaitController();commands.run(command){block(player)}
    }
    private fun pause(player:MediaController) {
        playbackStartIntent.interrupt()
        player.pause()
    }
    private fun prepareAfterNavigation(player:MediaController,play:Boolean=false) {
        if(player.playbackState==Player.STATE_IDLE || player.playerError!=null){player.prepare();player.play()}
        else if(play)player.play()
    }
    fun next() = transport {
        if(canSkipToNext(it)) {
            it.seekToNextMediaItem();prepareAfterNavigation(it)
        }
    }
    fun previous() = transport {
        if(it.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS) &&
            (it.hasPreviousMediaItem() || it.isCurrentMediaItemSeekable && it.currentPosition>0L)) {
            it.seekToPrevious();prepareAfterNavigation(it)
        }
    }
    fun previousTrack() = transport {
        if(canSkipToPrevious(it)) {
            it.seekToPreviousMediaItem();prepareAfterNavigation(it)
        }
    }
    fun seek(position:Long) = transport {it.seekTo(position)}
    fun shuffle() = transport {it.shuffleModeEnabled=!it.shuffleModeEnabled}
    fun repeat() = transport {it.repeatMode=nextRepeatMode(it.repeatMode)}
    fun playNext(track: Track) = task {
        val player = awaitController()
        repository.preparePlayback(listOf(track), track.id)
        requireTrackCommand(player, PLAY_NEXT_COMMAND, track.id, "Не удалось поставить трек следующим")
        message.value = "Следующим: ${track.title}"
    }
    fun queueIndex(index:Int) = transport(PlaybackCommand.QUEUE) {if(index in 0 until it.mediaItemCount) {it.seekTo(index,0);prepareAfterNavigation(it,true)}}
    fun removeQueueItem(index:Int) = transport(PlaybackCommand.QUEUE) {if(index in 0 until it.mediaItemCount)it.removeMediaItem(index)}
    fun moveQueueItem(from:Int,to:Int) = transport(PlaybackCommand.QUEUE) {if(from in 0 until it.mediaItemCount && to in 0 until it.mediaItemCount)it.moveMediaItem(from,to)}
    fun clearQueue() = transport(PlaybackCommand.QUEUE) {player->
            val active=player.currentMediaItemIndex
            if(active in 0 until player.mediaItemCount) {
                if(active+1<player.mediaItemCount)player.removeMediaItems(active+1,player.mediaItemCount)
                if(active>0)player.removeMediaItems(0,active)
            } else player.clearMediaItems()
    }
    fun startFlow() {
        if(flowJob?.isActive==true)return
        // The flow is a new selection: it supersedes a running preparation.
        commands.run(PlaybackCommand.SELECT) {
        val startGeneration=playbackStartIntent.generation
        flowJob=task {
            val queue=repository.flowCandidates(emptySet(),30)
            currentCoroutineContext().ensureActive()
            if(queue.isEmpty())throw SourceFailure("Для Flow пока нет доступных треков. Добавьте музыку или выполните поиск")
            val prepared=preparePlayback(queue.first(),queue,startGeneration)
            currentCoroutineContext().ensureActive();startPrepared(prepared)
            if(!playbackStartIntent.permits(startGeneration))return@task
            val started=withTimeoutOrNull(30_000) {playback.first {state->
                state.id==prepared.items[prepared.startIndex].id && state.queue.map {it.id}==prepared.items.map {it.id} &&
                    (state.playing || state.error!=null)
            }} ?: throw SourceFailure("Flow не запустился вовремя. Повторите попытку")
            started.error?.let {throw SourceFailure(it)}
            repository.audioSettings.update {it.copy(autoplay=true)}
        }
        }
    }

    fun startWave() {
        commands.run(PlaybackCommand.SELECT) {
            val generation = playbackStartIntent.generation
            task {
                val player = awaitController()
                if (!playbackStartIntent.permits(generation)) return@task
                requireSessionCommand(player, START_WAVE_COMMAND, Bundle().apply { putLong(WAVE_GENERATION, generation) },
                    "Не удалось запустить «Мою волну»")
            }
        }
    }

    /** The catalogue supplies only its selected track; preparation retains one shared ordering. */
    fun selectCatalog(owner:Any,load:suspend ()->Track,onFailure:(Exception)->Unit,onComplete:()->Unit) {
        commands.run(PlaybackCommand.SELECT) {
            selectionOwner=owner
            val startGeneration=playbackStartIntent.generation
            playRequests.submit(load={val track=load();preparePlayback(track,listOf(track),startGeneration)},onReady=::startPrepared,
                onFailure=onFailure,onComplete={if(selectionOwner===owner)selectionOwner=null;onComplete()})
        }
    }
    fun cancelCatalog(owner:Any) {if(selectionOwner===owner)cancelPendingPlayback()}
    suspend fun prepareForRemoval(id:String) = withContext(Dispatchers.Main.immediate) {
        cancelPendingPlaybackAndWait()
        controller?.let {player->
            requireTrackCommand(player,REMOVE_TRACK_COMMAND,id,"Не удалось убрать трек из очереди. Повторите удаление")
        }
        Unit
    }
    suspend fun pauseIfCurrent(id:String):Unit = withContext(Dispatchers.Main.immediate) {
        if(_playback.value.id==id)controller?.let(::pause)
    }
    suspend fun replaceTrack(track:Track,offline:OfflineDownload?):Int = withContext(Dispatchers.Main.immediate) {
        val item=trackMediaItem(track,offline)
        var replaced=0
        controller?.let {player->(0 until player.mediaItemCount).filter {player.getMediaItemAt(it).mediaId==track.id}
            .forEach {index->player.replaceMediaItem(index,item);replaced++}}
        replaced
    }
    suspend fun prepareForOfflineRemoval(id:String) = withContext(Dispatchers.Main.immediate) {
        cancelPendingPlaybackAndWait()
        controller?.let { player ->
            requireTrackCommand(player, DETACH_OFFLINE_COMMAND, id, "Не удалось закрыть скачанный файл. Повторите удаление")
        }
        Unit
    }
    private suspend fun requireTrackCommand(player:MediaController,command:SessionCommand,id:String,errorMessage:String) =
        requireSessionCommand(player, command, Bundle().apply { putString(OFFLINE_TRACK_ID, id) }, errorMessage)

    private suspend fun requireSessionCommand(player:MediaController,command:SessionCommand,args:Bundle,errorMessage:String) {
        val future=player.sendCustomCommand(command,args)
        val result=suspendCancellableCoroutine<SessionResult> {continuation->
            continuation.invokeOnCancellation {future.cancel(false)}
            future.addListener({if(continuation.isActive) {
                try {continuation.resume(future.get())}
                catch(_:Exception){continuation.resumeWithException(SourceFailure(errorMessage))}
            }},ContextCompat.getMainExecutor(appContext))
        }
        if(result.resultCode!=SessionResult.RESULT_SUCCESS)throw SourceFailure(errorMessage)
        Unit
    }
    private fun task(block:suspend ()->Unit)=scope.launch {
        try {app.awaitUiBootstrap();block()}catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){message.value=error.message?:"Не удалось выполнить действие"}
    }
    /** Process/test teardown only; feature screens never close the shared connection. */
    fun close() {
        cleared=true;cancelPendingPlayback();controller?.removeListener(listener)
        connector.close();controller=null;_connection.value=PlaybackConnectionState.DISCONNECTED;scope.cancel()
    }
}
