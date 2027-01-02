package ru.nedotify.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.HlsDataSourceFactory

/** A manifest embeds expiring segment URLs and must be fetched afresh. */
@UnstableApi
internal fun playbackHlsDataSources(network:DataSource.Factory,cached:DataSource.Factory)=
    HlsDataSourceFactory {type->
        (if(type==C.DATA_TYPE_MANIFEST)network else cached).createDataSource()
    }

/** Defers SimpleCache acquisition until loader.open(), and never caches the user's local media. */
@UnstableApi
internal class PlaybackDataSource(
    private val local:DataSource.Factory,
    private val remote:()->DataSource.Factory,
):DataSource {
    private var delegate:DataSource?=null
    private val listeners=mutableListOf<TransferListener>()
    override fun addTransferListener(listener:TransferListener) {listeners+=listener;delegate?.addTransferListener(listener)}
    override fun open(spec:DataSpec):Long {
        val factory=if(spec.uri.scheme in listOf("content","file","android.resource","asset"))local else remote()
        val source=factory.createDataSource();delegate=source
        listeners.forEach(source::addTransferListener)
        return source.open(spec)
    }
    override fun read(buffer:ByteArray,offset:Int,length:Int):Int=checkNotNull(delegate).read(buffer,offset,length)
    override fun getUri():Uri?=delegate?.uri
    override fun getResponseHeaders():Map<String,List<String>> = delegate?.responseHeaders.orEmpty()
    override fun close() {val source=delegate;delegate=null;source?.close()}
}
