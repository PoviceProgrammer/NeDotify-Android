package ru.nedotify.app.downloads

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import android.net.Uri
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import ru.nedotify.app.data.SourceFailure

internal const val DEFAULT_OFFLINE_REMOVAL_TIMEOUT_MS = 12_000L

internal class OfflineReadLeaseTimeoutException(message: String) : java.io.IOException(message)

/** Disk removal waits for actual loader closes, not merely an asynchronous player stop. */
class OfflineReadLeases {
    private val lock=Any()
    private val readers=mutableMapOf<String,Int>()
    private val removing=mutableSetOf<String>()
    private val changes=MutableStateFlow(0L)
    fun acquire(id:String):AutoCloseable=synchronized(lock) {
        if(id in removing)throw SourceFailure("Офлайн-копия удаляется. Повторите воспроизведение")
        readers[id]=(readers[id] ?: 0)+1
        val closed=java.util.concurrent.atomic.AtomicBoolean()
        AutoCloseable {
            if(closed.compareAndSet(false,true))synchronized(lock) {
                val remaining=(readers[id] ?: 1)-1
                if(remaining<=0)readers.remove(id) else readers[id]=remaining
                changes.value++
            }
        }
    }
    suspend fun awaitClosed(id: String, timeoutMs: Long = DEFAULT_OFFLINE_REMOVAL_TIMEOUT_MS) {
        try {
            withTimeout(timeoutMs) {
                changes.first { synchronized(lock) { (readers[id] ?: 0) == 0 } }
            }
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw OfflineReadLeaseTimeoutException("Офлайн-файл всё ещё используется плеером. Повторите удаление").also {
                it.initCause(timeout)
            }
        }
    }
    suspend fun <T> withRemoval(id: String, timeoutMs: Long = DEFAULT_OFFLINE_REMOVAL_TIMEOUT_MS, block: suspend () -> T): T {
        synchronized(lock){check(removing.add(id)){"Removal already in progress"}}
        try {awaitClosed(id, timeoutMs);return block()}
        finally {synchronized(lock){removing.remove(id);changes.value++}}
    }
}

/** Completed packages have a physically network-free read path, including HLS keys/segments. */
@UnstableApi
class OfflineSources(private val online:MediaSource.Factory,private val downloadsProvider:()->Downloads,
    private val errorPolicy:LoadErrorHandlingPolicy=DefaultLoadErrorHandlingPolicy()):MediaSource.Factory by online {
    constructor(online:MediaSource.Factory,downloads:Downloads,errorPolicy:LoadErrorHandlingPolicy=DefaultLoadErrorHandlingPolicy()):
        this(online,{downloads},errorPolicy)
    private val downloads get()=downloadsProvider()
    private val factories=object:LinkedHashMap<String,DefaultMediaSourceFactory>(16,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,DefaultMediaSourceFactory>?)=size>128
    }
    override fun createMediaSource(item:MediaItem):MediaSource {
        val asset=item.localConfiguration?.tag as? OfflineAsset?:return online.createMediaSource(item)
        val factory=synchronized(factories) {factories.getOrPut(asset.id) {
            DefaultMediaSourceFactory(DataSource.Factory {DeferredOfflineSource({downloads.offlineReads.acquire(asset.id)}) {downloads.storage.factory(asset.id,false).createDataSource()}})
                .setLoadErrorHandlingPolicy(errorPolicy)
        }}
        val local=item.buildUpon().setUri(asset.uri).setMimeType(asset.mime.ifBlank {null}).build()
        return factory.createMediaSource(local)
    }
}

/** SimpleCache opens only on the loader thread, including the offline path. */
@UnstableApi
private class DeferredOfflineSource(private val acquire:()->AutoCloseable,private val create:()->DataSource):DataSource {
    private var delegate:DataSource?=null
    private var lease:AutoCloseable?=null
    private val listeners=mutableListOf<TransferListener>()
    override fun addTransferListener(listener:TransferListener){listeners+=listener;delegate?.addTransferListener(listener)}
    override fun open(spec:DataSpec):Long {
        lease=acquire()
        try {
            val source=create();delegate=source;listeners.forEach(source::addTransferListener)
            return source.open(spec)
        } catch(error:Throwable) {try {close()} catch(_:Exception){};throw error}
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int)=checkNotNull(delegate).read(buffer,offset,length)
    override fun getUri():Uri?=delegate?.uri
    override fun getResponseHeaders():Map<String,List<String>> = delegate?.responseHeaders.orEmpty()
    override fun close(){val source=delegate;delegate=null;try {source?.close()}finally {val old=lease;lease=null;old?.close()}}
}
