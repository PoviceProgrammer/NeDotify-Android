package ru.nedotify.app.player

import android.app.PendingIntent
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import android.os.Bundle
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.*
import androidx.core.net.toUri
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.*
import ru.nedotify.app.MainActivity
import ru.nedotify.app.NeDotifyApp
import ru.nedotify.app.data.*
import ru.nedotify.app.downloads.*
import kotlinx.coroutines.flow.*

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
    private var restore:Job?=null
    private var recovery:Job?=null
    private var pendingSet:Job?=null
    private val checkpoint=QueueCheckpoint(POSITION_STEP_MS)
    private var audioSettings=AudioSettings()
    private var autoplayAttempt=""
    private var autoplayRetryAt=0L
    private var destroyed=false
    private var restoreCompleted=false
    private val detachingOffline=mutableMapOf<String,String>()
    private val checkpointPolling=MutableStateFlow(false)
    private val autoplayPolling=MutableStateFlow(false)
    private val sourceRefreshVersion=MutableStateFlow(0L)
    private var interactionVersion=0L
    private var selectionVersion=0L
    private var explicitQueueBoundaryId:String?=null
    private var explicitQueueBoundaryIndex=-1
    /** The controller that asked for the last play: a refusal is reported to it. */
    private var lastPlayController:MediaSession.ControllerInfo?=null
    private val selectionGate=PendingSelectionGate()
    private data class RestoredQueue(val items:List<MediaItem>,val index:Int,val position:Long,
        val shuffleOrder:IntArray?,val repeat:Int,val shuffled:Boolean)

    override fun onCreate() {
        super.onCreate()
        // The media client: no total call budget, a per-hop URL policy and the
        // headers the CDNs expect. The metadata client would cut a track off
        // in the middle, because Media3 reads the body through one call.
        val local=DefaultDataSource.Factory(this)
        // The cache key must not be the signed URL: every re-resolution signs
        // a new one, and the bytes that were already fetched would be
        // orphaned. The resolver puts the identity of the track into the data
        // spec, and the key factory turns it into the key.
        val source=DataSource.Factory {PlaybackDataSource(local) {
            val upstream=DefaultDataSource.Factory(this,OkHttpDataSource.Factory(repository.network.mediaHttp))
            CacheDataSource.Factory().setCache(app.audioCache)
            .setCacheKeyFactory {spec->streamingCacheKey(spec.key,spec.uri.toString())}
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)}}
        // Resolve a prepared item before the factory chooses its parser. The two
        // decks share immutable configuration; factory creation is serialized below.
        val loadErrors=DefaultLoadErrorHandlingPolicy()
        val formats=DefaultMediaSourceFactory(source).setLoadErrorHandlingPolicy(loadErrors)
        val online=object:MediaSource.Factory by formats {
            override fun createMediaSource(item:MediaItem):MediaSource {
                if(item.localConfiguration?.uri?.scheme!="nedotify")return synchronized(formats){formats.createMediaSource(item)}
                return ResolvingMediaSource(item) {
                    val track=repository.track(it.mediaId)?:throw SourceFailure("Трек отсутствует в библиотеке")
                    val resolved=repository.resolve(track)
                    val hls=resolved.mimeType.equals("application/x-mpegURL",true)
                    synchronized(formats){formats.createMediaSource(it.buildUpon().setUri(resolved.url.toUri()).setMimeType(resolved.mimeType)
                        .setCustomCacheKey(if(hls)null else track.id).build())}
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
            onPlaybackInterrupted={selectionGate.interruptPlay()}
            onPlaybackRefused={reason->reportRefusal(reason)}
            onQueueSet={id,index->restoreCompleted=true;autoplayAttempt="";explicitQueueBoundaryId=id;explicitQueueBoundaryIndex=index}
            onQueueMutation={selectionGate.queueChangeExecuted(session.controllerForCurrentRequest)}
            // The gate decides once per executed play; the decision is consumed.
            playRefusal={playWhenReady->
                lastPlayController=session.controllerForCurrentRequest
                val stale=selectionGate.evaluatePlay(playWhenReady,lastPlayController)
                // An allowed play has no offender: the next refusal is broadcast.
                if(!stale)lastPlayController=null
                playbackRefusal(playWhenReady,stale)
            }
            canStartPlayback={selectionGate.canStartPlayback(session.controllerForCurrentRequest)}
            onHandover={id->history.transition(id,true)}
            onFocusDenied={session.sendError(SessionError(SessionError.ERROR_INVALID_STATE,"Аудиовыход занят. Повторите воспроизведение"))}
        }
        session=MediaSession.Builder(this,decks).setSessionActivity(PendingIntent.getActivity(this,0,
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
                override fun onConnect(mediaSession:MediaSession,controller:MediaSession.ControllerInfo):MediaSession.ConnectionResult {
                    return if(controller.packageName==packageName || controller.isTrusted)
                        MediaSession.ConnectionResult.accept(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                            .add(DETACH_OFFLINE_COMMAND).build(),MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                    else MediaSession.ConnectionResult.reject()
                }
                override fun onCustomCommand(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,command:SessionCommand,args:Bundle):ListenableFuture<SessionResult> {
                    if(command.customAction!=DETACH_OFFLINE_ACTION)return super.onCustomCommand(mediaSession,controller,command,args)
                    val id=args.getString(OFFLINE_TRACK_ID).orEmpty()
                    if(id.isBlank())return com.google.common.util.concurrent.Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
                    return resolveFuture(controller,false) {
                        val track=repository.dao.track(id)
                        val generation=repository.dao.download(id)?.generation
                        currentCoroutineContext().ensureActive()
                        interactionVersion++
                        if(generation!=null)detachingOffline[id]=generation
                        try {
                            decks.detachOfflineSource(id,track?.let {trackMediaItem(it,null)})
                            withTimeout(10_000){decks.awaitPendingDecoderCommands();app.downloads.offlineReads.awaitClosed(id)}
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
                override fun onSetMediaItems(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,items:MutableList<MediaItem>,startIndex:Int,startPositionMs:Long):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    // A new selection supersedes an older pending one; a transport command
                    // does not, so the pending selection is guarded by its own version.
                    interactionVersion++;selectionVersion++
                    restore?.cancel();recovery?.cancel();pendingSet?.cancel();retryCount=0;decks.cancelTransition(false)
                    return resolveFuture(controller,true) {
                        val selected=readQueue(items.map {it.mediaId},startIndex)
                        MediaSession.MediaItemsWithStartPosition(mediaItems(selected.items),selected.startIndex,
                            if(selected.keptRequestedStart)startPositionMs else 0L)
                    }
                }
                override fun onAddMediaItems(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,items:MutableList<MediaItem>):ListenableFuture<MutableList<MediaItem>> {
                    interactionVersion++
                    selectionGate.queueChangeExecuted(controller)
                    return resolveFuture(controller,false) {mediaItems(readQueue(items.map {it.mediaId},0).items).toMutableList()}
                }
                override fun onPlaybackResumption(mediaSession:MediaSession,controller:MediaSession.ControllerInfo,isForPlayback:Boolean):ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    interactionVersion++;selectionVersion++;restore?.cancel()
                    return resolveFuture(controller,true) {
                        val snapshot=QueueSnapshotCodec.decode(repository.preferences.queue())?:throw SourceFailure("Сохранённая очередь пуста")
                        val selected=readQueue(snapshot.ids,snapshot.index)
                        MediaSession.MediaItemsWithStartPosition(mediaItems(selected.items),selected.startIndex,
                            if(selected.keptRequestedStart)snapshot.positionMs else 0L)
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
                recovery?.cancel();retryCount=0;decks.suppressPlaybackError(false)
                // The boundary belongs to the queue that set it: only the transition
                // that the set itself caused is an explicit queue boundary. A later,
                // unrelated transition to the same item is not a boundary - the listen
                // must not be split (P3-05).
                val newQueue=isExplicitQueueBoundary(reason,item?.mediaId,player.currentMediaItemIndex,
                    explicitQueueBoundaryId,explicitQueueBoundaryIndex)
                explicitQueueBoundaryId=null;explicitQueueBoundaryIndex=-1
                if(!decks.isHandover)history.transition(item?.mediaId,
                    reason==Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason==Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                    forceNewSession=newQueue || reason!=Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
            }
            override fun onIsPlayingChanged(isPlaying:Boolean) {
                history.playing(isPlaying)
                if(!isPlaying)sourceRefreshVersion.value++
            }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                if(!playWhenReady && reason==Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)recovery?.cancel()
            }
            override fun onEvents(player:Player,events:Player.Events) {
                updatePolling()
            }
            override fun onPlaybackStateChanged(state:Int) {
                if(state==Player.STATE_READY){retryCount=0;decks.suppressPlaybackError(false)}
                if(state==Player.STATE_ENDED)history.checkpoint(true)
            }
            override fun onPlayerError(error:PlaybackException) {
                val offline=player.currentMediaItem?.localConfiguration?.tag as? OfflineAsset
                if(offline!=null) {
                    val reason="Не удалось прочитать скачанный трек. Загрузите его повторно"
                    session.sendError(SessionError(SessionError.ERROR_IO,reason))
                    scope.launch {repository.dao.downloadState(offline.id,offline.generation,"failed",reason)}
                    return
                }
                val id=player.currentMediaItem?.mediaId
                // A self-healing error must not be shown: the automatic recovery runs
                // first and reports the failure only when it does not help.
                if(id==null || retryCount>=1 || !player.playWhenReady) {
                    reportPlaybackError(error);return
                }
                retryCount++
                decks.suppressPlaybackError(true)
                val position=player.currentPosition;val index=player.currentMediaItemIndex
                recovery=scope.launch {
                    // The self-healing path runs exactly when something has already
                    // gone wrong: no exception may escape into the app's crash handler.
                    try {
                        repository.invalidate(id)
                        ensureActive()
                        if(!destroyed&&player.currentMediaItem?.mediaId==id &&
                            player.currentMediaItemIndex==index && player.playWhenReady) {
                            decks.cancelTransition()
                            player.seekTo(index,position);player.prepare() // prepare retains playWhenReady; a paused user is never resumed.
                        }
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception) {
                        // The recovery did not help: the failure is reported like any
                        // other playback error.
                        decks.suppressPlaybackError(false);reportPlaybackError(error)
                    }
                }
            }
        })
        val restoreVersion=interactionVersion
        restore=scope.launch {
            try {
                guardedPlaybackMutation(
                    prepare={
                        app.awaitUiBootstrap()
                        val saved=repository.preferences.queue()
                        val snapshot=saved.takeIf {it.isNotBlank()}?.let {QueueSnapshotCodec.decode(it)}
                        if(snapshot==null||snapshot.ids.isEmpty())null else {
                            val ids=snapshot.ids
                            val selected=readQueue(ids,snapshot.index)
                            val remap=selected.originalIndices.withIndex().associate {it.value to it.index}
                            RestoredQueue(mediaItems(selected.items),selected.startIndex,
                                if(selected.keptRequestedStart)snapshot.positionMs else 0,
                                snapshot.shuffleOrder.takeIf {it.sorted()==ids.indices.toList()}?.mapNotNull {remap[it]}?.toIntArray(),
                                snapshot.repeat.coerceIn(0,2),snapshot.shuffle)
                        }
                    },
                    stillCurrent={restoreVersion==interactionVersion && player.mediaItemCount==0},
                    apply={saved->if(saved!=null) {
                        player.setMediaItems(saved.items,saved.index,saved.position)
                        saved.shuffleOrder?.let {player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(it,0L))}
                        player.repeatMode=saved.repeat;player.shuffleModeEnabled=saved.shuffled
                        // Keep the restored queue paused and lazy until the user's first play.
                    }})
            } catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){ /* Bad/empty saved data cannot prevent a new queue. */ }
            finally {if(restoreVersion==interactionVersion && !destroyed)restoreCompleted=true}
        }
        scope.launch {checkpointPolling.collectLatest {playing->if(playing)while(isActive) {
            delay(5000)
            if(player.isPlaying){history.checkpoint();checkpointQueue()}
        }}}
        launchReady {repository.audioSettings.settings.collect {settings->
            if(settings.autoplay!=audioSettings.autoplay)autoplayAttempt=""
            audioSettings=settings;decks.configure(settings);updatePolling()
        }}
        scope.launch {autoplayPolling.collectLatest {enabled->if(enabled)while(isActive) {
            delay(2000)
            if(!audioSettings.autoplay || !decks.playWhenReady || player.mediaItemCount==0 ||
                player.playerError!=null || (!player.isPlaying && player.playbackState!=Player.STATE_ENDED) ||
                player.repeatMode!=Player.REPEAT_MODE_OFF || SystemClock.elapsedRealtime()<autoplayRetryAt)continue
            // Use traversal order rather than numeric index: shuffling can end on any item.
            val timeline=player.currentTimeline
            if(timeline.isEmpty)continue
            val next=timeline.getNextWindowIndex(player.currentMediaItemIndex,Player.REPEAT_MODE_OFF,player.shuffleModeEnabled)
            if(next!=C.INDEX_UNSET && timeline.getNextWindowIndex(next,Player.REPEAT_MODE_OFF,player.shuffleModeEnabled)!=C.INDEX_UNSET)continue
            val ids=(0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}
            val key=ids.joinToString("\u0000")
            if(autoplayAttempt==key) {decks.finishIfEnded();continue}
            autoplayAttempt=key
            val requestVersion=interactionVersion
            try {
                val recommendations=repository.flowCandidates(ids.toSet(),12)
                ensureActive()
                fun stillCurrent()=requestVersion==interactionVersion && audioSettings.autoplay && decks.playWhenReady &&
                    player.playerError==null && (player.isPlaying || player.playbackState==Player.STATE_ENDED) &&
                    (0 until player.mediaItemCount).map {player.getMediaItemAt(it).mediaId}==ids
                if(stillCurrent()) {
                    val additions=recommendations.filterNot {it.id in ids}.distinctBy {it.id}
                    if(additions.isNotEmpty()) {
                        val appended=guardedPlaybackMutation(
                            prepare={repository.stageQueue(additions,append=true);mediaItems(additions)},
                            stillCurrent=::stillCurrent,
                            apply={items->
                                val traversal=if(player.shuffleModeEnabled)DualDeckPlayer.shuffleTraversal(player) else null
                                decks.appendMediaItems(items)
                                if(traversal!=null)player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(
                                    appendedShuffleTraversal(traversal,ids.size,items.size),0L))
                                if(player.playbackState==Player.STATE_ENDED && decks.playWhenReady) {
                                    decks.seekTo(ids.size,0L);decks.prepare()
                                }
                            })
                        if(!appended)autoplayAttempt=""
                    } else {autoplayAttempt="";autoplayRetryAt=SystemClock.elapsedRealtime()+30_000;decks.finishIfEnded()}
                } else autoplayAttempt=""
            } catch(cancelled:CancellationException) {throw cancelled}
            catch(_:Exception) {autoplayAttempt="";autoplayRetryAt=SystemClock.elapsedRealtime()+30_000}
        }}}
        launchReady {
            var previousOffline:Boolean?=null
            val completed=repository.dao.downloads().map {rows->rows.mapNotNull {row->
                row.download.takeIf {it.state=="complete" && it.uri.isNotBlank()}?.let {OfflineAsset(it.trackId,it.uri,it.mimeType,it.generation)}
            }.associateBy {it.id}}.distinctUntilChanged()
            combine(repository.preferences.appearance.map {it.offline}.distinctUntilChanged(),completed,sourceRefreshVersion) {offline,assets,_->offline to assets}
                .collectLatest {(offline,assets)->
                    detachingOffline.entries.removeAll {entry->assets[entry.key]?.generation!=entry.value}
                    if(offline && previousOffline!=true) {
                        interactionVersion++;decks.cancelTransition()
                        // Stop an already-open remote/HLS loader before any Room await. A
                        // paused ExoPlayer may keep buffering; stop retains its queue/position.
                        val current=player.currentMediaItem
                        if(current!=null && current.localConfiguration?.tag !is OfflineAsset &&
                            current.localConfiguration?.uri?.scheme !in listOf("content","file")) {decks.pause();decks.stop()}
                    }
                    if(!offline && previousOffline==true){autoplayAttempt="";autoplayRetryAt=0L}
                    previousOffline=offline
                    try {refreshQueueSources(offline,assets)}
                    catch(cancelled:CancellationException){throw cancelled}
                    catch(_:Exception) {
                        if(offline)decks.pause()
                        session.sendError(SessionError(SessionError.ERROR_IO,"Не удалось обновить доступность скачанной музыки"))
                    }
                }
        }
    }
    private fun updatePolling() {
        checkpointPolling.value=player.isPlaying
        autoplayPolling.value=audioSettings.autoplay && decks.playWhenReady &&
            (player.isPlaying || player.playbackState==Player.STATE_ENDED)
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
                    val replacements=planQueueSourceRefresh(items,refreshed,index,includeCurrent) {it.mediaId}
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
    private fun <T> resolveFuture(controller:MediaSession.ControllerInfo,replacesQueue:Boolean,block:suspend ()->T):ListenableFuture<T> {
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
                if(requestVersion==selectionVersion && scope.isActive)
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
        if(replacesQueue){pendingSet=job;selectionGate.begin(future,controller)}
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
            player.repeatMode,player.shuffleModeEnabled,shuffled,player.currentPosition)
    }
    override fun onGetSession(controllerInfo:MediaSession.ControllerInfo)=session
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val result=super.onStartCommand(intent,flags,startId)
        val key=intent?.takeIf {it.action==Intent.ACTION_MEDIA_BUTTON}?.let {
            IntentCompat.getParcelableExtra(it,Intent.EXTRA_KEY_EVENT,KeyEvent::class.java)
        }
        val actionableMediaButton=key?.let {it.action==KeyEvent.ACTION_DOWN && it.repeatCount==0 &&
            it.keyCode in setOf(KeyEvent.KEYCODE_MEDIA_PLAY,KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_MEDIA_PAUSE,KeyEvent.KEYCODE_MEDIA_NEXT,KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_STOP,KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD)}==true
        if(!isPlaybackOngoing) {
            // An exported session must remain discoverable to trusted controllers. An
            // arbitrary foreground start, however, cannot be left idle until Android's
            // foreground deadline. Satisfy and close that started-service contract.
            val notifications=getSystemService(NotificationManager::class.java)
            notifications.createNotificationChannel(NotificationChannel("playback-shutdown","Плеер",NotificationManager.IMPORTANCE_LOW))
            try {
                startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,Notification.Builder(this,"playback-shutdown")
                    .setSmallIcon(ru.nedotify.app.R.drawable.ic_nedotify).setContentTitle("NeDotify").build())
            } catch(_:IllegalStateException) { /* Android may already have withdrawn start eligibility. */ }
            if(!decks.playWhenReady && !actionableMediaButton) {
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)
                return START_NOT_STICKY
            }
            // The media-button path is asynchronous. A malformed/unsupported button
            // must not leave a started foreground service behind after that dispatch.
            scope.launch {
                delay(1500)
                if(!isPlaybackOngoing && (!decks.playWhenReady || player.mediaItemCount==0)) {
                    stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId)
                }
            }
        }
        return result
    }
    override fun onTaskRemoved(rootIntent:Intent?) {if(!decks.playWhenReady || player.mediaItemCount==0)stopSelf()}
    override fun onDestroy() {
        destroyed=true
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
