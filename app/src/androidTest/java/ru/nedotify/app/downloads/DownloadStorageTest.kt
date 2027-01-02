package ru.nedotify.app.downloads

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.media3.database.DatabaseProvider
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.exoplayer.offline.Downloader
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import ru.nedotify.app.data.*
import ru.nedotify.app.player.offlinePackageReadFailed
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadStorageTest {
    private lateinit var storage:DownloadStorage
    private lateinit var directory:File
    private lateinit var database:SQLiteDatabase
    private val hits=mutableListOf<String>()
    private var rejectSecond=true
    private var live=false
    private var empty=false
    private var captionsOnly=false
    private var hugeManifest=false
    private var fragmented=false
    private var redirected=false
    private var validAudio = false
    private var corruptSecond = false
    private var secondRevision = 1
    private var byteRangeFixture = false
    private var progressiveAudio: ByteArray? = null
    private val hlsMime = "application/x-mpegURL"
    private val tone by lazy {
        InstrumentationRegistry.getInstrumentation().context.assets.open("download-audit-tone.aac").use { it.readBytes() }
    }
    private var waveValidator="\"original\""
    private var waveChanged=false
    private var waveChunkSize: Int? = null
    private val waveRequests=mutableListOf<Pair<String?,String?>>()
    private val host="https://playback.media-streaming.soundcloud.cloud/test/"
    @Before fun setup() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        directory=File(context.cacheDir,"download-test-${UUID.randomUUID()}").apply {mkdirs()}
        val isolated=object:ContextWrapper(context) {
            override fun getFilesDir()=directory
            override fun getDatabasePath(name:String)=File(directory,name)
        }
        database=SQLiteDatabase.create(null)
        val provider=object:DatabaseProvider {
            override fun getReadableDatabase()=database
            override fun getWritableDatabase()=database
        }
        storage=DownloadStorage(isolated,MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            val request=chain.request();val path=request.url.encodedPath
            synchronized(hits){hits+=path}
            val playlist="#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\n${host}one.aac?Signature=${request.url.queryParameter("Signature")}\n#EXTINF:5,\n${host}two.aac?Signature=${request.url.queryParameter("Signature")}\n"+(if(live)"" else "#EXT-X-ENDLIST\n")
            val denied=path.endsWith("two.aac") && rejectSecond
            val text=when {
                path.endsWith("master.m3u8") -> "#EXTM3U\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=256000,CODECS=\"mp4a.40.2\"\nlive.m3u8\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=96000,CODECS=\"mp4a.40.2\"\nindex.m3u8\n"
                path.endsWith("live.m3u8") -> playlist.replace("#EXT-X-ENDLIST", "")
                byteRangeFixture -> "#EXTM3U\n#EXT-X-VERSION:4\n#EXT-X-TARGETDURATION:2\n" +
                    "#EXTINF:2,\n#EXT-X-BYTERANGE:20@0\nfile.aac\n#EXTINF:2,\n#EXT-X-BYTERANGE:30@80\nfile.aac\n#EXT-X-ENDLIST\n"
                validAudio -> "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\none.aac\n#EXTINF:2,\ntwo.aac?revision=$secondRevision\n#EXT-X-ENDLIST\n"
                redirected->"#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\none.aac\n#EXT-X-ENDLIST\n"
                fragmented-> {
                    val signature = request.url.queryParameter("Signature")?.let { "?Signature=$it" }.orEmpty()
                    "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:5\n#EXT-X-MAP:URI=\"init.mp4$signature\"\n" +
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin$signature\",IV=0x00000000000000000000000000000001\n" +
                        "#EXTINF:5,\none.m4s\n#EXT-X-ENDLIST\n"
                }
                hugeManifest->"#EXTM3U\n"+"#padding\n".repeat(270_000)
                captionsOnly->"#EXTM3U\n#EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID=\"cc\",NAME=\"English\",INSTREAM-ID=\"CC1\"\n"
                empty->"#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXT-X-ENDLIST\n"
                else->playlist
            }
            val mime = when {
                path.endsWith(".m3u8") -> "application/x-mpegURL"
                path.endsWith(".wav") -> "audio/wav"
                path.endsWith(".m4a") -> "audio/mp4"
                else -> "audio/aac"
            }
            val bytes = when (mime) {
                "application/x-mpegURL" -> text.toByteArray()
                "audio/wav" -> testWave()
                "audio/mp4" -> checkNotNull(progressiveAudio)
                else -> if (validAudio) {
                    if (corruptSecond && path.endsWith("two.aac")) ByteArray(tone.size) else tone
                } else ByteArray(4096) { if (path.endsWith("one.aac")) 1 else 2 }
            }
            if(mime=="audio/wav") {
                val range=request.header("Range")
                val validator=request.header("If-Range")
                synchronized(waveRequests){waveRequests+=range to validator}
                val start=range?.substringAfter('=')?.substringBefore('-')?.toInt()
                val partial=start!=null && validator==waveValidator
                val reply=Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
                    .code(if(partial)206 else 200).header("ETag",waveValidator)
                if (partial) {
                    val first = checkNotNull(start)
                    val chunkSize = waveChunkSize
                    if (first >= bytes.size) {
                        reply.code(416).header("Content-Range", "bytes */${bytes.size}")
                            .body(ByteArray(0).toResponseBody(mime.toMediaType()))
                    } else {
                        val limit = chunkSize?.let { minOf(first + it, bytes.size) } ?: bytes.size
                        val total = if (chunkSize == null) bytes.size.toString() else "*"
                        reply.header("Content-Range", "bytes $first-${limit - 1}/$total")
                        reply.body(bytes.copyOfRange(first, limit).toResponseBody(mime.toMediaType()))
                    }
                } else reply.body(bytes.toResponseBody(mime.toMediaType()))
                return@addInterceptor reply.build()
            }
            val finalRequest=if(redirected)request.newBuilder().url("${host}redirected/final.m3u8").build() else request
            Response.Builder().request(finalRequest).protocol(Protocol.HTTP_1_1).code(if(denied)503 else 200).message("test")
                .body(bytes.toResponseBody(mime.toMediaType())).build()
        }.build()),provider)
    }
    @After fun close() {storage.cache.release();database.close();directory.deleteRecursively()}
    @Test fun hlsPackageIncludesInitializationAndEncryptionResources()=runBlocking {
        fragmented=true
        val resources=storage.verifyVod("${host}index.m3u8").segments
        assertEquals(setOf("${host}init.mp4","${host}key.bin","${host}one.m4s"),resources.toSet())
    }

    @Test fun relativeHlsSegmentsResolveAgainstTheFinalManifestUrl()=runBlocking {
        redirected=true
        val playlist=storage.verifyVod("${host}original.m3u8")
        assertEquals(listOf("${host}redirected/one.aac"),playlist.segments)
    }

    @Test fun signedHlsKeyAndInitializationUrlsDoNotChangeTheRevision() = runBlocking {
        fragmented = true
        val old = storage.verifyVod("${host}index.m3u8?Signature=old")
        val fresh = storage.verifyVod("${host}index.m3u8?Signature=fresh")
        assertNotEquals(old.segments, fresh.segments)
        assertEquals(old.revision, fresh.revision)
    }

    @Test fun knownResourceLengthRejectsPartialCachedSpans() {
        val key="partial"
        val hole=storage.cache.startReadWrite(key,0,100)
        try {
            val file=storage.cache.startFile(key,0,100)
            file.writeBytes(ByteArray(5){1});storage.cache.commitFile(file,5)
            val metadata=androidx.media3.datasource.cache.ContentMetadataMutations()
            androidx.media3.datasource.cache.ContentMetadataMutations.setContentLength(metadata,100)
            storage.cache.applyContentMetadataMutations(key,metadata)
            assertEquals(5L,storage.cachedBytes(key));assertFalse(storage.resourceComplete(key))
        } finally {storage.cache.releaseHoleSpan(hole)}
    }

    @Test fun orphanCleanupPreservesPackagesStillReferencedByRoom() {
        val url = "${host}fixture.wav"
        val saved = "test:referenced"
        val orphan = "test:orphaned"
        seedWavePrefix(saved, url, null)
        seedWavePrefix(orphan, url, null)
        storage.removeOrphanPackages(setOf(downloadPrefix(saved)))
        assertEquals(8192L, storage.bytes(saved))
        assertEquals(0L, storage.bytes(orphan))
    }
    @Test fun hlsResumesAfterSigningUrlAgainAndCompletedFilesReadWithoutNetwork()=runBlocking {
        val id="test:track";val old="${host}index.m3u8?Signature=old"
        val pack = storage.verifyVod(old)
        storage.prepareHls(id, pack)
        try {awaitDownload(storage.downloader(id,old,"application/x-mpegURL",DownloadStorage.observedKeys()),Downloader.ProgressListener {_,_,_->});fail("Must fail on second segment")}
        catch(_:java.io.IOException){}
        assertTrue(storage.bytes(id)>0)
        val firstReads=synchronized(hits){hits.count {it.endsWith("one.aac")}}
        rejectSecond=false
        val refreshed = storage.verifyVod("${host}index.m3u8?Signature=fresh")
        assertEquals(pack.revision, refreshed.revision)
        assertFalse(pack.manifest.contentEquals(refreshed.manifest))
        storage.prepareHls(id, refreshed)
        downloadHls(id, refreshed)
        assertTrue(storage.completeHls(id, refreshed))
        assertEquals(firstReads,synchronized(hits){hits.count {it.endsWith("one.aac")}})
        val networkReads=hits.size
        for(file in listOf("index.m3u8","one.aac","two.aac")) {
            val source=storage.factory(id,false).createDataSource()
            try {
                source.open(DataSpec.Builder().setUri("$host$file?Signature=expired".toUri()).build())
                val out=ByteArrayOutputStream();val buffer=ByteArray(1024)
                while(true){val count=source.read(buffer,0,buffer.size);if(count<0)break;out.write(buffer,0,count)}
                assertTrue(out.size()>0)
                if (file.endsWith(".m3u8")) assertTrue(out.toString("UTF-8").contains("Signature=fresh"))
            } finally {source.close()}
        }
        assertEquals(networkReads,hits.size)
        storage.remove(id);assertEquals(0L,storage.bytes(id))
    }

    @Test fun brokenHlsTailCannotBePublishedAndFreshRevisionFetchesItAgain() = runBlocking {
        validAudio = true
        rejectSecond = false
        corruptSecond = true
        val id = "test:hls-corrupt"
        val old = storage.verifyVod("${host}index.m3u8?Signature=old")
        storage.prepareHls(id, old)
        downloadHls(id, old)
        assertTrue(storage.completeHls(id, old))
        assertTrue(runCatching { storage.verifyAudio(id, old.url, hlsMime, 4_000, old) }.exceptionOrNull() is SourceFailure)

        corruptSecond = false
        secondRevision++
        val fresh = storage.verifyVod("${host}index.m3u8?Signature=fresh")
        assertNotEquals(old.revision, fresh.revision)
        val reads = hits.count { it.endsWith("two.aac") }
        storage.prepareHls(id, fresh)
        downloadHls(id, fresh)
        assertTrue(hits.count { it.endsWith("two.aac") } > reads)
        assertTrue(storage.completeHls(id, fresh))
        storage.verifyAudio(id, fresh.url, hlsMime, 4_000, fresh)
    }

    @Test fun olderPartialHlsDownloadsKeepCachedSegmentsAfterUpgrade() = runBlocking {
        val id = "test:hls-upgrade"
        val old = storage.verifyVod("${host}index.m3u8?Signature=old")
        storage.prepareHls(id, old)
        assertTrue(runCatching { downloadHls(id, old) }.exceptionOrNull() is java.io.IOException)
        val key = downloadCacheKey(id, old.url)
        storage.cache.applyContentMetadataMutations(key, ContentMetadataMutations()
            .set("nedotify.offline.hlsRevision", "legacy-raw-manifest-hash").remove("nedotify.offline.hlsManifestContent"))
        val reads = hits.count { it.endsWith("one.aac") }
        assertTrue(reads > 0)
        rejectSecond = false
        val fresh = storage.verifyVod("${host}index.m3u8?Signature=fresh")
        storage.prepareHls(id, fresh)
        downloadHls(id, fresh)
        assertTrue(storage.completeHls(id, fresh))
        assertEquals(reads, hits.count { it.endsWith("one.aac") })
    }

    @Test fun absentOfflineBytesAreDistinguishedFromAudioOutputFailure() {
        val source = storage.factory("test:missing", false).createDataSource()
        try {
            val error = assertThrows(DataSourceException::class.java) {
                source.open(DataSpec("${host}missing.aac".toUri()))
            }
            assertTrue(offlinePackageReadFailed(error.reason))
            assertFalse(offlinePackageReadFailed(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
            assertFalse(offlinePackageReadFailed(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
            assertTrue(hits.isEmpty())
        } finally {
            source.close()
        }
    }

    @Test fun healthyAudioVariantIsSelectedEvenIfFirstVariantIsLive() = runBlocking {
        validAudio = true
        rejectSecond = false
        val pack = storage.verifyVod("${host}master.m3u8")
        assertEquals("${host}index.m3u8", pack.url)
        val id = "test:hls-variant"
        storage.prepareHls(id, pack)
        downloadHls(id, pack)
        assertTrue(storage.completeHls(id, pack))
        storage.verifyAudio(id, pack.url, hlsMime, 4_000, pack)
        assertEquals(1, hits.count { it.endsWith("index.m3u8") })
    }

    @Test fun hlsWithMissingByteRangeIsIncompleteEvenWhenAnotherRangeOfSameUrlIsCached() = runBlocking {
        byteRangeFixture = true
        val pack = storage.verifyVod("${host}index.m3u8")
        assertEquals(listOf(0L, 80L), pack.resources.map(HlsResource::offset))
        assertEquals(listOf(20L, 30L), pack.resources.map(HlsResource::length))
        val id = "test:hls-byte-ranges"
        storage.prepareHls(id, pack)
        val key = downloadCacheKey(id, pack.resources.single { it.offset == 0L }.url)
        fun cacheRange(offset: Long, length: Long) {
            val hole = storage.cache.startReadWrite(key, offset, length)
            try {
                val span = storage.cache.startFile(key, offset, length)
                span.writeBytes(ByteArray(length.toInt()) { 1 })
                storage.cache.commitFile(span, length)
            } finally { storage.cache.releaseHoleSpan(hole) }
        }
        cacheRange(0, 20)
        assertFalse(storage.completeHls(id, pack))
        cacheRange(80, 30)
        assertTrue(storage.completeHls(id, pack))
    }

    private suspend fun downloadHls(id: String, pack: HlsPackage) {
        awaitDownload(storage.downloader(id, pack.url, hlsMime, DownloadStorage.observedKeys()),
            Downloader.ProgressListener { _, _, _ -> })
    }

    @Test fun livePlaylistCannotBeDeclaredAsACompleteRecording()=runBlocking {
        live=true
        try {storage.verifyVod("${host}index.m3u8");fail("Must reject live HLS")}
        catch(_:SourceFailure){}
    }
    @Test fun emptyVodCannotBeDeclaredAsDownloadedMusic()=runBlocking {
        empty=true
        try {storage.verifyVod("${host}index.m3u8");fail("Must reject empty HLS")}
        catch(_:SourceFailure){}
    }
    @Test fun multivariantWithoutMediaCannotBeDeclaredAsDownloadedMusic()=runBlocking {
        captionsOnly=true
        try {storage.verifyVod("${host}index.m3u8");fail("A captions-only master has no downloadable music")}
        catch(_:SourceFailure){}
    }
    @Test fun manifestSizeIsBoundedBeforeHlsParserReadsIt()=runBlocking {
        hugeManifest=true
        try {storage.verifyVod("${host}index.m3u8");fail("Oversized manifest must reject")}
        catch(error:SourceFailure){assertTrue(error.message.orEmpty().contains("большой"))}
    }

    @Test fun downloadedAudioIsValidatedWithoutNetworkAndShortAudioIsRejected() = runBlocking {
        val id = "test:audio-verification"
        val url = "${host}fixture.wav"
        awaitDownload(storage.downloader(id, url, "audio/wav", DownloadStorage.observedKeys()),
            Downloader.ProgressListener { _, _, _ -> })
        val networkReads = synchronized(hits) { hits.size }
        storage.verifyAudio(id, url, "audio/wav", 1_000)
        val error = runCatching { storage.verifyAudio(id, url, "audio/wav", 9_000) }.exceptionOrNull()
        assertTrue(error is SourceFailure && error.message.orEmpty().contains("короче"))
        assertEquals(networkReads, synchronized(hits) { hits.size })
    }

    @Test fun downloadedM4aWithAnIntactContainerAndCorruptAudioIsRejected() = runBlocking {
        val original = InstrumentationRegistry.getInstrumentation().context.assets.open("download-audit-tone.m4a")
            .use { it.readBytes() }
        val damaged = original.copyOf()
        val boxes = ByteBuffer.wrap(damaged)
        while (boxes.remaining() >= 8) {
            val start = boxes.position()
            val size = boxes.int
            val type = boxes.int
            check(size >= 8 && size <= damaged.size - start)
            if (type == 0x6d646174) { // mdat
                damaged.fill(0, fromIndex = start + 8 + (size - 8) / 2, toIndex = start + size)
                break
            }
            boxes.position(start + size)
        }
        assertFalse(original.contentEquals(damaged))
        val url = "${host}fixture.m4a"
        progressiveAudio = original
        awaitDownload(storage.downloader("test:valid-aac", url, "audio/mp4", DownloadStorage.observedKeys()),
            Downloader.ProgressListener { _, _, _ -> })
        storage.verifyAudio("test:valid-aac", url, "audio/mp4", 2_000)

        progressiveAudio = damaged
        awaitDownload(storage.downloader("test:damaged-aac", url, "audio/mp4", DownloadStorage.observedKeys()),
            Downloader.ProgressListener { _, _, _ -> })
        assertEquals(DownloadCompletion.Complete, downloadCompletion(damaged.size.toLong(),
            storage.cachedBytes(downloadCacheKey("test:damaged-aac", url))))
        val failure = runCatching { storage.verifyAudio("test:damaged-aac", url, "audio/mp4", 2_000) }.exceptionOrNull()
        assertTrue("Expected damaged AAC to be rejected, got $failure", failure is SourceFailure)
    }

    @Test fun progressiveResumeKeepsMatchingBytesAndSendsIfRange()=runBlocking {
        val id="test:progressive-resume"
        val url="${host}fixture.wav"
        seedWavePrefix(id,url,waveValidator)
        downloadWave(id,url)
        val (range,validator)=waveRequests.single()
        assertEquals("bytes=8192",range?.substringBefore('-'))
        assertEquals(waveValidator,validator)
        assertArrayEquals(testWave(),readWave(id,url))
    }

    @Test fun progressiveResumeJoinsShortResponsesWithUnknownTotal() = runBlocking {
        val id = "test:progressive-chunks"
        val url = "${host}fixture.wav"
        seedWavePrefix(id, url, waveValidator, knownLength = false)
        waveChunkSize = 16_384
        downloadWave(id, url)
        assertTrue("Expected consecutive range requests, got $waveRequests", waveRequests.size > 2)
        assertTrue(waveRequests.all { it.second == waveValidator })
        assertEquals("bytes=8192-", waveRequests.first().first)
        assertEquals("bytes=${testWave().size}-", waveRequests.last().first)
        assertArrayEquals(testWave(), readWave(id, url))
    }

    @Test fun progressiveResumeRejectsChangedAudioAndRetriesFromZero()=runBlocking {
        val id="test:progressive-replaced"
        val url="${host}fixture.wav"
        seedWavePrefix(id,url,waveValidator)
        waveValidator="\"replacement\""
        waveChanged=true
        val failure=runCatching {downloadWave(id,url)}.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertEquals(8192L,storage.bytes(id))
        assertTrue(waveRequests.isNotEmpty() && waveRequests.all {it.second=="\"original\""})
        downloadWave(id,url)
        assertEquals(null to null,waveRequests.last())
        assertArrayEquals(testWave(),readWave(id,url))
    }

    @Test fun unvalidatedPartialFromAnOlderVersionIsReplaced()=runBlocking {
        val id="test:progressive-legacy"
        val url="${host}fixture.wav"
        seedWavePrefix(id,url,null)
        waveChanged=true
        downloadWave(id,url)
        assertEquals(listOf(null to null),waveRequests)
        assertArrayEquals(testWave(),readWave(id,url))
    }

    private fun seedWavePrefix(id:String,url:String,validator:String?,knownLength:Boolean=true) {
        val key=downloadCacheKey(id,url)
        val wave=testWave()
        val hole=storage.cache.startReadWrite(key,0,8192)
        try {
            val file=storage.cache.startFile(key,0,8192)
            file.writeBytes(wave.copyOf(8192))
            storage.cache.commitFile(file,8192)
            val metadata=ContentMetadataMutations()
            if (knownLength) ContentMetadataMutations.setContentLength(metadata,wave.size.toLong())
            if(validator!=null)metadata.set(OFFLINE_VALIDATOR,validator)
            storage.cache.applyContentMetadataMutations(key,metadata)
        } finally {storage.cache.releaseHoleSpan(hole)}
    }

    private suspend fun downloadWave(id:String,url:String) =
        awaitDownload(storage.downloader(id,url,"audio/wav",DownloadStorage.observedKeys()),
            Downloader.ProgressListener {_,_,_->})

    private fun readWave(id:String,url:String):ByteArray {
        val source=storage.factory(id,false).createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(url.toUri()).build())
            val result=ByteArrayOutputStream()
            val buffer=ByteArray(8192)
            while(true) {
                val read=source.read(buffer,0,buffer.size)
                if(read<0)return result.toByteArray()
                result.write(buffer,0,read)
            }
        } finally {source.close()}
    }

    private fun testWave(): ByteArray {
        val sampleRate = 44_100
        val bytes = sampleRate * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + bytes); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(sampleRate); putInt(bytes)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
        }.array().also {if(waveChanged)it[100]=1}
    }
}
