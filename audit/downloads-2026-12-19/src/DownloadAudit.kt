package ru.nedotify.app.downloads

import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.offline.Downloader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.runner.RunWith
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadAudit {
    private val probe = Track("youtube:TW9d8vYrVFQ","Sky High","Elektronomia",
        durationMs=236000,source="youtube",sourceId="TW9d8vYrVFQ")
    private val sc = probe.copy(id="soundcloud:42",source="soundcloud",sourceId="42")
    private val scUrl = "https://cf-media.sndcdn.com/tone.m4a"
    private val ytUrl = "https://rr1.googlevideo.com/videoplayback?id=123&itag=251"
    private fun report(s:String) { Log.i("DlAudit", s) }
    private fun coordinator(
        search:suspend (String,String)->List<Track> = { _,_->emptyList() },
        direct:suspend (Track,String,String)->ResolvedStream = { _,_,_-> ResolvedStream(ytUrl,"audio/webm") },
        renditions:suspend (Track,String)->List<SoundCloudRendition> = { _,_->listOf(SoundCloudRendition("a","audio/mp4")) },
        rendition:suspend (SoundCloudRendition)->ResolvedStream = { ResolvedStream(scUrl,"audio/mp4") },
        warm:ResolvedStream?=null
    )=StreamResolutionCoordinator({false},{"high"},{"guest"},{false},search,direct,renditions,rendition,
        {emptyList()},{},{_,_,_->},{warm},{})
    private suspend fun storage(network:MusicNetwork, block:suspend (DownloadStorage)->Unit) {
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=Files.createTempDirectory(base.cacheDir.toPath(),"dl-audit-").toFile()
        val ctx=FixtureStorageContext(base,root)
        val db=StandaloneDatabaseProvider(ctx)
        val store=DownloadStorage(ctx,network,db)
        try { block(store) } finally {store.cache.release();db.close();root.deleteRecursively()}
    }
    private suspend fun download(s:DownloadStorage,id:String,stream:ResolvedStream) {
        val d=s.downloader(id,stream.url,stream.mimeType.orEmpty(),DownloadStorage.observedKeys())
        awaitDownload(d,Downloader.ProgressListener{_,_,_->})
    }
    @Test fun liveYouTube()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveDlAudit")=="true")
        val n=MusicNetwork()
        var shape="none"
        val client=n.mediaHttp.newBuilder().addInterceptor { c->
            shape=c.request().header("Range")?:"full"
            c.proceed(c.request())
        }.build()
        val y=InnerTubeClient(n)
        storage(MusicNetwork(n.http,client)) { s->
            val cases=listOf(probe,probe.copy(sourceId="jioq9wc57fE"),probe.copy(sourceId="FGBhQbmPwH8"))
            for(t in cases) {
                shape="none"
                var phase="resolve"
                var bounded=0
                val id="audit:"+t.sourceId
                val start=System.currentTimeMillis()
                try {
                    val stream=withinBudget(StreamResolutionCoordinator.YOUTUBE_DOWNLOAD_BUDGET_MS,"timeout"){y.resolve(t)}
                    phase="bounded"
                    bounded=try{ n.mediaHttp.newCall(Request.Builder().url(stream.url).header("Range","bytes=0-4095").build()).execute().use { r->
                        if(r.isSuccessful) check(r.body!!.source().request(128))
                        r.code
                    }}catch(e:IOException){mediaResponseStatus(e)?:-1}
                    phase="downloader"
                    if(t==probe) {
                        withTimeout(60000){download(s,id,stream)}
                        phase="validate"
                        s.verifyAudio(id,stream.url,stream.mimeType.orEmpty(),t.durationMs)
                        report("YT ${t.sourceId} bounded=$bounded shape=$shape validated=${s.bytes(id)}")
                    } else {
                        // Only inspect the HTTP response, never store these two controls.
                        val code=try{client.newCall(Request.Builder().url(stream.url).build()).execute().use{it.code}}
                            catch(e:IOException){mediaResponseStatus(e)?:-1}
                        report("YT ${t.sourceId} bounded=$bounded shape=$shape status=$code")
                    }
                }catch(e:Exception) {
                    report("YT ${t.sourceId} phase=$phase bounded=$bounded shape=$shape status=${mediaResponseStatus(e)} bytes=${s.bytes(id)} chain=${chain(e)} ms=${System.currentTimeMillis()-start}")
                }
            }
        }
    }
    private fun chain(e:Exception)=generateSequence<Throwable>(e){it.cause}.take(6).joinToString(">"){it.javaClass.simpleName}
    @Test fun media3RefreshAfterProgress()=runBlocking {
        val calls=AtomicInteger()
        val endpoint="https://playback.media-streaming.soundcloud.cloud/"
        val manifest="#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n${endpoint}one.aac\n#EXTINF:2,\n${endpoint}two.aac\n#EXT-X-ENDLIST\n"
        val tone=InstrumentationRegistry.getInstrumentation().context.assets.open("download-audit-tone.aac").use{it.readBytes()}
        val http=OkHttpClient.Builder().addInterceptor { c->
            val path=c.request().url.encodedPath
            if(path=="/two.aac" && calls.get()==1) throw MediaAccessFailure(403)
            val hls=path=="/index.m3u8"
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(if(hls)manifest.toResponseBody("application/x-mpegURL".toMediaType()) else tone.toResponseBody("audio/aac".toMediaType())).build()
        }.build()
        storage(MusicNetwork(http)){s->
            var progress=false
            val coord=coordinator(rendition={calls.incrementAndGet();ResolvedStream(endpoint+"index.m3u8","application/x-mpegURL")})
            try {
                coord.resolveDownload(sc,{canTryAnotherDownloadCandidate(it,progress)},false,{progress}) {stream->
                    val pack=s.verifyVod(stream.url,originSource="soundcloud")
                    val before=s.bytes(sc.id)
                    s.prepareHls(sc.id,pack)
                    try {download(s,sc.id,stream)} finally {progress=s.bytes(sc.id)>before}
                    check(s.completeHls(sc.id,pack))
                }
            }catch(e:Exception){
                report("HLS refreshes=${calls.get()-1} progress=$progress bytes=${s.bytes(sc.id)} status=${mediaResponseStatus(e)} retry=${downloadRetry(e,0,mediaResponseStatus(e))} chain=${chain(e)}")
                throw e
            }
            report("HLS completed calls=${calls.get()}")
        }
    }
    @Test fun laterTemporaryFailureShouldRemainRetryable()=runBlocking {
        val coord=coordinator(search={source,_-> if(source=="soundcloud")listOf(sc) else emptyList()},
            direct={_,_,_->throw SourceConnectionFailure("timeout",IOException())})
        val e=try{
            coord.resolveDownload(probe,{canTryAnotherDownloadCandidate(it)},false){throw SourceFailure("Gone",404)}
            error("unexpected success")
        }catch(e:Exception){e}
        val retry=downloadRetry(e,0,mediaResponseStatus(e))
        report("SC 404 then YT timeout: status=${mediaResponseStatus(e)} retry=$retry chain=${chain(e)}")
        Assert.assertTrue(retry)
    }
    @Test fun transientTransferBeforeFirstByte()=runBlocking {
        val missed=mutableListOf<String>()
        for(src in listOf("youtube","vk","lmusic","yandex","soundcloud","spotify","deezer","itunes")) {
            val t=when(src){
                "youtube"->probe
                "soundcloud"->sc
                "itunes"->probe.copy(id="spotify:itunes_42",source="spotify",sourceId="itunes_42")
                else->probe.copy(id="$src:42",source=src,sourceId="42")
            }
            val url=when(src){
                "vk"->"https://a.vkuseraudio.net/a.mp3"
                "lmusic"->"https://lmusic.kz/api/stream/42"
                "yandex"->"https://storage.mds.yandex.net/a.mp3"
                else->ytUrl
            }
            val coord=coordinator(search={s,_->if(s=="soundcloud")listOf(sc) else listOf(probe)},
                direct={_,s,_->ResolvedStream(if(s=="youtube")ytUrl else url,"audio/mpeg")})
            var transfers=0
            try {
                coord.resolveDownload(t,{canTryAnotherDownloadCandidate(it)},false){stream->
                    if(++transfers==1)throw SourceFailure("Bad Gateway",502)
                }
                report("$src 502: recovered transfers=$transfers")
            }catch(e:Exception){
                report("$src 502: transfers=$transfers status=${mediaResponseStatus(e)} retry=${downloadRetry(e,0,mediaResponseStatus(e))}")
                missed+=src
            }
        }
        Assert.assertTrue("No fallback: $missed",missed.isEmpty())
    }
    @Test fun warmYouTubeTransferReset()=runBlocking {
        var searches=0
        var transfers=0
        val coord=coordinator(search={_,_-> searches++;listOf(sc)},warm=ResolvedStream(ytUrl,"audio/webm",System.currentTimeMillis()+600000))
        try{
            coord.resolveDownload(probe,{canTryAnotherDownloadCandidate(it)},false){
                if(++transfers==1) throw IOException("connection reset")
            }
        }finally{report("warm YT reset: transfers=$transfers searches=$searches")}
        Assert.assertEquals(2,transfers)
    }
    @Test fun multipleRetryAfter()=runBlocking {
        val c=coordinator(search={_,_->throw SourceFailure("rate",429,"120")},
            direct={_,_,_->throw SourceFailure("rate",429,"10")})
        val e=try{c.resolveDownload(probe,{false},false){}; error("unexpected success")}catch(e:Exception){e}
        val value=mediaRetryAfter(e,mediaResponseStatus(e))
        report("SC 120 + YT 10: retryAfter=$value")
        Assert.assertEquals("120",value)
    }
    @Test fun vkShouldResolveAgainAfter403()=runBlocking {
        val pages=AtomicInteger()
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor { c->
            val page=c.request().url.encodedPath=="/audio42_27"
            val body=if(page) """<div data-audio='{"id":27,"owner_id":42,"title":"Sky High","artist":"Elektronomia","duration":236,"url":"https://cs1.vkuseraudio.net/a${pages.incrementAndGet()}.mp3"}'></div>""" else ""
            Response.Builder().protocol(Protocol.HTTP_1_1).request(c.request()).code(if(page)200 else 404).message("fixture").body(body.toResponseBody("text/html".toMediaType())).build()
        }.build())
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=Files.createTempDirectory(base.cacheDir.toPath(),"dl-audit-vk-").toFile()
        val ctx=FixtureStorageContext(base,root)
        val db=androidx.room.Room.inMemoryDatabaseBuilder(ctx, LibraryDatabase::class.java).build()
        try {
            val repo=LibraryRepository(ctx,db.library(),Preferences(ctx),network)
            val t=probe.copy(id="vk:42_27",source="vk",sourceId="42_27")
            val results=mutableListOf<Int>()
            val paths=mutableListOf<String>()
            repeat(2) {
                try{
                    repo.downloadWithCandidates(t,{canTryAnotherDownloadCandidate(it)}) { s->
                        paths+=s.url.substringAfterLast('/')
                        if(s.url.endsWith("a1.mp3")) throw MediaAccessFailure(403)
                    }
                    results+=200
                }catch(e:Exception){results+=mediaResponseStatus(e)?:-1}
            }
            report("VK pages=${pages.get()} files=$paths statuses=$results")
            Assert.assertEquals(listOf(403,200),results)
        }finally{db.close();root.deleteRecursively()}
    }
    @Test fun yandexNextBitrateAfter502()=runBlocking {
        val tried=mutableListOf<Int>()
        val plan=listOf(320,192).map{YandexDownloadVariant("https://storage.mds.yandex.net/info$it",it)}
        val c=StreamResolutionCoordinator({false},{"high"},{"guest"},{false},{_,_->emptyList()},
            {_,_,_->error("unexpected")},{_,_->emptyList()},{error("unexpected")},
            {emptyList()},{},{_,_,_->},{null},{},
            resolveYandexPlan={YandexCatalog.ResolutionPlan(236000L,plan)},
            resolveYandexVariant={v,_->tried+=v.bitrate; ResolvedStream("https://storage.mds.yandex.net/${v.bitrate}.mp3","audio/mpeg")})
        try{
            c.resolveDownload(probe.copy(id="yandex:42",source="yandex",sourceId="42"),{canTryAnotherDownloadCandidate(it)},false){
                if(it.url.endsWith("320.mp3")) throw SourceFailure("Bad Gateway",502)
            }
        }finally{report("Yandex 502 attempted=$tried")}
        Assert.assertEquals(listOf(320,192),tried)
    }
    @Test fun direct403Control()=runBlocking {
        var calls=0
        val coord=coordinator(rendition={calls++;ResolvedStream(scUrl,"audio/mp4")})
        coord.resolveDownload(sc,{canTryAnotherDownloadCandidate(it,true)},false,{true}){
            if(calls==1)throw MediaAccessFailure(403)
        }
        report("direct SC 403 refreshes=${calls-1}")
        Assert.assertEquals(2,calls)
    }
    @Test fun liveCatalogues()=runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveDlAudit")=="true")
        val n=MusicNetwork()
        val base=InstrumentationRegistry.getInstrumentation().targetContext
        val root=Files.createTempDirectory(base.cacheDir.toPath(),"dl-audit-catalog-").toFile()
        val ctx=FixtureStorageContext(base,root)
        val db=androidx.room.Room.inMemoryDatabaseBuilder(ctx, LibraryDatabase::class.java).build()
        try {
            val repo=LibraryRepository(ctx,db.library(),Preferences(ctx),n)
            storage(n){s->
                for(source in listOf("deezer","spotify","lmusic","soundcloud")){
                    var phase="search"
                    val origins=mutableListOf<String>()
                    val start=System.currentTimeMillis()
                    try {
                        withTimeout(90000){
                            val hits=repo.search("Elektronomia Sky High",source)
                            val track=hits.firstOrNull{ it.title.equals("Sky High",true)&&it.artist.contains("Elektronomia",true) }
                            if(track==null) {
                                report("catalog $source hits=${hits.size} exact=false")
                                return@withTimeout
                            }
                            val label=DownloadAndPlaybackPolicy.canonicalSource(track.source,track.sourceId)
                            phase="resolve"
                            var progress=false
                            repo.downloadWithCandidates(track,{canTryAnotherDownloadCandidate(it,progress)},
                                quality="high",hasTransferProgress={progress}){ stream->
                                val origin=listOf("soundcloud","youtube","lmusic").first{MediaUrlPolicy.accepts(it,stream.url)}
                                origins+=origin
                                phase="manifest"
                                val hls=if(stream.mimeType.equals("application/x-mpegURL",true))s.verifyVod(stream.url,originSource=origin) else null
                                val url=hls?.url?:stream.url
                                val before=s.bytes(track.id)
                                if(hls!=null)s.prepareHls(track.id,hls)
                                phase="transfer"
                                try { download(s,track.id,stream.copy(url=url)) }finally{ progress=s.bytes(track.id)>before }
                                if(hls!=null)check(s.completeHls(track.id,hls))
                                phase="verify"
                                s.verifyAudio(track.id,url,stream.mimeType.orEmpty(),track.durationMs,hls)
                                report("catalog $source canonical=$label via=$origins hls=${hls!=null} validated=${s.bytes(track.id)} ms=${System.currentTimeMillis()-start}")
                            }
                        }
                    }catch(e:Exception){report("catalog $source phase=$phase via=$origins status=${mediaResponseStatus(e)} chain=${chain(e)} ms=${System.currentTimeMillis()-start}")}
                }
            }
        }finally{db.close();root.deleteRecursively()}
    }
}