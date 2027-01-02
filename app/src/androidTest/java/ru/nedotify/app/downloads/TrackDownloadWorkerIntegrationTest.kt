package ru.nedotify.app.downloads

import android.app.Application
import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext

@UnstableApi
@RunWith(AndroidJUnit4::class)
class TrackDownloadWorkerIntegrationTest {
    private lateinit var targetContext: Context

    private val toneM4a by lazy {
        InstrumentationRegistry.getInstrumentation().context.assets.open("download-audit-tone.m4a").use { it.readBytes() }
    }
    private val toneAac by lazy {
        InstrumentationRegistry.getInstrumentation().context.assets.open("download-audit-tone.aac").use { it.readBytes() }
    }

    @Before fun initWorkManager() {
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        WorkManagerTestInitHelper.initializeTestWorkManager(targetContext)
    }

    @After fun clearWorkManager() {
        WorkManager.getInstance(targetContext).cancelAllWork().result.get()
    }

    @Test fun singleTrackWorkerDownloadsProgressiveM4aAndClearsTransientAndRetryState() = runBlocking {
        val track = Track("soundcloud:42", "Sky High", "Elektronomia", durationMs = 2_000, source = "soundcloud", sourceId = "42")
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/42" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                "/tone.m4a" -> binaryResponse(request, 200, "audio/mp4", toneM4a)
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val record = repository.dao.download(track.id)!!
            assertEquals("queued", record.state)
            assertTrue(downloads.transientDownloads.isTransient(track.id))
            downloads.retryLedger.incrementAuth(track.id)

            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(record.generation))
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            val completed = repository.dao.download(track.id)!!
            assertEquals("complete", completed.state)
            assertEquals(100f, completed.percent, 0.01f)
            assertEquals(toneM4a.size.toLong(), completed.bytes)
            assertTrue(downloads.storage.bytes(track.id) >= toneM4a.size.toLong())
            assertFalse(downloads.transientDownloads.isTransient(track.id))
            assertEquals(0, downloads.retryLedger.authAttempts(track.id))
        }
    }

    @Test fun singleTrackWorkerDownloadsAndVerifiesHlsPackage() = runBlocking {
        val track = Track("soundcloud:77", "Hls Track", "Artist", durationMs = 4_000, source = "soundcloud", sourceId = "77")
        val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nhttps://playback.media-streaming.soundcloud.cloud/one.aac\n#EXTINF:2,\nhttps://playback.media-streaming.soundcloud.cloud/two.aac\n#EXT-X-ENDLIST\n"
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/77" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/hls","format":{"protocol":"hls"}}]}}""")
                "/hls" -> jsonResponse(request, 200, """{"url":"https://playback.media-streaming.soundcloud.cloud/index.m3u8"}""")
                "/index.m3u8" -> binaryResponse(request, 200, "application/x-mpegURL", playlist.toByteArray())
                "/one.aac", "/two.aac" -> binaryResponse(request, 200, "audio/aac", toneAac)
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val record = repository.dao.download(track.id)!!
            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(record.generation))
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            val completed = repository.dao.download(track.id)!!
            assertEquals("complete", completed.state)
            assertTrue(downloads.storage.bytes(track.id) > 0L)
        }
    }

    @Test fun youtubeDownloadJoinsBoundedRangesAndValidatesOfflineAudio() = runBlocking {
        val track = Track("youtube:TW9d8vYrVFQ", "Fixture", "Artist", durationMs = 2_000,
            source = "youtube", sourceId = "TW9d8vYrVFQ")
        val offsets = mutableListOf<Int>()
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/search/tracks" -> jsonResponse(request, 200, """{"collection":[]}""")
                "/youtubei/v1/player" -> jsonResponse(request, 200,
                    """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","url":"https://rr1.googlevideo.com/videoplayback"}]}}""")
                "/videoplayback" -> {
                    val range = requireNotNull(request.header("Range"))
                    val bounds = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range)!!
                    val start = bounds.groupValues[1].toInt()
                    val end = minOf(bounds.groupValues[2].toInt(), start + 4095, toneM4a.lastIndex)
                    offsets += start
                    binaryResponse(request, 206, "audio/mp4", toneM4a.copyOfRange(start, end + 1))
                        .newBuilder().header("Content-Range", "bytes $start-$end/${toneM4a.size}").build()
                }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val record = repository.dao.download(track.id)!!
            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id),
                UUID.fromString(record.generation))
            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            val saved = repository.dao.download(track.id)!!
            assertEquals("complete", saved.state)
            assertEquals(toneM4a.size.toLong(), saved.bytes)
            assertEquals((0 until toneM4a.size step 4096).toList(), offsets)
        }
    }

    @Test fun hlsManifestAloneDoesNotPreventUsingAHealthyRenditionAfter502() = runBlocking {
        val track = Track("soundcloud:78", "Fixture", "Artist", durationMs = 2_000,
            source = "soundcloud", sourceId = "78")
        val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nhttps://playback.media-streaming.soundcloud.cloud/first.aac\n#EXT-X-ENDLIST\n"
        val transfers = mutableListOf<String>()
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/78" -> jsonResponse(request, 200,
                    """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/hls","format":{"protocol":"hls"}},{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/hls" -> jsonResponse(request, 200, """{"url":"https://playback.media-streaming.soundcloud.cloud/index.m3u8"}""")
                "/index.m3u8" -> binaryResponse(request, 200, "application/x-mpegURL", playlist.toByteArray())
                "/first.aac" -> jsonResponse(request, 502, "{}").also { transfers += "hls" }
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                "/tone.m4a" -> binaryResponse(request, 200, "audio/mp4", toneM4a).also { transfers += "progressive" }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val record = repository.dao.download(track.id)!!
            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id),
                UUID.fromString(record.generation))
            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            val saved = repository.dao.download(track.id)!!
            assertEquals("complete", saved.state)
            assertTrue(saved.uri.endsWith("tone.m4a"))
            assertEquals(listOf("hls", "progressive"), transfers)
        }
    }

    @Test fun partialYouTubeDenialRefreshesTheSameRecordingWithoutSoundCloud() = runBlocking {
        verifyPartialYouTubeDenial(false)
    }

    @Test fun permanentYouTubeDenialUsesMatchingSoundCloudRecordingAfterRefresh() = runBlocking {
        verifyPartialYouTubeDenial(true)
    }

    private suspend fun verifyPartialYouTubeDenial(permanent: Boolean) {
        val track = Track("youtube:TW9d8vYrVFQ", "Sky High", "Elektronomia", durationMs = 2_000,
            source = "youtube", sourceId = "TW9d8vYrVFQ")
        val mediaRequests = mutableListOf<Int>()
        val playerRequests = AtomicInteger()
        val soundCloudTransfers = AtomicInteger()
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/youtubei/v1/player" -> jsonResponse(request, 200,
                    """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","url":"https://rr1.googlevideo.com/videoplayback?id=fixture&itag=140&sig=${playerRequests.incrementAndGet()}"}]}}""")
                "/videoplayback" -> {
                    val bounds = Regex("bytes=(\\d+)-(\\d+)").matchEntire(requireNotNull(request.header("Range")))!!
                    val start = bounds.groupValues[1].toInt()
                    val end = minOf(bounds.groupValues[2].toInt(), start + 4095, toneM4a.lastIndex)
                    mediaRequests += start
                    if (start > 0 && (permanent || request.url.queryParameter("sig") == "1")) throw MediaAccessFailure(403)
                    binaryResponse(request, 206, "audio/mp4", toneM4a.copyOfRange(start, end + 1))
                        .newBuilder().header("Content-Range", "bytes $start-$end/${toneM4a.size}")
                        .header("ETag", "\"same-audio\"").build()
                }
                "/search/tracks" -> jsonResponse(request, 200,
                    """{"collection":[{"id":42,"streamable":true,"title":"Sky High","duration":2000,"user":{"username":"Elektronomia"}}]}""")
                "/tracks/42" -> jsonResponse(request, 200,
                    """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/tone.m4a"}""")
                "/tone.m4a" -> binaryResponse(request, 200, "audio/mp4", toneM4a).also { soundCloudTransfers.incrementAndGet() }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            assertTrue(MediaUrlPolicy.accepts("youtube", repository.resolve(track).url))
            val record = repository.dao.download(track.id)!!
            val generation = UUID.fromString(record.generation)
            val input = workDataOf("trackId" to track.id)
            val first = buildTrackWorker(context, downloads, repository, input, generation)
            assertEquals(ListenableWorker.Result.success(), first.doWork())
            val saved = repository.dao.download(track.id)!!
            assertEquals("complete", saved.state)
            assertTrue(MediaUrlPolicy.accepts(if (permanent) "soundcloud" else "youtube", saved.uri))
            assertEquals(toneM4a.size.toLong(), saved.bytes)
            assertEquals(2, playerRequests.get())
            assertTrue(mediaRequests.count { it > 0 } >= 2)
            assertEquals(if (permanent) 1 else 0, soundCloudTransfers.get())
        }
    }

    @Test fun youtubePlaybackAdvancesWithBoundedRanges() = runBlocking {
        val offsets = mutableListOf<Int>()
        val network = soundCloudMockNetwork { request ->
            if (request.url.encodedPath != "/videoplayback") return@soundCloudMockNetwork null
            val bounds = request.header("Range")?.let { Regex("bytes=(\\d+)-(\\d+)").matchEntire(it) }
                ?: return@soundCloudMockNetwork binaryResponse(request, 403, "text/plain", byteArrayOf())
            val start = bounds.groupValues[1].toInt()
            val end = minOf(bounds.groupValues[2].toInt(), start + 4095, toneM4a.lastIndex)
            offsets += start
            binaryResponse(request, 206, "audio/mp4", toneM4a.copyOfRange(start, end + 1))
                .newBuilder().header("Content-Range", "bytes $start-$end/${toneM4a.size}").build()
        }
        withContext(Dispatchers.Main) {
            val source = DefaultMediaSourceFactory(OkHttpDataSource.Factory(network.playbackHttp))
            val player = ExoPlayer.Builder(targetContext).setMediaSourceFactory(source).build()
            try {
                player.volume = 0f
                player.setMediaItem(MediaItem.Builder().setUri("https://rr1.googlevideo.com/videoplayback")
                    .setMimeType("audio/mp4").build())
                player.prepare()
                player.play()
                withTimeout(10_000) {
                    while (player.currentPosition < 700L) {
                        player.playerError?.let { throw it }
                        delay(25)
                    }
                }
                assertTrue(offsets.size > 1)
            } finally { player.release() }
        }
    }

    @Test fun enqueueAllSchedulesAtMostTwoSlotWorkersAndPausingOneTrackDoesNotAbortSiblings() = runBlocking {
        val t1Started = CountDownLatch(1)
        val t1Release = CountDownLatch(1)
        val t1 = Track("soundcloud:101", "Slow One", "Artist", durationMs = 2_000, source = "soundcloud", sourceId = "101")
        val t2 = Track("soundcloud:102", "Fast Two", "Artist", durationMs = 2_000, source = "soundcloud", sourceId = "102")
        val t3 = Track("soundcloud:103", "Fast Three", "Artist", durationMs = 2_000, source = "soundcloud", sourceId = "103")
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/101" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/a101","format":{"protocol":"progressive"}}]}}""")
                "/tracks/102" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/a102","format":{"protocol":"progressive"}}]}}""")
                "/tracks/103" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/a103","format":{"protocol":"progressive"}}]}}""")
                "/a101" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/101.m4a"}""")
                "/a102" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/102.m4a"}""")
                "/a103" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/103.m4a"}""")
                "/101.m4a" -> {
                    t1Started.countDown()
                    t1Release.await(10, TimeUnit.SECONDS)
                    binaryResponse(request, 200, "audio/mp4", toneM4a)
                }
                "/102.m4a", "/103.m4a" -> binaryResponse(request, 200, "audio/mp4", toneM4a)
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueueAll(listOf(t1, t2, t3))
            val workManager = WorkManager.getInstance(context)
            val allTagWork = workManager.getWorkInfosByTag(Downloads.TAG).get()
            assertEquals(2, allTagWork.size)
            assertEquals(1, workManager.getWorkInfosForUniqueWork(Downloads.slotName(0)).get().size)
            assertEquals(1, workManager.getWorkInfosForUniqueWork(Downloads.slotName(1)).get().size)

            val slotWorker = buildTrackWorker(
                context, downloads, repository,
                workDataOf(TrackDownloadWorker.KEY_SLOT_WORKER to true, TrackDownloadWorker.KEY_SLOT_INDEX to 0),
                UUID.randomUUID(),
            )
            val runningSlot = async(Dispatchers.IO) { slotWorker.doWork() }
            assertTrue(t1Started.await(10, TimeUnit.SECONDS))
            downloads.pause(t1.id)
            t1Release.countDown()

            val result = withTimeout(20_000) { runningSlot.await() }
            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals("paused", repository.dao.download(t1.id)!!.state)
            assertEquals("complete", repository.dao.download(t2.id)!!.state)
            assertEquals("complete", repository.dao.download(t3.id)!!.state)
        }
    }

    @Test fun transportIoExceptionRetriesWithoutDeletingSoundCloudProviderMapping() = runBlocking {
        val track = Track("spotify:fixture", "Sky High", "Elektronomia", durationMs = 2_000, source = "spotify", sourceId = "fixture")
        val searchHits = AtomicInteger()
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/42" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/flaky.m4a"}""")
                "/flaky.m4a" -> throw java.io.IOException("Connection reset by peer")
                "/search/tracks" -> {
                    searchHits.incrementAndGet()
                    jsonResponse(request, 200, """{"collection":[{"id":43,"streamable":true,"title":"Sky High","duration":2000,"user":{"username":"Elektronomia"}}]}""")
                }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            repository.dao.putProviderMapping(ProviderMapping(track.id, "soundcloud", "42", track.title, track.artist, track.album, track.durationMs))
            val record = repository.dao.download(track.id)!!

            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(record.generation))
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(0, searchHits.get())
            assertEquals("42", repository.dao.providerMappings(track.id).single().sourceId)
            val queued = repository.dao.download(track.id)!!
            assertEquals("queued", queued.state)
            assertNotEquals(record.generation, queued.generation)
            assertTrue(queued.retryNotBefore > System.currentTimeMillis())
            val workInfo = WorkManager.getInstance(context).getWorkInfoById(UUID.fromString(queued.generation)).get()
            assertNotNull(workInfo)
            assertEquals(WorkInfo.State.ENQUEUED, workInfo!!.state)
        }
    }

    @Test fun deterministicDurationDefectFailsImmediatelyWithoutRetry() = runBlocking {
        val track = Track("soundcloud:88", "Long Song", "Artist", durationMs = 180_000, source = "soundcloud", sourceId = "88")
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/88" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/short.m4a"}""")
                "/short.m4a" -> binaryResponse(request, 200, "audio/mp4", toneM4a)
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val record = repository.dao.download(track.id)!!
            val worker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(record.generation))
            val result = worker.doWork()

            assertEquals(ListenableWorker.Result.failure(), result)
            val row = repository.dao.download(track.id)!!
            assertEquals("failed", row.state)
            assertTrue(row.error.contains("короче"))
            assertEquals(0L, downloads.storage.bytes(track.id))
        }
    }

    @Test fun rateLimit429DeferralDoesNotExhaustSubsequent403AuthRetryBudget() = runBlocking {
        val track = Track("soundcloud:99", "Retry Budget", "Artist", durationMs = 2_000, source = "soundcloud", sourceId = "99")
        val phase = AtomicInteger(0)
        val network = soundCloudMockNetwork { request ->
            when (request.url.encodedPath) {
                "/tracks/99" -> jsonResponse(request, 200, """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}""")
                "/audio" -> jsonResponse(request, 200, """{"url":"https://cf-media.sndcdn.com/auth.m4a"}""")
                "/auth.m4a" -> when (phase.get()) {
                    0 -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(429).message("Limited").header("Retry-After", "2")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType())).build()
                    1 -> Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(403).message("Expired")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType())).build()
                    else -> binaryResponse(request, 200, "audio/mp4", toneM4a)
                }
                else -> null
            }
        }
        withFixtureDownloads(network) { context, repository, downloads ->
            downloads.enqueue(track)
            val initial = repository.dao.download(track.id)!!

            // Attempt 1: 429 Retry-After -> defers retry in Room and schedules delayed WorkManager request.
            val firstWorker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(initial.generation))
            assertEquals(ListenableWorker.Result.success(), firstWorker.doWork())
            val deferred = repository.dao.download(track.id)!!
            assertEquals("queued", deferred.state)
            assertEquals(1, deferred.retryAttempts)
            assertTrue(deferred.retryNotBefore > System.currentTimeMillis())
            val cooldown = DownloadOriginCooldown(context.getSharedPreferences(
                "nedotify-download-origin-cooldown", Context.MODE_PRIVATE))
            assertTrue(cooldown.until("soundcloud") > System.currentTimeMillis())
            assertEquals(0L, cooldown.until("youtube"))
            delay((deferred.retryNotBefore - System.currentTimeMillis()).coerceAtLeast(0L) + 50L)

            // Attempt 2: 403 MediaAccessFailure -> defers retry with a new generation because auth retries are tracked separately.
            phase.set(1)
            val secondWorker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(deferred.generation))
            assertEquals(ListenableWorker.Result.success(), secondWorker.doWork())
            assertEquals(1, downloads.retryLedger.authAttempts(track.id))
            val afterAuth = repository.dao.download(track.id)!!
            assertEquals("queued", afterAuth.state)
            assertNotEquals(deferred.generation, afterAuth.generation)
            assertTrue(afterAuth.retryNotBefore > System.currentTimeMillis())

            // Attempt 3: succeeds and clears retry ledger.
            phase.set(2)
            val thirdWorker = buildTrackWorker(context, downloads, repository, workDataOf("trackId" to track.id), UUID.fromString(afterAuth.generation), runAttemptCount = 1)
            assertEquals(ListenableWorker.Result.success(), thirdWorker.doWork())
            assertEquals("complete", repository.dao.download(track.id)!!.state)
            assertEquals(0, downloads.retryLedger.authAttempts(track.id))
        }
    }

    @Test fun wifiOnlyPreferenceConfiguresUnmeteredWorkConstraints() = runBlocking {
        val track = Track("soundcloud:120", "Wifi Track", "Artist", durationMs = 2_000, source = "soundcloud", sourceId = "120")
        withFixtureDownloads(MusicNetwork()) { context, repository, downloads ->
            repository.audioSettings.update { it.copy(wifiOnlyDownloads = true) }
            downloads.enqueue(track)
            val info = WorkManager.getInstance(context).getWorkInfosForUniqueWork(Downloads.slotName(0)).get().single()
            assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
            assertEquals(WorkInfo.State.ENQUEUED, info.state)
        }
    }

    private fun buildTrackWorker(
        context: Context,
        downloads: Downloads,
        repository: LibraryRepository,
        inputData: androidx.work.Data,
        workerId: UUID,
        runAttemptCount: Int = 0,
    ): TrackDownloadWorker {
        val host = object : DownloadWorkerHost {
            override val downloads = downloads
            override val repository = repository
        }
        return TestListenableWorkerBuilder.from(context, TrackDownloadWorker::class.java)
            .setId(workerId)
            .setInputData(inputData)
            .setRunAttemptCount(runAttemptCount)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                    TrackDownloadWorker(appContext, workerParameters).apply { testHost = host }
            })
            .build()
    }

    private fun soundCloudMockNetwork(override: (Request) -> Response?): MusicNetwork =
        MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            override(request)?.let { return@addInterceptor it }
            if (request.url.host == "music.youtube.com" && request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@addInterceptor jsonResponse(request, 200, "{}")
            }
            when (request.url.host to request.url.encodedPath) {
                "soundcloud.com" to "/" -> jsonResponse(
                    request, 200,
                    """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>""",
                    "text/html",
                )
                "a-v2.sndcdn.com" to "/assets/player.js" -> jsonResponse(
                    request, 200,
                    """client_id:"abcdefghijklmnopqrstuvwxyz123456"""",
                    "application/javascript",
                )
                "music.youtube.com" to "/youtubei/v1/search" -> jsonResponse(request, 200, "{}")
                "lmusic.kz" to "/search" -> jsonResponse(request, 200, "<html></html>", "text/html")
                else -> error("Unexpected network request: ${request.url}")
            }
        }.build())

    private fun jsonResponse(request: Request, code: Int, body: String, mime: String = "application/json"): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
            .body(body.toResponseBody(mime.toMediaType())).build()

    private fun binaryResponse(request: Request, code: Int, mime: String, bytes: ByteArray): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
            .body(bytes.toResponseBody(mime.toMediaType())).build()

    private suspend fun <T> withFixtureDownloads(
        network: MusicNetwork,
        block: suspend (Context, LibraryRepository, Downloads) -> T,
    ): T {
        val root = Files.createTempDirectory(targetContext.cacheDir.toPath(), "dl-worker-int-").toFile()
        val context = FixtureStorageContext(targetContext, root).apply {
            application = targetContext.applicationContext as Application
        }
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        val mediaDatabase = StandaloneDatabaseProvider(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = LibraryRepository(context, database.library(), Preferences(context), network)
        val downloads = Downloads(context, repository, scope, mediaDatabase)
        return try {
            scope.coroutineContext.job.children.first().join()
            block(context, repository, downloads)
        } finally {
            scope.cancel()
            runCatching { downloads.storage.cache.release() }
            mediaDatabase.close()
            database.close()
            root.deleteRecursively()
        }
    }
}
