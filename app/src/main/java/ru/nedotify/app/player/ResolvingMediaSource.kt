package ru.nedotify.app.player

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.Allocator
import kotlinx.coroutines.*
import java.io.IOException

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
        owner.launch {
            try {
                val source=resolve(item)
                ensureActive()
                handler.post {if(work===owner && owner.isActive){child=source;prepareChildSource(Unit,source)}}
            } catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception) {
                handler.post {if(work===owner)failure=error as? IOException?:IOException("Не удалось подготовить источник",error)}
            }
        }
    }
    override fun maybeThrowSourceInfoRefreshError() {failure?.let {throw it};super.maybeThrowSourceInfoRefreshError()}
    override fun onChildSourceInfoRefreshed(id:Unit,source:MediaSource,timeline:Timeline) {refreshSourceInfo(timeline)}
    override fun createPeriod(id:MediaSource.MediaPeriodId,allocator:Allocator,startPositionUs:Long):MediaPeriod =
        checkNotNull(child).createPeriod(id,allocator,startPositionUs)
    override fun releasePeriod(period:MediaPeriod) {checkNotNull(child).releasePeriod(period)}
    override fun releaseSourceInternal() {
        work?.cancel();work=null;super.releaseSourceInternal();child=null;failure=null
    }
}
