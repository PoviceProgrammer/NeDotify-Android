package ru.nedotify.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import ru.nedotify.app.data.AudioSettings

/**
 * The MediaSession always sees this one Player. Swapping its delegate preserves the prepared,
 * already audible incoming decoder, its position, queue index and exact shuffle traversal.
 * Both decoders deliberately have automatic audio focus disabled: one shared request owns audio.
 */
@UnstableApi
internal class DualDeckPlayer(
    context:Context,
    first:ExoPlayer,
    second:ExoPlayer,
    scope:CoroutineScope,
    private val elapsed:()->Long=SystemClock::elapsedRealtime,
):SessionPlayerBridge(first) {
    private val appContext=context.applicationContext
    private val decks=arrayOf(first,second)
    private var activeSlot=0
    val active:ExoPlayer get()=decks[activeSlot]
    private val standby:ExoPlayer get()=decks[1-activeSlot]
    private val effects=AsyncAudioEffectsController(virtualizerModes = ::mediaVirtualizerModes) {applyVolumes()}
    private val manager=appContext.getSystemService(AudioManager::class.java)
    private val focusState=PlaybackFocusState()
    private var userVolume=1f
    private var sleepGain = 1f
    private var sleepAtTrackEnd = false
    var onSleepTrackEnd: () -> Unit = {}
    private var unmutedVolume=1f
    private var ducked=false
    private var settings=AudioSettings()
    private var targetIndex=C.INDEX_UNSET
    private var targetId:String?=null
    private var preparedFor:String?=null
    private var blockedFor:String?=null
    private var fadeStarted=0L
    private var fadeDuration=0L
    private val transitionRecovery=CrossfadeRecovery()
    private var outgoingGain=1f
    private var incomingGain=0f
    private var closed=false
    private var suppressError=false
    private var preservingAppend=false
    private var refreshQueuedStreams=false
    fun suppressPlaybackError(value:Boolean) {suppressError=value;invalidateState()}
    var isHandover=false
        private set
    /** The next boundary is already prepared on the standby deck (or handing over right now). */
    val isTransitioning:Boolean get()=!closed && (targetIndex!=C.INDEX_UNSET || isHandover)
    var onHandover:(String)->Unit={}
    /** A real user action: it supersedes the running restore/autoplay/refresh requests. */
    var onUserInteraction:()->Unit={}
    var onStandbyError:(MediaItem, PlaybackException)->Unit={_,_->}
    /** The playback environment changed or another controller paused: a queued play must not resume. */
    var onPlaybackInterrupted:(explicitPause:Boolean)->Unit={}
    /** The gate refused the play: the controller must be able to tell "refused" from "succeeded". */
    var onPlaybackRefused:(String)->Unit={}
    var onQueueSet:(String,Int,Long)->Unit={_,_,_->}
    var onSeekCommand:(Int,Int)->Unit={_,_->}
    var onRepeatModeCommand:(Int)->Unit={}
    var onQueueInstalled:(List<MediaItem>)->Unit={}
    var onQueueMediaSelected:()->Unit={}
    var onQueueMutation:()->Unit={}
    var onManualWaveEdit:(moved:List<MediaItem>, removed:List<MediaItem>)->Unit={_,_->}

    private fun editedRange(from: Int, to: Int) = (from.coerceAtLeast(0) until minOf(to, active.mediaItemCount))
        .map(active::getMediaItemAt)
    /**
     * The gate's decision for the play that is executed now: the refusal reason,
     * or null when the play may start. The gate consumes the play, so the
     * decision must be asked exactly once per play.
     */
    var playRefusal:(Boolean)->String?={null}
    var canStartPlayback:(List<MediaItem>)->Boolean={true}
    var prepareForAudioFocus:()->Boolean={true}
    var onFocusDenied:(foregroundReady:Boolean)->Unit={}
    private val focusRequest=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener({change->audioFocusChanged(change)},Handler(Looper.getMainLooper()))
        .build()
    private val noisyReceiver=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            if(intent.action==AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        }
    }
    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            if (addedDevices.any(AudioDeviceInfo::isSink)) effects.refreshOutput()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
            if (removedDevices.any(AudioDeviceInfo::isSink)) effects.refreshOutput()
        }
    }

    @Suppress("DEPRECATION")
    private fun mediaVirtualizerModes(): Set<Int> {
        if (Build.VERSION.SDK_INT < 33) return emptySet()
        return runCatching { manager.getAudioDevicesForAttributes(focusRequest.audioAttributes).mapNotNull { device ->
            when (device.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> Virtualizer.VIRTUALIZATION_MODE_TRANSAURAL
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET -> Virtualizer.VIRTUALIZATION_MODE_BINAURAL
                else -> null
            }
        }.toSet() }.getOrDefault(emptySet())
    }
    private val tick:Job
    private val polling=MutableStateFlow(false)
    private val pollWake=MutableStateFlow(0L)
    private fun needsPolling()=!closed && (fadeDuration>0 ||
        (!sleepAtTrackEnd && focusState.canPlay && settings.crossfadeSeconds>0 && active.isPlaying))

    private fun nextPollDelayMs(): Long {
        if (fadeDuration > 0L) return 40L
        val current = active
        if (!current.isPlaying || current.isCurrentMediaItemLive || current.isPlayingAd) return 200L
        val duration = current.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return 200L
        val speed = current.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
        val remainingMs = ((duration - current.currentPosition).coerceAtLeast(0L) / speed).toLong()
        val prepareWindowMs = settings.crossfadeSeconds * 1000L + 12_000L
        val untilWindowMs = remainingMs - prepareWindowMs
        return if (untilWindowMs > 400L) {
            minOf(2_000L, untilWindowMs / 2L).coerceAtLeast(200L)
        } else {
            200L
        }
    }

    init {
        decks.forEachIndexed {slot,deck->
            deck.addListener(object:Player.Listener {
                override fun onEvents(player:Player,events:Player.Events) {polling.value=needsPolling()}
                override fun onAudioSessionIdChanged(audioSessionId:Int) {
                    effects.session(slot,audioSessionId,slot==activeSlot);applyVolumes()
                }
                override fun onMediaItemTransition(mediaItem:MediaItem?,reason:Int) {
                    if(slot==activeSlot && !isHandover) {cancelTransition();blockedFor=null}
                }
                override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                    if (slot == activeSlot && !playWhenReady && sleepAtTrackEnd &&
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) finishSleepAtTrackEnd()
                    if(slot==activeSlot && !playWhenReady && fadeDuration>0 &&
                        reason==Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)transitionRecovery.boundaryPause()
                }
                override fun onPlaybackStateChanged(playbackState:Int) {
                    if (slot == activeSlot && playbackState == Player.STATE_ENDED && sleepAtTrackEnd) finishSleepAtTrackEnd()
                    if(slot==activeSlot && playbackState==Player.STATE_ENDED && fadeDuration==0L && !settings.autoplay)
                        finishIfEnded()
                }
                override fun onPlayerError(error:PlaybackException) {
                    if(slot!=activeSlot) {
                        blockedFor=currentKey()
                        deck.currentMediaItem?.let { onStandbyError(it, error) }
                    }
                    cancelTransition()
                }
                override fun onTimelineChanged(timeline:Timeline,reason:Int) {
                    if(slot==activeSlot && reason==Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED && !isHandover && !preservingAppend) {
                        cancelTransition()
                        if(timeline.isEmpty)pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
                    }
                }
            })
        }
        ContextCompat.registerReceiver(appContext,noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),ContextCompat.RECEIVER_NOT_EXPORTED)
        manager.registerAudioDeviceCallback(outputDeviceCallback, Handler(Looper.getMainLooper()))
        tick=scope.launch {
            polling.combine(pollWake) { enabled, _ -> enabled }.collectLatest {enabled->if(enabled) {
                while(isActive && needsPolling()) {
                    delay(nextPollDelayMs())
                    if(!closed)advanceTransition()
                }
                polling.value=needsPolling()
            }}
        }
    }

    fun configure(value:AudioSettings) {
        val normalized=value.normalized()
        if (normalized.tools.playbackRate != settings.tools.playbackRate || normalized.tools.playbackPitch != settings.tools.playbackPitch) {
            val parameters = PlaybackParameters(normalized.tools.playbackRate, normalized.tools.playbackPitch)
            active.playbackParameters = parameters
            standby.playbackParameters = parameters
        }
        val crossfadeChanged = normalized.crossfadeSeconds != settings.crossfadeSeconds
        refreshQueuedStreams = refreshQueuedStreams || normalized.quality != settings.quality
        settings=normalized
        if (crossfadeChanged || (refreshQueuedStreams && fadeDuration == 0L && targetIndex != C.INDEX_UNSET)) {
            cancelTransition()
        } else {
            refreshPreparedStreams()
        }
        effects.configure(normalized);applyVolumes()
        if(!normalized.autoplay)finishIfEnded()
        polling.value=needsPolling()
    }

    fun setSleepAtTrackEnd(enabled: Boolean) {
        if (closed || sleepAtTrackEnd == enabled) return
        sleepAtTrackEnd = enabled
        if (enabled) cancelTransition(resumeBoundary = false)
        else active.pauseAtEndOfMediaItems = fadeDuration > 0L
        polling.value = needsPolling()
    }

    fun setSleepGain(value: Float) {
        if (closed) return
        sleepGain = value
        applyVolumes()
    }

    private fun finishSleepAtTrackEnd() {
        sleepAtTrackEnd = false
        pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
        onSleepTrackEnd()
    }
    /** A service-owned append does not change the current or prepared successor. */
    fun appendMediaItems(items:List<MediaItem>) {
        preservingAppend=true
        try {
            val synchronized=standbyCarriesSameQueue(active)
            val traversal=if(active.shuffleModeEnabled)
                appendedShuffleTraversal(shuffleTraversal(active),active.mediaItemCount,items.size) else null
            active.addMediaItems(items)
            if(synchronized)standby.addMediaItems(items)
            if(traversal!=null) {
                active.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(traversal,0L))
                if(synchronized)standby.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(traversal,0L))
            }
        } finally {preservingAppend=false}
    }

    fun restoreQueueRow(index: Int, item: MediaItem, order: IntArray?) {
        addMediaItem(index, item)
        if (order != null && active.shuffleModeEnabled && order.size == active.mediaItemCount) {
            active.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 0L))
        }
    }

    fun trimWaveHistory(keep: Int) {
        val count = active.currentMediaItemIndex - keep
        if (count <= 0 || targetIndex != C.INDEX_UNSET || isHandover) return
        preservingAppend = true
        try {
            val synchronized = standbyCarriesSameQueue(active)
            active.removeMediaItems(0, count)
            if (synchronized) standby.removeMediaItems(0, count)
        } finally { preservingAppend = false }
    }

    /** Synchronous on the player thread. Neither deck seeks, prepares or resets its fade clock. */
    fun replaceUpcoming(
        from: Int,
        expected: List<MediaItem>,
        items: List<MediaItem>,
        allowImmediateNext: Boolean = false,
    ): Boolean {
        val minFrom = if (allowImmediateNext && targetIndex == C.INDEX_UNSET && !isTransitioning) {
            active.currentMediaItemIndex + 1
        } else {
            active.currentMediaItemIndex + 2
        }
        if (closed || isHandover || active.shuffleModeEnabled || from < minFrom ||
            from + expected.size != active.mediaItemCount || expected.size != items.size) return false
        if (expected.indices.any { index ->
                val held = active.getMediaItemAt(from + index)
                held.mediaId != expected[index].mediaId || held.waveOccurrence() != expected[index].waveOccurrence() ||
                    held.localConfiguration != expected[index].localConfiguration
            }) return false
        val mirrored = standbyCarriesSameQueue(active)
        if (targetIndex != C.INDEX_UNSET && (!mirrored || targetIndex >= from ||
                standby.currentMediaItemIndex >= from)) return false
        preservingAppend = true
        try {
            active.replaceMediaItems(from, active.mediaItemCount, items)
            if (mirrored) standby.replaceMediaItems(from, standby.mediaItemCount, items)
        } finally { preservingAppend = false }
        return true
    }

    /** Insert at the live cursor and keep the pending shuffle traversal in playback order. */
    fun enqueueNext(item: MediaItem) {
        val current = active.currentMediaItemIndex
        val count = active.mediaItemCount
        val index = if (current in 0 until count) current + 1 else 0
        val order = if (active.shuffleModeEnabled) {
            shuffleTraversal(active).takeIf { it.size == count } ?: IntArray(count) { it }
        } else null
        val position = order?.let { it.indexOf(current) + 1 } ?: index
        val next = if (order == null) index else order.getOrNull(position)
        if (next != null && next in 0 until count && active.getMediaItemAt(next).mediaId == item.mediaId) return

        runCommandResumingBoundary {
            active.addMediaItem(index, item)
            if (order != null) {
                val traversal = IntArray(count + 1) { step ->
                    if (step == position) index else {
                        val old = order[if (step < position) step else step - 1]
                        if (old >= index) old + 1 else old
                    }
                }
                active.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(traversal, 0L))
            }
        }
    }
    /** Rebind both physical decoders before the service acknowledges offline removal.
     * Data-source leases provide the subsequent asynchronous loader-close barrier. */
    fun detachOfflineSource(id:String,replacement:MediaItem?) {
        if(closed)return
        val affected=(0 until active.mediaItemCount).filter {index->
            val item=active.getMediaItemAt(index)
            item.mediaId==id && item.localConfiguration?.tag is ru.nedotify.app.downloads.OfflineAsset
        }
        val standbyAffected=(0 until standby.mediaItemCount).any {index->
            val item=standby.getMediaItemAt(index)
            item.mediaId==id && item.localConfiguration?.tag is ru.nedotify.app.downloads.OfflineAsset
        }
        if(affected.isEmpty() && !standbyAffected)return
        if(affected.isEmpty()) {
            if(fadeDuration>0 || targetIndex!=C.INDEX_UNSET)cancelTransition()
            standby.stop();standby.clearMediaItems()
            return
        }
        val index=active.currentMediaItemIndex;val position=active.currentPosition
        val wasPrepared=active.playbackState!=Player.STATE_IDLE
        val order=shuffleTraversal(active)
        val removingCurrent=index in affected
        if(removingCurrent)pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        cancelTransition(false)
        standby.stop();standby.clearMediaItems()
        active.stop()
        if(replacement!=null) {
            affected.forEach {
                active.replaceMediaItem(it, replacement.withSearchSelectionOf(active.getMediaItemAt(it)))
            }
            active.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order,0L))
            if(index in 0 until active.mediaItemCount)active.seekTo(index,position)
            if(wasPrepared && !removingCurrent)active.prepare()
        } else {
            affected.asReversed().forEach(active::removeMediaItem)
            val remainingCount=active.mediaItemCount
            if(remainingCount>0) {
                val removedBefore=affected.count {it<index}
                val targetIndex=if(index>=0)(index-removedBefore).coerceIn(0,remainingCount-1) else 0
                val targetPosition=if(removingCurrent || index<0)0L else position.coerceAtLeast(0L)
                active.seekTo(targetIndex,targetPosition)
                if(wasPrepared && !removingCurrent)active.prepare()
            }
        }
        active.playWhenReady=focusState.canPlay
        invalidateState()
    }
    /** Library deletion removes every occurrence, including sources without an offline asset tag. */
    fun removeTrackFromQueue(id:String) {
        val activeMatches=(0 until active.mediaItemCount).filter {active.getMediaItemAt(it).mediaId==id}
        val standbyMatches=(0 until standby.mediaItemCount).any {standby.getMediaItemAt(it).mediaId==id}
        activeMatches.asReversed().forEach(::removeMediaItem)
        if(standbyMatches) {
            cancelTransition()
            standby.stop()
            standby.clearMediaItems()
        }
    }

    /** A playback-thread message follows the stop/source replacement on each decoder.
     * The service then waits for the data sources' independent close leases as well. */
    suspend fun awaitPendingDecoderCommands() {
        val barriers=decks.map {decoder->CompletableDeferred<Unit>().also {barrier->
            decoder.createMessage {_,_->barrier.complete(Unit)}.send()
        }}
        barriers.awaitAll()
    }

    /** Also used before a service-owned offline replacement or autoplay queue append. */
    fun cancelTransition(resumeBoundary:Boolean=true) {
        if(closed)return
        val boundary=transitionRecovery.boundaryPaused
        val resume=transitionRecovery.cancel(focusState.canPlay && resumeBoundary)
        PlaybackDiagnostics.record("cancelTransition","resume" to resume,"boundary" to boundary,
            "target" to targetId,"activePwr" to active.playWhenReady,"canPlay" to focusState.canPlay)
        fadeDuration=0;fadeStarted=0;targetIndex=C.INDEX_UNSET;targetId=null;preparedFor=null
        outgoingGain=1f;incomingGain=0f
        active.pauseAtEndOfMediaItems=sleepAtTrackEnd
        standby.pause();standby.stop()
        // The standby keeps its playlist so the next boundary can reuse it instead of
        // rebuilding the whole queue; a stale playlist is detected before it is reused.
        if(settings.crossfadeSeconds==0)standby.clearMediaItems()
        // A failed incoming decoder at the last instant must not strand the outgoing deck
        // in ExoPlayer's automatic pause-at-boundary state. User/focus pauses clear intent first.
        if(resume)active.play()
        effects.crossfade(false);applyVolumes()
        refreshPreparedStreams()
    }

    /** Recreate queued remote sources lazily. Leave the playing item and any audible overlap alone. */
    private fun refreshPreparedStreams() {
        if (!refreshQueuedStreams || fadeDuration > 0L || isHandover) return
        refreshQueuedStreams = false
        val decoder = active
        val current = decoder.currentMediaItemIndex
        val count = decoder.mediaItemCount
        if (current !in 0 until count) return
        val queued = (0 until count).filter { index ->
            index != current && decoder.getMediaItemAt(index).localConfiguration?.uri?.scheme == "nedotify"
        }
        if (queued.isEmpty()) return
        val order = shuffleTraversal(decoder)
        val wasPreserving = preservingAppend
        preservingAppend = true
        try {
            // Replace ranges to keep queue indices stable and avoid one timeline event per track.
            var start = queued.first()
            var end = start + 1
            for (index in queued.drop(1)) {
                if (index != end) {
                    decoder.replaceMediaItems(start, end, (start until end).map(decoder::getMediaItemAt))
                    start = index
                }
                end = index + 1
            }
            decoder.replaceMediaItems(start, end, (start until end).map(decoder::getMediaItemAt))
            if (order.size == count) decoder.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 0L))
            // Rebuilding this stopped playlist lazily avoids reusing a source prepared at the old quality.
            standby.clearMediaItems()
        } finally { preservingAppend = wasPreserving }
    }

    fun finishIfEnded() {
        // The queue ended by itself: that is not an environment interruption, so
        // it must not invalidate a play the user asked for (R7). A play that
        // belongs to a new selection still starts the new queue.
        if(!closed && active.playbackState==Player.STATE_ENDED)
            pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,false)
    }

    private fun currentKey()="${active.currentMediaItemIndex}:${active.currentMediaItem?.mediaId}"

    private fun advanceTransition() {
        val current=active
        if(fadeDuration>0) {
            // A stalled or failed target must never fade a healthy outgoing track to silence.
            if(!focusState.canPlay || !standby.isPlaying || standby.playbackState!=Player.STATE_READY ||
                current.playerError!=null ||
                (!current.isPlaying && !transitionRecovery.boundaryPaused && current.playbackState!=Player.STATE_ENDED) ||
                (current.playbackState!=Player.STATE_READY && current.playbackState!=Player.STATE_ENDED)) {
                blockedFor=currentKey();cancelTransition();return
            }
            val progress=((elapsed()-fadeStarted).toFloat()/fadeDuration).coerceIn(0f,1f)
            val gains=CrossfadePolicy.gains(progress)
            outgoingGain=gains.outgoing;incomingGain=gains.incoming;applyVolumes()
            // The fade always completes before the handover: an outgoing deck that ended
            // early must not shorten it, or the incoming deck would jump in gain.
            if(CrossfadePolicy.shouldHandOver(progress))handover()
            return
        }
        if(sleepAtTrackEnd || settings.crossfadeSeconds==0 || !focusState.canPlay || !current.isPlaying ||
            current.isCurrentMediaItemLive || current.isPlayingAd || current.duration==C.TIME_UNSET) {
            if(targetIndex!=C.INDEX_UNSET)cancelTransition()
            return
        }
        val remaining=((current.duration-current.currentPosition)/current.playbackParameters.speed).toLong()
        if(blockedFor==currentKey() || !CrossfadePolicy.shouldPrepare(settings.crossfadeSeconds,remaining))return
        val next=if(current.repeatMode==Player.REPEAT_MODE_ONE)current.currentMediaItemIndex else current.nextMediaItemIndex
        if(next==C.INDEX_UNSET)return
        if(targetIndex==C.INDEX_UNSET) {
            preparedFor=currentKey();targetIndex=next;targetId=current.getMediaItemAt(next).mediaId
            standby.volume=0f
            // The standby already holds this playlist: move its cursor instead of
            // rebuilding the whole queue at every boundary.
            val reuse=standbyCarriesSameQueue(current)
            if(!reuse) {
                val items=(0 until current.mediaItemCount).map(current::getMediaItemAt)
                standby.setMediaItems(items,next,0L)
            }
            // The shuffle mode must be set before the order: enabling it randomises the order.
            standby.shuffleModeEnabled=current.shuffleModeEnabled
            if(!standbyCarriesSameOrder(current))standby.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(shuffleTraversal(current),0L))
            standby.repeatMode=current.repeatMode
            standby.playbackParameters=current.playbackParameters
            standby.trackSelectionParameters=current.trackSelectionParameters
            if(reuse)standby.seekTo(next,0L)
            standby.pauseAtEndOfMediaItems=true;standby.prepare()
        }
        if(preparedFor!=currentKey() || targetIndex!=next || targetId!=current.getMediaItemAt(next).mediaId) {
            cancelTransition();return
        }
        if(remaining>settings.crossfadeSeconds*1000L || standby.playbackState!=Player.STATE_READY ||
            standby.playerError!=null || standby.isCurrentMediaItemLive || standby.duration==C.TIME_UNSET)return
        val targetDuration=(standby.duration/standby.playbackParameters.speed).toLong()
        if(!CrossfadePolicy.shouldStart(settings.crossfadeSeconds,remaining,targetDuration))return
        val duration=CrossfadePolicy.durationMs(settings.crossfadeSeconds,remaining,targetDuration)
        if(duration==0L)return
        // Prevent an automatic transition racing the final fade tick. The new delegate will
        // resume its normal queue traversal at handover without seeking or preparing it again.
        current.pauseAtEndOfMediaItems=true
        fadeDuration=duration;fadeStarted=elapsed();standby.play();effects.crossfade(true)
    }

    /**
     * The standby may only be reused when it provably holds the same queue: the same
     * items, in the same order, with the same sources, the same shuffle traversal and the
     * same repeat mode. Anything else falls back to a full install.
     */
    private fun standbyCarriesSameQueue(current:ExoPlayer):Boolean {
        if(standby.mediaItemCount!=current.mediaItemCount)return false
        if(standby.shuffleModeEnabled!=current.shuffleModeEnabled)return false
        if(standby.repeatMode!=current.repeatMode)return false
        for(index in 0 until current.mediaItemCount) {
            val source=current.getMediaItemAt(index);val held=standby.getMediaItemAt(index)
            if(source.mediaId!=held.mediaId || source.waveOccurrence()!=held.waveOccurrence())return false
            if(source.localConfiguration?.uri!=held.localConfiguration?.uri)return false
            if(source.localConfiguration?.tag!=held.localConfiguration?.tag)return false
            if(source.localConfiguration?.mimeType!=held.localConfiguration?.mimeType)return false
            if(source.mediaMetadata.title!=held.mediaMetadata.title)return false
        }
        return true
    }

    /** The two decks must traverse the queue in the same order, item by item. */
    private fun standbyCarriesSameOrder(current:ExoPlayer):Boolean {
        var mine=standby.shuffleOrder.firstIndex;var theirs=current.shuffleOrder.firstIndex
        var guard=0
        while(mine!=C.INDEX_UNSET && theirs!=C.INDEX_UNSET && guard++<=current.mediaItemCount) {
            if(mine!=theirs)return false
            mine=standby.shuffleOrder.getNextIndex(mine);theirs=current.shuffleOrder.getNextIndex(theirs)
        }
        return mine==C.INDEX_UNSET && theirs==C.INDEX_UNSET
    }

    private fun handover() {
        val incoming=standby
        if(incoming.playbackState!=Player.STATE_READY || !incoming.isPlaying || incoming.currentMediaItem?.mediaId!=targetId) {
            blockedFor=currentKey();cancelTransition();return
        }
        val outgoing=active
        isHandover=true
        PlaybackDiagnostics.record("handover","id" to incoming.currentMediaItem?.mediaId,
            "outGain" to outgoingGain,"inGain" to incomingGain,"slot" to activeSlot)
        try {
            // Exactly one history session boundary; overlap is attributed to the displayed
            // outgoing item until here, never to both decoders simultaneously.
            onHandover(incoming.currentMediaItem!!.mediaId)
            // The gains move with the slots: neither deck's effective gain changes here.
            val moved=CrossfadePolicy.handoverGains(outgoingGain,incomingGain)
            outgoingGain=moved.outgoing;incomingGain=moved.incoming
            activeSlot=1-activeSlot
            fadeDuration=0;fadeStarted=0
            transitionRecovery.reset()
            targetIndex=C.INDEX_UNSET;targetId=null;preparedFor=null;blockedFor=null
            incoming.pauseAtEndOfMediaItems=false
            effects.active(activeSlot);effects.crossfade(false);applyVolumes()
            handoverTo(incoming)
            // The outgoing deck keeps its playlist: it becomes the next standby and can be
            // reused instead of rebuilt.
            outgoing.pause();outgoing.stop();outgoing.pauseAtEndOfMediaItems=false
        } finally {isHandover=false}
        refreshPreparedStreams()
    }

    private fun applyVolumes() {
        // The equaliser headroom follows the platform effect state, never a published
        // UI snapshot that may be stale.
        val gain=audioOutputGain(userVolume,settings,effects.eqControlled(activeSlot),ducked)
        active.volume=(gain*outgoingGain*sleepGain).coerceIn(0f,1f)
        standby.volume=(audioOutputGain(userVolume,settings,effects.eqControlled(1-activeSlot),ducked)*incomingGain*sleepGain).coerceIn(0f,1f)
    }

    override fun getState():State = super.getState().buildUpon()
        .setPlayerError(if(suppressError)null else active.playerError?.let {error->
            if(active.currentMediaItem?.localConfiguration?.tag is ru.nedotify.app.downloads.OfflineAsset &&
                offlinePackageReadFailed(error.errorCode))
                PlaybackException("Не удалось прочитать скачанный трек. Загрузите его повторно",error,error.errorCode)
            else error
        })
        .setVolume(userVolume).setUnmuteVolume(unmutedVolume)
        .setPlayWhenReady(focusState.requested,focusState.reason)
        .setPlaybackSuppressionReason(if(focusState.suspended && focusState.requested)
            Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS else Player.PLAYBACK_SUPPRESSION_REASON_NONE).build()

    override fun handleSetPlayWhenReady(playWhenReady:Boolean):ListenableFuture<*> {
        val refusal=playRefusal(playWhenReady)
        if(refusal!=null) {
            // The gate is closed. The controller must be able to tell a refusal from a
            // success, so the command fails and the session reports the reason.
            PlaybackDiagnostics.record("playRequest","value" to playWhenReady,"refused" to refusal)
            invalidateState()
            onPlaybackRefused(refusal)
            return Futures.immediateFailedFuture<Any>(PlaybackRefusedException(refusal))
        }
        if(playWhenReady && active.mediaItemCount==0)return Futures.immediateVoidFuture()
        focusState.userRequest(playWhenReady)
        onUserInteraction()
        // A pause is a competing interaction: a play that is already queued must not undo it.
        if(!playWhenReady)onPlaybackInterrupted(true)
        cancelTransition()
        if(playWhenReady) {
            if(!focusState.hasFocus) {
                val foregroundReady=prepareForAudioFocus()
                val granted=runCatching {manager.requestAudioFocus(focusRequest)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED}.getOrDefault(false)
                focusState.requestResult(granted)
                if(granted){ducked=false;applyVolumes()}
                if(!granted)onFocusDenied(foregroundReady)
            }
            active.playWhenReady=focusState.canPlay
        } else {active.pause();abandonFocus()}
        PlaybackDiagnostics.record("playRequest","value" to playWhenReady,"granted" to focusState.hasFocus,
            "canPlay" to focusState.canPlay,"activePwr" to active.playWhenReady,"count" to active.mediaItemCount)
        invalidateState();return Futures.immediateVoidFuture()
    }

    private fun audioFocusChanged(change:Int) {
        if(closed)return
        PlaybackDiagnostics.record("focus","change" to change,"canPlay" to focusState.canPlay)
        when(change) {
            AudioManager.AUDIOFOCUS_GAIN->{focusState.gain();ducked=false;active.playWhenReady=focusState.canPlay;applyVolumes()}
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK->{ducked=true;applyVolumes()}
            // The environment changed, not the user's intent: the queued play must not
            // resume, but the running restore/autoplay/refresh requests stay valid.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT->{focusState.transientLoss();ducked=false;onPlaybackInterrupted(false);cancelTransition();active.pause();applyVolumes()}
            AudioManager.AUDIOFOCUS_LOSS->pauseForReason(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        }
        invalidateState()
    }

    private fun pauseForReason(reason:Int,invalidateQueuedPlay:Boolean=true) {
        focusState.stop(reason)
        // Only an environment interruption invalidates a play that is already
        // queued: a pause that comes from the queue itself does not.
        if(invalidateQueuedPlay)onPlaybackInterrupted(false)
        cancelTransition();active.pause();abandonFocus();invalidateState()
    }
    private fun abandonFocus() {manager.abandonAudioFocusRequest(focusRequest);focusState.abandon();ducked=false;applyVolumes()}
    /** A transport or queue command: it never cancels a pending queue selection. */
    private fun command(resumeBoundary:Boolean=true) {onUserInteraction();cancelTransition(resumeBoundary);blockedFor=null}
    private fun <T> runCommandResumingBoundary(block:()->T):T {
        val wasBoundaryPaused=transitionRecovery.boundaryPaused
        command(resumeBoundary=false)
        return block().also {
            if(wasBoundaryPaused && focusState.canPlay && active.mediaItemCount>0)active.play()
        }
    }

    override fun handleSetVolume(volume:Float,volumeOperationType:Int):ListenableFuture<*> {
        when(volumeOperationType) {
            C.VOLUME_OPERATION_TYPE_MUTE->{if(userVolume>0f)unmutedVolume=userVolume;userVolume=0f}
            C.VOLUME_OPERATION_TYPE_UNMUTE->userVolume=unmutedVolume
            else->{userVolume=volume.coerceIn(0f,1f);if(userVolume>0f)unmutedVolume=userVolume}
        }
        applyVolumes();invalidateState();return Futures.immediateVoidFuture()
    }
    override fun handlePrepare():ListenableFuture<*> = runCommandResumingBoundary {super.handlePrepare()}
    override fun handleStop():ListenableFuture<*> {
        focusState.stop(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        command(resumeBoundary=false);onPlaybackInterrupted(false);abandonFocus();return super.handleStop()
    }
    override fun handleSeek(mediaItemIndex:Int,positionMs:Long,seekCommand:Int):ListenableFuture<*> = runCommandResumingBoundary {
        onSeekCommand(mediaItemIndex,seekCommand)
        if(mediaItemIndex in 0 until active.mediaItemCount &&
            seekCommand in setOf(Player.COMMAND_SEEK_TO_MEDIA_ITEM,Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,Player.COMMAND_SEEK_TO_PREVIOUS))
            onQueueMediaSelected()
        pollWake.value++
        super.handleSeek(mediaItemIndex,positionMs,seekCommand)
    }
    override fun handleSetMediaItems(mediaItems:List<MediaItem>,startIndex:Int,startPositionMs:Long):ListenableFuture<*> {
        command(resumeBoundary=false);onQueueSet(mediaItems.getOrNull(startIndex)?.mediaId.orEmpty(),startIndex,startPositionMs)
        // A closed gate means the play was refused: the queue is installed, but paused.
        if(installPaused(focusState.requested || active.playWhenReady,canStartPlayback(mediaItems))) {
            focusState.stop(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            active.playWhenReady=false;abandonFocus()
        }
        val future=super.handleSetMediaItems(mediaItems.withoutPlaybackStartGeneration(),startIndex,startPositionMs)
        onQueueInstalled(mediaItems)
        return future
    }
    override fun handleAddMediaItems(index:Int,mediaItems:List<MediaItem>):ListenableFuture<*> =
        // The asynchronous onAddMediaItems callback has already consumed its ticket,
        // including when resolution fails and no player mutation follows.
        runCommandResumingBoundary {super.handleAddMediaItems(index,mediaItems)}
    override fun handleMoveMediaItems(fromIndex:Int,toIndex:Int,newIndex:Int):ListenableFuture<*> =
        runCommandResumingBoundary {
            onQueueMutation()
            onManualWaveEdit(editedRange(fromIndex, toIndex), emptyList())
            super.handleMoveMediaItems(fromIndex,toIndex,newIndex)
        }
    override fun handleReplaceMediaItems(fromIndex:Int,toIndex:Int,mediaItems:List<MediaItem>):ListenableFuture<*> =
        runCommandResumingBoundary {
            onQueueMutation()
            onManualWaveEdit(emptyList(), editedRange(fromIndex, toIndex))
            super.handleReplaceMediaItems(fromIndex,toIndex,mediaItems)
        }
    override fun handleRemoveMediaItems(fromIndex:Int,toIndex:Int):ListenableFuture<*> =
        runCommandResumingBoundary {
            onQueueMutation()
            onManualWaveEdit(emptyList(), editedRange(fromIndex, toIndex))
            super.handleRemoveMediaItems(fromIndex,toIndex)
        }
    override fun handleSetRepeatMode(repeatMode:Int):ListenableFuture<*> =
        runCommandResumingBoundary {
            onRepeatModeCommand(repeatMode)
            super.handleSetRepeatMode(repeatMode)
        }
    override fun handleSetShuffleModeEnabled(shuffleModeEnabled:Boolean):ListenableFuture<*> =
        runCommandResumingBoundary {super.handleSetShuffleModeEnabled(shuffleModeEnabled)}
    override fun handleSetPlaybackParameters(playbackParameters:PlaybackParameters):ListenableFuture<*> =
        runCommandResumingBoundary {super.handleSetPlaybackParameters(playbackParameters)}
    override fun handleSetTrackSelectionParameters(trackSelectionParameters:TrackSelectionParameters):ListenableFuture<*> =
        runCommandResumingBoundary {super.handleSetTrackSelectionParameters(trackSelectionParameters)}
    override fun handleSetAudioAttributes(audioAttributes:AudioAttributes,handleAudioFocus:Boolean):ListenableFuture<*> =
        runCommandResumingBoundary {standby.setAudioAttributes(audioAttributes,false);super.handleSetAudioAttributes(audioAttributes,false)}
    override fun handleRelease():ListenableFuture<*> {
        if(!closed) {
            focusState.stop(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST);cancelTransition();closed=true;tick.cancel()
            manager.abandonAudioFocusRequest(focusRequest)
            manager.unregisterAudioDeviceCallback(outputDeviceCallback)
            appContext.unregisterReceiver(noisyReceiver);effects.close();decks.forEach(ExoPlayer::release)
        }
        return Futures.immediateVoidFuture()
    }

    companion object {
        fun shuffleTraversal(player:ExoPlayer):IntArray {
            val result=mutableListOf<Int>();val order=player.shuffleOrder;var index=order.firstIndex
            while(index!=C.INDEX_UNSET && result.size<player.mediaItemCount) {result+=index;index=order.getNextIndex(index)}
            return result.toIntArray()
        }
    }
}
