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
import androidx.media3.exoplayer.analytics.AnalyticsListener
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.*
import kotlinx.coroutines.flow.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.atomic.AtomicBoolean

internal fun offlinePackageReadFailed(errorCode: Int): Boolean = errorCode in setOf(
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
)

internal fun findNextPlayableWindowIndex(
    timeline: Timeline,
    currentIndex: Int,
    repeatMode: Int,
    shuffleModeEnabled: Boolean,
    isPlayable: (Int) -> Boolean,
): Int? {
    if (timeline.isEmpty || currentIndex !in 0 until timeline.windowCount) return null
    val visited = HashSet<Int>(timeline.windowCount)
    visited += currentIndex
    val effectiveRepeatMode = if (repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else repeatMode
    var cursor = currentIndex
    while (true) {
        val next = timeline.getNextWindowIndex(cursor, effectiveRepeatMode, shuffleModeEnabled)
        if (next == C.INDEX_UNSET || !visited.add(next)) return null
        if (isPlayable(next)) return next
        cursor = next
    }
}

private fun shouldRetryRemoteSource(errorCode: Int): Boolean =
    errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
        errorCode in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED

internal fun shouldInvalidateStreamOnPlaybackStatus(status: Int?): Boolean =
    status in setOf(401, 403, 410)

internal fun shouldRetryPlaybackError(
    error: Throwable,
    errorCode: Int,
    retryCount: Int,
    playWhenReady: Boolean,
    offline: Boolean,
    searchLocalOnly: Boolean,
): Boolean = retryCount == 0 &&
    playWhenReady &&
    !offline &&
    !searchLocalOnly &&
    shouldRetryRemoteSource(errorCode) &&
    classifyAvailabilityFailure(error, offline = false) != TrackAvailability.UNAVAILABLE

internal fun resolvePlaybackUnavailableReason(
    error: Throwable,
    isLocal: Boolean,
    existingReason: String? = null,
): String {
    val specific = mediaSessionError(error)?.takeIf(String::isNotBlank)
        ?: generateSequence<Throwable>(error) { it.cause }.take(12)
            .filterIsInstance<DeterministicAudioDefect>()
            .firstOrNull()?.message?.trim()?.take(240)?.takeIf(String::isNotBlank)
    if (specific != null) return specific
    existingReason?.trim()?.take(240)?.takeIf(String::isNotBlank)?.let { return it }
    return if (isLocal) "Файл не найден на устройстве" else "Трек недоступен"
}

internal fun finishSkippedPlaybackRetry(
    clearSuppression: () -> Unit,
    recordSkipped: () -> Unit,
) {
    clearSuppression()
    recordSkipped()
}

private class PlaybackSourceRetry(val failedSource: String?) {
    val pending = AtomicBoolean(true)
}

private data class QueueCheckpointRequest(val snapshot: QueueSnapshot, val force: Boolean)

@UnstableApi
class PlaybackService:MediaSessionService() {
    private val app get()=application as NeDotifyApp
    private val repository get()=app.repository
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var decks:DualDeckPlayer
    private val player:ExoPlayer get()=decks.active
    private lateinit var session:MediaSession
    private val pendingListens = java.util.concurrent.ConcurrentHashMap<String, ListeningSession>()
    private val pendingShows = java.util.concurrent.ConcurrentHashMap<String, WaveEvent>()
    private val history=ListeningHistory(SystemClock::elapsedRealtime) {record->
        pendingListens[record.id] = record
        app.ioScope.launch {
        try {
            // One fence for the checkpoint and the removal. The track row and
            // the history row are written together, so a delete that lands in
            // between either precedes the record (the track is gone, the record
            // is skipped) or follows it (the record is removed with the track).
            // The old three-step sequence could write the row back after the
            // user had deleted it.
            repository.recordSession(record)
            // Equal elapsed times can carry different end reasons. Only retire this exact snapshot.
            pendingListens.computeIfPresent(record.id) { _, latest -> latest.takeUnless { it === record } }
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
    private var consecutiveUnavailableSkips = 0
    private var replacementAfterFailure: MediaItem? = null
    private val resolvedOrigins=LruCache<MediaItem,String>(128)
    private val resolvedUrls=LruCache<MediaItem,String>(128)
    private var restore:Job?=null
    private var recovery:Job?=null
    private var pendingSet:Job?=null
    private val checkpoint=QueueCheckpoint(POSITION_STEP_MS)
    private val checkpointRequests=Channel<QueueCheckpointRequest>(Channel.UNLIMITED)
    private var audioSettings=AudioSettings()
    private val audioToolsProcessors = List(2) { AudioToolsProcessor(demandGated = true) }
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
    private var queueUndoSequence = SystemClock.elapsedRealtimeNanos()
    private val measuredSearchSelections = LinkedHashSet<Pair<String,Long>>()
    private var queueRemoval: QueueRemoval? = null
    private var explicitQueueBoundaryId:String?=null
    private var explicitQueueBoundaryIndex=-1
    private var explicitlySelectedQueue=false
    private var restartedSelectedTrack=false
    private data class HistorySeek(val index:Int,val manualNext:Boolean,val selectedItem:Boolean)
    private var historySeek:HistorySeek?=null
    private var selectedRepeatId:String?=null
    private val isControllerRequest get()=::session.isInitialized && session.controllerForCurrentRequest!=null
    /** The controller that asked for the last play: a refusal is reported to it. */
    private var lastPlayController:MediaSession.ControllerInfo?=null
    private val selectionGate=PendingSelectionGate()
    private data class RestoredQueue(val items:List<MediaItem>,val index:Int,val position:Long,
        val shuffleOrder:IntArray?,val repeat:Int,val shuffled:Boolean,val needsSelection:Boolean,
        val wave: WaveQueueCheckpoint? = null, val listening: ListeningSession? = null,
        val waveSettings: WaveSettings = WaveSettings())
    private val waveConfig = WaveRankingConfig()
    private val waveAccess by lazy {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            WaveSourceAccess(deezer = true, audioSources = setOf("youtube", "soundcloud"))
        } else WaveSourceAccess()
    }
    private class WaveRun(
        val startedAt: Long,
        val engine: WaveRecommendations,
        var settings: WaveSettings = WaveSettings(),
    ) {
        val played = ArrayDeque<WaveExposure>()
        val failed = mutableSetOf<String>()
        val failedRemote = mutableSetOf<String>()
        val renewFailures = mutableMapOf<String, Int>()
        var pool = emptyList<WaveCandidate>()
        var poolItems = emptyMap<String, MediaItem>()
        var blocked = emptySet<Long>()
        var artistFrequencies = emptyMap<String, ArtistTasteFrequency>()
        var playlistNamesByTrack = emptyMap<String, List<String>>()
        var lastShown: String? = null
        var initialized = false
        var memory = WaveMemory()
        var feedback = emptyList<WaveFeedback>()
        var feedbackWork: Job? = null
        var revision = 0L
        var directionRevision = 0L
        var links = emptyMap<String, Long>()
        val removed = mutableSetOf<Long>()
        val pinned = mutableSetOf<String>()
        val offers = LruCache<String, WaveCandidate>(WAVE_AHEAD * 3)
        var reactionWork: Job? = null
        var reactionPending = false
        var pendingModeReaction = false
        var poolWork: Job? = null
        var fillWork: Job? = null
        var renewWork: Job? = null
        var nextAttempt = 0L
        var nextPool = 0L
        var consecutiveFillFailures = 0
        var consecutiveRemoteErrors = 0
        var consecutivePlaybackFailures = 0
        var playbackErrorHalted = false
        var pausedRefillAttempts = 0
        var statusMessage: String? = null
        var networkFallback = false
        var waitingAfterFailure = false
        var resumeOnRetrySuccess = false
        val startedElapsedMs: Long = SystemClock.elapsedRealtime()
    }
    private var waveRun: WaveRun? = null
    private var currentWaveSettings = WaveSettings()
    private var waveSettingsLoaded = false
    private var lastPublishedExtrasKey = ""
    private var waveStarting: Job? = null
    private var waveNetwork = true
    private var waveTick: Job? = null
    private val waveRanker = WaveRanking(waveConfig, kotlin.random.Random.Default)

    override fun onCreate() {
        super.onCreate()
        // Queue identity checks (JSON) and encoding run off the main thread, in submission order.
        app.ioScope.launch {
            for (request in checkpointRequests) {
                try {
                    if (checkpoint.shouldWrite(request.snapshot, request.force)) {
                        app.saveQueue(QueueSnapshotCodec.encode(request.snapshot))
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    android.util.Log.e("NeDotify", "Queue checkpoint could not be saved", error)
                }
            }
        }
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
        fun upstream()=DefaultDataSource.Factory(this,OkHttpDataSource.Factory(repository.network.playbackHttp))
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
                if (item.searchLocalOnly() && item.localConfiguration?.uri?.scheme !in setOf("content", "file")) {
                    // The OfflineSources wrapper has already handled a valid
                    // OfflineAsset. No remote URI is legal for this selection.
                    return ResolvingMediaSource(item) {
                        throw SourceFailure("Локальная копия трека недоступна")
                    }
                }
                if(item.localConfiguration?.uri?.scheme!="nedotify") {
                    val factory = if (item.waveRecording() == null) formats else waveFormats
                    return synchronized(factory) { factory.createMediaSource(item) }
                }
                return ResolvingMediaSource(item) {
                    resolvedOrigins.remove(it)
                    resolvedUrls.remove(it)
                    val track=repository.track(it.mediaId)?:throw SourceFailure("Трек отсутствует в библиотеке")
                    val retry=it.localConfiguration?.tag as? PlaybackSourceRetry
                    val waveAudio = it.localConfiguration?.tag as? WaveAudio
                    val resolved=if (waveAudio != null) {
                        if (offlineMode.value) throw SourceFailure("Удалённое аудио недоступно без сети")
                        val quality = repository.audioSettings.settings.first().quality
                        val ready = waveAudio.route?.takeIf { route -> route.validUntilMs > System.currentTimeMillis() }
                            ?.stream?.takeIf { stream -> stream.requestedQuality == quality }
                        ready ?: repository.resolveWaveAudio(track, waveAccess.audioSources, failedSource = waveAudio.failedSource)
                            ?: throw SourceFailure("Маршрут волны недоступен")
                    } else if(retry?.pending?.compareAndSet(true,false)==true)
                        repository.recoverPlayback(track,retry.failedSource) else repository.resolve(track)
                    val origin=resolved.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor)
                    if(origin!=null) {
                        resolvedOrigins.put(it,origin)
                        resolvedUrls.put(it,resolved.url)
                    }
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
        fun isLocalMediaItem(item: MediaItem?): Boolean {
            if (item == null) return true
            if (item.localConfiguration?.tag is OfflineAsset) return true
            val scheme = item.localConfiguration?.uri?.scheme
            return scheme == "content" || scheme == "file"
        }
        fun syncDeckWakeMode(deck: ExoPlayer) {
            val mode = if (isLocalMediaItem(deck.currentMediaItem)) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
            deck.setWakeMode(mode)
        }
        fun buildDeck(processor: AudioToolsProcessor): ExoPlayer {
            val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 30_000, 1_000, 2_000)
                .setTargetBufferBytes(4 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
            return ExoPlayer.Builder(this, AudioToolsRenderers(this, processor))
                .setLoadControl(loadControl)
                .setMediaSourceFactory(OfflineSources(online,{app.downloads},loadErrors)).build().apply {
                setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).setUsage(C.USAGE_MEDIA).build(),false)
                setHandleAudioBecomingNoisy(false);setWakeMode(C.WAKE_MODE_LOCAL)
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                        if (!PlaybackDiagnostics.enabled || eventTime.windowIndex !in 0 until eventTime.timeline.windowCount) return
                        val item = eventTime.timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem
                        val selectedAt = item.searchSelectedAt() ?: return
                        val key = item.mediaId to selectedAt
                        if (measuredSearchSelections.add(key)) {
                            while (measuredSearchSelections.size > 128)
                                measuredSearchSelections.remove(measuredSearchSelections.first())
                            PlaybackDiagnostics.record("search.timeToPlay", "ms" to
                                (SystemClock.elapsedRealtime() - selectedAt).coerceAtLeast(0L))
                        }
                    }
                })
                addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                            processor.trackGain = player.currentTracks.normalizationGain()
                        }
                        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                            events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                            events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
                        ) {
                            syncDeckWakeMode(this@apply)
                        }
                    }
                })
            }
        }
        decks=DualDeckPlayer(this,buildDeck(audioToolsProcessors[0]),buildDeck(audioToolsProcessors[1]),scope).apply {
            onSleepTrackEnd = PlaybackSleepTimer::trackEnded
            // A user action supersedes the running restore/autoplay/refresh requests.
            // It never cancels a queue selection: the queue the user asked for survives.
            onUserInteraction={
                interactionVersion++;restore?.cancel();recovery?.cancel();retryCount=0;replacementAfterFailure=null;decks.suppressPlaybackError(false)
                if (isControllerRequest) {
                    waveRun?.let { run ->
                        run.consecutivePlaybackFailures = 0
                        run.playbackErrorHalted = false
                    }
                }
            }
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
                consecutiveUnavailableSkips = 0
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
                    consecutiveUnavailableSkips = 0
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
            onManualWaveEdit = { moved, removed ->
                waveRun?.let { run ->
                    moved.mapNotNullTo(run.pinned) { it.waveOccurrence() }
                    removed.mapNotNullTo(run.removed) { it.waveRecording() }
                    run.revision++
                    run.reactionWork?.cancel()
                    run.reactionPending = false
                    scope.launch { yield(); if (waveRun === run) checkpointQueue(true) }
                }
            }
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
                history.transition(id,completedPrevious=true,selectedByUser=chosenRepeat,wave=waveRun != null)
                if (waveRun != null) PlaybackDiagnostics.record("wave.handover", "id" to id)
                scope.launch { yield(); showWaveItem(player.currentMediaItem) }
                scheduleWave()
            }
            onStandbyError = { item, error ->
                val offlineAsset = item.localConfiguration?.tag as? OfflineAsset
                if (offlineAsset != null && offlinePackageReadFailed(error.errorCode)) {
                    val reason = "Не удалось прочитать скачанный трек. Загрузите его повторно"
                    scope.launch {
                        app.downloads.invalidateCorruptedOfflineCopy(offlineAsset.id, offlineAsset.generation, reason)
                    }
                }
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
                                val mode = args.getString(WAVE_MODE)?.let(WaveMode::fromKey)
                                val mood = args.getString(WAVE_MOOD)?.let(WaveMood::fromKey)
                                val stored = runCatching { repository.preferences.waveSettings.first() }.getOrDefault(currentWaveSettings)
                                val requested = if (mode != null || mood != null) {
                                    WaveSettings(
                                        mode = mode ?: stored.mode,
                                        mood = mood ?: stored.mood,
                                    ).also { updated ->
                                        val changed = updated != stored
                                        currentWaveSettings = updated
                                        waveSettingsLoaded = true
                                        if (changed) app.ioScope.launch { repository.preferences.updateWaveSettings { updated } }
                                    }
                                } else {
                                    stored.also {
                                        currentWaveSettings = it
                                        waveSettingsLoaded = true
                                    }
                                }
                                startWave(args.getLong(WAVE_GENERATION, app.playbackStartIntent.generation), requested)
                            }
                            if (decision.action == SET_WAVE_MODE_ACTION) return resolveFuture(controller, false) {
                                val retry = args.getBoolean(WAVE_RETRY, false)
                                val mode = args.getString(WAVE_MODE)?.let(WaveMode::fromKey) ?: currentWaveSettings.mode
                                val mood = args.getString(WAVE_MOOD)?.let(WaveMood::fromKey) ?: currentWaveSettings.mood
                                val updated = WaveSettings(mode, mood)
                                val changed = updated != currentWaveSettings
                                currentWaveSettings = updated
                                waveSettingsLoaded = true
                                if (changed) app.ioScope.launch { repository.preferences.updateWaveSettings { updated } }
                                val run = waveRun
                                if (run != null) {
                                    if (retry) {
                                        run.consecutiveFillFailures = 0
                                        run.consecutiveRemoteErrors = 0
                                        run.consecutivePlaybackFailures = 0
                                        run.playbackErrorHalted = false
                                        run.pausedRefillAttempts = 0
                                        run.nextAttempt = 0L
                                        run.networkFallback = false
                                        run.statusMessage = null
                                        run.failed.removeAll(run.failedRemote)
                                        run.failedRemote.clear()
                                        run.renewFailures.clear()
                                        if (waveAheadCount() == 0 && (!decks.playWhenReady || player.playbackState == Player.STATE_ENDED)) {
                                            run.resumeOnRetrySuccess = true
                                        }
                                    }
                                    if (run.settings != updated) {
                                        applyWaveSettingsToRun(run, updated)
                                    } else {
                                        publishSessionExtras()
                                        if (retry) scheduleWave()
                                    }
                                } else {
                                    publishSessionExtras()
                                }
                                SessionResult(SessionResult.RESULT_SUCCESS)
                            }
                            val id=decision.trackId
                            if (decision.action == REMOVE_QUEUE_ROW_ACTION) {
                                return Futures.immediateFuture(removeQueueRowForUndo(id, args))
                            }
                            if (decision.action == UNDO_QUEUE_ROW_ACTION) return resolveFuture(controller, false) {
                                undoQueueRow(args.getLong(QUEUE_UNDO_TOKEN))
                            }
                            val removeTrack=decision.action==REMOVE_TRACK_ACTION
                            val playNext=decision.action==PLAY_NEXT_ACTION
                            val append=decision.action==ADD_TO_QUEUE_ACTION
                            resolveFuture(controller,false) {
                                if (playNext || append) {
                                    val item = mediaItems(readQueue(listOf(id), 0).items).single()
                                    restore?.join()
                                    currentCoroutineContext().ensureActive()
                                    val wasEmpty = player.mediaItemCount == 0
                                    if (playNext) decks.enqueueNext(item) else decks.appendMediaItems(listOf(item))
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
                                    waveRun?.let { run ->
                                        val entry = run.poolItems[id]
                                        if (entry?.localConfiguration?.tag is OfflineAsset) {
                                            val replacement = track?.takeUnless { offlineMode.value }?.let { trackMediaItem(it, null) }
                                            run.poolItems = if (replacement != null) {
                                                run.poolItems + (id to replacement)
                                            } else {
                                                run.poolItems - id
                                            }
                                        }
                                    }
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
                            consecutiveUnavailableSkips = 0
                            restore?.cancel();recovery?.cancel();pendingSet?.cancel();retryCount=0;decks.cancelTransition(false)
                            pendingResumption=null
                            val generation=decision.startGeneration
                            val searchSelection = if (SessionAccessPolicy.classifyController(packageName, mediaSession, controller)
                                == SessionCallerTrust.IN_APP) items.toList() else emptyList()
                            return resolveFuture(controller,true,{generation?.let(app.playbackStartIntent::permits)!=false}) {
                                val selected=readQueue(decision.mediaIds,startIndex)
                                if (generation != null && decision.mediaIds.isNotEmpty() && !selected.keptRequestedStart)
                                    throw SourceFailure("Выбранный трек больше не доступен")
                                val resolved=mediaItems(selected.items).mapIndexed { index, item ->
                                    searchSelection.getOrNull(selected.originalIndices[index])?.let(item::withSearchSelectionOf) ?: item
                                }.withPlaybackStartGeneration(generation)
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
                // Media3 can deliver this event after replaceFailedSource() returns.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    item != null && item == replacementAfterFailure) return
                replacementAfterFailure = null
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
                    selectedByUser=queueSelection || manualSeek?.selectedItem==true || chosenRepeat,userSkippedPrevious=manualSeek?.manualNext==true, wave=item?.waveOccurrence()!=null)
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
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) waveRun?.let { it.revision++ }
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                waveRun?.let {
                    it.revision++
                    if (playWhenReady) {
                        it.pausedRefillAttempts = 0
                        it.consecutivePlaybackFailures = 0
                        it.playbackErrorHalted = false
                        if (it.consecutiveFillFailures > 0 && waveAheadCount() == 0) {
                            it.nextAttempt = 0L
                        }
                    }
                }
                PlaybackDiagnostics.record("playWhenReady","value" to playWhenReady,"reason" to reason,
                    "state" to player.playbackState)
                if(!playWhenReady && reason==Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    recovery?.cancel()
                    waveRun?.resumeOnRetrySuccess = false
                }
                if (playWhenReady) scheduleWave()
                if (waveRun != null) publishSessionExtras()
            }
            override fun onEvents(player:Player,events:Player.Events) {
                updatePolling()
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) scheduleWave()
                if (waveRun != null && events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                    )) {
                    publishSessionExtras()
                }
            }
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                if (shuffleModeEnabled && waveRun != null) stopWave()
            }
            override fun onPlaybackStateChanged(state:Int) {
                PlaybackDiagnostics.record("state","value" to state,"pos" to player.currentPosition,
                    "buffered" to player.bufferedPosition,"pwr" to player.playWhenReady,
                    "id" to player.currentMediaItem?.mediaId)
                if(state==Player.STATE_READY){
                    consecutiveUnavailableSkips = 0
                    app.playbackStartIntent.clearYouTubeFallback()
                    player.currentMediaItem?.let { readyItem ->
                        val id = readyItem.mediaId
                        if (id.isNotBlank() && !id.startsWith("hitmos:")) {
                            val isLocal = readyItem.localConfiguration?.tag !is OfflineAsset &&
                                readyItem.localConfiguration?.uri?.scheme in setOf("content", "file")
                            repository.availability.recordPlaybackOutcome(id, TrackAvailability.AVAILABLE, isLocal = isLocal)
                        }
                    }
                    waveRun?.let {
                        it.consecutivePlaybackFailures = 0
                        it.playbackErrorHalted = false
                        if (player.currentMediaItem?.localConfiguration?.tag is WaveAudio) {
                            it.consecutiveRemoteErrors = 0
                        }
                    }
                    // A renewed stream can become ready on buffered data and fail
                    // again at the same offset. Keep the retry charged to this item.
                    decks.suppressPlaybackError(false)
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
                if (item != null && shouldInvalidateStreamOnPlaybackStatus(mediaResponseStatus(error))) {
                    resolvedUrls.remove(item)?.let { url ->
                        scope.launch { repository.invalidatePlaybackStream(item.mediaId, url) }
                    }
                }
                val failedSource = item?.let(resolvedOrigins::get)
                val waveItem = item?.takeIf { it.waveRecording() != null && waveRun != null && decks.playWhenReady }
                val canRetry = shouldRetryPlaybackError(
                    error = error,
                    errorCode = error.errorCode,
                    retryCount = retryCount,
                    playWhenReady = player.playWhenReady,
                    offline = offlineMode.value,
                    searchLocalOnly = item?.searchLocalOnly() == true,
                )
                val retryWave = shouldRetryWavePlaybackError(
                    isWaveAudio = waveItem?.localConfiguration?.tag is WaveAudio,
                    failedSource = failedSource,
                    retryCount = retryCount,
                    playWhenReady = player.playWhenReady,
                    offline = offlineMode.value,
                    retryableCode = shouldRetryRemoteSource(error.errorCode),
                )
                val offline=item?.localConfiguration?.tag as? OfflineAsset
                if(offline!=null) {
                    if(offlinePackageReadFailed(error.errorCode)) {
                        val reason="Не удалось прочитать скачанный трек. Загрузите его повторно"
                        scope.launch {
                            app.downloads.invalidateCorruptedOfflineCopy(offline.id, offline.generation, reason)
                        }
                        if (waveItem != null) {
                            failWaveItem(waveItem, error)
                        } else {
                            session.sendError(SessionError(SessionError.ERROR_IO,reason))
                        }
                    } else if (waveItem != null) {
                        failWaveItem(waveItem, error)
                    } else {
                        reportPlaybackError(error)
                    }
                    return
                }
                if (waveItem != null && (!canRetry || !retryWave)) {
                    failWaveItem(waveItem, error)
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
                if(item==null || id==null || !canRetry) {
                    handleTerminalPlaybackError(error, item, id, waveItem, offline);return
                }
                retryCount++
                decks.suppressPlaybackError(true)
                val position=player.currentPosition;val index=player.currentMediaItemIndex
                resolvedOrigins.remove(item)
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
                                // Keep the wave recording and resolve a new route under
                                // the wave's source policy, bypassing its prefetched URL.
                                val retryTag = if (retryWave) WaveAudio(null, failedSource = failedSource) else PlaybackSourceRetry(failedSource)
                                val replacement=item.buildUpon().setTag(retryTag).build()
                                replacementAfterFailure = replacement
                                player.replaceFailedSource(index, position, replacement)
                            } else {
                                player.seekTo(index,position)
                                player.prepare()
                            }
                            // Preparing clears the old error. A replacement can fail
                            // before READY, so its error must already be observable.
                            decks.suppressPlaybackError(false)
                        } else finishSkippedPlaybackRetry(
                            clearSuppression = { decks.suppressPlaybackError(false) },
                            recordSkipped = {
                                PlaybackDiagnostics.record("retry.skipped","id" to id,
                                    "current" to player.currentMediaItem?.mediaId,"pwr" to player.playWhenReady,
                                    "index" to player.currentMediaItemIndex,"destroyed" to destroyed)
                            },
                        )
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception) {
                        // The recovery did not help: the failure is reported like any
                        // other playback error.
                        if (waveItem != null) failWaveItem(waveItem, error) else handleTerminalPlaybackError(error, item, id, waveItem, offline)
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
            delay(20_000)
            if(player.isPlaying){history.checkpoint();checkpointQueue()}
        }}}
        scope.launch { wavePolling.collectLatest { enabled ->
            if (enabled) while (isActive) {
                delay(5_000)
                scheduleWave()
            }
        } }
        launchReady {repository.audioSettings.playbackSettings.collect {settings->
            val previous = audioSettings
            if(settings.autoplay!=previous.autoplay)autoplayRetryAt=0L
            if (settings.tools != previous.tools) audioToolsProcessors.forEach { it.settings = settings.tools }
            audioSettings=settings;decks.configure(settings.copy(autoplay=settings.autoplay || waveRun != null));updatePolling()
            if (settings.crossfadeSeconds != previous.crossfadeSeconds || settings.autoplay != previous.autoplay ||
                settings.eqEnabled != previous.eqEnabled || settings.quality != previous.quality) {
                PlaybackDiagnostics.record("settings","crossfade" to settings.crossfadeSeconds,
                    "autoplay" to settings.autoplay,"eq" to settings.eqEnabled,"quality" to settings.quality)
            }
        }}
        scope.launch {
            PlaybackSleepTimer.run(decks::setSleepAtTrackEnd, { decks.isPlaying }, decks::setSleepGain, decks::pause)
        }
        scope.launch {autoplayPolling.collectLatest {enabled->if(enabled)while(isActive) {
            delay(5_000)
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
            val completed=repository.dao.observeCompletedOfflineAssets().map {rows->rows.map {row->
                OfflineAsset(row.trackId,row.uri,row.mimeType,row.generation)
            }.associateBy {it.id}}.distinctUntilChanged()
            combine(repository.preferences.appearance.map {it.offline}.distinctUntilChanged().onEach {offlineMode.value=it},completed,sourceRefreshVersion) {offline,assets,_->offline to assets}
                .collectLatest {(offline,assets)->
                    detachingOffline.entries.removeAll {entry->assets[entry.key]?.generation!=entry.value}
                    waveRun?.let { run ->
                        if (offline && previousOffline != true) waveOffline(run, stopCurrent = true)
                        if (!offline && previousOffline == true) {
                            run.networkFallback = !waveNetwork
                            run.nextAttempt = 0
                            run.consecutiveFillFailures = 0
                            run.consecutiveRemoteErrors = 0
                            run.consecutivePlaybackFailures = 0
                            run.playbackErrorHalted = false
                            run.pausedRefillAttempts = 0
                            run.statusMessage = null
                        }
                        previousOffline = offline
                        detachRemovedWaveOfflineAssets(run, assets)
                        publishSessionExtras()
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
                val blocked = rows.mapTo(mutableSetOf()) { it.id }
                if (blocked != run.blocked) {
                    run.revision++
                    run.directionRevision++
                    run.nextPool = 0L
                    run.nextAttempt = 0L
                    run.consecutiveFillFailures = 0
                    run.statusMessage = null
                    run.fillWork?.cancel()
                }
                run.blocked = blocked
                removeWaveUpcoming(run, includeManual = true) { exposure(run, it)?.recordingId in run.blocked }
                publishSessionExtras()
                if (player.currentMediaItem?.let { exposure(run, it)?.recordingId } in run.blocked || waveAheadCount() < WAVE_MIN_PAUSED_AHEAD)
                    scheduleWave()
            }
        }
        launchReady {
            repository.preferences.tasteArtistFrequencies.collect { frequencies ->
                val run = waveRun ?: return@collect
                if (frequencies != run.artistFrequencies) {
                    run.artistFrequencies = frequencies
                    run.revision++
                    run.directionRevision++
                    run.nextPool = 0L
                    run.nextAttempt = 0L
                    run.consecutiveFillFailures = 0
                    run.consecutiveRemoteErrors = 0
                    run.consecutivePlaybackFailures = 0
                    run.playbackErrorHalted = false
                    run.pausedRefillAttempts = 0
                    run.statusMessage = null
                    run.fillWork?.cancel()
                    run.reactionWork?.cancel()
                    val muted = frequencies.filterValues { it == ArtistTasteFrequency.NEVER }.keys
                    if (muted.isNotEmpty()) {
                        removeWaveUpcoming(run, includeManual = false) { exposure(run, it)?.artistKey in muted }
                    }
                    if (waveAheadCount() > 0 && run.initialized && player.mediaItemCount > 0) {
                        run.pendingModeReaction = true
                        run.reactionPending = true
                        publishSessionExtras()
                        scheduleWaveReaction(run)
                    } else {
                        run.pendingModeReaction = false
                        run.reactionPending = false
                        publishSessionExtras()
                        scheduleWave()
                    }
                }
            }
        }
        launchReady {
            repository.preferences.waveSettings.collect { settings ->
                currentWaveSettings = settings
                waveSettingsLoaded = true
                val run = waveRun
                if (run != null && run.settings != settings) {
                    applyWaveSettingsToRun(run, settings)
                } else {
                    publishSessionExtras()
                }
            }
        }
    }
    private fun detachRemovedWaveOfflineAssets(run: WaveRun, assets: Map<String, OfflineAsset>) {
        fun isStale(asset: OfflineAsset): Boolean =
            assets[asset.id]?.generation != asset.generation || detachingOffline[asset.id] == asset.generation
        val staleIds = LinkedHashSet<String>()
        for (index in 0 until player.mediaItemCount) {
            val asset = player.getMediaItemAt(index).localConfiguration?.tag as? OfflineAsset ?: continue
            if (isStale(asset)) staleIds += asset.id
        }
        run.poolItems.values.forEach { item ->
            val asset = item.localConfiguration?.tag as? OfflineAsset ?: return@forEach
            if (isStale(asset)) staleIds += asset.id
        }
        if (staleIds.isEmpty()) return
        val fallbacks = staleIds.associateWith { id ->
            if (offlineMode.value) null
            else run.pool.firstOrNull { it.track.id == id }?.track?.let { trackMediaItem(it, null) }
        }
        staleIds.forEach { id ->
            decks.detachOfflineSource(id, fallbacks[id])
        }
        run.poolItems = buildMap(run.poolItems.size) {
            run.poolItems.forEach { (id, item) ->
                val asset = item.localConfiguration?.tag as? OfflineAsset
                if (asset != null && isStale(asset)) {
                    fallbacks[id]?.let { put(id, it) }
                } else {
                    put(id, item)
                }
            }
        }
    }

    private fun waveAheadCount(): Int =
        if (!::decks.isInitialized || player.mediaItemCount == 0 || player.currentMediaItemIndex < 0) 0
        else (player.mediaItemCount - player.currentMediaItemIndex - 1).coerceAtLeast(0)

    private fun updatePolling() {
        checkpointPolling.value=player.isPlaying
        val run = waveRun
        wavePolling.value = run != null && (
            decks.playWhenReady ||
                (waveAheadCount() < WAVE_MIN_PAUSED_AHEAD && run.pausedRefillAttempts < 3)
            )
        autoplayPolling.value=waveRun == null && audioSettings.autoplay && decks.playWhenReady &&
            (player.isPlaying || player.playbackState==Player.STATE_ENDED)
    }

    private fun newWave(startedAt: Long, settings: WaveSettings = currentWaveSettings) = WaveRun(
        startedAt,
        WaveRecommendations(
            repository,
            waveAccess,
            downloadedBytes = { app.downloads.storage.bytes(it) },
            cacheRoutes = ::completeWaveCache,
            config = waveConfig,
        ),
        settings = settings,
    )

    private fun applyWaveSettingsToRun(run: WaveRun, settings: WaveSettings) {
        if (run.settings == settings) return
        run.settings = settings
        run.revision++
        run.directionRevision++
        run.nextPool = 0L
        run.nextAttempt = 0L
        run.consecutiveFillFailures = 0
        run.consecutivePlaybackFailures = 0
        run.playbackErrorHalted = false
        run.pausedRefillAttempts = 0
        run.statusMessage = null
        run.fillWork?.cancel()
        run.reactionWork?.cancel()
        if (waveAheadCount() == 0) {
            run.pendingModeReaction = false
            run.reactionPending = false
            publishSessionExtras()
            scheduleWave()
        } else {
            run.pendingModeReaction = true
            run.reactionPending = true
            publishSessionExtras()
            if (run.initialized && player.mediaItemCount > 0) {
                scheduleWaveReaction(run)
            }
        }
    }

    private class QueueRemoval(
        val token: Long,
        val selection: Long,
        val wave: WaveRun?,
        val waveAlreadyRemoved: Boolean,
        val item: MediaItem,
        val index: Int,
        val remaining: List<MediaItem>,
        val order: IntArray?,
    )

    private fun currentQueueItems(): List<MediaItem> = List(player.mediaItemCount, player::getMediaItemAt)

    private fun removeQueueRowForUndo(id: String, args: Bundle): SessionResult {
        val index = args.getInt(QUEUE_ROW_INDEX, -1)
        val items = currentQueueItems()
        val item = items.getOrNull(index)
        if (item?.mediaId != id || !args.containsKey(QUEUE_STAMP) || items.map(MediaItem::mediaId).hashCode() != args.getInt(QUEUE_STAMP)) {
            return SessionResult(SessionError.ERROR_BAD_VALUE)
        }
        val activeWave = waveRun
        val recording = item.waveRecording()
        val alreadyRemoved = recording != null && activeWave?.removed?.contains(recording) == true
        val order = if (decks.active.shuffleModeEnabled) DualDeckPlayer.shuffleTraversal(decks.active) else null
        val token = ++queueUndoSequence
        decks.removeMediaItem(index)
        queueRemoval = QueueRemoval(token, selectionVersion, activeWave, alreadyRemoved, item, index, currentQueueItems(), order)
        checkpointQueue()
        return SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putLong(QUEUE_UNDO_TOKEN, token) })
    }

    private suspend fun undoQueueRow(token: Long): SessionResult {
        fun QueueRemoval.isCurrent() = this.token == token && selection == selectionVersion && wave === waveRun
        val removal = queueRemoval?.takeIf { it.isCurrent() } ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
        val id = removal.item.mediaId
        val old = removal.item
        val isWaveItem = old.localConfiguration?.tag is WaveAudio || old.localConfiguration?.tag is WaveCache
        val saved = if (isWaveItem) null else {
            mediaItems(readQueue(listOf(id), 0).items).singleOrNull() ?: return SessionResult(SessionError.ERROR_BAD_VALUE)
        }
        if (queueRemoval !== removal || !removal.isCurrent() || DeletedTracks.isDeleted(id)) return SessionResult(SessionError.ERROR_BAD_VALUE)
        val items = currentQueueItems()
        val sameQueue = items.size == removal.remaining.size && items.indices.all { items[it] === removal.remaining[it] }
        val before = removal.remaining.getOrNull(removal.index - 1)
        val after = removal.remaining.getOrNull(removal.index)
        val previousIndex = items.indexOfFirst { it === before }
        val nextIndex = items.indexOfFirst { it === after }
        val index = when {
            sameQueue -> removal.index
            nextIndex >= 0 && nextIndex > previousIndex -> nextIndex
            previousIndex >= 0 -> previousIndex + 1
            else -> removal.index.coerceIn(0, items.size)
        }
        // Renew local packages through the repository. Remote wave items retain their route and occurrence.
        val item = if (isWaveItem) old
            else saved!!.buildUpon().setMediaMetadata(old.mediaMetadata).build()
        queueRemoval = null
        decks.restoreQueueRow(index, item, removal.order.takeIf { sameQueue })
        if (!removal.waveAlreadyRemoved) item.waveRecording()?.let { waveRun?.removed?.remove(it) }
        item.waveOccurrence()?.let { waveRun?.pinned?.add(it) }
        checkpointQueue()
        return SessionResult(SessionResult.RESULT_SUCCESS)
    }

    private fun completeWaveCache(): Map<String, String> {
        val cache = app.audioCache
        return cache.keys.asSequence().filter { key ->
            key.indexOf('|') == 64 && ContentMetadata.getContentLength(cache.getContentMetadata(key)).let { length ->
                length > 0 && cache.isCached(key, 0, length)
            }
        }.sorted().associateBy { it.substring(0, 65) }
    }

    private suspend fun startWave(generation: Long, settings: WaveSettings = currentWaveSettings): SessionResult {
        if (!app.playbackStartIntent.permits(generation)) return SessionResult(SessionResult.RESULT_SUCCESS)
        consecutiveUnavailableSkips = 0
        waveStarting?.cancel()
        waveStarting = currentCoroutineContext()[Job]
        publishSessionExtras()
        val request = ++selectionVersion
        interactionVersion++
        restore?.cancel(); recovery?.cancel(); pendingSet?.cancel()
        val run = newWave(System.currentTimeMillis(), settings)
        try {
            history.checkpoint()
            refreshWavePool(run)
            val onlineDeadline = SystemClock.elapsedRealtime() + waveConfig.onlineStartTimeoutMs
            val seedItem = player.currentMediaItem
            val seedId = seedItem?.mediaId
            val seedRecording = seedItem?.waveRecording() ?: seedId?.let(run.links::get) ?: seedId?.let { id ->
                repository.track(id)?.let { repository.dao.registerWaveRecording(it, run.startedAt) }
            }
            // The current recording can guide discovery, including after process restore.
            // It must never be enough to declare that a new wave has started.
            val initial = WaveSelection(
                blocked = run.blocked + listOfNotNull(seedRecording),
                memory = run.memory,
                artistFrequencies = run.artistFrequencies,
                settings = run.settings,
                playlistNamesByTrack = run.playlistNamesByTrack,
                timePreferences = run.engine.timePreferences,
                genrePreferences = run.engine.genrePreferences,
            )
            val offline = offlineMode.value || !waveNetwork
            val minimumStartTracks = 2
            var items = if (offline) {
                val targetOffline = minOf(WAVE_REFILL_BATCH, run.pool.size.coerceAtLeast(minimumStartTracks))
                selectWavePool(run, initial, targetOffline, recycle = true, useEmergency = true)
            } else {
                val ready = when (run.settings.mode) {
                    WaveMode.FOR_YOU -> selectWavePool(run, initial, minimumStartTracks, recycle = false, useEmergency = false)
                    WaveMode.FAMILIAR -> selectWavePool(run, initial, minimumStartTracks, recycle = true, useEmergency = false)
                    WaveMode.NEW -> selectWavePool(run, initial, minimumStartTracks, recycle = false, useEmergency = false, requireUnheard = true)
                    WaveMode.MOOD, WaveMode.ENERGY, WaveMode.CALM ->
                        selectWavePool(run, initial, minimumStartTracks, recycle = false, useEmergency = false, requireModeMatch = true)
                }
                if (ready.size >= minimumStartTracks) ready else {
                    val queued = ready.mapNotNull { exposure(run, it) }
                    val seed = seedId?.let { repository.track(it) }
                    val remainingBudget = (onlineDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(1_500L)
                    val candidates = withTimeoutOrNull(remainingBudget) {
                        run.engine.next(initial.copy(queued = queued), minimumStartTracks - ready.size, seed,
                            startWhenReady = true)
                    }.orEmpty()
                    val combined = (ready + prepareWaveItems(run, candidates)).distinctBy { it.waveRecording() ?: it.mediaId }
                    if (combined.size >= minimumStartTracks) combined else {
                        val combinedQueued = combined.mapNotNull { exposure(run, it) }
                        val fallback = selectWavePool(
                            run,
                            initial.copy(queued = combinedQueued),
                            minimumStartTracks - combined.size,
                            recycle = true,
                            useEmergency = true,
                        )
                        (combined + fallback).distinctBy { it.waveRecording() ?: it.mediaId }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (request != selectionVersion || !app.playbackStartIntent.permits(generation)) return SessionResult(SessionResult.RESULT_SUCCESS)
            val usedNetwork = items.any { it.localConfiguration?.tag is WaveAudio }
            if (usedNetwork) run.blocked = repository.dao.observeWaveBlocked().first().mapTo(hashSetOf()) { it.id }
            currentCoroutineContext().ensureActive()
            if (request != selectionVersion || !app.playbackStartIntent.permits(generation)) return SessionResult(SessionResult.RESULT_SUCCESS)
            val live = player.currentMediaItem
            val liveRecording = live?.waveRecording() ?: live?.mediaId?.let(run.links::get)
            items = items.filterNot { item ->
                item.mediaId == live?.mediaId ||
                    (liveRecording != null && item.waveRecording() == liveRecording) ||
                    item.waveRecording() in run.blocked || DeletedTracks.isDeleted(item.mediaId) ||
                    (item.localConfiguration?.tag as? WaveAudio)?.let { audio ->
                        offlineMode.value || !waveNetwork || (audio.route?.validUntilMs ?: 0L) <= System.currentTimeMillis()
                    } == true
            }
            if (items.size < minimumStartTracks) {
                val errorReason = when {
                    offline -> "Для запуска волны нужны два доступных трека офлайн"
                    run.artistFrequencies.values.any { it == ArtistTasteFrequency.NEVER } && run.pool.isNotEmpty() &&
                        run.pool.all { run.artistFrequencies[it.artistKey] == ArtistTasteFrequency.NEVER || it.recordingId in run.blocked } ->
                        "Все доступные треки скрыты настройками «Твоего звука» или заблокированы"
                    else -> "«Моя волна» пока не нашла два разных трека с доступным аудио"
                }
                return SessionResult(SessionError.ERROR_BAD_VALUE, Bundle().apply {
                    putString(WAVE_START_ERROR, errorReason)
                })
            }
            stopWave()
            waveRun = run
            observeWaveFeedback(run)
            restoreCompleted = true
            setQueueRecovery(false)
            decks.configure(audioSettings.copy(autoplay = true))
            decks.cancelTransition()
            player.shuffleModeEnabled = false
            player.repeatMode = Player.REPEAT_MODE_OFF
            player.setMediaItems(items, 0, 0L)
            decks.prepare()
            if (app.playbackStartIntent.permits(generation)) decks.play()
            if (run.settings != currentWaveSettings) {
                applyWaveSettingsToRun(run, currentWaveSettings)
            }
            publishSessionExtras()
            checkpointQueue(true)
            scheduleWave()
            return SessionResult(SessionResult.RESULT_SUCCESS)
        } finally {
            if (waveStarting === currentCoroutineContext()[Job]) {
                waveStarting = null
                publishSessionExtras()
            }
        }
    }

    private fun stopWave() {
        val old = waveRun ?: return
        waveRun = null
        old.fillWork?.cancel(); old.poolWork?.cancel(); old.renewWork?.cancel(); old.feedbackWork?.cancel()
        old.reactionWork?.cancel(); waveTick?.cancel()
        decks.configure(audioSettings)
        publishSessionExtras()
        updatePolling()
    }

    private suspend fun refreshWavePool(run: WaveRun) {
        val activeSessionId = player.currentMediaItem?.mediaId?.let(history::currentSessionId)
        val snapshot = run.engine.refresh(pendingListens.values.toList(), pendingShows.values.toList(), activeSessionId)
        val pool = run.engine.emergencyPool()
        val items = mediaItems(pool.map(WaveCandidate::track)).associateBy(MediaItem::mediaId)
        run.pool = pool.filter { candidate ->
            items[candidate.track.id]?.let { item ->
                candidate.route?.source != "offline" || item.localConfiguration?.tag is OfflineAsset
            } == true
        }
        run.poolItems = items
        run.memory = snapshot.memory
        run.links = snapshot.links + run.pool.associate { it.track.id to it.recordingId }
        run.blocked = repository.dao.observeWaveBlocked().first().mapTo(mutableSetOf()) { it.id }
        run.artistFrequencies = repository.preferences.tasteArtistFrequencies.first()
        val playlistsById = repository.dao.allPlaylists().associate { it.id to it.name }
        run.playlistNamesByTrack = repository.dao.allPlaylistLinks()
            .groupBy({ it.trackId }, { playlistsById[it.playlistId] })
            .mapValues { (_, names) -> names.filterNotNull().distinct() }
        run.initialized = true
        run.nextPool = SystemClock.elapsedRealtime() + 30_000L
    }

    private fun exposure(run: WaveRun, item: MediaItem): WaveExposure? {
        val id = item.waveRecording() ?: run.links[item.mediaId] ?: return null
        val signal = run.offers.get(item.mediaId)?.moodSignal
            ?: run.pool.firstOrNull { it.track.id == item.mediaId }?.moodSignal
        return WaveExposure(id, item.waveArtist().ifBlank {
            HomeRecordingIdentity.artistKey(item.mediaMetadata.artist?.toString().orEmpty())
        }, item.waveGroups(), item.waveCategory(), signal?.bpm ?: WaveMetadataCache.getTrack(item.mediaId)?.bpm, signal?.energy)
    }

    private fun waveSelection(run: WaveRun): WaveSelection {
        val queued = (player.currentMediaItemIndex + 1 until player.mediaItemCount).mapNotNull { index ->
            exposure(run, player.getMediaItemAt(index))
        }
        val current = player.currentMediaItem?.let { exposure(run, it) }
        val history = if (current != null && run.played.lastOrNull()?.recordingId != current.recordingId)
            run.played.toList() + current else run.played.toList()
        return WaveSelection(history, queued, run.blocked + run.removed, run.feedback, run.memory,
            avoidedWaveGroups(run.feedback, System.currentTimeMillis(), waveConfig),
            artistFrequencies = run.artistFrequencies,
            settings = run.settings,
            playlistNamesByTrack = run.playlistNamesByTrack,
            timePreferences = run.engine.timePreferences,
            genrePreferences = run.engine.genrePreferences)
    }

    private fun observeWaveFeedback(run: WaveRun, restored: Boolean = false) {
        val inbox = WaveInbox(restored)
        run.feedbackWork = scope.launch {
            try {
                repository.dao.observeWaveFeedback(run.startedAt).collect { rows ->
                    if (waveRun !== run) return@collect
                    val groups = run.played.associate { it.recordingId to it.relatedArtists }.toMutableMap()
                    for (index in player.currentMediaItemIndex.coerceAtLeast(0) until player.mediaItemCount) {
                        val item = player.getMediaItemAt(index)
                        item.waveRecording()?.let { groups.putIfAbsent(it, item.waveGroups()) }
                    }
                    val fresh = inbox.update(rows, groups)
                    run.feedback = inbox.events
                    if (fresh.isEmpty()) return@collect
                    run.nextPool = 0
                    if (fresh.none(WaveFeedback::isWaveQueueAction)) {
                        // A listen sustains the direction in upcoming refills. It must not replace
                        // the audible result of the listener's most recent explicit action.
                        scheduleWave()
                        return@collect
                    }
                    run.revision++
                    run.directionRevision++
                    // The running batch was based on the old direction. The current playable queue stays installed.
                    run.fillWork?.cancel()
                    run.reactionWork?.cancel()
                    run.reactionPending = true
                    scheduleWaveReaction(run)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось прочитать сигналы волны") }
        }
    }

    private data class WaveTicket(val revision: Long, val selection: Long, val interaction: Long,
        val index: Int, val occurrence: String?, val playing: Boolean, val remote: Boolean)

    private fun waveTicket(run: WaveRun) = WaveTicket(run.revision, selectionVersion, interactionVersion,
        player.currentMediaItemIndex, player.currentMediaItem?.waveOccurrence(), decks.playWhenReady,
        waveNetwork && !offlineMode.value && !run.networkFallback)

    private fun scheduleWaveReaction(run: WaveRun) {
        if (waveRun !== run || !run.initialized || run.reactionWork?.isActive == true) return
        run.reactionWork = scope.launch {
            delay(waveConfig.reactionDelayMs)
            try {
                run.poolWork?.cancelAndJoin()
                refreshWavePool(run)
                ensureActive()
                if (waveRun !== run) return@launch
                run.reactionPending = false
                reactWave(run)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (error: Exception) {
                run.reactionPending = false
                android.util.Log.w("NeDotify", "Не удалось пересчитать очередь волны", error)
            } finally {
                if (waveRun === run) scheduleWave()
            }
        }
    }

    /** Keep the protected successor, manual inserts and moved occurrences in their exact slots. */
    private suspend fun reactWave(run: WaveRun) {
        val ticket = waveTicket(run)
        val modeChanged = run.pendingModeReaction
        val allowImmediateNext = modeChanged &&
            ticket.index + 2 >= player.mediaItemCount &&
            ticket.index + 1 < player.mediaItemCount &&
            !decks.isTransitioning
        val from = if (allowImmediateNext) ticket.index + 1 else ticket.index + 2
        if (ticket.index < 0 || from >= player.mediaItemCount || waveStarting?.isActive == true) {
            run.pendingModeReaction = false
            return
        }
        val expected = (from until player.mediaItemCount).map(player::getMediaItemAt)
        val protectedSuccessor = if (allowImmediateNext) null else player.getMediaItemAt(from - 1)
        val selection = waveSelection(run).copy(
            queued = listOfNotNull(protectedSuccessor?.let { exposure(run, it) }),
        )
        val slots = expected.map { item ->
            WaveTailSlot(exposure(run, item), item.waveOccurrence() == null || item.waveOccurrence() in run.pinned)
        }
        if (slots.all { it.fixed }) {
            run.pendingModeReaction = false
            return
        }
        val old = expected.mapNotNull { item ->
            val route = (item.localConfiguration?.tag as? WaveAudio)?.route ?: return@mapNotNull null
            run.offers.get(item.mediaId)?.copy(route = route)?.takeIf { ticket.remote }
        }
        val manualIds = expected.filterIndexed { i, _ -> slots[i].fixed }.mapTo(hashSetOf()) { it.mediaId }
        protectedSuccessor?.mediaId?.let(manualIds::add)
        val ready = (run.pool + old).filterNot {
            it.track.id in run.failed || it.track.id in manualIds || DeletedTracks.isDeleted(it.track.id)
        }
        fun current() = waveRun === run && waveStarting?.isActive != true && waveTicket(run) == ticket
        suspend fun plan(pool: List<WaveCandidate>) = withContext(Dispatchers.Default) {
            waveReplacement(waveRanker, waveConfig, selection, slots, pool, System.currentTimeMillis(), modeChanged = modeChanged)
        }
        val canFetchOnline = ticket.remote && waveAccess.audioSources.isNotEmpty() && (ticket.playing || modeChanged)
        var result = if (modeChanged && canFetchOnline) null else plan(ready)
        var extra = emptyMap<String, MediaItem>()
        if (result == null && canFetchOnline) {
            val protected = slots.filter { it.fixed }.mapNotNull { it.exposure?.recordingId }
            val seed = player.currentMediaItem?.mediaId?.let { repository.track(it) }
            val rows = withTimeoutOrNull(8_000L) {
                run.engine.next(selection.copy(blocked = selection.blocked + protected), WAVE_REFILL_BATCH, seed)
            }.orEmpty().filterNot { it.track.id in run.failed || it.track.id in manualIds }
            if (!current()) return
            if (rows.isNotEmpty()) {
                extra = prepareWaveItems(run, rows).associateBy { it.mediaId }
                result = plan(ready + rows.filter { it.track.id in extra })
            } else {
                result = plan(ready)
            }
        }
        if (result == null && modeChanged) result = plan(ready)
        val replacements = result ?: run {
            run.pendingModeReaction = false
            return
        }
        if (!current() || !run.engine.stillAvailable(replacements.filterNotNull())) return
        currentCoroutineContext().ensureActive()
        if (!current()) return
        val now = System.currentTimeMillis()
        val updates = replacements.mapIndexed { i, row ->
            if (row == null) return@mapIndexed expected[i]
            val id = row.track.id
            val relaxMem = row.explanation?.reserve == true || (selection.settings.mode == WaveMode.FAMILIAR && row.familiar)
            if (id in run.failed || DeletedTracks.isDeleted(id) || row.recordingId in run.blocked ||
                row.recordingId in run.removed ||
                (!run.memory.allowed(row.recordingId, now, recycle = relaxMem)) ||
                (row.route?.validUntilMs ?: 0) <= now) return
            val held = expected.firstOrNull { it.mediaId == id }
            val base = run.poolItems[id] ?: extra[id] ?: held ?: return
            val activeRoute = (base.localConfiguration?.tag as? WaveAudio)?.route
            if (activeRoute != null && (activeRoute.validUntilMs <= now || !ticket.remote)) return
            base.markWave(row.recordingId, row.artistKey, row.waveTrace(selection.settings), activeRoute ?: row.route,
                row.relatedArtists, held?.waveOccurrence(), row.category)
        }
        if (decks.replaceUpcoming(from, expected, updates, allowImmediateNext = allowImmediateNext)) {
            run.pendingModeReaction = false
            checkpointQueue(true)
            publishSessionExtras()
            PlaybackDiagnostics.record("wave.reaction", "index" to from, "size" to updates.size)
        } else if (decks.isTransitioning) {
            // Retry from the new playback cursor, never apply a proposal across a handover.
            run.reactionPending = true
        }
    }

    private fun selectWavePool(
        run: WaveRun,
        selection: WaveSelection,
        count: Int,
        recycle: Boolean = true,
        useEmergency: Boolean = true,
        requireUnheard: Boolean = false,
        requireModeMatch: Boolean = false,
    ): List<MediaItem> {
        if (count <= 0) return emptyList()
        val baseEligible = run.pool.filterNot { candidate ->
            val hasOffline = run.poolItems[candidate.track.id]?.localConfiguration?.tag is OfflineAsset ||
                candidate.route?.source == "offline"
            candidate.track.id in run.failed ||
                DeletedTracks.isDeleted(candidate.track.id) ||
                (!hasOffline && repository.availability.isKnownUnavailable(candidate.track.id))
        }
        val eligible = when {
            requireUnheard -> baseEligible.filterNot { it.familiar }
            requireModeMatch -> baseEligible.filter { candidate ->
                val signal = selection.trackSignals[candidate.track.id]
                    ?: candidate.moodSignal
                    ?: WaveTrackSignals.analyze(candidate.track, selection.playlistNamesByTrack[candidate.track.id].orEmpty())
                WaveTrackSignals.scoreForSettings(candidate, selection.settings, signal, waveConfig) > 0.05
            }
            else -> baseEligible
        }
        val now = System.currentTimeMillis()
        val chosen = waveRanker.next(eligible, selection, now, count, allowFallback = recycle && useEmergency).toMutableList()
        while (useEmergency && chosen.size < count) {
            val current = selection.copy(queued = selection.queued + chosen.map(WaveCandidate::exposure))
            val checkNow = System.currentTimeMillis()
            val reserve = if (recycle) eligible else eligible.filter { selection.memory.allowed(it.recordingId, checkNow) }
            val candidate = waveEmergency(reserve, current, run.failed, waveConfig, checkNow) ?: break
            chosen += candidate
        }
        return chosen.mapNotNull { row -> run.poolItems[row.track.id]?.markWave(row.recordingId, row.artistKey,
            row.waveTrace(selection.settings), row.route, row.relatedArtists, category = row.category) }
    }

    private suspend fun prepareWaveItems(run: WaveRun, candidates: List<WaveCandidate>): List<MediaItem> {
        val tracks = repository.persistAutoplayQueue(
            candidates.filterNot { candidate ->
                candidate.route?.source !in setOf("offline", "local", "cache") &&
                    repository.availability.isKnownUnavailable(candidate.track.id)
            }.map(WaveCandidate::track),
        )
        val byId = candidates.associateBy { it.track.id }
        val settings = run.settings
        return mediaItems(tracks).mapNotNull { item ->
            val row = byId[item.mediaId] ?: return@mapNotNull null
            val route = row.route?.takeIf { it.validUntilMs > System.currentTimeMillis() } ?: return@mapNotNull null
            if (route.source == "offline" && item.localConfiguration?.tag !is OfflineAsset) return@mapNotNull null
            val base = if (route.stream == null) item else trackMediaItem(row.track)
            run.offers.put(row.track.id, row)
            base.markWave(row.recordingId, row.artistKey, row.waveTrace(settings), route, row.relatedArtists, category = row.category)
        }
    }

    private fun showWaveItem(item: MediaItem?) {
        val run = waveRun ?: return
        val recording = item?.waveRecording() ?: return
        val occurrence = item.waveOccurrence() ?: return
        if (run.lastShown == occurrence) return
        run.lastShown = occurrence
        exposure(run, item)?.let(run.played::addLast)
        if (run.played.size > waveConfig.recordingWindow) run.played.removeFirst()
        val time = System.currentTimeMillis()
        val event = WaveEvent("show:$occurrence", recording, item.mediaId, null, WaveEventKind.SHOW.name, time)
        pendingShows[event.id] = event
        app.ioScope.launch {
            try {
                repository.dao.insertWaveEvent(event)
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось записать показ трека волны") }
            finally {
                pendingShows.remove(event.id)
            }
        }
    }

    private fun removeWaveUpcoming(run: WaveRun, includeManual: Boolean = false, remove: (MediaItem) -> Boolean) {
        if (waveRun !== run) return
        for (index in player.mediaItemCount - 1 downTo player.currentMediaItemIndex + 1) {
            val item = player.getMediaItemAt(index)
            if ((includeManual || item.waveRecording() != null) && remove(item)) player.removeMediaItem(index)
        }
    }

    private fun waveOffline(run: WaveRun, stopCurrent: Boolean) {
        run.revision++
        run.directionRevision++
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
        publishSessionExtras()
    }

    private fun failWaveItem(item: MediaItem, error: Throwable? = null) {
        val run = waveRun ?: return
        run.failed += item.mediaId
        run.consecutivePlaybackFailures++
        if (error != null && !offlineMode.value && !run.networkFallback &&
            !item.searchLocalOnly() && !item.mediaId.startsWith("hitmos:") &&
            classifyAvailabilityFailure(error, offline = false) == TrackAvailability.UNAVAILABLE
        ) {
            val existingReason = repository.availability.currentStatus(item.mediaId)
                ?.takeIf { it.status == TrackAvailability.UNAVAILABLE }?.reason
            val reason = resolvePlaybackUnavailableReason(error, isLocal = false, existingReason = existingReason)
            repository.availability.recordPlaybackOutcome(item.mediaId, TrackAvailability.UNAVAILABLE, reason)
        }
        if (shouldStopWaveAfterPlaybackFailures(run.consecutivePlaybackFailures)) {
            run.waitingAfterFailure = false
            run.resumeOnRetrySuccess = false
            run.fillWork?.cancel()
            run.renewWork?.cancel()
            val message = (error as? PlaybackException)?.let(::mediaSessionError)
                ?: error?.message?.takeIf(String::isNotBlank)
                ?: "Не удалось воспроизвести треки в «Моей волне»"
            run.statusMessage = message
            decks.cancelTransition()
            decks.pause()
            player.stop()
            decks.suppressPlaybackError(false)
            run.playbackErrorHalted = true
            publishSessionExtras()
            if (error is PlaybackException) {
                reportPlaybackError(error)
            } else {
                session.sendError(SessionError(SessionError.ERROR_IO, message))
            }
            return
        }
        decks.suppressPlaybackError(true)
        if (item.localConfiguration?.tag is WaveAudio) {
            run.failedRemote += item.mediaId
            run.consecutiveRemoteErrors++
            val hasLocalPool = run.pool.any { it.track.id !in run.failed && it.recordingId !in run.blocked }
            if (shouldEnterWaveNetworkFallback(run.consecutiveRemoteErrors, hasLocalPool)) {
                run.networkFallback = true
                run.nextAttempt = SystemClock.elapsedRealtime() + 8_000L
                run.fillWork?.cancel()
                scope.launch {
                    yield()
                    if (waveRun === run && run.networkFallback) removeWaveUpcoming(run) { it.localConfiguration?.tag is WaveAudio }
                }
            } else {
                scope.launch {
                    yield()
                    if (waveRun === run) removeWaveUpcoming(run) { it.mediaId == item.mediaId }
                }
            }
        }
        run.waitingAfterFailure = true
        publishSessionExtras()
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
        if (run.playbackErrorHalted) {
            updatePolling()
            publishSessionExtras()
            return
        }
        if (run.reactionPending && run.reactionWork?.isActive != true && !decks.isTransitioning) scheduleWaveReaction(run)
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed >= run.nextPool && run.poolWork?.isActive != true && run.reactionWork?.isActive != true) {
            run.poolWork = scope.launch {
                run.nextPool = SystemClock.elapsedRealtime() + 30_000L
                try { refreshWavePool(run); scheduleWave() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { android.util.Log.w("NeDotify", "Не удалось обновить резерв волны") }
            }
        }
        if (!run.initialized || player.shuffleModeEnabled || player.repeatMode != Player.REPEAT_MODE_OFF) return
        val playingIntent = decks.playWhenReady
        val desiredAhead = if (playingIntent) WAVE_AHEAD else WAVE_MIN_PAUSED_AHEAD
        if (!playingIntent && (waveAheadCount() >= desiredAhead || run.pausedRefillAttempts >= 3)) {
            updatePolling()
            publishSessionExtras()
            return
        }
        if (playingIntent) decks.trimWaveHistory(waveConfig.recordingWindow)
        val ended = playingIntent && player.playbackState == Player.STATE_ENDED
        val currentBlocked = player.currentMediaItem?.let { exposure(run, it)?.recordingId } in run.blocked
        val currentArtistMuted = player.currentMediaItem?.let { exposure(run, it)?.artistKey }
            ?.let { run.artistFrequencies[it] == ArtistTasteFrequency.NEVER } == true
        val currentExcluded = currentBlocked || currentArtistMuted
        val skip = playingIntent && (run.waitingAfterFailure || currentExcluded)
        // Wait briefly for the first startup frame before bulk refill when a successor is already queued.
        if (shouldDeferWaveStartupRefill(playingIntent, skip, ended, player.playbackState, waveAheadCount(), elapsed, run.startedElapsedMs)) return
        val remote = waveNetwork && !offlineMode.value
        if (run.networkFallback && remote && elapsed >= run.nextAttempt) run.networkFallback = false
        val canFetch = remote && !run.networkFallback && elapsed >= run.nextAttempt && waveAccess.audioSources.isNotEmpty()
        if (canFetch && playingIntent) renewWaveRoutes(run)
        fun ahead() = waveAheadCount()
        val remaining = (player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - player.currentPosition
        val targetLocal = when {
            !remote -> desiredAhead
            !playingIntent && !canFetch -> desiredAhead
            skip || ended || remaining <= 18_000L || !canFetch -> 1
            else -> 0
        }
        if (ahead() < targetLocal) {
            val items = selectWavePool(run, waveSelection(run), minOf(WAVE_REFILL_BATCH, targetLocal - ahead()))
            if (items.isNotEmpty()) {
                run.consecutiveFillFailures = 0
                run.pausedRefillAttempts = 0
                run.statusMessage = null
                decks.appendMediaItems(items)
                publishSessionExtras()
                if (ahead() < targetLocal) scope.launch { yield(); scheduleWave() }
            }
        }
        if ((skip || ended) && ahead() > 0 && playingIntent) {
            run.waitingAfterFailure = false
            decks.cancelTransition()
            player.seekTo(player.currentMediaItemIndex + 1, 0L)
            player.prepare()
        }
        if (ahead() == 0 && (skip || ended)) {
            if (!remote || waveAccess.audioSources.isEmpty()) {
                run.waitingAfterFailure = false
                run.statusMessage = "В «Моей волне» больше нет доступных треков"
                if (ended) decks.finishIfEnded() else {
                    decks.pause()
                    player.stop()
                }
                publishSessionExtras()
                session.sendError(SessionError(SessionError.ERROR_BAD_VALUE, run.statusMessage!!))
                return
            }
            if (currentExcluded &&
                player.playbackState != Player.STATE_IDLE) {
                run.waitingAfterFailure = true
                player.stop()
            }
        }
        if (!canFetch || ahead() >= desiredAhead || run.fillWork?.isActive == true ||
            (run.reactionWork?.isActive == true && ahead() >= 2)) {
            publishSessionExtras()
            return
        }
        val capturedDirection = run.directionRevision
        val capturedSettings = run.settings
        run.fillWork = scope.launch {
            publishSessionExtras()
            try {
                val seed = player.currentMediaItem?.mediaId?.let { repository.track(it) }
                val batchSize = (desiredAhead - ahead()).coerceIn(1, WAVE_REFILL_BATCH)
                val chosen = run.engine.next(waveSelection(run), batchSize, seed)
                ensureActive()
                if (!shouldAcceptWaveRefill(
                        sameRun = waveRun === run,
                        sameDirection = run.directionRevision == capturedDirection,
                        sameSettings = run.settings == capturedSettings,
                        online = waveNetwork && !offlineMode.value,
                    )) {
                    if (waveRun === run && waveNetwork && !offlineMode.value) scheduleWave()
                    return@launch
                }
                val prepared = prepareWaveItems(run, chosen).associateBy(MediaItem::mediaId)
                ensureActive()
                if (!shouldAcceptWaveRefill(
                        sameRun = waveRun === run,
                        sameDirection = run.directionRevision == capturedDirection,
                        sameSettings = run.settings == capturedSettings,
                        online = waveNetwork && !offlineMode.value,
                    )) {
                    if (waveRun === run && waveNetwork && !offlineMode.value) scheduleWave()
                    return@launch
                }
                val needed = (desiredAhead - ahead()).coerceAtLeast(0)
                val add = eligibleWaveChoice(
                    chosen.filter { it.track.id in prepared && it.track.id !in run.failed && !DeletedTracks.isDeleted(it.track.id) },
                    waveSelection(run),
                    System.currentTimeMillis(),
                    needed,
                    waveConfig,
                ).mapNotNull { prepared[it.track.id] }
                val needsAdvance = decks.playWhenReady && (run.waitingAfterFailure || player.playbackState == Player.STATE_ENDED)
                if (add.isNotEmpty()) {
                    run.consecutiveFillFailures = 0
                    run.pausedRefillAttempts = 0
                    run.statusMessage = null
                    decks.appendMediaItems(add)
                    val shouldResume = run.resumeOnRetrySuccess
                    val shouldAdvance = (needsAdvance && decks.playWhenReady) || shouldResume
                    if (shouldAdvance) {
                        run.waitingAfterFailure = false
                        run.resumeOnRetrySuccess = false
                        player.seekTo(player.currentMediaItemIndex + 1, 0L)
                        player.prepare()
                        if (shouldResume && !decks.playWhenReady) decks.play()
                    }
                    checkpointQueue()
                    publishSessionExtras()
                    if (ahead() < desiredAhead) scheduleWave()
                } else {
                    val localSafety = if (ahead() < 2) {
                        selectWavePool(run, waveSelection(run), minOf(WAVE_REFILL_BATCH, 2 - ahead()), recycle = true, useEmergency = true)
                    } else emptyList()
                    if (localSafety.isNotEmpty()) {
                        run.consecutiveFillFailures = 0
                        run.pausedRefillAttempts = 0
                        run.statusMessage = null
                        decks.appendMediaItems(localSafety)
                        val shouldResume = run.resumeOnRetrySuccess
                        val shouldAdvance = (needsAdvance && decks.playWhenReady) || shouldResume
                        if (shouldAdvance) {
                            run.waitingAfterFailure = false
                            run.resumeOnRetrySuccess = false
                            player.seekTo(player.currentMediaItemIndex + 1, 0L)
                            player.prepare()
                            if (shouldResume && !decks.playWhenReady) decks.play()
                        }
                        checkpointQueue()
                        publishSessionExtras()
                    } else {
                        handleWaveFillFailure(
                            run = run,
                            needsAdvance = needsAdvance,
                            ahead = ahead(),
                            exhaustedMessage = "Не удалось подобрать следующие треки под текущие настройки",
                            transientMessage = "Временная ошибка при подборе следующих треков",
                        )
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (waveRun === run) {
                    val needsAdvance = decks.playWhenReady && (run.waitingAfterFailure || player.playbackState == Player.STATE_ENDED)
                    handleWaveFillFailure(
                        run = run,
                        needsAdvance = needsAdvance,
                        ahead = ahead(),
                        exhaustedMessage = "Источники временно недоступны — повторите подбор",
                        transientMessage = "Временная ошибка сети при пополнении очереди",
                    )
                }
            } finally {
                if (waveRun === run) {
                    updatePolling()
                    publishSessionExtras()
                }
            }
        }
    }

    private fun handleWaveFillFailure(
        run: WaveRun,
        needsAdvance: Boolean,
        ahead: Int,
        exhaustedMessage: String,
        transientMessage: String,
    ) {
        run.consecutiveFillFailures++
        if (!decks.playWhenReady) run.pausedRefillAttempts++
        run.nextAttempt = SystemClock.elapsedRealtime() + waveBackoffMs(run.consecutiveFillFailures)
        val exhausted = run.consecutiveFillFailures >= WAVE_MAX_FAILURES_EXHAUSTED
        run.statusMessage = if (exhausted) exhaustedMessage else transientMessage
        if ((needsAdvance || run.resumeOnRetrySuccess) && ahead == 0 && exhausted) {
            run.waitingAfterFailure = false
            run.resumeOnRetrySuccess = false
            if (player.playbackState == Player.STATE_ENDED) decks.finishIfEnded() else decks.pause()
            session.sendError(SessionError(SessionError.ERROR_IO, run.statusMessage!!))
        }
        publishSessionExtras()
    }

    private fun renewWaveRoutes(run: WaveRun) {
        if (run.renewWork?.isActive == true) return
        val now = System.currentTimeMillis()
        val expiring = (player.currentMediaItemIndex + 1 until player.mediaItemCount).take(3).mapNotNull { index ->
            val item = player.getMediaItemAt(index)
            val tag = item.localConfiguration?.tag as? WaveAudio ?: return@mapNotNull null
            val route = tag.route ?: return@mapNotNull null
            if (route.validUntilMs - now <= 20_000L) Triple(item, tag, route) else null
        }
        if (expiring.isEmpty()) return
        run.renewWork = scope.launch {
            for ((item, tag, route) in expiring) {
                val stream = try {
                    val track = repository.track(item.mediaId)
                    if (track == null) null else {
                        val targetSources = if (waveAccess.audioSources.isNotEmpty()) waveAccess.audioSources else setOf(route.source)
                        if (route.source in targetSources) {
                            val fallbackSources = targetSources - route.source
                            repository.resolveWaveAudio(track, setOf(route.source))
                                ?: fallbackSources.takeIf { it.isNotEmpty() }?.let { repository.resolveWaveAudio(track, it) }
                        } else {
                            repository.resolveWaveAudio(track, targetSources)
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { null }
                if (waveRun !== run || !waveNetwork || offlineMode.value || run.networkFallback) return@launch
                if ((player.currentMediaItemIndex + 1 until player.mediaItemCount).none {
                        player.getMediaItemAt(it).waveOccurrence() == item.waveOccurrence() &&
                            player.getMediaItemAt(it).localConfiguration?.tag === tag
                    } || tag.route !== route) continue
                val checkedAt = System.currentTimeMillis()
                val validUntil = stream?.let { if (it.expiresAt > 0) it.expiresAt - 5_000L else checkedAt + 5 * 60_000L }
                if (stream != null && validUntil != null && validUntil > checkedAt) {
                    run.renewFailures.remove(item.mediaId)
                    val actualSource = stream.url.toHttpUrlOrNull()?.let(MediaUrlPolicy::sourceFor) ?: route.source
                    tag.route = route.copy(source = actualSource, validUntilMs = validUntil, stream = stream)
                } else if (route.validUntilMs <= checkedAt) {
                    if (run.renewFailures.size >= 64) run.renewFailures.clear()
                    val failures = (run.renewFailures[item.mediaId] ?: 0) + 1
                    run.renewFailures[item.mediaId] = failures
                    if (failures >= 2 || waveAheadCount() >= 2) {
                        run.failed += item.mediaId
                        run.failedRemote += item.mediaId
                        removeWaveUpcoming(run) { it.localConfiguration?.tag === tag }
                        publishSessionExtras()
                        scheduleWave()
                    } else {
                        // Keep the last upcoming item resolvable lazily on playback instead of collapsing the queue to 1 track.
                        tag.route = null
                        scheduleWave()
                    }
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
                trySend(!power.isDeviceIdleMode && caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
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
                run.revision++
                if (!connected) waveOffline(run, stopCurrent = false) else {
                    run.networkFallback = false
                    run.nextAttempt = 0L
                    run.consecutiveFillFailures = 0
                    run.consecutiveRemoteErrors = 0
                    run.consecutivePlaybackFailures = 0
                    run.playbackErrorHalted = false
                    run.pausedRefillAttempts = 0
                    run.statusMessage = null
                    run.failed.removeAll(run.failedRemote); run.failedRemote.clear()
                    run.renewFailures.clear()
                }
                publishSessionExtras()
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
                    val replacements=planQueueSourceRefresh(comparable,refreshed,index,includeCurrent,
                        merge={old,new->new.withSearchSelectionOf(old)}) {it.mediaId}
                    if(replacements.isNotEmpty()) {
                        decks.cancelTransition()
                        val wasPrepared=player.playbackState!=Player.STATE_IDLE
                        val order=DualDeckPlayer.shuffleTraversal(player)
                        replacements.forEach {player.replaceMediaItem(it.index,it.item)}
                        player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order,0L))
                        val currentAfter = player.currentMediaItem
                        val unplayableOffline = offline && currentAfter?.localConfiguration?.tag !is OfflineAsset &&
                            currentAfter?.localConfiguration?.uri?.scheme !in listOf("content","file")
                        if (unplayableOffline) {
                            decks.pause()
                            player.stop()
                        } else if(replacements.any {it.index==index}) {
                            player.seekTo(index,position)
                            if(wasPrepared || intent)player.prepare()
                            player.playWhenReady=intent
                        }
                    } else {
                        val current=player.currentMediaItem
                        if(offline && current?.localConfiguration?.tag !is OfflineAsset &&
                            current?.localConfiguration?.uri?.scheme !in listOf("content","file"))decks.pause()
                    }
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
            items.zip(selected.items).mapIndexed { index, (item, track) ->
                val entry = snapshot.wave.entries.getOrNull(selected.originalIndices[index])
                if (entry != null && entry.occurrence == null) return@mapIndexed item
                val link = repository.dao.waveRecordingLink(track.id)
                val id = link?.recordingId ?: repository.dao.registerWaveRecording(track, snapshot.wave.startedAt)
                val key = cached[mediaNamespace(track.id)]
                val route = key?.let { WavePlaybackRoute("cache", Long.MAX_VALUE, true, cacheKey = it) }
                item.markWave(id, HomeRecordingIdentity.artistKey(track), entry?.trace?.ifBlank { null }
                    ?: snapshot.wave.explanations[track.id].orEmpty(), route, entry?.groups.orEmpty(), entry?.occurrence,
                    WaveCategory.entries.firstOrNull { it.name == entry?.category })
            }
        }
        val savedWaveSettings = runCatching { repository.preferences.waveSettings.first() }.getOrDefault(currentWaveSettings)
        return RestoredQueue(marked,selected.startIndex,
            if(selected.keptRequestedStart)snapshot.positionMs else 0,
            order,snapshot.repeat,snapshot.shuffle,!selected.keptRequestedStart,
            snapshot.wave.takeIf { selected.keptRequestedStart },
            snapshot.wave?.sessionId?.takeIf { selected.keptRequestedStart }?.let { repository.dao.session(it) }
                ?.takeIf { it.trackId == snapshot.currentId && !it.completed && !it.earlySkip },
            savedWaveSettings)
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
        saved.listening?.let(history::resumeSession)
        currentWaveSettings = saved.waveSettings
        waveSettingsLoaded = true
        val run = newWave(checkpoint.startedAt, saved.waveSettings)
        saved.items.take(saved.index + 1).takeLast(waveConfig.recordingWindow).forEach { item ->
            if (item.waveRecording() != null) exposure(run, item)?.let(run.played::addLast)
        }
        run.lastShown = saved.items.getOrNull(saved.index)?.waveOccurrence()
        run.removed += checkpoint.removed
        checkpoint.entries.filter { it.pinned }.mapNotNullTo(run.pinned) { it.occurrence }
        waveRun = run
        observeWaveFeedback(run, restored = true)
        decks.configure(audioSettings.copy(autoplay = true))
        publishSessionExtras()
        scope.launch {
            yield()
            // After a process restart, signed URLs are gone. Only the current item
            // may re-resolve lazily; refill replaces unresolved upcoming slots.
            removeWaveUpcoming(run) { (it.localConfiguration?.tag as? WaveAudio)?.route == null &&
                it.localConfiguration?.tag is WaveAudio }
            publishSessionExtras()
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
        if (!::session.isInitialized || destroyed) return
        val run = waveRun
        val activeSettings = run?.settings ?: currentWaveSettings
        val ahead = if (run != null) waveAheadCount() else 0
        val offline = offlineMode.value || !waveNetwork
        val status = deriveWaveStatus(
            waveActive = run != null,
            starting = waveStarting?.isActive == true,
            replenishing = run != null && !run.playbackErrorHalted && (run.fillWork?.isActive == true || run.reactionWork?.isActive == true || !run.initialized),
            playWhenReady = ::decks.isInitialized && decks.playWhenReady,
            aheadCount = if (run?.playbackErrorHalted == true) 0 else ahead,
            consecutiveFailures = if (run?.playbackErrorHalted == true) maxOf(run.consecutiveFillFailures, 1) else (run?.consecutiveFillFailures ?: 0),
            offline = offline,
            hasPoolCandidates = run?.pool?.any { it.track.id !in run.failed && it.recordingId !in run.blocked } == true,
            hasErrorMessage = !run?.statusMessage.isNullOrBlank(),
        )
        val statusMessage = if (status == WaveStatus.TEMPORARY_ERROR || status == WaveStatus.EXHAUSTED) run?.statusMessage else null
        val includeSettings = run != null || waveSettingsLoaded
        val notice = if (queueNeedsSelection) queueRecoveryNotice(queueRecoveryHasTracks) else null
        val extrasKey = "$notice|${run != null}|$includeSettings|${activeSettings.mode.storageKey}|${activeSettings.mood.storageKey}|${status.wire}|$statusMessage|$ahead"
        if (extrasKey == lastPublishedExtrasKey) return
        lastPublishedExtrasKey = extrasKey
        session.setSessionExtras(Bundle().apply {
            if (notice != null) putString(QUEUE_RECOVERY_NOTICE, notice)
            putBoolean(WAVE_ACTIVE, run != null)
            putString(WAVE_STATUS, status.wire)
            putInt(WAVE_AHEAD_COUNT, ahead)
            if (statusMessage != null) putString(WAVE_STATUS_MESSAGE, statusMessage)
            if (includeSettings) {
                putString(WAVE_MODE, activeSettings.mode.storageKey)
                putString(WAVE_MOOD, activeSettings.mood.storageKey)
            }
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
    private fun handleTerminalPlaybackError(
        error: PlaybackException,
        item: MediaItem?,
        id: String?,
        waveItem: MediaItem?,
        offline: OfflineAsset?,
    ) {
        if (id != null && waveItem == null && offline == null) {
            val skipGlobalRecord = item?.searchLocalOnly() == true || id.startsWith("hitmos:")
            val unavailable = !skipGlobalRecord &&
                classifyAvailabilityFailure(error, offlineMode.value) == TrackAvailability.UNAVAILABLE
            if (unavailable) {
                val isLocal = item?.localConfiguration?.uri?.scheme in setOf("content", "file")
                val existingReason = repository.availability.currentStatus(id)
                    ?.takeIf { it.status == TrackAvailability.UNAVAILABLE }?.reason
                val reason = resolvePlaybackUnavailableReason(error, isLocal = isLocal, existingReason = existingReason)
                repository.availability.recordPlaybackOutcome(id, TrackAvailability.UNAVAILABLE, reason, isLocal = isLocal)
                if (player.playWhenReady && player.mediaItemCount > 1 && consecutiveUnavailableSkips < 3) {
                    val nextIndex = nextPlayableQueueIndex(player.currentMediaItemIndex)
                    if (nextIndex != null) {
                        consecutiveUnavailableSkips++
                        app.uiEvents.postMessage("Трек недоступен — переходим к следующему")
                        player.seekToDefaultPosition(nextIndex)
                        player.prepare()
                        player.play()
                        return
                    }
                }
            }
        }
        reportPlaybackError(error)
    }

    private fun nextPlayableQueueIndex(currentIndex: Int): Int? {
        val offline = offlineMode.value
        return findNextPlayableWindowIndex(
            timeline = player.currentTimeline,
            currentIndex = currentIndex,
            repeatMode = player.repeatMode,
            shuffleModeEnabled = player.shuffleModeEnabled,
        ) { idx ->
            if (idx !in 0 until player.mediaItemCount) return@findNextPlayableWindowIndex false
            val candidate = player.getMediaItemAt(idx)
            if (candidate.localConfiguration?.tag is OfflineAsset) return@findNextPlayableWindowIndex true
            val isLocalUri = candidate.localConfiguration?.uri?.scheme in setOf("content", "file")
            if (offline && !isLocalUri) return@findNextPlayableWindowIndex false
            !repository.availability.isKnownUnavailable(candidate.mediaId)
        }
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
        checkpointRequests.trySend(QueueCheckpointRequest(currentQueueSnapshot(),force))
    }
    private fun currentQueueSnapshot():QueueSnapshot {
        val count=player.mediaItemCount
        val ids=ArrayList<String>(count)
        val run=waveRun
        val traces=if(run!=null)LinkedHashMap<String,String>() else null
        val entries=if(run!=null)ArrayList<WaveEntryCheckpoint>(count) else null
        for(index in 0 until count) {
            val item=player.getMediaItemAt(index)
            ids+=item.mediaId
            if(run!=null) {
                val metadata=item.mediaMetadata
                val trace=metadata.extras?.getString(WAVE_TRACE)
                if(!trace.isNullOrBlank())traces!![item.mediaId]=trace
                val occurrence=item.waveOccurrence()
                entries!!+=WaveEntryCheckpoint(occurrence,item.waveGroups(),item.waveCategory()?.name,
                    pinned=occurrence in run.pinned,trace=trace.orEmpty())
            }
        }
        val order=player.shuffleOrder
        val shuffled=ArrayList<Int>(count);var orderIndex=order.firstIndex
        while(orderIndex!=C.INDEX_UNSET && shuffled.size<count){shuffled+=orderIndex;orderIndex=order.getNextIndex(orderIndex)}
        val currentId=player.currentMediaItem?.mediaId.orEmpty()
        return QueueSnapshot(ids,player.currentMediaItemIndex,currentId,
            player.repeatMode,player.shuffleModeEnabled,shuffled,player.currentPosition,
            run?.let { wave -> WaveQueueCheckpoint(wave.startedAt, traces.orEmpty(), entries.orEmpty(),
                sessionId=history.currentSessionId(currentId), removed=wave.removed.toSet()) })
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
        PlaybackSleepTimer.cancel()
        releaseTemporaryForeground(isDestroying=true)
        originIsland.release()
        bitmapLoader.release()
        history.playing(false);checkpointQueue(true);checkpointRequests.close();scope.cancel();session.release();decks.release()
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
