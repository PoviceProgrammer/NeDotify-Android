package ru.nedotify.app.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.os.Bundle
import android.os.PowerManager
import android.util.LruCache
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.core.content.ContextCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.*
import androidx.core.net.toUri
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.*
import kotlinx.coroutines.flow.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicBoolean

internal fun offlinePackageReadFailed(errorCode: Int): Boolean = errorCode in setOf(
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
)

private fun shouldRetryRemoteSource(errorCode: Int): Boolean =
    errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
        errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

private class PlaybackSourceRetry(val failedSource: String?) {
    val pending = AtomicBoolean(true)
}

@UnstableApi
class PlaybackService:MediaSessionService() {
    private val app get()=application as NeDotifyApp
    private val repository get()=app.repository
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var decks:DualDeckPlayer
    private val player:ExoPlayer get()=decks.active
    private lateinit var session:MediaSession
    private val history=ListeningHistory(SystemClock::elapsedRealtime) {record->app.ioScope.launch {
        try {
            // One fence for the checkpoint and the removal. The track row and
            // the history row are written together, so a delete that lands in
            // between either precedes the record (the track is gone, the record
            // is skipped) or follows it (the record is removed with the track).
            // The old three-step sequence could write the row back after the
            // user had deleted it.
            repository.recordSession(record)
        }
        catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception) {
            android.util.Log.e("NeDotify","Listening history could not be saved",error)
            withContext(Dispatchers.Main) {
                if(!destroyed && ::session.isInitialized)
                    session.sendError(SessionError(SessionError.ERROR_IO,"Не удалось сохранить историю прослушивания. Проверьте свободное место"))
            }
        }
    }}
    private var retryCount=0
    private var replacingFailedSource=false
    private val resolvedOrigins=LruCache<MediaItem,String>(128)
    private var restore:Job?=null
    private var recovery:Job?=null
    private var pendingSet:Job?=null
    private val checkpoint=QueueCheckpoint(POSITION_STEP_MS)
    private var audioSettings=AudioSettings()
    private var autoplayRetryAt=0L
    private var destroyed=false
    private var restoreCompleted=false
    private var queueNeedsSelection=false
    private var queueRecoveryHasTracks=true
    private var pendingResumption:RestoredQueue?=null
    private var resumptionStartGeneration:Long?=null
    private val foregroundController=PlaybackForegroundController()
    private var foregroundCleanup:Job?=null
    private val offlineMode=MutableStateFlow(false)
    private lateinit var bitmapLoader:CoilBitmapLoader
    private val originIsland by lazy {
        OriginIslandExperimentalAdapter(
            context = this,
            initialEnabled = OriginIslandExperimentalAdapter.DEFAULT_ENABLED,
        )
    }
    private val detachingOffline=mutableMapOf<String,String>()
    private val checkpointPolling=MutableStateFlow(false)
    private val autoplayPolling=MutableStateFlow(false)
    private val wavePolling=MutableStateFlow(false)
    private val sourceRefreshVersion=MutableStateFlow(0L)
    private var interactionVersion=0L
    private var selectionVersion=0L
    private var explicitQueueBoundaryId:String?=null
    private var explicitQueueBoundaryIndex=-1
    private var explicitlySelectedQueue=false
    private var restartedSelectedTrack=false
    private data class HistorySeek(val index:Int,val earlySkip:Boolean,val selectedItem:Boolean)
    private var historySeek:HistorySeek?=null
    private var selectedRepeatId:String?=null
    private val isControllerRequest get()=::session.isInitialized && session.controllerForCurrentRequest!=null
    /** The controller that asked for the last play: a refusal is reported to it. */
    private var lastPlayController:MediaSession.ControllerInfo?=null
    private val selectionGate=PendingSelectionGate()
    private data class RestoredQueue(val items:List<MediaItem>,val index:Int,val position:Long,
        val shuffleOrder:IntArray?,val repeat:Int,val shuffled:Boolean,val needsSelection:Boolean,
        val wave: WaveQueueCheckpoint? = null)
    private val waveConfig = WaveRankingConfig()
    private val waveAccess by lazy {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WaveSourceAccess(deezer = true, audioSources = setOf("youtube", "soundcloud"))
        } else WaveSourceAccess()
    }
    private class WaveRun(val startedAt: Long, val engine: WaveRecommendations) {
        val played = ArrayDeque<WaveExposure>()
        val failed = mutableSetOf<String>()
        val failedRemote = mutableSetOf<String>()
        var pool = emptyList<WaveCandidate>()
        var poolItems = emptyMap<String, MediaItem>()
        var blocked = emptySet<Long>()
        var lastShown: String? = null
        var feedback = emptyList<WaveFeedback>()
        var feedbackWork: Job? = null
        var poolWork: Job? = null
        var fillWork: Job? = null
        var renewWork: Job? = null
        var nextAttempt = 0L
        var nextPool = 0L
        var networkFallback = false
        var waitingAfterFailure = false
    }
    private var waveRun: WaveRun? = null
    private var waveStarting: Job? = null
    private var waveNetwork = true
    private var waveTick: Job? = null
    private val waveRanker = WaveRanking(waveConfig, kotlin.random.Random.Default)

    override fun onCreate() {
        super.onCreate()
        bitmapLoader=CoilBitmapLoader(this,offline=offlineMode)
        setMediaNotificationProvider(SonethMediaNotificationProvider(this))
        setListener(object:MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                foregroundController.onMedia3ForegroundStartFailed()
                releaseTemporaryForeground()
            }
        })
        // The media client: no total call budget, a per-hop URL policy and the
        // headers the CDNs expect. The metadata client would cut a track off
        // in the middle, because Media3 reads the body through one call.
        val local=DefaultDataSource.Factory(this)
        // The cache key must not be the signed URL: every re-resolution signs
        // a new one, and the bytes that were already fetched would be
        // orphaned. The resolver puts the identity of the track into the data
        // spec, and the key factory turns it into the key.
        fun upstream()=DefaultDataSource.Factory(this,OkHttpDataSource.Factory(repository.network.mediaHttp))
        val fresh=DataSource.Factory {PlaybackDataSource(local,::upstream)}
        val source=DataSource.Factory {PlaybackDataSource(local) {
            CacheDataSource.Factory().setCache(app.audioCache)
            .setCacheKeyFactory {spec->streamingCacheKey(spec.key,spec.uri.toString())}
            .setUpstreamDataSourceFactory(upstream())
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)}}
        // Resolve a prepared item before the factory chooses its parser. The two
        // decks share immutable configuration; factory creation is serialized below.
        val loadErrors=DefaultLoadErrorHandlingPolicy()
        val formats=DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(loadErrors)
        val hlsFormats=HlsMediaSource.Factory(playbackHlsDataSources(fresh,source)).setLoadErrorHandlingPolicy(loadErrors)
        val waveLoadErrors = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
        }
        val waveFormats = DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(waveLoadErrors)
        val waveHls = HlsMediaSource.Factory(playbackHlsDataSources(fresh, source)).setLoadErrorHandlingPolicy(waveLoadErrors)
        val online=object:MediaSource.Factory by formats {
            override fun createMediaSource(item:MediaItem):MediaSource {
                val cache = item.localConfiguration?.tag as? WaveCache
                if (cache != null) {
                    val readOnly = DataSource.Factory {
                        CacheDataSource.Factory().setCache(app.audioCache).setCacheKeyFactory { cache.key }.createDataSource()
                    }
                    return DefaultMediaSourceFactory(readOnly).setLoadErrorHandlingPolicy(waveLoadErrors).createMediaSource(item)
                }
                if(item.localConfiguration?.uri?.scheme!="nedotify") {
                    val factory = if (item.waveRecording() == null) formats else waveFormats
                    return synchronized(factory) { factory.createMediaSource(item) }
                }
                return ResolvingMediaSource(item) {
                    resolvedOrigins.remove(it)
                    val track=repository.track(it.mediaId)?:throw SourceFailure("Трек отсутствует в библиотеке")
                    val retry=it.localConfiguration?.tag as? PlaybackSourceRetry
                    val waveAudio = it.localConfiguration?.tag as? WaveAudio
                    val resolved=if (waveAudio != null) {
                        if (offlineMode.value) throw SourceFailure("Удалённое аудио недоступно без сети")
                        val ready = waveAudio.route?.takeIf { route -> route.validUntilMs > System.currentTimeMillis() }?.stream
                        ready ?: repository.resolveWaveAudio(track, waveAccess.audioSources)
                            ?: throw SourceFailure("Маршрут волны недоступен")
                    } else if(retry?.pending?.compareAndSet(true,false)==true)
                        repository.recoverPlayback(track,retry.failedSource) else repository.resolve(track)
                    val origin=resolved.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                    if(origin!=null)resolvedOrigins.put(it,origin)
                    val hls=resolved.mimeType.equals("application/x-mpegURL",true)
                    val concrete=it.buildUpon().setUri(resolved.url.toUri()).setMimeType(resolved.mimeType)
                        .setCustomCacheKey(if(hls)null else track.id).build()
                    if (hls) {
                        val factory = if (waveAudio == null) hlsFormats else waveHls
                        synchronized(factory) { factory.createMediaSource(concrete) }
                    } else {
                        val factory = if (waveAudio == null) formats else waveFormats
                        synchronized(factory) { factory.createMediaSource(concrete) }
                    }
                }
            }
        }
        fun buildDeck()=ExoPlayer.Builder(this).setMediaSourceFactory(OfflineSources(online,{app.downloads},loadErrors)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(C.USAGE_MEDIA).build(),false)
            setHandleAudioBecomingNoisy(false);setWakeMode(C.WAKE_MODE_NETWORK)
        }
        decks=DualDeckPlayer(this,buildDeck(),buildDeck(),scope).apply {
            // A user action supersedes the running restore/autoplay/refresh requests.
            // It never cancels a queue selection: the queue the user asked for survives.
            onUserInteraction={interactionVersion++;restore?.cancel();recovery?.cancel();retryCount=0;decks.suppressPlaybackError(false)}
            // The environment changed or another controller paused: a play that is
            // already queued must not resume, but the pending selection is untouched.
            onPlaybackInterrupted={explicitPause->
                selectionGate.interruptPlay()
                if (explicitPause) waveStarting?.cancel()
                val controller=if(::session.isInitialized)session.controllerForCurrentRequest else null
                // The app controller records its pause when the user taps, before
                // the IPC. Media buttons, focus and noisy changes originate here.
                if(!explicitPause || controller==null || controller.packageName!=packageName || session.isMediaNotificationController(controller))
                    app.playbackStartIntent.interrupt()
            }
            onPlaybackRefused={reason->
                releaseTemporaryForeground()
                reportRefusal(reason)
            }
            onQueueSet={id,index,startPosition->
                restoreCompleted=true;setQueueRecovery(false);autoplayRetryAt=0L
                explicitQueueBoundaryId=id;explicitQueueBoundaryIndex=index
                historySeek=null
                selectedRepeatId=null
                explicitlySelectedQueue=isControllerRequest && pendingResumption==null && id.isNotBlank()
                restartedSelectedTrack=explicitlySelectedQueue && (startPosition==0L || startPosition==C.TIME_UNSET) &&
                    (player.currentPosition>=1_000L || player.playbackState==Player.STATE_ENDED) &&
                    player.currentMediaItem?.mediaId==id && history.restartSelectedTrack(id)
            }
            onSeekCommand={index,command->
                historySeek=null
                if(isControllerRequest) {
                    if(index==player.currentMediaItemIndex)history.invalidateEarlySkip()
                    else if(index in 0 until player.mediaItemCount) {
                        val next=command==Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM || command==Player.COMMAND_SEEK_TO_NEXT
                        historySeek=HistorySeek(index,next && player.isPlaying && player.playerError==null,
                            command==Player.COMMAND_SEEK_TO_MEDIA_ITEM)
                    }
                }
            }
            onRepeatModeCommand={mode->
                if (mode != Player.REPEAT_MODE_OFF && waveRun != null) stopWave()
                if(mode!=Player.REPEAT_MODE_ONE)selectedRepeatId=null
                else if(isControllerRequest && player.repeatMode!=Player.REPEAT_MODE_ONE)
                    selectedRepeatId=player.currentMediaItem?.mediaId
            }
            onQueueInstalled={items->
                val resumption=pendingResumption
                pendingResumption=null
                val startGeneration=items.playbackStartGeneration()
                if(resumption!=null && startGeneration!=null &&
                    resumption.items.playbackStartGeneration()==startGeneration &&
                    resumption.items.map(MediaItem::mediaId)==items.map(MediaItem::mediaId)) {
                    applyQueueModes(resumption)
                    restoreWaveState(resumption)
                    resumptionStartGeneration=startGeneration
                }
            }
            onQueueMediaSelected={
                if(queueNeedsSelection){setQueueRecovery(false);restoreCompleted=true}
            }
            onQueueMutation={selectionGate.queueChangeExecuted(session.controllerForCurrentRequest)}
            // The gate decides once per executed play; the decision is consumed.
            playRefusal={playWhenReady->
                lastPlayController=session.controllerForCurrentRequest
                val stale=selectionGate.evaluatePlay(playWhenReady,lastPlayController) ||
                    resumptionStartGeneration?.let {playWhenReady && !app.playbackStartIntent.permits(it)}==true
                if(playWhenReady)resumptionStartGeneration=null
                // An allowed play has no offender: the next refusal is broadcast.
                if(playWhenReady && queueNeedsSelection)SELECT_QUEUE_TRACK
                else {
                    if(!stale)lastPlayController=null
                    playbackRefusal(playWhenReady,stale)
                }
            }
            canStartPlayback={items->
                items.playbackStartGeneration()?.let(app.playbackStartIntent::permits)!=false &&
                    selectionGate.canStartPlayback(session.controllerForCurrentRequest)
            }
            onHandover={id->
                val chosenRepeat=consumeSelectedRepeat(id) && player.repeatMode==Player.REPEAT_MODE_ONE
                history.transition(id,completedPrevious=true,selectedByUser=chosenRepeat)
                if (waveRun != null) PlaybackDiagnostics.record("wave.handover", "id" to id)
                scope.launch { yield(); showWaveItem(player.currentMediaItem) }
                scheduleWave()
            }
            onStandbyError = { item ->
                val run = waveRun
                if (run != null && item.waveRecording() != null && item.mediaId != player.currentMediaItem?.mediaId) {
                    run.failed += item.mediaId
                    if (item.localConfiguration?.tag is WaveAudio) run.failedRemote += item.mediaId
                    scope.launch {
                        yield()
                        removeWaveUpcoming(run) { it.mediaId == item.mediaId }
                        scheduleWave()
                    }
                }
            }
            prepareForAudioFocus={
                val plan=foregroundController.prepareForAudioFocus(Build.VERSION.SDK_INT)
                if(plan.ready) {
                    true
                } else if(plan.startTemporaryForeground && startTemporaryForeground()) {
                    scheduleForegroundTimeout(plan.timeoutToken,plan.timeoutMs)
                    true
                } else {
                    false
                }
            }
            onFocusDenied={foregroundReady->
                releaseTemporaryForeground()
                val message=if(foregroundReady)"Аудиовыход занят. Повторите воспроизведение"
                    else "Откройте ${getString(ru.nedotify.app.R.string.app_name)}, чтобы возобновить воспроизведение"
                session.sendError(SessionError(SessionError.ERROR_INVALID_STATE,message))
            }
        }
        val sessionPlayer = object : androidx.media3.common.ForwardingPlayer(decks) {
            override fun seekToPrevious() {
                if (isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) && hasPreviousMediaItem()) {
                    seekToPreviousMediaItem()
                } else {
                    super.seekToPrevious()
                }
            }
        }
        session=MediaSession.Builder(this,sessionPlayer)
            .setBitmapLoader(bitmapLoader)
            .setSessionActivity(PendingIntent.getActivity(this,0,
                Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(object:MediaSession.Callback {
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun onPlayerCommandRequest(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,playerCommand:Int):Int {
                    // The command is enqueued now and executed after the queue is
                    // installed: the gate remembers it so an interruption that
                    // happens in between can refuse the stale play.
                    if(playerCommand==Player.COMMAND_PLAY_PAUSE) {
                        selectionGate.expectQueuedPlay(controller)
                        lastPlayController=controller
                    }
                    if(playerCommand==Player.COMMAND_CHANGE_MEDIA_ITEMS || playerCommand==Player.COMMAND_SET_MEDIA_ITEM)
                        selectionGate.expectQueueChange(controller)
                    return SessionResult.RESULT_SUCCESS
                }
                override fun onDisconnected(mediaSession:MediaSession,controller:MediaSession.ControllerInfo) {
                    // The controller is gone: the command it queued will never be
                    // executed, so it must not stay in the gate's ledger.
                    selectionGate.abandonCommands(controller)
                    if(lastPlayController==controller)lastPlayController=null
                }
                override fun onConnect(mediaSession:MediaSession,controller:MediaSession.ControllerInfo):MediaSession.ConnectionResult =
                    SessionAccessPolicy.buildConnectionResult(packageName,mediaSession,controller)

                override fun onMediaButtonEvent(mediaSession:MediaSession,controllerInfo:MediaSession.ControllerInfo,intent:Intent):Boolean {
                    if(!SessionAccessPolicy.canHandleMediaButtonEvent(this@PlaybackService,mediaSession,controllerInfo)) {
                        return true
                    }
                    return super.onMediaButtonEvent(mediaSession,controllerInfo,intent)
                }

                override fun onCustomCommand(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,command:SessionCommand,args:Bundle):ListenableFuture<SessionResult> {
                    val decision=SessionAccessPolicy.authorizeCustomCommand(packageName,mediaSession,controller,command,args)
                    return when(decision) {
                        CustomCommandDecision.Unsupported -> super.onCustomCommand(mediaSession,controller,command,args)
                        is CustomCommandDecision.Denied -> Futures.immediateFuture(SessionResult(decision.errorCode))
                        is CustomCommandDecision.Invalid -> Futures.immediateFuture(SessionResult(decision.errorCode))
                        is CustomCommandDecision.Allowed -> {
                            if (decision.action == START_WAVE_ACTION) return resolveFuture(controller,false) {
                                startWave(args.getLong(WAVE_GENERATION, app.playbackStartIntent.generation))
                                SessionResult(SessionResult.RESULT_SUCCESS)
                            }
                            val id=decision.trackId
                            val removeTrack=decision.action==REMOVE_TRACK_ACTION
                            val playNext=decision.action==PLAY_NEXT_ACTION
                            resolveFuture(controller,false) {
                                if (playNext) {
                                    val item = mediaItems(readQueue(listOf(id), 0).items).single()
                                    restore?.join()
                                    currentCoroutineContext().ensureActive()
                                    val wasEmpty = player.mediaItemCount == 0
                                    decks.enqueueNext(item)
                                    if (wasEmpty) setQueueRecovery(false)
                                    if (!queueNeedsSelection) restoreCompleted = true
                                    checkpointQueue()
                                    return@resolveFuture SessionResult(SessionResult.RESULT_SUCCESS)
                                }
                                if(removeTrack) {
                                    decks.removeTrackFromQueue(id)
                                    val closed=withTimeoutOrNull(10_000) {
                                        decks.awaitPendingDecoderCommands()
                                        app.downloads.offlineReads.awaitClosed(id)
                                        true
                                    } ?: false
                                    return@resolveFuture SessionResult(if(closed) SessionResult.RESULT_SUCCESS else SessionError.ERROR_IO)
                                }
                                val track=repository.dao.track(id)
                                val generation=repository.dao.download(id)?.generation
                                currentCoroutineContext().ensureActive()
                                interactionVersion++
                                if(generation!=null)detachingOffline[id]=generation
                                try {
                                    decks.detachOfflineSource(id,track?.let {trackMediaItem(it,null)})
                                    val closed=withTimeoutOrNull(10_000){
                                        decks.awaitPendingDecoderCommands()
                                        app.downloads.offlineReads.awaitClosed(id)
                                        true
                                    } ?: false
                                    if(!closed) {
                                        if(detachingOffline[id]==generation)detachingOffline.remove(id)
                                        sourceRefreshVersion.value++
                                        return@resolveFuture SessionResult(SessionError.ERROR_IO)
                                    }
                                    // Room's removing/new-generation emission normally clears the
                                    // fence immediately. If the caller abandons removal after the
                                    // acknowledgment, restore source eligibility after a bounded wait.
                                    scope.launch {delay(30_000);if(detachingOffline[id]==generation){detachingOffline.remove(id);sourceRefreshVersion.value++}}
                                    SessionResult(SessionResult.RESULT_SUCCESS)
                                } catch(error:Exception) {
                                    if(detachingOffline[id]==generation)detachingOffline.remove(id)
                                    sourceRefreshVersion.value++
                                    throw error
                                }
                            }
                        }
                    }
                }
                override fun onSetMediaItems(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,items:MutableList<MediaItem>,startIndex:Int,startPositionMs:Long):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val decision=SessionAccessPolicy.authorizeMediaItems(packageName,mediaSession,controller,items,allowEmpty=true)
                    when(decision) {
                        is MediaItemsDecision.Rejected -> {
                            session.sendError(controller,SessionError(decision.errorCode,decision.reason))
                            return Futures.immediateFailedFuture(SecurityException(decision.reason))
                        }
                        is MediaItemsDecision.Allowed -> {
                            // A new selection supersedes an older pending one; a transport command
                            // does not, so the pending selection is guarded by its own version.
                            interactionVersion++;selectionVersion++
                            waveStarting?.cancel(); stopWave()
                            restore?.cancel();recovery?.cancel();pendingSet?.cancel();retryCount=0;decks.cancelTransition(false)
                            pendingResumption=null
                            val generation=decision.startGeneration
                            return resolveFuture(controller,true,{generation?.let(app.playbackStartIntent::permits)!=false}) {
                                val selected=readQueue(decision.mediaIds,startIndex)
                                if (generation != null && decision.mediaIds.isNotEmpty() && !selected.keptRequestedStart)
                                    throw SourceFailure("Выбранный трек больше не доступен")
                                val resolved=mediaItems(selected.items).withPlaybackStartGeneration(generation)
                                MediaSession.MediaItemsWithStartPosition(resolved,selected.startIndex,
                                    if(selected.keptRequestedStart)startPositionMs else 0L)
                            }
                        }
                    }
                }
                override fun onAddMediaItems(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,items:MutableList<MediaItem>):ListenableFuture<MutableList<MediaItem>> {
                    val decision=SessionAccessPolicy.authorizeMediaItems(packageName,mediaSession,controller,items,allowEmpty=false)
                    when(decision) {
                        is MediaItemsDecision.Rejected -> {
                            session.sendError(controller,SessionError(decision.errorCode,decision.reason))
                            return Futures.immediateFailedFuture(SecurityException(decision.reason))
                        }
                        is MediaItemsDecision.Allowed -> {
                            interactionVersion++
                            selectionGate.queueChangeExecuted(controller)
                            return resolveFuture(controller,false) {mediaItems(readQueue(decision.mediaIds,0).items).toMutableList()}
                        }
                    }
                }
                override fun onPlaybackResumption(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,isForPlayback:Boolean):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val trust=SessionAccessPolicy.classifyController(packageName,mediaSession,controller)
                    if(!SessionAccessPolicy.canResumePlayback(trust)) {
                        val reason="Возобновление воспроизведения недоступно для этого контроллера"
                        session.sendError(controller,SessionError(SessionError.ERROR_PERMISSION_DENIED,reason))
                        return Futures.immediateFailedFuture(SecurityException(reason))
                    }
                    if(isForPlayback) {
                        interactionVersion++;selectionVersion++;restore?.cancel()
                    }
                    val generation=app.playbackStartIntent.generation
                    return resolveFuture(controller,isForPlayback,{app.playbackStartIntent.permits(generation)}) {
                        val saved=readRestoredQueue() ?: throw SourceFailure("Сохранённая очередь пуста")
                        currentCoroutineContext().ensureActive()
                        if(saved.needsSelection) {
                            if(isForPlayback)installRestoredQueue(saved)
                            throw SourceFailure(queueRecoveryNotice(saved.items.isNotEmpty()))
                        }
                        if(!isForPlayback) {
                            val previewItem=SessionAccessPolicy.sanitizeResumptionPreviewItem(saved.items[saved.index])
                            MediaSession.MediaItemsWithStartPosition(listOf(previewItem),0,saved.position)
                        } else {
                            val resumed=saved.copy(items=saved.items.withPlaybackStartGeneration(generation))
                            pendingResumption=resumed
                            MediaSession.MediaItemsWithStartPosition(resumed.items,resumed.index,resumed.position)
                        }
                    }
                }
                override fun onPlayerInteractionFinished(mediaSession:MediaSession,controllerInfo:MediaSession.ControllerInfo,commands:Player.Commands) {
                    selectionGate.finishCommands(controllerInfo)
                    if(commands.contains(Player.COMMAND_PREPARE)){retryCount=0;recovery?.cancel()}
                }
            }).build()
        decks.addListener(QueueCheckpointListener(::checkpointQueue))
        decks.addListener(object:Player.Listener {
            override fun onMediaItemTransition(item:MediaItem?,reason:Int) {
                if(replacingFailedSource)return
                PlaybackDiagnostics.record("transition","reason" to reason,"id" to item?.mediaId,
                    "index" to player.currentMediaItemIndex,"pwr" to player.playWhenReady,
                    "state" to player.playbackState,"route" to PlaybackDiagnostics.route())
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) app.playbackStartIntent.clearYouTubeFallback()
                recovery?.cancel();retryCount=0;decks.suppressPlaybackError(false)
                // The boundary belongs to the queue that set it: only the transition
                // that the set itself caused is an explicit queue boundary. A later,
                // unrelated transition to the same item is not a boundary - the listen
                // must not be split (P3-05).
                val newQueue=isExplicitQueueBoundary(reason,item?.mediaId,player.currentMediaItemIndex,
                    explicitQueueBoundaryId,explicitQueueBoundaryIndex)
                val manualSeek=historySeek?.takeIf {
                    reason==Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && it.index==player.currentMediaItemIndex
                }
                val queueSelection=newQueue && explicitlySelectedQueue
                val alreadyRestarted=newQueue && restartedSelectedTrack
                val chosenRepeat=reason==Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && consumeSelectedRepeat(item?.mediaId)
                if(item?.mediaId!=selectedRepeatId)selectedRepeatId=null
                explicitQueueBoundaryId=null;explicitQueueBoundaryIndex=-1
                explicitlySelectedQueue=false;restartedSelectedTrack=false;historySeek=null
                if(!decks.isHandover)history.transition(item?.mediaId,
                    reason==Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason==Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                    forceNewSession=!alreadyRestarted && (newQueue || reason!=Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED),
                    selectedByUser=queueSelection || manualSeek?.selectedItem==true || chosenRepeat,userSkippedPrevious=manualSeek?.earlySkip==true)
                showWaveItem(item)
                scheduleWave()
                syncOriginIsland()
            }
            override fun onIsPlayingChanged(isPlaying:Boolean) {
                PlaybackDiagnostics.record("isPlaying","value" to isPlaying,"state" to player.playbackState,
                    "pos" to player.currentPosition,"buffered" to player.bufferedPosition,
                    "pwr" to player.playWhenReady,"id" to player.currentMediaItem?.mediaId)
                history.playing(isPlaying)
                if(!isPlaying)sourceRefreshVersion.value++
                syncOriginIsland(isPlaying)
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                PlaybackDiagnostics.record("playWhenReady","value" to playWhenReady,"reason" to reason,
                    "state" to player.playbackState)
                if(!playWhenReady && reason==Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)recovery?.cancel()
                if (playWhenReady) scheduleWave()
            }
            override fun onEvents(player:Player,events:Player.Events) {
                updatePolling()
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) scheduleWave()
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled && waveRun != null) stopWave()
            }
            override fun onPlaybackStateChanged(state:Int) {
                PlaybackDiagnostics.record("state","value" to state,"pos" to player.currentPosition,
                    "buffered" to player.bufferedPosition,"pwr" to player.playWhenReady,
                    "id" to player.currentMediaItem?.mediaId)
                if(state==Player.STATE_READY){
                    app.playbackStartIntent.clearYouTubeFallback()
                    retryCount=0;decks.suppressPlaybackError(false)
                }
                if(state==Player.STATE_ENDED)history.checkpoint(true)
                if(state==Player.STATE_ENDED || state==Player.STATE_READY) scheduleWave()
            }
            override fun onPlayerError(error:PlaybackException) {
                history.invalidateEarlySkip()
                PlaybackDiagnostics.record("playerError","code" to error.errorCodeName,
                    "failure" to PlaybackDiagnostics.failureText(error),
                    "id" to player.currentMediaItem?.mediaId,"pwr" to player.playWhenReady,
                    "state" to player.playbackState,"pos" to player.currentPosition,
                    "retry" to retryCount,"route" to PlaybackDiagnostics.route())
                originIsland.onPlaybackError()
                val item=player.currentMediaItem
                if (item != null && item.waveRecording() != null && waveRun != null && decks.playWhenReady) {
                    failWaveItem(item)
                    return
                }
                val offline=item?.localConfiguration?.tag as? OfflineAsset
                if(offline!=null) {
                    if(offlinePackageReadFailed(error.errorCode)) {
                        val reason="Не удалось прочитать скачанный трек. Загрузите его повторно"
                        session.sendError(SessionError(SessionError.ERROR_IO,reason))
                        scope.launch {repository.dao.downloadState(offline.id,offline.generation,"failed",reason)}
                    } else reportPlaybackError(error)
                    return
                }
                val id=item?.mediaId
                if (id != null && generateSequence<Throwable>(error) { it.cause }.take(12).any { it is YouTubeGuestAudioUnavailable }) {
                    app.playbackStartIntent.takeYouTubeFallback(id)?.let { app.uiEvents.openYouTubeOriginal.tryEmit(it) }
                    reportPlaybackError(error)
                    return
                }
                // A self-healing error must not be shown: the automatic recovery runs
                // first and reports the failure only when it does not help.
                if(item==null || id==null ||
                    !shouldRetryRemoteSource(error.errorCode) || retryCount>=1 || !player.playWhenReady) {
                    reportPlaybackError(error);return
                }
                retryCount++
                decks.suppressPlaybackError(true)
                val position=player.currentPosition;val index=player.currentMediaItemIndex
                val failedSource=resolvedOrigins.remove(item)
                PlaybackDiagnostics.record("retry.start","id" to id,"index" to index,"pos" to position,"source" to failedSource)
                recovery=scope.launch {
                    // The self-healing path runs exactly when something has already
                    // gone wrong: no exception may escape into the app's crash handler.
                    try {
                        yield()
                        if(!destroyed&&player.currentMediaItem==item &&
                            player.currentMediaItemIndex==index && player.playWhenReady) {
                            decks.cancelTransition()
                            if(item.localConfiguration?.uri?.scheme=="nedotify") {
                                val replacement=item.buildUpon().setTag(PlaybackSourceRetry(failedSource)).build()
                                replacingFailedSource=true
                                try {
                                    player.replaceFailedSource(index,position,replacement)
                                } finally {
                                    replacingFailedSource=false
                                }
                            } else {
                                player.seekTo(index,position)
                                player.prepare()
                            }
                        } else PlaybackDiagnostics.record("retry.skipped","id" to id,
                            "current" to player.currentMediaItem?.mediaId,"pwr" to player.playWhenReady,
                            "index" to player.currentMediaItemIndex,"destroyed" to destroyed)
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception) {
                        // The recovery did not help: the failure is reported like any
                        // other playback error.
                        decks.suppressPlaybackError(false);reportPlaybackError(error)
                    }
                }
            }
        })
        val restoreVersion=selectionVersion
        restore=scope.launch {
            try {
                val applied=guardedPlaybackMutation(
                    prepare={
                        app.awaitUiBootstrap()
                        offlineMode.value=repository.preferences.appearance.first().offline
                        readRestoredQueue()
                    },
                    stillCurrent={restoreVersion==selectionVersion && player.mediaItemCount==0},
                    apply={saved->if(saved!=null) {
                        installRestoredQueue(saved)
                        sourceRefreshVersion.value++
                    }})
                if(applied && !queueNeedsSelection)restoreCompleted=true
            } catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(restoreVersion==selectionVersion && !destroyed)
                    session.sendError(SessionError(SessionError.ERROR_IO,"Не удалось восстановить очередь"))
            }
        }
        scope.launch {checkpointPolling.collectLatest {playing->if(playing)while(isActive) {
            delay(5000)
            if(player.isPlaying){history.checkpoint();checkpointQueue()}
        }}}
        scope.launch { wavePolling.collectLatest { enabled ->
            if (enabled) while (isActive) {
                delay(1_500)
                scheduleWave()
            }
        } }
        launchReady {repository.audioSettings.settings.collect {settings->
            if(settings.autoplay!=audioSettings.autoplay)autoplayRetryAt=0L
            audioSettings=settings;decks.configure(settings.copy(autoplay=settings.autoplay || waveRun != null));updatePolling()
            PlaybackDiagnostics.record("settings","crossfade" to settings.crossfadeSeconds,
                "autoplay" to settings.autoplay,"eq" to settings.eqEnabled,"quality" to settings.quality)
        }}
        scope.launch {autoplayPolling.collectLatest {enabled->if(enabled)while(isActive) {
            delay(2000)
            if(waveRun != null || !audioSettings.autoplay || !decks.playWhenReady || player.mediaItemCount==0 ||
                player.playerError!=null || (!player.isPlaying && player.playbackState!=Player.STATE_ENDED) ||
                player.repeatMode!=Player.REPEAT_MODE_OFF || SystemClock.elapsedRealtime()<autoplayRetryAt)continue
            // Use traversal order rather than numeric index: shuffling can end on any item.
            val timeline=player.currentTimeline
            if(timeline.isEmpty)continue
            val next=timeline.getNextWindowIndex(player.currentMediaItemIndex,Player.REPEAT_MODE_OFF,player.shuffleModeEnabled)
            if(next!=C.INDEX_UNSET && timeline.getNextWindowIndex(next,Player.REPEAT_MODE_OFF,player.shuffleModeEnabled)!=C.INDEX_UNSET)continue
            val ids=(0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}
            val requestVersion=interactionVersion
            try {
                val recommendations=repository.flowCandidates(ids.toSet(),12)
                ensureActive()
                fun stillCurrent()=requestVersion==interactionVersion && audioSettings.autoplay && decks.playWhenReady &&
                    player.repeatMode==Player.REPEAT_MODE_OFF &&
                    player.playerError==null && (player.isPlaying || player.playbackState==Player.STATE_ENDED) &&
                    (0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}==ids
                if(stillCurrent()) {
                    val additions=recommendations.filterNot {it.id in ids}.distinctBy {it.id}
                    guardedPlaybackMutation(
                        prepare={mediaItems(repository.persistAutoplayQueue(additions))},
                        stillCurrent=::stillCurrent,
                        apply={prepared->
                            val items=prepared.filterNot {DeletedTracks.isDeleted(it.mediaId)}
                            if(items.isEmpty()) {
                                autoplayRetryAt=SystemClock.elapsedRealtime()+30_000
                                decks.finishIfEnded()
                            } else {
                                val ended=player.playbackState==Player.STATE_ENDED
                                decks.appendMediaItems(items)
                                if(ended && decks.playWhenReady) {
                                    decks.seekTo(ids.size,0L);decks.prepare()
                                }
                            }
                        })
                }
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {autoplayRetryAt=SystemClock.elapsedRealtime()+30_000}
        }}}
        launchReady {
            var previousOffline:Boolean?=null
            val completed=repository.dao.downloads().map {rows->rows.mapNotNull {row->
                row.download.takeIf {it.state=="complete" && it.uri.isNotBlank()}?.let {OfflineAsset(it.trackId,it.uri,it.mimeType,it.generation)}
            }.associateBy {it.id}}.distinctUntilChanged()
            combine(repository.preferences.appearance.map {it.offline}.distinctUntilChanged().onEach {offlineMode.value=it},completed,sourceRefreshVersion) {offline,assets,_->offline to assets}
                .collectLatest {(offline,assets)->
                    detachingOffline.entries.removeAll {entry->assets[entry.key]?.generation!=entry.value}
                    waveRun?.let { run ->
                        if (offline && previousOffline != true) waveOffline(run, stopCurrent = true)
                        if (!offline && previousOffline == true) { run.networkFallback = !waveNetwork; run.nextAttempt = 0 }
                        previousOffline = offline
                        scheduleWave()
                        return@collectLatest
                    }
                    if(offline && previousOffline!=true) {
                        // Stop an already-open remote/HLS loader before any Room await. A
                        // paused ExoPlayer may keep buffering; stop retains its queue/position.
                        val current=player.currentMediaItem
                         val remoteOpen=current!=null && current.localConfiguration?.tag !is OfflineAsset &&
                             current.localConfiguration?.uri?.scheme !in listOf("content","file")
                         if(previousOffline==false || remoteOpen) {
                             interactionVersion++;decks.cancelTransition()
                         }
                         if(remoteOpen) {decks.pause();decks.stop()}
                    }
                    if(!offline && previousOffline==true)autoplayRetryAt=0L
                    previousOffline=offline
                    try {refreshQueueSources(offline,assets)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception) {
                        if(offline)decks.pause()
                        session.sendError(SessionError(SessionError.ERROR_IO,"Не удалось обновить доступность скачанной музыки"))
                    }
                }
        }
        launchReady { observeWaveNetwork() }
        launchReady {
            repository.dao.observeWaveBlocked().collect { rows ->
                val run = waveRun ?: return@collect
                run.blocked = rows.mapTo(mutableSetOf()) { it.id }
                removeWaveUpcoming(run) { it.waveRecording() in run.blocked }
                if (player.currentMediaItem?.waveRecording() in run.blocked && decks.playWhenReady) scheduleWave()
            }
        }
    }
    private fun updatePolling() {
        checkpointPolling.value=player.isPlaying
        wavePolling.value=waveRun != null && decks.playWhenReady
        autoplayPolling.value=waveRun == null && audioSettings.autoplay && decks.playWhenReady &&
            (player.isPlaying || player.playbackState==Player.STATE_ENDED)
    }

    private fun newWave(startedAt: Long) = WaveRun(startedAt, WaveRecommendations(repository, waveAccess,
        downloadedBytes = { app.downloads.storage.bytes(it) }, cacheRoutes = ::completeWaveCache, config = waveConfig))

    private fun completeWaveCache(): Map<String, String> {
        val cache = app.audioCache
        return cache.keys.asSequence().filter { key ->
            key.indexOf('|') == 64 && ContentMetadata.getContentLength(cache.getContentMetadata(key)).let { length ->
                length > 0 && cache.isCached(key, 0, length)
            }
        }.sorted().associateBy { it.substring(0, 65) }
    }

    private suspend fun startWave(generation: Long) {
        waveRun?.let {
            if (app.playbackStartIntent.permits(generation)) { decks.prepare(); decks.play(); scheduleWave() }
            return
        }
        waveStarting?.cancel()
        waveStarting = currentCoroutineContext()[Job]
        val request = ++selectionVersion
        interactionVersion++
        restore?.cancel(); recovery?.cancel(); pendingSet?.cancel()
        val run = newWave(System.currentTimeMillis())
        try {
            refreshWavePool(run)
            val seed = player.currentMediaItem?.mediaId?.let { repository.track(it) }
            val local = selectWavePool(run, WaveSelection(blocked = run.blocked), 2)
            val items = if (local.isNotEmpty()) local else {
                val candidates = run.engine.next(WaveSelection(blocked = run.blocked), 1, seed,
                    cacheOnly = !waveNetwork || offlineMode.value)
                prepareWaveItems(candidates)
            }
            currentCoroutineContext().ensureActive()
            if (request != selectionVersion || !app.playbackStartIntent.permits(generation)) return
            if (items.isEmpty()) throw SourceFailure("Для «Моей волны» нет доступных треков. Добавьте музыку или проверьте сеть")
            waveRun = run
            observeWaveFeedback(run)
            restoreCompleted = true
            setQueueRecovery(false)
            publishSessionExtras()
            decks.configure(audioSettings.copy(autoplay = true))
            decks.cancelTransition()
            player.shuffleModeEnabled = false
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.setMediaItems(items, 0, 0L)
            decks.prepare()
            if (app.playbackStartIntent.permits(generation)) decks.play()
            checkpointQueue(true)
            scheduleWave()
        } finally {
            if (waveStarting === currentCoroutineContext()[Job]) waveStarting = null
        }
    }

    private fun stopWave() {
        val old = waveRun ?: return
        waveRun = null
        old.fillWork?.cancel(); old.poolWork?.cancel(); old.renewWork?.cancel(); old.feedbackWork?.cancel(); waveTick?.cancel()
        decks.configure(audioSettings)
        publishSessionExtras()
        updatePolling()
    }

    private suspend fun refreshWavePool(run: WaveRun) {
        val pool = run.engine.emergencyPool()
        val items = mediaItems(pool.map(WaveCandidate::track)).associateBy(MediaItem::mediaId)
        run.pool = pool.filter { candidate ->
            items[candidate.track.id]?.let { item ->
                candidate.route?.source != "offline" || item.localConfiguration?.tag is OfflineAsset
            } == true
        }
        run.poolItems = items
        run.blocked = repository.dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id }
        run.nextPool = SystemClock.elapsedRealtime() + 30_000L
    }

    private fun waveSelection(run: WaveRun): WaveSelection {
        val queued = (player.currentMediaItemIndex + 1 until player.mediaItemCount).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            item.waveRecording()?.let { WaveExposure(it, item.waveArtist(), item.waveGroups()) }
        }
        return WaveSelection(run.played.toList(), queued, run.blocked, run.feedback)
    }

    private fun observeWaveFeedback(run: WaveRun) {
        run.feedbackWork = scope.launch {
            try {
                repository.dao.observeWaveFeedback(run.startedAt).collect { rows ->
                    run.feedback = rows.mapNotNull { row ->
                        WaveEventKind.entries.firstOrNull { it.name == row.kind }?.let { kind ->
                            WaveFeedback(row.recordingId, row.artistKey, kind, row.atMs, row.listenedMs)
                        }
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось прочитать сигналы волны") }
        }
    }

    private fun selectWavePool(run: WaveRun, selection: WaveSelection, count: Int): List<MediaItem> {
        val eligible = run.pool.filterNot { it.track.id in run.failed || DeletedTracks.isDeleted(it.track.id) }
        val chosen = waveRanker.next(eligible, selection, System.currentTimeMillis(), count).toMutableList()
        while (chosen.size < count) {
            val current = selection.copy(queued = selection.queued + chosen.map(WaveCandidate::exposure))
            val candidate = waveEmergency(eligible, current, run.failed, waveConfig) ?: break
            chosen += candidate
        }
        return chosen.mapNotNull { row -> run.poolItems[row.track.id]?.markWave(row.recordingId, row.artistKey,
            row.waveTrace(), row.route, row.relatedArtists) }
    }

    private suspend fun prepareWaveItems(candidates: List<WaveCandidate>): List<MediaItem> {
        val tracks = repository.persistAutoplayQueue(candidates.map(WaveCandidate::track))
        val byId = candidates.associateBy { it.track.id }
        return mediaItems(tracks).mapNotNull { item ->
            val row = byId[item.mediaId] ?: return@mapNotNull null
            val route = row.route?.takeIf { it.validUntilMs > System.currentTimeMillis() } ?: return@mapNotNull null
            if (route.source == "offline" && item.localConfiguration?.tag !is OfflineAsset) return@mapNotNull null
            val base = if (route.stream == null) item else trackMediaItem(row.track)
            base.markWave(row.recordingId, row.artistKey, row.waveTrace(), route, row.relatedArtists)
        }
    }

    private fun showWaveItem(item: MediaItem?) {
        val run = waveRun ?: return
        val recording = item?.waveRecording() ?: return
        val occurrence = item.waveOccurrence() ?: return
        if (run.lastShown == occurrence) return
        run.lastShown = occurrence
        run.played.addLast(WaveExposure(recording, item.waveArtist(), item.waveGroups()))
        if (run.played.size > waveConfig.recordingWindow) run.played.removeFirst()
        val time = System.currentTimeMillis()
        app.ioScope.launch {
            try { repository.dao.insertWaveEvent(WaveEvent("show:$occurrence", recording, item.mediaId, null, WaveEventKind.SHOW.name, time)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось записать показ трека волны") }
        }
    }

    private fun removeWaveUpcoming(run: WaveRun, remove: (MediaItem) -> Boolean) {
        if (waveRun !== run) return
        for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            val item = player.getMediaItemAt(index)
            if (item.waveRecording() != null && remove(item)) player.removeMediaItem(index)
        }
    }

    private fun waveOffline(run: WaveRun, stopCurrent: Boolean) {
        run.networkFallback = true
        run.fillWork?.cancel(); run.renewWork?.cancel()
        removeWaveUpcoming(run) { it.localConfiguration?.tag is WaveAudio }
        val item = player.currentMediaItem
        if (stopCurrent && item?.localConfiguration?.tag is WaveAudio) {
            player.stop()
            if (decks.playWhenReady) {
                run.waitingAfterFailure = true
                scheduleWave()
            }
        }
    }

    private fun failWaveItem(item: MediaItem) {
        val run = waveRun ?: return
        decks.suppressPlaybackError(true)
        run.failed += item.mediaId
        if (item.localConfiguration?.tag is WaveAudio) {
            run.failedRemote += item.mediaId
            run.nextAttempt = SystemClock.elapsedRealtime() + 25_000L
            run.networkFallback = run.pool.any { it.track.id !in run.failed && it.recordingId !in run.blocked }
            run.fillWork?.cancel()
            scope.launch {
                yield()
                if (waveRun === run && run.networkFallback) removeWaveUpcoming(run) { it.localConfiguration?.tag is WaveAudio }
            }
        }
        run.waitingAfterFailure = true
        scheduleWave()
    }

    private fun scheduleWave() {
        val run = waveRun ?: return
        if (waveTick?.isActive == true) return
        waveTick = scope.launch {
            yield()
            if (waveRun !== run || player.mediaItemCount == 0) return@launch
            advanceWave(run)
        }
    }

    private fun advanceWave(run: WaveRun) {
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed >= run.nextPool && run.poolWork?.isActive != true) {
            run.poolWork = scope.launch {
                run.nextPool = SystemClock.elapsedRealtime() + 30_000L
                try { refreshWavePool(run); scheduleWave() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось обновить резерв волны") }
            }
        }
        if (!decks.playWhenReady || player.shuffleModeEnabled || player.repeatMode != Player.REPEAT_MODE_OFF) return
        decks.trimWaveHistory(waveConfig.recordingWindow)
        val ended = player.playbackState == Player.STATE_ENDED
        val skip = run.waitingAfterFailure || player.currentMediaItem?.waveRecording() in run.blocked
        val remote = waveNetwork && !offlineMode.value
        if (run.networkFallback && remote && elapsed >= run.nextAttempt) run.networkFallback = false
        val canFetch = remote && !run.networkFallback && elapsed >= run.nextAttempt
        if (canFetch) renewWaveRoutes(run)
        fun ahead() = (player.mediaItemCount - player.currentMediaItemIndex - 1).coerceAtLeast(0)
        val targetLocal = if (canFetch && !skip && !ended) 1 else 2
        if (ahead() < targetLocal) {
            val items = selectWavePool(run, waveSelection(run), targetLocal - ahead())
            if (items.isNotEmpty()) decks.appendMediaItems(items)
        }
        if ((skip || ended) && ahead() > 0 && decks.playWhenReady) {
            run.waitingAfterFailure = false
            decks.cancelTransition()
            player.seekTo(player.currentMediaItemIndex + 1, 0L)
            player.prepare()
        }
        if (!canFetch || ahead() >= 2 || run.fillWork?.isActive == true) return
        run.fillWork = scope.launch {
            try {
                val seed = player.currentMediaItem?.mediaId?.let { repository.track(it) }
                val chosen = run.engine.next(waveSelection(run), (2 - ahead()).coerceAtLeast(0), seed)
                ensureActive()
                if (waveRun !== run || !decks.playWhenReady || !waveNetwork || offlineMode.value) return@launch
                val prepared = prepareWaveItems(chosen).associateBy(MediaItem::mediaId)
                ensureActive()
                if (waveRun !== run || !decks.playWhenReady || !waveNetwork || offlineMode.value) return@launch
                val add = eligibleWaveChoice(chosen.filter { it.track.id in prepared && it.track.id !in run.failed &&
                    !DeletedTracks.isDeleted(it.track.id) }, waveSelection(run), System.currentTimeMillis(),
                    (2 - ahead()).coerceAtLeast(0), waveConfig).mapNotNull { prepared[it.track.id] }
                val needsAdvance = run.waitingAfterFailure || player.playbackState == Player.STATE_ENDED
                if (add.isNotEmpty()) {
                    decks.appendMediaItems(add)
                    if (needsAdvance && decks.playWhenReady) {
                        run.waitingAfterFailure = false
                        player.seekTo(player.currentMediaItemIndex + 1, 0L); player.prepare()
                    }
                } else run.nextAttempt = SystemClock.elapsedRealtime() + 15_000L
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { run.nextAttempt = SystemClock.elapsedRealtime() + 15_000L }
        }
    }

    private fun renewWaveRoutes(run: WaveRun) {
        if (run.renewWork?.isActive == true) return
        val now = System.currentTimeMillis()
        val expiring = (player.currentMediaItemIndex + 1 until player.mediaItemCount).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            val tag = item.localConfiguration?.tag as? WaveAudio ?: return@mapNotNull null
            val route = tag.route ?: return@mapNotNull null
            if (route.validUntilMs - now <= 8_000L) Triple(item, tag, route) else null
        }
        if (expiring.isEmpty()) return
        run.renewWork = scope.launch {
            for ((item, tag, route) in expiring) {
                val stream = try {
                    val track = repository.track(item.mediaId)
                    track?.let { repository.resolveWaveAudio(it, setOf(route.source)) }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                if (waveRun !== run || !waveNetwork || offlineMode.value || run.networkFallback) return@launch
                val checkedAt = System.currentTimeMillis()
                val validUntil = stream?.let { if (it.expiresAt > 0) it.expiresAt - 5_000L else checkedAt + 30_000L }
                if (stream != null && validUntil != null && validUntil > checkedAt) {
                    tag.route = route.copy(validUntilMs = validUntil, stream = stream)
                } else if (route.validUntilMs <= checkedAt) {
                    run.failed += item.mediaId
                    run.failedRemote += item.mediaId
                    removeWaveUpcoming(run) { it.localConfiguration?.tag === tag }
                    scheduleWave()
                }
            }
        }
    }

    private suspend fun observeWaveNetwork() {
        val manager = getSystemService(ConnectivityManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        callbackFlow {
            fun publish() {
                val caps = manager.getNetworkCapabilities(manager.activeNetwork)
                trySend(!power.isDeviceIdleMode && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            }
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = publish()
                override fun onLost(network: Network) = publish()
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = publish()
            }
            val idle = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = publish()
            }
            manager.registerDefaultNetworkCallback(callback)
            ContextCompat.registerReceiver(this@PlaybackService, idle, IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            publish()
            awaitClose { unregisterReceiver(idle); manager.unregisterNetworkCallback(callback) }
        }.distinctUntilChanged().collect { connected ->
            waveNetwork = connected
            waveRun?.let { run ->
                if (!connected) waveOffline(run, stopCurrent = false) else {
                    run.networkFallback = false
                    run.nextAttempt = 0L
                    run.failed.removeAll(run.failedRemote); run.failedRemote.clear()
                }
                scheduleWave()
            }
        }
    }
    private fun launchReady(block:suspend CoroutineScope.()->Unit)=scope.launch {
        try {app.awaitUiBootstrap();block()}
        catch(cancelled:CancellationException){throw cancelled}
        catch(error:Exception) {
            android.util.Log.e("NeDotify","Playback dependencies could not be initialized",error)
            if(!destroyed)session.sendError(SessionError(SessionError.ERROR_IO,"Не удалось открыть библиотеку для плеера. Повторите действие"))
        }
    }
    private suspend fun refreshQueueSources(offline:Boolean,assets:Map<String,OfflineAsset>) {
        // Do not drop a persistent download-state change merely because a seek/pause raced
        // its lookup: retry against the latest queue, while collectLatest cancels stale assets.
        while(currentCoroutineContext().isActive && player.mediaItemCount>0) {
            val requestVersion=interactionVersion
            val ids=(0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}
            val applied=guardedPlaybackMutation(
                prepare={mediaItems(repository.queueTracks(ids).values.toList()).associateBy {it.mediaId}},
                stillCurrent={requestVersion==interactionVersion &&
                    (0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}==ids},
                apply={refreshed->
                    val index=player.currentMediaItemIndex;val position=player.currentPosition;val intent=player.playWhenReady
                    val currentAsset=player.currentMediaItem?.localConfiguration?.tag as? OfflineAsset
                    val includeCurrent=offline || !player.isPlaying || (currentAsset!=null && assets[currentAsset.id]!=currentAsset)
                    val items=(0 until player.mediaItemCount).map(player::getMediaItemAt)
                    val comparable=items.map {
                        if(it.localConfiguration?.tag is PlaybackSourceRetry)it.buildUpon().setTag(null).build() else it
                    }
                    val replacements=planQueueSourceRefresh(comparable,refreshed,index,includeCurrent) {it.mediaId}
                    if(replacements.isNotEmpty()) {
                        decks.cancelTransition()
                        val wasPrepared=player.playbackState!=Player.STATE_IDLE
                        val order=DualDeckPlayer.shuffleTraversal(player)
                        replacements.forEach {player.replaceMediaItem(it.index,it.item)}
                        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order,0L))
                        if(replacements.any {it.index==index}) {
                            player.seekTo(index,position)
                            if(wasPrepared || intent)player.prepare()
                            player.playWhenReady=intent
                        }
                    }
                    val current=player.currentMediaItem
                    if(offline && current?.localConfiguration?.tag !is OfflineAsset &&
                        current?.localConfiguration?.uri?.scheme !in listOf("content","file"))decks.pause()
                })
            if(applied)return
            delay(50)
        }
    }
    private suspend fun readQueue(ids:List<String>,start:Int):QueueSelection<Track> = withContext(Dispatchers.IO) {
        selectQueue(ids,repository.queueTracks(ids),start)
    }
    private suspend fun readRestoredQueue():RestoredQueue? {
        val snapshot=QueueSnapshotCodec.decode(repository.preferences.queue()) ?: return null
        val ids=snapshot.ids
        if(ids.isEmpty())return null
        val selected=withContext(Dispatchers.IO) {selectRestoredQueue(snapshot,repository.queueTracks(ids))}
        val remap=selected.originalIndices.withIndex().associate {it.value to it.index}
        val order=snapshot.shuffleOrder.takeIf {it.sorted()==ids.indices.toList()}?.mapNotNull(remap::get)?.toIntArray()
        val items = mediaItems(selected.items)
        val marked = if (snapshot.wave == null || !selected.keptRequestedStart) items else {
            val cached = withContext(Dispatchers.IO) { completeWaveCache() }
            items.zip(selected.items).map { (item, track) ->
                val link = repository.dao.waveRecordingLink(track.id)
                val id = link?.recordingId ?: repository.dao.registerWaveRecording(track, snapshot.wave.startedAt)
                val key = cached[mediaNamespace(track.id)]
                val route = key?.let { WavePlaybackRoute("cache", Long.MAX_VALUE, true, cacheKey = it) }
                item.markWave(id, HomeRecordingIdentity.artistKey(track), snapshot.wave.explanations[track.id].orEmpty(), route)
            }
        }
        return RestoredQueue(marked,selected.startIndex,
            if(selected.keptRequestedStart)snapshot.positionMs else 0,
            order,snapshot.repeat,snapshot.shuffle,!selected.keptRequestedStart,
            snapshot.wave.takeIf { selected.keptRequestedStart })
    }
    private fun consumeSelectedRepeat(id:String?):Boolean {
        val selected=id!=null && id==selectedRepeatId
        selectedRepeatId=null
        return selected
    }

    private fun installRestoredQueue(saved:RestoredQueue) {
        setQueueRecovery(saved.needsSelection,saved.items.isNotEmpty())
        restoreWaveState(saved)
        if(saved.items.isNotEmpty())player.setMediaItems(saved.items,saved.index,saved.position)
        applyQueueModes(saved)
    }

    private fun restoreWaveState(saved: RestoredQueue) {
        val checkpoint = saved.wave ?: return
        if (waveRun != null) return
        val run = newWave(checkpoint.startedAt)
        saved.items.take(saved.index + 1).takeLast(waveConfig.recordingWindow).forEach { item ->
            item.waveRecording()?.let { run.played.addLast(WaveExposure(it, item.waveArtist())) }
        }
        run.lastShown = saved.items.getOrNull(saved.index)?.waveOccurrence()
        waveRun = run
        observeWaveFeedback(run)
        decks.configure(audioSettings.copy(autoplay = true))
        publishSessionExtras()
        scope.launch {
            yield()
            // After a process restart, signed URLs are gone. Only the current item
            // may re-resolve lazily; refill replaces unresolved upcoming slots.
            removeWaveUpcoming(run) { (it.localConfiguration?.tag as? WaveAudio)?.route == null &&
                it.localConfiguration?.tag is WaveAudio }
            scheduleWave()
        }
    }
    private fun applyQueueModes(saved:RestoredQueue) {
        saved.shuffleOrder?.let {player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(it,0L))}
        player.repeatMode=saved.repeat
        player.shuffleModeEnabled=saved.shuffled
    }
    private fun queueRecoveryNotice(hasTracks:Boolean):String =
        if(hasTracks)SELECT_QUEUE_TRACK else "Треки из сохранённой очереди недоступны. Выберите музыку заново"

    private fun setQueueRecovery(needsSelection:Boolean,hasTracks:Boolean=true) {
        if(queueNeedsSelection==needsSelection)return
        queueNeedsSelection=needsSelection
        queueRecoveryHasTracks = hasTracks
        publishSessionExtras()
    }

    private fun publishSessionExtras() {
        session.setSessionExtras(Bundle().apply {
            if(queueNeedsSelection)putString(QUEUE_RECOVERY_NOTICE,queueRecoveryNotice(queueRecoveryHasTracks))
            putBoolean(WAVE_ACTIVE, waveRun != null)
        })
    }
    private fun <T> resolveFuture(
        controller:MediaSession.ControllerInfo,replacesQueue:Boolean,
        permitsPlayback:()->Boolean={true},block:suspend ()->T,
    ):ListenableFuture<T> {
        val future=SettableFuture.create<T>()
        // A pending selection is guarded by the selection version: only a newer
        // selection supersedes it. A transport command never does.
        val requestVersion=selectionVersion
        val job=scope.launch(start=CoroutineStart.LAZY) {
            try {
                app.awaitUiBootstrap()
                val result=block();ensureActive()
                if(replacesQueue && requestVersion!=selectionVersion) {selectionGate.fail(future);future.cancel(false)} else future.set(result)
            }
            catch(cancelled:CancellationException) {
                // The selection was abandoned: the controller must learn that the queue
                // it asked for will not be installed. A superseded selection is not an
                // error: the newer one takes its place.
                if(replacesQueue && requestVersion==selectionVersion && scope.isActive)
                    session.sendError(controller,SessionError(SessionError.ERROR_INVALID_STATE,"Не удалось подготовить очередь. Повторите выбор трека"))
                if(replacesQueue)selectionGate.fail(future)
                future.cancel(false);throw cancelled
            }
            catch(error:Exception) {
                // A raw exception message is never forwarded: it can carry a URL, a
                // file path or a SQL fragment. Only the app's own text is shown.
                session.sendError(controller,SessionError(SessionError.ERROR_BAD_VALUE,
                    failureText(error,"Не удалось подготовить очередь. Повторите выбор трека")))
                if(replacesQueue)selectionGate.fail(future)
                future.setException(error)
            }
        }
        if(replacesQueue){pendingSet=job;selectionGate.begin(future,controller,permitsPlayback=permitsPlayback)}
        future.addListener({
            if(future.isCancelled){if(replacesQueue)selectionGate.fail(future);job.cancel()}
            if(replacesQueue)selectionGate.complete(future)
        },MoreExecutors.directExecutor())
        job.invokeOnCompletion {cause->if(cause is CancellationException)future.cancel(false)}
        job.start()
        return future
    }
    /** The failure is reported only when no automatic recovery can hide it. */
    private fun reportPlaybackError(error:PlaybackException) {
        decks.suppressPlaybackError(false)
        // Send a plain string as well: a remote controller need not reconstruct
        // the app-specific exception class when Media3 parcels the cause chain.
        mediaSessionError(error)?.let {session.sendError(SessionError(SessionError.ERROR_IO,it))}
    }
    /**
     * The refusal is reported to the controller that asked for the play; the
     * other controllers are not told about a command they did not send.
     */
    private fun reportRefusal(reason:String) {
        val controller=lastPlayController
        lastPlayController=null
        val error=SessionError(SessionError.ERROR_INVALID_STATE,reason)
        if(controller!=null&&session.connectedControllers.any {it==controller}) {
            val delivered=runCatching {session.sendError(controller,error)}.isSuccess
            if(delivered)return
        }
        runCatching {session.sendError(error)}
    }
    private suspend fun mediaItems(tracks:List<Track>):List<MediaItem> {
        val completed=tracks.map {it.id}.chunked(900).flatMap {repository.dao.completedDownloads(it)}.associateBy {it.trackId}
        if(completed.isNotEmpty())withContext(Dispatchers.IO){app.downloads.storage}
        return tracks.map {trackMediaItem(it,completed[it.id]?.takeUnless {row->detachingOffline[it.id]==row.generation})}
    }
    private fun checkpointQueue(force:Boolean=false) {
        if(!restoreCompleted)return
        val snapshot=currentQueueSnapshot()
        if(!checkpoint.shouldWrite(snapshot,force))return
        app.saveQueue(QueueSnapshotCodec.encode(snapshot))
    }
    private fun currentQueueSnapshot():QueueSnapshot {
        val ids=(0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}
        val order=player.shuffleOrder
        val shuffled=mutableListOf<Int>();var index=order.firstIndex
        while(index!=C.INDEX_UNSET && shuffled.size<player.mediaItemCount){shuffled+=index;index=order.getNextIndex(index)}
        return QueueSnapshot(ids,player.currentMediaItemIndex,player.currentMediaItem?.mediaId.orEmpty(),
            player.repeatMode,player.shuffleModeEnabled,shuffled,player.currentPosition,
            waveRun?.let { run -> WaveQueueCheckpoint(run.startedAt, (0 until player.mediaItemCount).mapNotNull { index ->
                val item = player.getMediaItemAt(index)
                item.mediaMetadata.extras?.getString(WAVE_TRACE)?.takeIf(String::isNotBlank)?.let { item.mediaId to it }
            }.toMap()) })
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo):MediaSession? =
        if(::session.isInitialized && SessionAccessPolicy.canGetSession(packageName,controllerInfo))session else null

    override fun onUpdateNotification(mediaSession:MediaSession,startInForegroundRequired:Boolean) {
        val hasItems=::decks.isInitialized && player.mediaItemCount>0
        if(foregroundController.onMedia3NotificationUpdate(startInForegroundRequired,hasItems)) {
            foregroundCleanup?.cancel()
            foregroundCleanup=null
        }
        super.onUpdateNotification(mediaSession,startInForegroundRequired)
    }

    private fun scheduleForegroundTimeout(token:Long?,timeoutMs:Long) {
        if(token==null)return
        foregroundCleanup?.cancel()
        foregroundCleanup=scope.launch {
            delay(timeoutMs)
            val plan=foregroundController.onTimeout(
                token=token,
                playWhenReady=decks.playWhenReady,
                hasMediaItems=player.mediaItemCount>0,
            ) ?: return@launch
            applyReleaseForegroundPlan(plan)
        }
    }

    private fun applyReleaseForegroundPlan(plan:ReleaseForegroundPlan) {
        foregroundCleanup?.cancel()
        foregroundCleanup=null
        when(plan.stopMode) {
            StopForegroundMode.DETACH -> ServiceCompat.stopForeground(this,ServiceCompat.STOP_FOREGROUND_DETACH)
            StopForegroundMode.REMOVE -> ServiceCompat.stopForeground(this,ServiceCompat.STOP_FOREGROUND_REMOVE)
            StopForegroundMode.NONE -> Unit
        }
        if(plan.refreshNotification && !destroyed) {
            triggerNotificationUpdate()
        }
        plan.stopStartId?.let(::stopSelf)
    }

    /** Android 15 checks the process's foreground eligibility at the focus call.
     * Media3 takes over this notification as soon as playback is ready or buffering. */
    private fun startTemporaryForeground():Boolean {
        if(foregroundController.isInForeground)return true
        val notification=SonethMediaNotificationProvider.buildTemporaryForegroundNotification(
            context=this,
            session=if(::session.isInitialized)session else null,
            metadata=if(::decks.isInitialized)player.currentMediaItem?.mediaMetadata else null,
        )
        val started=try {
            ServiceCompat.startForeground(
                this,
                SonethMediaNotificationProvider.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            true
        } catch(_:IllegalStateException) {
            false
        } catch(_:SecurityException) {
            false
        }
        foregroundController.onTemporaryForegroundAttempt(started)
        return started
    }

    private fun releaseTemporaryForeground(isDestroying:Boolean=false) {
        val hasItems=::decks.isInitialized && player.mediaItemCount>0
        foregroundController.releaseTemporaryForeground(
            hasMediaItems=hasItems,
            isDestroying=isDestroying,
        )?.let(::applyReleaseForegroundPlan)
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val key=intent?.takeIf {it.action==Intent.ACTION_MEDIA_BUTTON}?.let {
            IntentCompat.getParcelableExtra(it,Intent.EXTRA_KEY_EVENT,KeyEvent::class.java)
        }
        val input=StartCommandInput(
            action=intent?.action,
            keyAction=key?.action,
            keyCode=key?.keyCode,
            keyRepeatCount=key?.repeatCount ?: 0,
            hasMedia3StartUid=intent?.hasExtra(Intent.EXTRA_UID)==true,
            isNullIntent=intent==null,
            startId=startId,
        )
        if(foregroundController.onStartCommandPreSuper(input).startTemporaryForeground) {
            startTemporaryForeground()
        }
        val result=super.onStartCommand(intent,flags,startId)
        val postPlan=foregroundController.onStartCommandPostSuper(
            input=input,
            playWhenReady=decks.playWhenReady,
            hasMediaItems=player.mediaItemCount>0,
        )
        if(postPlan.stopServiceImmediately) {
            releaseTemporaryForeground()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        scheduleForegroundTimeout(postPlan.timeoutToken,postPlan.timeoutMs)
        return if(postPlan.returnSticky)result else START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent:Intent?) {
        if(foregroundController.shouldStopOnTaskRemoved(decks.playWhenReady,player.mediaItemCount>0)) {
            stopSelf()
        }
    }

    private fun syncOriginIsland(isPlaying:Boolean=player.isPlaying) {
        if(!originIsland.enabled && !originIsland.isActive)return
        val metadata=player.currentMediaItem?.mediaMetadata
        val snapshot=player.currentMediaItem?.let {item->
            OriginIslandTrackSnapshot(
                trackId=item.mediaId,
                title=metadata?.title?.toString().orEmpty(),
                artist=metadata?.artist?.toString().orEmpty(),
                album=metadata?.albumTitle?.toString().orEmpty(),
            )
        }
        originIsland.onPlaybackChanged(snapshot,isPlaying)
    }

    override fun onDestroy() {
        destroyed=true
        releaseTemporaryForeground(isDestroying=true)
        originIsland.release()
        bitmapLoader.release()
        history.playing(false);checkpointQueue(true);scope.cancel();session.release();decks.release()
        super.onDestroy()
    }

    companion object {
        /**
         * The playback position is persisted on a much slower cadence than the
         * queue itself. The checkpoint runs every 5 s, so a 5 s step would write
         * on every tick: the settings file was rewritten ~12 times a minute
         * (REG P2-01). The position may be up to half a minute stale after a
         * crash; the queue identity is always saved at once.
         */
        private const val POSITION_STEP_MS=30_000L
    }
}
