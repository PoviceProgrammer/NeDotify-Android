package ru.nedotify.app.ui.state

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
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
import ru.nedotify.app.player.ADD_TO_QUEUE_COMMAND
import ru.nedotify.app.player.REMOVE_QUEUE_ROW_COMMAND
import ru.nedotify.app.player.UNDO_QUEUE_ROW_COMMAND
import ru.nedotify.app.player.QUEUE_ROW_INDEX
import ru.nedotify.app.player.QUEUE_STAMP
import ru.nedotify.app.player.QUEUE_UNDO_TOKEN
import ru.nedotify.app.player.QUEUE_RECOVERY_NOTICE
import ru.nedotify.app.player.withPlaybackStartGeneration
import ru.nedotify.app.player.withSearchLocalOnly
import ru.nedotify.app.player.withSearchSelectedAt
import ru.nedotify.app.player.searchLocalYandexAvailable
import ru.nedotify.app.player.START_WAVE_COMMAND
import ru.nedotify.app.player.SET_WAVE_MODE_COMMAND
import ru.nedotify.app.player.WAVE_ACTIVE
import ru.nedotify.app.player.WAVE_AHEAD_COUNT
import ru.nedotify.app.player.WAVE_GENERATION
import ru.nedotify.app.player.WAVE_MODE
import ru.nedotify.app.player.WAVE_MOOD
import ru.nedotify.app.player.WAVE_RETRY
import ru.nedotify.app.player.WAVE_START_ERROR
import ru.nedotify.app.player.WAVE_STATUS
import ru.nedotify.app.player.WAVE_STATUS_MESSAGE
import ru.nedotify.app.player.WaveTapAction
import ru.nedotify.app.player.resolveWaveTapAction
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
    private val _playback=MutableStateFlow(NowPlaying())
    val playback:StateFlow<NowPlaying> = _playback.asStateFlow()
    private val _queueUndo = MutableStateFlow<Long?>(null)
    internal val queueUndo = _queueUndo.asStateFlow()
    private val _waveActive = MutableStateFlow(false)
    val waveActive = _waveActive.asStateFlow()
    private val _waveStarting = MutableStateFlow(false)
    val waveStarting = _waveStarting.asStateFlow()
    private val _waveSettings = MutableStateFlow(WaveSettings())
    val waveSettings: StateFlow<WaveSettings> = _waveSettings.asStateFlow()
    private val _waveStatus = MutableStateFlow(WaveStatus.IDLE)
    val waveStatus: StateFlow<WaveStatus> = _waveStatus.asStateFlow()
    private val _waveStatusMessage = MutableStateFlow<String?>(null)
    val waveStatusMessage: StateFlow<String?> = _waveStatusMessage.asStateFlow()
    private val _waveAheadCount = MutableStateFlow(0)
    val waveAheadCount: StateFlow<Int> = _waveAheadCount.asStateFlow()
    private var activeWaveSettings: WaveSettings? = null
    private var serviceWaveStatus: WaveStatus = WaveStatus.IDLE
    private var waveSettingsWriteVersion = 0L
    private var waveSettingsSyncJob: Job? = null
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
    private var waveStartJob: Job? = null
    private var selectionOwner:Any?=null
    private data class PreparedPlayback(
        val items:List<Track>,val startIndex:Int,val ordered:Boolean,val startGeneration:Long,
        val openYouTubeOnFailure: Boolean = false,
        val searchSelectedAt: Long? = null,
    )
    private var selectionGeneration=0L
    private val playRequests=PlaybackPreparation<PreparedPlayback>(scope)
    @Volatile private var offlineArtwork=false
    private var prefetchedArtwork:String?=null
    private var prefetchedArtworkOffline:Boolean?=null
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
                    app.uiEvents.postMessage(text)
                }
                override fun onDisconnected(controller:MediaController) {
                    if(cleared || this@PlaybackConnection.controller!==controller)return
                    this@PlaybackConnection.controller=null;_connection.value=PlaybackConnectionState.DISCONNECTED
                    serviceWaveStatus = WaveStatus.IDLE
                    connector.disconnect()
                    app.uiEvents.postMessage("Плеер недоступен. Повторите попытку")
                    // The controller is dead: a new one takes its place.
                    scope.launch {delay(1000);if(cleared || this@PlaybackConnection.controller!=null)return@launch
                    try {
                        _connection.value=PlaybackConnectionState.CONNECTING
                        connector.connect()
                    } catch(_:Exception) {
                        _connection.value=PlaybackConnectionState.DISCONNECTED
                        app.uiEvents.postMessage("Не удалось подключиться к плееру. Повторите действие")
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
                _connection.value=PlaybackConnectionState.DISCONNECTED;app.uiEvents.postMessage("Не удалось подключиться к плееру")
            }
        },ContextCompat.getMainExecutor(appContext))})
    private fun connect() {
        if(cleared)return
        _connection.value=PlaybackConnectionState.CONNECTING
        try {connector.connect()}
        catch(_:Exception) {
            _connection.value=PlaybackConnectionState.DISCONNECTED
            app.uiEvents.postMessage("Не удалось подключиться к плееру. Повторите действие")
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
            offlineArtwork=offline
            if(offline) {
                val generation=cancelPendingPlaybackAndWait()
                if(generation!=selectionGeneration)return@collectLatest
                val id=_playback.value.id
                val needsNetwork=repository.dao.track(id)?.localUri.isNullOrBlank() && repository.dao.download(id)?.state!="complete"
                if(needsNetwork && !_waveActive.value && selectionGeneration==generation && _playback.value.id==id)controller?.let(::pause)
            }
        }}
        task {
            repository.preferences.waveSettings.collect { settings ->
                if (waveSettingsSyncJob?.isActive != true) {
                    _waveSettings.value = settings
                }
            }
        }
    }
    private fun update(player:Player,rebuildQueue:Boolean=false) {
        val item=player.currentMediaItem
        val id=item?.mediaId.orEmpty()
        if(id!=_playback.value.id) {

            // A refusal of the previous track must not follow the user.
            playerErrors.onTrackChanged(id)
        }
        if (player.playerError == null && (player.isPlaying || (player.playbackState == Player.STATE_READY && player.playWhenReady))) {
            playerErrors.onPlaybackStarted()
        }
        _positionMs.value=player.currentPosition.coerceAtLeast(0)
        val mediaError=player.playerError?.let {playbackFailureMessage(it)}
        val speed=player.playbackParameters.speed.takeIf {it.isFinite() && it>0f}?:1f
        val snapshot=playbackSnapshot(player,_playback.value,rebuildQueue,playerErrors.errorFor(id,mediaError) ?: queueRecoveryNotice,speed)
        _playback.value=snapshot
        prefetchArtwork(snapshot)
        playerErrorMessage(player.playerError,shownMediaError)?.let {app.uiEvents.postMessage(it)}
        shownMediaError=mediaError
    }
    /** Warm only the current cover's 112px atmosphere off the main thread; stream URLs stay untouched. */
    private fun prefetchArtwork(now:NowPlaying) {
        val artwork=now.artwork
        if(artwork==prefetchedArtwork&&offlineArtwork==prefetchedArtworkOffline)return
        prefetchedArtwork=artwork
        prefetchedArtworkOffline=offlineArtwork
        // Don't decode covers while no UI observes playback (e.g. screen off), but keep the
        // shared atmosphere cache warm for the next foreground track switch.
        if(artwork.isNotBlank() && _playback.subscriptionCount.value>0)
            CoverAtmospheres.prefetch(appContext,artwork,offlineArtwork)
    }
    /** Publish the player error without waiting for the next player event. */
    private fun publishPlayerError() {
        val id=_playback.value.id
        val error=playerErrors.errorFor(id,controller?.playerError?.let{playbackFailureMessage(it)}) ?: queueRecoveryNotice
        if(error!=_playback.value.error)_playback.value=_playback.value.copy(error=error)
    }
    private fun updateQueueRecovery(extras:Bundle) {
        val active = extras.getBoolean(WAVE_ACTIVE)
        _waveActive.value = active
        _waveAheadCount.value = extras.getInt(WAVE_AHEAD_COUNT, 0).coerceAtLeast(0)
        val extraStatus = extras.getString(WAVE_STATUS)?.let(WaveStatus::fromWire)
            ?: if (active) WaveStatus.PLAYING else WaveStatus.IDLE
        serviceWaveStatus = extraStatus
        _waveStatus.value = if (_waveStarting.value) WaveStatus.PREPARING else extraStatus
        _waveStatusMessage.value = extras.getString(WAVE_STATUS_MESSAGE)?.takeIf(String::isNotBlank)
        val extraMode = extras.getString(WAVE_MODE)
        val extraMood = extras.getString(WAVE_MOOD)
        if (extraMode != null || extraMood != null) {
            val current = _waveSettings.value
            val serviceSettings = WaveSettings(
                mode = extraMode?.let(WaveMode::fromKey) ?: current.mode,
                mood = extraMood?.let(WaveMood::fromKey) ?: current.mood,
            )
            activeWaveSettings = if (active) serviceSettings else null
            if (waveSettingsSyncJob?.isActive != true) {
                _waveSettings.value = serviceSettings
            }
        } else if (!active) {
            activeWaveSettings = null
        }
        val notice=extras.getString(QUEUE_RECOVERY_NOTICE)
        if(notice==queueRecoveryNotice)return
        if(notice==null)playerErrors.onRetry()
        queueRecoveryNotice=notice
        if(notice!=null)app.uiEvents.postMessage(notice)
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
    internal fun playFromSearch(track: Track, queue: List<Track>, verifyBeforeSave: Boolean = false) {
        val selectedAt = SystemClock.elapsedRealtime()
        commands.run(PlaybackCommand.SELECT) {
            playSelected(track, queue, verifyBeforeSave = verifyBeforeSave, searchSelectedAt = selectedAt)
        }
    }
    fun playCollection(tracks:List<Track>,shuffled:Boolean=false) {
        if (tracks.isEmpty()) return
        val startGeneration = playbackStartIntent.generation
        playRequests.submit(
            load = {
                app.awaitUiBootstrap()
                val available = repository.filterAvailableTracks(tracks)
                if (available.isEmpty()) {
                    val offline = repository.preferences.appearance.first().offline
                    throw SourceFailure(if (offline) "Нет доступных офлайн-треков" else "Нет доступных треков")
                }
                val queue = if (shuffled) available.shuffled() else available
                val start = queue.first()
                preparePlayback(start, queue, startGeneration, ordered = true).copy(openYouTubeOnFailure = false)
            },
            onReady = ::startPrepared,
            onFailure = { error ->
                app.uiEvents.postMessage(error.message ?: "Не удалось начать воспроизведение")
            },
        )
    }
    private suspend fun preparePlayback(
        track:Track,queue:List<Track>,startGeneration:Long,ordered:Boolean=false,verifyBeforeSave:Boolean=false,
        searchSelectedAt: Long? = null,
    ):PreparedPlayback {
        app.awaitUiBootstrap()
        val offline = repository.preferences.appearance.first().offline
        val raw = playbackQueue(track, queue)
        val completedIds = repository.intactCompletedDownloadIds(raw.map(Track::id))
        val requested = raw.filter { candidate ->
            if (candidate.id == track.id) true
            else if (candidate.id in completedIds) true
            else if (candidate.source == "local") {
                candidate.localUri.isNotBlank() && !repository.availability.isKnownUnavailable(candidate.id)
            } else if (offline) {
                candidate.localUri.isNotBlank() && !repository.availability.isKnownUnavailable(candidate.id)
            } else {
                !repository.availability.isKnownUnavailable(candidate.id)
            }
        }
        val fromSearch = searchSelectedAt != null
        val eligible = if (fromSearch) {
            requested.filter { searchLocalYandexAvailable(app, it) }.also {
                if (it.none { candidate -> candidate.id == track.id })
                    throw SourceFailure("Локальная копия трека недоступна")
            }
        } else requested
        val items = if (verifyBeforeSave && !(fromSearch && track.source in SearchPlaybackHints.yandexSources)) {
            repository.prepareVerifiedPlayback(eligible, track.id)
        } else {
            repository.preparePlayback(eligible, track.id)
        }
        val index=items.indexOfFirst {it.id==track.id}
        if(index<0)throw SourceFailure("Выбранный трек недоступен")
        awaitController()
        return PreparedPlayback(items,index,ordered,startGeneration, searchSelectedAt = searchSelectedAt)
    }
    private fun startPrepared(request:PreparedPlayback) {
        val player=controller?:throw SourceFailure("Плеер недоступен. Повторите действие")
        val items=request.items
        // The items are built by the shared factory: an item without a URI would
        // make the source factory throw. The service rebuilds them with the
        // resolved sources anyway.
        if (request.ordered) player.shuffleModeEnabled = false
        val mediaItems=items.mapIndexed { index, track ->
            var item = trackMediaItem(track, null)
            request.searchSelectedAt?.let { selectedAt ->
                if (track.source in SearchPlaybackHints.yandexSources) item = item.withSearchLocalOnly()
                if (index == request.startIndex) item = item.withSearchSelectedAt(selectedAt)
            }
            item
        }.withPlaybackStartGeneration(request.startGeneration)
        player.setMediaItems(mediaItems,request.startIndex,0)
        if(playbackStartIntent.permits(request.startGeneration)) {
            if (request.openYouTubeOnFailure) playbackStartIntent.armYouTubeFallback(items[request.startIndex].id)
            player.prepare()
            player.play()
        }
    }
    private fun playSelected(
        track:Track,queue:List<Track>,ordered:Boolean=false,verifyBeforeSave:Boolean=false,
        searchSelectedAt: Long? = null,
    ) {
        val startGeneration=playbackStartIntent.generation
        playRequests.submit(
            load={preparePlayback(track,queue,startGeneration,ordered,verifyBeforeSave,searchSelectedAt).copy(openYouTubeOnFailure = !ordered)},
            onReady=::startPrepared,
            onFailure={error->
                if (!ordered && error is YouTubeGuestAudioUnavailable) {
                    youtubeWatchPage(track.id)?.let { app.uiEvents.openYouTubeOriginal.tryEmit(it) }
                }
                app.uiEvents.postMessage(error.message?:"Не удалось начать воспроизведение")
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
        selectionGeneration++;selectionOwner=null;playRequests.cancel();flowJob?.cancel();waveStartJob?.cancel()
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
        val wave=waveStartJob;waveStartJob=null
        _waveStarting.value = false
        if (_waveStatus.value == WaveStatus.PREPARING) {
            _waveStatus.value = if (_waveActive.value) serviceWaveStatus else WaveStatus.IDLE
        }
        flow?.cancelAndJoin();wave?.cancelAndJoin();playRequests.cancelAndAwait()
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
            app.uiEvents.postMessage("Плеер подключается. Повторите действие")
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
    fun playNext(track: Track) = enqueue(track, next = true)
    fun addToQueue(track: Track) = enqueue(track, next = false)
    private fun enqueue(track: Track, next: Boolean) = task {
        val player = awaitController()
        repository.preparePlayback(listOf(track), track.id)
        requireTrackCommand(player, if (next) PLAY_NEXT_COMMAND else ADD_TO_QUEUE_COMMAND, track.id,
            if (next) "Не удалось поставить трек следующим" else "Не удалось добавить трек в очередь")
        app.uiEvents.postMessage(if (next) "Следующим: ${track.title}" else "В очереди: ${track.title}")
    }
    fun queueIndex(index:Int) = transport(PlaybackCommand.QUEUE) {if(index in 0 until it.mediaItemCount) {it.seekTo(index,0);prepareAfterNavigation(it,true)}}
    internal fun removeQueueRow(index: Int, id: String, stamp: Int) = task {
        val player = awaitController()
        val result = requireSessionCommand(player, REMOVE_QUEUE_ROW_COMMAND, Bundle().apply {
            putString(OFFLINE_TRACK_ID, id)
            putInt(QUEUE_ROW_INDEX, index)
            putInt(QUEUE_STAMP, stamp)
        }, "Очередь изменилась. Повторите действие.")
        _queueUndo.value = result.extras.getLong(QUEUE_UNDO_TOKEN)
    }
    internal fun dismissQueueUndo(token: Long) { _queueUndo.compareAndSet(token, null) }
    internal fun undoQueueRemoval(token: Long) = task {
        val player = awaitController()
        requireSessionCommand(player, UNDO_QUEUE_ROW_COMMAND, Bundle().apply { putLong(QUEUE_UNDO_TOKEN, token) },
            "Не удалось вернуть трек в очередь")
    }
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

    fun startWave() = startWave(waveSettings.value.mode, waveSettings.value.mood)

    fun startWave(mode: WaveMode, mood: WaveMood = waveSettings.value.mood) {
        if (waveStartJob?.isActive == true) return
        val requested = WaveSettings(mode, mood)
        _waveSettings.value = requested
        _waveStatusMessage.value = null
        commands.run(PlaybackCommand.SELECT) {
            val generation = playbackStartIntent.generation
            val job = task {
                try {
                    repository.preferences.updateWaveSettings { requested }
                    val player = awaitController()
                    if (!playbackStartIntent.permits(generation)) return@task
                    requireSessionCommand(
                        player,
                        START_WAVE_COMMAND,
                        Bundle().apply {
                            putLong(WAVE_GENERATION, generation)
                            putString(WAVE_MODE, requested.mode.storageKey)
                            putString(WAVE_MOOD, requested.mood.storageKey)
                        },
                        "Не удалось запустить «Мою волну»",
                    )
                    activeWaveSettings = requested
                    _waveStatusMessage.value = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val text = error.message ?: "Не удалось запустить «Мою волну»"
                    _waveStatusMessage.value = text
                    val lower = text.lowercase()
                    _waveStatus.value = if ("не нашлось" in lower || "нет доступных" in lower) {
                        WaveStatus.EXHAUSTED
                    } else {
                        WaveStatus.TEMPORARY_ERROR
                    }
                    throw error
                }
            }
            waveStartJob = job
            _waveStarting.value = true
            _waveStatus.value = WaveStatus.PREPARING
            job.invokeOnCompletion { cause ->
                if (waveStartJob === job) {
                    _waveStarting.value = false
                    if (_waveStatus.value == WaveStatus.PREPARING) {
                        _waveStatus.value = when {
                            cause == null || cause is CancellationException -> {
                                if (_waveActive.value) serviceWaveStatus else WaveStatus.IDLE
                            }
                            else -> {
                                val lower = _waveStatusMessage.value.orEmpty().lowercase()
                                if ("не нашлось" in lower || "нет доступных" in lower) {
                                    WaveStatus.EXHAUSTED
                                } else {
                                    WaveStatus.TEMPORARY_ERROR
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun setWaveSettings(settings: WaveSettings) {
        val recovering = _waveStatus.value == WaveStatus.TEMPORARY_ERROR || _waveStatus.value == WaveStatus.EXHAUSTED
        if (settings == _waveSettings.value && !recovering && waveSettingsSyncJob?.isActive != true) return
        _waveSettings.value = settings
        if (recovering) {
            _waveStatusMessage.value = null
            if (!_waveActive.value) _waveStatus.value = WaveStatus.IDLE
        }
        val version = ++waveSettingsWriteVersion
        waveSettingsSyncJob?.cancel()
        waveSettingsSyncJob = task {
            repository.preferences.updateWaveSettings { settings }
            if (version != waveSettingsWriteVersion) return@task
            syncWaveSettingsToService(settings, retry = recovering && _waveActive.value)
        }
    }

    fun setWaveMode(mode: WaveMode) = setWaveSettings(_waveSettings.value.copy(mode = mode))

    fun setWaveMood(mood: WaveMood) = setWaveSettings(_waveSettings.value.copy(mood = mood))

    fun resetWaveSettings() = setWaveSettings(WaveSettings())

    fun retryWave() {
        val current = _playback.value
        val player = controller
        if (_waveActive.value && current.queue.isNotEmpty() && current.error == null && player != null) {
            _waveStatusMessage.value = null
            _waveStatus.value = WaveStatus.REPLENISHING
            task {
                try {
                    syncWaveSettingsToService(_waveSettings.value, retry = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (_waveStatus.value == WaveStatus.REPLENISHING) {
                        _waveStatus.value = serviceWaveStatus
                    }
                    throw error
                }
            }
        } else {
            startWave()
        }
    }

    private suspend fun syncWaveSettingsToService(latest: WaveSettings, retry: Boolean = false) {
        val player = controller ?: return
        val args = Bundle().apply {
            putString(WAVE_MODE, latest.mode.storageKey)
            putString(WAVE_MOOD, latest.mood.storageKey)
            if (retry) putBoolean(WAVE_RETRY, true)
        }
        if (_waveActive.value) {
            requireSessionCommand(player, SET_WAVE_MODE_COMMAND, args, "Не удалось обновить режим волны")
            activeWaveSettings = latest
        } else {
            runCatching { requireSessionCommand(player, SET_WAVE_MODE_COMMAND, args, "Не удалось обновить режим волны") }
        }
    }

    fun toggleWave() {
        if (_waveStarting.value) return
        when (resolveWaveTapAction(
            waveActive = _waveActive.value,
            nowPlaying = _playback.value,
            activeWaveSettings = activeWaveSettings,
            selectedWaveSettings = _waveSettings.value,
            waveStatus = _waveStatus.value,
        )) {
            WaveTapAction.PAUSE, WaveTapAction.RESUME -> toggle()
            WaveTapAction.START_FRESH -> startWave()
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
    private suspend fun controllerForRemoval(): MediaController? {
        controller?.let { return it }
        if (_connection.value != PlaybackConnectionState.CONNECTING) return null
        return withTimeoutOrNull(3_000L) {
            try {
                awaitController()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    suspend fun prepareForRemoval(id:String) = withContext(Dispatchers.Main.immediate) {
        cancelPendingPlaybackAndWait()
        controllerForRemoval()?.let {player->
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
        controllerForRemoval()?.let { player ->
            requireTrackCommand(player, DETACH_OFFLINE_COMMAND, id, "Не удалось закрыть скачанный файл. Повторите удаление")
        }
        Unit
    }
    private suspend fun requireTrackCommand(player:MediaController,command:SessionCommand,id:String,errorMessage:String) =
        requireSessionCommand(player, command, Bundle().apply { putString(OFFLINE_TRACK_ID, id) }, errorMessage)

    private suspend fun requireSessionCommand(player:MediaController,command:SessionCommand,args:Bundle,errorMessage:String): SessionResult {
        val future=player.sendCustomCommand(command,args)
        val result=suspendCancellableCoroutine<SessionResult> {continuation->
            continuation.invokeOnCancellation {future.cancel(false)}
            future.addListener({if(continuation.isActive) {
                try {continuation.resume(future.get())}
                catch(_:Exception){continuation.resumeWithException(SourceFailure(errorMessage))}
            }},ContextCompat.getMainExecutor(appContext))
        }
        if(result.resultCode!=SessionResult.RESULT_SUCCESS)throw SourceFailure(
            if (command == START_WAVE_COMMAND) result.extras.getString(WAVE_START_ERROR) ?: errorMessage else errorMessage
        )
        return result
    }
    private fun task(block:suspend ()->Unit)=scope.launch {
        try {app.awaitUiBootstrap();block()}catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception){app.uiEvents.postMessage(error.message?:"Не удалось выполнить действие")}
    }
    /** Process/test teardown only; feature screens never close the shared connection. */
    fun close() {
        cleared=true;waveSettingsSyncJob?.cancel();cancelPendingPlayback();controller?.removeListener(listener)
        connector.close();controller=null;_connection.value=PlaybackConnectionState.DISCONNECTED;scope.cancel()
    }
}
