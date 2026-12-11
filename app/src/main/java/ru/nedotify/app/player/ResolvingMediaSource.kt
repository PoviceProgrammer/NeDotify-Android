package ru.nedotify.app.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.exoplayer.upstream.Allocator
import kotlinx.coroutines.*
import java.io.IOException

@UnstableApi
internal fun ExoPlayer.replaceFailedSource(index: Int, position: Long, replacement: MediaItem) {
    val order = DualDeckPlayer.shuffleTraversal(this)
    val items = (0 until mediaItemCount).map { if (it == index) replacement else getMediaItemAt(it) }
    // Rebuild the failed source and select the retry position in a single Media3 command.
    setMediaItems(items, index, position)
    setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, 0L))
    prepare()
}

/** Resolves only a prepared item, before choosing HLS versus progressive. A playlist can
 * remain lazy and a fallback provider may legitimately return a different format. */
@UnstableApi
internal class ResolvingMediaSource(
    private val item:MediaItem,
    private val resolve:suspend (MediaItem)->MediaSource,
):CompositeMediaSource<Unit>() {
    private var work:CoroutineScope?=null
    private var child:MediaSource?=null
    private var failure:IOException?=null
    override fun getMediaItem():MediaItem=item
    override fun prepareSourceInternal(listener:TransferListener?) {
        super.prepareSourceInternal(listener)
        failure=null
        val handler=Handler(checkNotNull(Looper.myLooper()))
        val owner=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        work=owner
        val started=SystemClock.elapsedRealtime()
        PlaybackDiagnostics.record("resolve.start","id" to item.mediaId,
            "scheme" to item.localConfiguration?.uri?.scheme)
        owner.launch {
            try {
                val source=resolve(item)
                ensureActive()
                handler.post {if(work===owner && owner.isActive){
                    PlaybackDiagnostics.record("resolve.ok","id" to item.mediaId,
                        "ms" to (SystemClock.elapsedRealtime()-started))
                    child=source;prepareChildSource(Unit,source)}}
            } catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception) {
                handler.post {if(work===owner){
                    PlaybackDiagnostics.record("resolve.fail","id" to item.mediaId,
                        "ms" to (SystemClock.elapsedRealtime()-started),
                        "failure" to PlaybackDiagnostics.failureText(error))
                    failure=error as? IOException?:IOException("Не удалось подготовить источник",error)}}
            }
        }
    }
    override fun maybeThrowSourceInfoRefreshError() {failure?.let {throw it};super.maybeThrowSourceInfoRefreshError()}
    override fun onChildSourceInfoRefreshed(id:Unit,source:MediaSource,timeline:Timeline) {
        // Keep the queue item stable after the underlying source resolves to a signed URL.
        refreshSourceInfo(object : ForwardingTimeline(timeline) {
            override fun getWindow(index: Int, window: Timeline.Window, projectionUs: Long): Timeline.Window =
                super.getWindow(index, window, projectionUs).apply { mediaItem = item }
        })
    }
    override fun createPeriod(id:MediaSource.MediaPeriodId,allocator:Allocator,startPositionUs:Long):MediaPeriod =
        checkNotNull(child).createPeriod(id,allocator,startPositionUs)
    override fun releasePeriod(period:MediaPeriod) {checkNotNull(child).releasePeriod(period)}
    override fun releaseSourceInternal() {
        work?.cancel();work=null;super.releaseSourceInternal();child=null;failure=null
    }
}
