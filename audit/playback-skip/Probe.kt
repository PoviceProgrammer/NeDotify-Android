package ru.nedotify.app.player
import androidx.media3.common.*
import ru.nedotify.app.data.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okio.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.media3.common.util.UnstableApi
object Probe:Interceptor {
    lateinit var service:PlaybackService
    lateinit var provider:String
    lateinit var mode:String
    var log:(String)->Unit={}
    @Volatile var version=0
    @Volatile var pos=0L
    const val third=524288
    val wav=ByteArray(third*3).also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(it.size-8);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(2);putInt(32000);putInt(128000);putShort(4);putShort(16)
            put("data".toByteArray());putInt(it.size-44)
        }
    }
    val prefix="audit"+System.nanoTime()
    fun items(wave:Boolean)=listOf("A","B").mapIndexed { i,k ->
        val item = MediaItem.Builder().setMediaId(prefix+k).setUri("nedotify://audit/"+k)
            .setMediaMetadata(MediaMetadata.Builder().setDurationMs(12287L).build()).build()
        if (wave) {
            val initial = checkNotNull(resolve(checkNotNull(track(item.mediaId)), "prefetch"))
                .copy(requestedQuality = AudioSettings().quality)
            item.markWave(1L+i, "probe", "probe", WavePlaybackRoute(provider, Long.MAX_VALUE, true, initial))
        } else item
    }
    fun track(id:String)=if(id.startsWith(prefix))Track(id,id,source=provider,durationMs=12287) else null
    fun resolve(t:Track,failed:String?):ResolvedStream? {
        if(!t.id.startsWith(prefix))return null
        require(provider=="youtube")
        val host="rr1.googlevideo.com"
        val v=if(t.id.endsWith("A"))++version else 0
        log("resolve "+t.id.last()+" version="+v+" failed="+failed)
        return ResolvedStream("https://"+host+"/"+v+".wav","audio/wav")
    }
    override fun intercept(chain:Interceptor.Chain):Response {
        val req=chain.request()
        val v=req.url.pathSegments.last().substringBefore(".").toInt()
        val range=req.header("Range")?.removePrefix("bytes=")
        val start=range?.substringBefore("-")?.toInt()?:0
        val end=minOf(wav.lastIndex,range?.substringAfter("-")?.toIntOrNull()?:wav.lastIndex)
        val fault=v>0 && mode!="ok" && (v==1 || mode=="deny")
        fun waitPlayed(){repeat(160){if(pos>=3750)return;Thread.sleep(50)}}
        val res=Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("fixture")
        if(fault && start>=third) {
            waitPlayed()
            log("403 offset="+start+" pos="+pos)
            return res.code(403).body("".toResponseBody()).build()
        }
        val cut=fault && end>=third
        val data=wav.copyOfRange(start,if(cut)third else end+1)
        val type="audio/wav".toMediaType()
        val body=if(!cut)data.toResponseBody(type) else object:ResponseBody(){
            override fun contentType()=type
            override fun contentLength()=(end-start+1).toLong()
            val stream=object:ForwardingSource(Buffer().write(data)){
                override fun read(sink:Buffer,byteCount:Long):Long {
                    val n=super.read(sink,byteCount)
                    if(n<0){waitPlayed();log("cut pos="+pos);throw java.io.IOException("disconnect")}
                    return n
                }
            }.buffer()
            override fun source()=stream
        }
        log("serve v="+v+" "+start+"-"+end)
        if(range!=null)res.header("Content-Range","bytes "+start+"-"+end+"/"+wav.size)
        return res.header("Content-Length",body.contentLength().toString()).header("Content-Type","audio/wav")
            .header("Accept-Ranges","bytes").code(if(range==null)200 else 206).body(body).build()
    }
}
