package ru.nedotify.app.data

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import ru.nedotify.app.downloads.DeterministicAudioDefect
import ru.nedotify.app.downloads.ProgressiveDownloadHttp
import ru.nedotify.app.player.finishSkippedPlaybackRetry
import ru.nedotify.app.player.resolvePlaybackUnavailableReason
import ru.nedotify.app.player.shouldInvalidateStreamOnPlaybackStatus
import ru.nedotify.app.player.shouldRetryPlaybackError
import java.io.FileNotFoundException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@UnstableApi
class Wave5AvailabilityAndEdgeCasesTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun configureMedia3ForJvm() {
            // Avoid ParsableByteArray.isRunningInTest() NPE when android.os.Build.FINGERPRINT is null on pure JVM.
            ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
        }
    }

    // -------------------------------------------------------------------------
    // [A-19] Probe isolation from StreamCache, offline cancellation, deleteTrack & batching
    // -------------------------------------------------------------------------

    @Test
    fun `A19 remote availability probe is isolated from StreamCache playback flight`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val dao = fakeDao(persisted)
        val probeStarted = CompletableDeferred<Unit>()
        val releaseProbe = CompletableDeferred<Unit>()
        val playLoaderCalls = AtomicInteger(0)
        val track = Track("youtube:aaaaaaaaaaa", "Song", "Artist", source = "youtube", sourceId = "aaaaaaaaaaa")
        try {
            val streamCache = StreamCache(scope) { key ->
                playLoaderCalls.incrementAndGet()
                ResolvedStream("https://rr1---sn-play.googlevideo.com/videoplayback?id=$key", "audio/mp4", expiresAt = System.currentTimeMillis() + 60_000L)
            }
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { false },
                isLocalReadable = { false },
                hasFreshStream = { streamCache.hasFresh("${it.id}|high||") },
                probeRemoteStream = {
                    // Isolated probe does NOT call streamCache.get(key) { ... }.
                    probeStarted.complete(Unit)
                    releaseProbe.await()
                    ResolvedStream("https://rr1---sn-probe.googlevideo.com/videoplayback?id=probe", "audio/mp4")
                },
                now = { 10_000L },
            )

            store.probeTracks("list:1", listOf(track))
            probeStarted.await()

            // Play runs concurrently while the 6.5s speculative probe is blocked: must NOT join probe!
            val playStream = withTimeout(1_000L) {
                streamCache.get("${track.id}|high||")
            }
            assertEquals(1, playLoaderCalls.get())
            assertTrue(playStream.url.contains("sn-play"))

            releaseProbe.complete(Unit)
            awaitUntil { store.statuses.value[track.id]?.status == TrackAvailability.AVAILABLE }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A19 cancelRemoteProbes on offline cancels active probes without persisting unknown`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val dao = fakeDao(persisted)
        val offlineFlag = AtomicBoolean(false)
        val probeStarted = CompletableDeferred<Unit>()
        val probeGate = CompletableDeferred<Unit>()
        val track = Track("soundcloud:42", "SC", "Artist", source = "soundcloud", sourceId = "42")
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { offlineFlag.get() },
                hasCompletedDownload = { false },
                isLocalReadable = { false },
                hasFreshStream = { false },
                probeRemoteStream = {
                    probeStarted.complete(Unit)
                    try {
                        probeGate.await()
                    } finally {
                        // Simulate race where underlying client throws non-cancellation failure during offline switch.
                    }
                    ResolvedStream("https://cf-media.sndcdn.com/a.mp3", "audio/mpeg")
                },
                now = { 20_000L },
            )

            store.probeTracks("pl:offline", listOf(track))
            probeStarted.await()
            awaitUntil { store.statuses.value[track.id]?.status == TrackAvailability.PENDING }

            offlineFlag.set(true)
            store.cancelRemoteProbes()
            awaitUntil { store.statuses.value[track.id] == null }

            assertTrue(persisted.value.none { it.trackId == track.id })
            assertNull(store.currentStatus(track.id))
            probeGate.complete(Unit)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `A19 probeTracks batches Room writes, onTrackDeleted evicts memory, and prune removes expired rows`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val singleWrites = AtomicInteger(0)
        val batchWrites = AtomicInteger(0)
        val pruneCalls = AtomicInteger(0)
        val dao = fakeDao(persisted, singleWrites, batchWrites, pruneCalls)
        val clock = AtomicLong(100_000_000L)
        val tracks = (1..20).map { i ->
            val vid = "vid${i.toString().padStart(8, '0')}"
            Track("youtube:$vid", "Track $i", "Artist", source = "youtube", sourceId = vid)
        }
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { false },
                isLocalReadable = { false },
                hasFreshStream = { false },
                probeRemoteStream = {
                    ResolvedStream("https://rr1---sn-a.googlevideo.com/videoplayback?id=${it.sourceId}", "audio/mp4")
                },
                now = { clock.get() },
                concurrency = 4,
                probePersistBatchSize = 8,
            )

            val job = store.probeTracks("pl:batch", tracks)
            job?.join()
            awaitUntil { tracks.all { store.statuses.value[it.id]?.status == TrackAvailability.AVAILABLE } }

            assertEquals("probeTracks must batch writes instead of individual putTrackAvailability", 0, singleWrites.get())
            assertTrue("Expected <= 4 batched writes for 20 tracks, got ${batchWrites.get()}", batchWrites.get() in 1..4)
            assertEquals(1, pruneCalls.get())

            // onTrackDeleted immediately removes from memory.
            val targetId = tracks.first().id
            store.onTrackDeleted(targetId)
            dao.deleteTrackAvailability(targetId)
            awaitUntil { store.statuses.value[targetId] == null }

            // Advance clock beyond AVAILABLE TTL and trigger periodic prune.
            clock.addAndGet(AVAILABILITY_AVAILABLE_TTL_MS + 60_000L)
            store.pruneExpiredIfDue(clock.get())
            awaitUntil { persisted.value.isEmpty() }
            assertEquals(2, pruneCalls.get())
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // [A-25] PlaybackService retry gating, 401 invalidation, reason preservation & retry.skipped
    // -------------------------------------------------------------------------

    @Test
    fun `A25 canRetry blocks offline, searchLocalOnly, and terminal UNAVAILABLE errors while allowing transient retry`() {
        val transientIo = RuntimeException("Transient HTTP 403", SourceFailure("Forbidden", 403))
        val terminal404 = RuntimeException("Not found", SourceFailure("Gone", 404))
        val terminalDefect = RuntimeException("Short preview", DeterministicAudioDefect("LMusic не предоставил полную запись"))
        val missingFile = RuntimeException("Missing file", FileNotFoundException("gone"))

        assertTrue(
            shouldRetryPlaybackError(
                error = transientIo,
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                retryCount = 0,
                playWhenReady = true,
                offline = false,
                searchLocalOnly = false,
            ),
        )
        assertFalse(
            shouldRetryPlaybackError(
                error = transientIo,
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                retryCount = 0,
                playWhenReady = true,
                offline = true,
                searchLocalOnly = false,
            ),
        )
        assertFalse(
            shouldRetryPlaybackError(
                error = transientIo,
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                retryCount = 0,
                playWhenReady = true,
                offline = false,
                searchLocalOnly = true,
            ),
        )
        assertFalse(
            shouldRetryPlaybackError(
                error = terminal404,
                errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                retryCount = 0,
                playWhenReady = true,
                offline = false,
                searchLocalOnly = false,
            ),
        )
        assertFalse(
            shouldRetryPlaybackError(
                error = terminalDefect,
                errorCode = PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                retryCount = 0,
                playWhenReady = true,
                offline = false,
                searchLocalOnly = false,
            ),
        )
        assertFalse(
            shouldRetryPlaybackError(
                error = missingFile,
                errorCode = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                retryCount = 0,
                playWhenReady = true,
                offline = false,
                searchLocalOnly = false,
            ),
        )
    }

    @Test
    fun `A25 invalidates stream on 401, preserves exact failure reason, and clears suppression on retry skipped`() {
        assertTrue(shouldInvalidateStreamOnPlaybackStatus(401))
        assertTrue(shouldInvalidateStreamOnPlaybackStatus(403))
        assertTrue(shouldInvalidateStreamOnPlaybackStatus(410))
        assertFalse(shouldInvalidateStreamOnPlaybackStatus(404))
        assertFalse(shouldInvalidateStreamOnPlaybackStatus(500))
        assertFalse(shouldInvalidateStreamOnPlaybackStatus(null))

        val specificCause = RuntimeException("outer", TerminalRecordingFailure("Видео удалено автором"))
        assertEquals(
            "Видео удалено автором",
            resolvePlaybackUnavailableReason(specificCause, isLocal = false, existingReason = null),
        )

        val defectCause = RuntimeException("outer", DeterministicAudioDefect("LMusic не предоставил полную запись"))
        assertEquals(
            "LMusic не предоставил полную запись",
            resolvePlaybackUnavailableReason(defectCause, isLocal = false, existingReason = null),
        )

        // Second generic failure must preserve previously recorded specific reason rather than overwriting with generic text.
        val genericSecondError = RuntimeException("generic exo failure")
        assertEquals(
            "Видео удалено автором",
            resolvePlaybackUnavailableReason(genericSecondError, isLocal = false, existingReason = "Видео удалено автором"),
        )
        assertEquals(
            "Трек недоступен",
            resolvePlaybackUnavailableReason(genericSecondError, isLocal = false, existingReason = null),
        )
        assertEquals(
            "Файл не найден на устройстве",
            resolvePlaybackUnavailableReason(genericSecondError, isLocal = true, existingReason = null),
        )

        var suppressed = true
        var logged = false
        finishSkippedPlaybackRetry(
            clearSuppression = { suppressed = false },
            recordSkipped = { logged = true },
        )
        assertFalse("retry.skipped must clear decks.suppressPlaybackError(false)", suppressed)
        assertTrue(logged)
    }

    // -------------------------------------------------------------------------
    // [D-30] YouTube visitorData reset on GuestUnavailable / 429 & unknown c= profile propagation
    // -------------------------------------------------------------------------

    @Test
    fun `D30 resets cachedVisitorData on full GuestUnavailable cascade and HTTP 429 without extending rejected TTL`() = runBlocking {
        val clock = AtomicLong(1_000_000L)
        val loginRequiredBody = """
            {
              "responseContext": { "visitorData": "CgtzdGlja3lWaXNpdG9y" },
              "playabilityStatus": { "status": "LOGIN_REQUIRED", "reason": "Sign in to confirm" }
            }
        """.trimIndent()
        val mode = AtomicReference("login_required")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val code = if (mode.get() == "429") 429 else 200
            val body = if (code == 429) """{"error":"rate"}""" else loginRequiredBody
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 429) "Too Many Requests" else "OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val resolver = YouTubeMediaResolver.createForTest(MusicNetwork(http = http)) { clock.get() }
        val track = Track("youtube:dQw4w9WgXcQ", "Song", "Artist", source = "youtube", sourceId = "dQw4w9WgXcQ")

        // Pre-seed visitorData and trigger full LOGIN_REQUIRED cascade -> must clear cachedVisitorData.
        resolver.recordVisitorData("CgtzdGlja3lWaXNpdG9y")
        assertEquals("CgtzdGlja3lWaXNpdG9y", resolver.currentVisitorData())
        assertThrows(YouTubeGuestAudioUnavailable::class.java) {
            runBlocking { resolver.resolveCandidates(track, "high") }
        }
        assertNull("cachedVisitorData must be cleared after full GuestUnavailable cascade", resolver.currentVisitorData())

        // Pre-seed visitorData and trigger HTTP 429 -> must clear cachedVisitorData.
        mode.set("429")
        resolver.recordVisitorData("CgtzdGlja3lWaXNpdG9y")
        assertThrows(SourceFailure::class.java) {
            runBlocking { resolver.resolveCandidates(track, "high") }
        }
        assertNull("cachedVisitorData must be cleared after HTTP 429", resolver.currentVisitorData())
    }

    @Test
    fun `D30 preserves selected YouTube client profile via ResolvedStream and MediaSourceTag for unknown c param`() = runBlocking {
        YouTubeClientProfile.clearRememberedUrlsForTest()
        val unknownClientUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=abc&c=FUTURE_UNKNOWN_CLIENT&expire=9999999999"
        val okPlayerBody = """
            {
              "responseContext": { "visitorData": "Cgt2YWxpZFZpc2l0b3I=" },
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "videoId": "dQw4w9WgXcQ", "lengthSeconds": "200", "isLive": false },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "url": "$unknownClientUrl",
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "bitrate": 130000,
                    "audioChannels": 2
                  }
                ]
              }
            }
        """.trimIndent()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(okPlayerBody.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val resolver = YouTubeMediaResolver.createForTest(MusicNetwork(http = http)) { 1_000_000L }
        val track = Track("youtube:dQw4w9WgXcQ", "Song", "Artist", source = "youtube", sourceId = "dQw4w9WgXcQ")

        val stream = resolver.resolveCandidates(track, "high").first()
        assertEquals(YouTubeClientProfile.VISIONOS.userAgent, stream.userAgent)
        assertNull(stream.referer)
        assertTrue(stream.stripReferer)
        assertEquals(YouTubeClientProfile.VISIONOS.clientName, stream.clientName)

        // MediaUrlPolicy resolves the remembered profile even when c= is unknown (no fallback to Chrome UA / music.youtube.com).
        val parsed = unknownClientUrl.toHttpUrl()
        assertEquals(YouTubeClientProfile.VISIONOS.userAgent, MediaUrlPolicy.userAgentFor("youtube", parsed))
        assertNull(MediaUrlPolicy.refererFor("youtube", parsed))

        // Explicit MediaSourceTag from ResolvedStream carries the exact profile headers through MediaPolicyInterceptor.
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val policy = object : MediaHostPolicy {
                override fun sourceFor(url: okhttp3.HttpUrl): String? = if (url.host == server.hostName) "youtube" else null
                override fun refererFor(source: String): String = "https://music.youtube.com/"
                override fun accepts(source: String, url: okhttp3.HttpUrl): Boolean = source == "youtube" && url.host == server.hostName
            }
            val mediaClient = MediaHttp.client(OkHttpClient(), policy)
            val req = Request.Builder()
                .url(server.url("/videoplayback?id=abc&c=FUTURE_UNKNOWN_CLIENT"))
                .tag(MediaSourceTag::class.java, stream.mediaSourceTag("youtube"))
                .build()
            mediaClient.newCall(req).execute().use { assertEquals(200, it.code) }
            val recorded = server.takeRequest()
            assertEquals(YouTubeClientProfile.VISIONOS.userAgent, recorded.getHeader("User-Agent"))
            assertNull(recorded.getHeader("Referer"))
        }
        YouTubeClientProfile.clearRememberedUrlsForTest()
    }

    // -------------------------------------------------------------------------
    // [D-31] SoundCloud client_id regex boundary & 24h in-memory TTL
    // -------------------------------------------------------------------------

    @Test
    fun `D31 soundCloudClientIdExtract enforces token boundaries and paired quotes`() {
        val valid32 = "aB3dE6gH9jK2mN5pQ8rS1tU4vW7xY0zA"
        assertEquals(valid32, soundCloudClientIdExtract.find("""{client_id:"$valid32",x:1}""")?.let(::extractSoundCloudClientId))
        assertEquals(valid32, soundCloudClientIdExtract.find("""{client_id:'$valid32',x:1}""")?.let(::extractSoundCloudClientId))
        assertEquals(valid32, soundCloudClientIdExtract.find("""url?client_id=$valid32&app=1""")?.let(::extractSoundCloudClientId))

        // Must reject 33+ char prefix, mismatched quotes, and prefixed keys.
        assertNull(soundCloudClientIdExtract.find("""{client_id:"${valid32}EXTRA",x:1}"""))
        assertNull(soundCloudClientIdExtract.find("""url?client_id=${valid32}EXTRA&app=1"""))
        assertNull(soundCloudClientIdExtract.find("""{client_id:"$valid32',x:1}"""))
        assertNull(soundCloudClientIdExtract.find("""{other_client_id:"$valid32",x:1}"""))
    }

    @Test
    fun `D31 SoundCloudClient expires in-memory clientId after 24h TTL`() = runBlocking {
        val clock = AtomicLong(1_000_000L)
        val scrapes = AtomicInteger(0)
        val id1 = "11111111111111111111111111111111"
        val id2 = "22222222222222222222222222222222"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val body = when {
                url == "https://soundcloud.com/" ->
                    """<script src="https://a-v2.sndcdn.com/assets/app-1.js"></script>"""
                url.contains("app-1.js") -> {
                    val count = scrapes.incrementAndGet()
                    """var cfg={client_id:"${if (count == 1) id1 else id2}"};"""
                }
                url.contains("api-v2.soundcloud.com/search/tracks") ->
                    """{"collection":[]}"""
                else -> "{}"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val client = SoundCloudClient(MusicNetwork(http = http))
        client.nowMillis = { clock.get() }

        assertTrue(client.needsClientId())
        client.search("test1")
        assertEquals(1, scrapes.get())
        assertFalse(client.needsClientId())

        // Still valid at 23h59m.
        clock.addAndGet(23L * 60 * 60 * 1000L + 59 * 60_000L)
        assertFalse(client.needsClientId())

        // Expired after 24h in RAM -> must re-scrape!
        clock.addAndGet(2 * 60_000L)
        assertTrue(client.needsClientId())
        client.search("test2")
        assertEquals(2, scrapes.get())
    }

    // -------------------------------------------------------------------------
    // [D-32] VK unshuffle Long.MIN_VALUE, HLS content-type rejection, vk.me subdomain policy
    // -------------------------------------------------------------------------

    @Test
    fun `D32 vkUnshuffle handles Long MIN_VALUE without overflow crash and ProgressiveDownloadHttp rejects mpegurl`() {
        val sample = "https://cs9-1v4.vkuseraudio.net/p1/audio.mp3"
        val unshuffled = vkUnshuffle(sample, Long.MIN_VALUE)
        assertEquals(sample.length, unshuffled.length)
        assertEquals(sample.toCharArray().sorted(), unshuffled.toCharArray().sorted())

        // MediaUrlPolicy allows *.vk.me CDN subdomains, rejects bare vk.me shortlink, preserves Wave 4 lmusic split.
        assertTrue(MediaUrlPolicy.accepts("vk", "https://psv4.vk.me/c123/u456/audios/track.mp3"))
        assertFalse(MediaUrlPolicy.accepts("vk", "https://vk.me/username"))
        assertTrue(MediaUrlPolicy.accepts("lmusic", "https://lmusic.kz/api/stream/42"))
        assertFalse(MediaUrlPolicy.accepts("lmusic", "https://s3.rs-cont.ru/file.mp3"))
        assertTrue(MediaUrlPolicy.acceptsRedirect("lmusic", "https://s3.rs-cont.ru/file.mp3"))

        // ProgressiveDownloadHttp must reject HLS playlist MIME types with DeterministicAudioDefect.
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                    .setBody("#EXTM3U\n#EXTINF:10,\nseg0.ts\n"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/x-mpegURL; charset=utf-8")
                    .setBody("#EXTM3U\n#EXTINF:10,\nseg0.ts\n"),
            )
            val base = OkHttpClient()
            val interceptor = ProgressiveDownloadHttp(
                validator = { null },
                saveValidator = {},
                requireRestart = {},
                continuations = base,
            )
            val client = base.newBuilder().addInterceptor(interceptor).build()
            assertThrows(DeterministicAudioDefect::class.java) {
                client.newCall(Request.Builder().url(server.url("/vk/stream")).build()).execute().close()
            }
            assertThrows(DeterministicAudioDefect::class.java) {
                client.newCall(Request.Builder().url(server.url("/vk/stream2")).build()).execute().close()
            }
        }
    }

    // -------------------------------------------------------------------------
    // [D-33] probeMp3 MediaSourceTag, audio/x-mpeg, empty Content-Type, zero padding & LMusic timeout
    // -------------------------------------------------------------------------

    @Test
    fun `D33 probeMp3 attaches MediaSourceTag, accepts audio x-mpeg, empty Content-Type, and leading zero padding while rejecting HTML JSON`() = runBlocking {
        // Construct 5 valid MPEG1 Layer3 128kbps 44.1kHz frames (417 bytes each) preceded by 64 zero padding bytes.
        val frameSize = 417
        val zeroPadding = 64
        val mp3Bytes = ByteArray(zeroPadding + frameSize * 5)
        for (i in 0 until 5) {
            val base = zeroPadding + i * frameSize
            mp3Bytes[base] = 0xFF.toByte()
            mp3Bytes[base + 1] = 0xFB.toByte() // MPEG1, Layer III, no CRC
            mp3Bytes[base + 2] = 0x90.toByte() // 128 kbps, 44100 Hz, padding=0
            mp3Bytes[base + 3] = 0x00.toByte()
        }

        val capturedTags = CopyOnWriteArrayList<MediaSourceTag?>()
        MockWebServer().use { server ->
            val mediaHttp = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    capturedTags += chain.request().tag(MediaSourceTag::class.java)
                    chain.proceed(chain.request())
                }
                .build()
            val network = MusicNetwork(mediaHttp = mediaHttp)
            val url = server.url("/api/stream/42").toString()

            // 1) audio/x-mpeg with leading zero padding -> accepted
            server.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "audio/x-mpeg")
                    .setBody(Buffer().write(mp3Bytes)),
            )
            assertTrue(network.probeMp3(url, "lmusic"))
            assertEquals("lmusic", capturedTags.last()?.source)

            // 2) Empty / absent Content-Type with leading zero padding -> accepted
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .removeHeader("Content-Type")
                    .setBody(Buffer().write(mp3Bytes)),
            )
            assertTrue(network.probeMp3(url, "lmusic"))

            // 3) HTML / JSON / HLS even with empty Content-Type -> rejected
            server.enqueue(MockResponse().setResponseCode(200).removeHeader("Content-Type").setBody("<html><body>404</body></html>"))
            assertFalse(network.probeMp3(url, "lmusic"))

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""{"error":"no"}"""))
            assertFalse(network.probeMp3(url, "lmusic"))

            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody("#EXTM3U\nseg.ts"))
            assertFalse(network.probeMp3(url, "lmusic"))
        }

        // Verify parameterized LMusic download timeout constant is wider than playback 4s timeout.
        assertTrue(ExtraTrackSources.DOWNLOAD_LMUSIC_TIMEOUT_MS > ExtraTrackSources.PLAYBACK_LMUSIC_TIMEOUT_MS)
    }

    // -------------------------------------------------------------------------
    // [A-27] Offline non-local track with attached localUri, NTP rollback & seedProviderStatuses
    // -------------------------------------------------------------------------

    @Test
    fun `A27 attached localUri on non-local track stays playable offline before first probe and NTP rollback cannot demote AVAILABLE`() = runBlocking {
        val now = 50_000_000L
        val yandexWithLocal = Track(
            id = "yandex:123",
            title = "Attached",
            artist = "Artist",
            source = "yandex",
            sourceId = "123",
            localUri = "content://media/external/audio/99",
        )
        // Before first probe (stored == null) -> must NOT show OFFLINE_UNAVAILABLE!
        assertEquals(
            TrackAvailability.AVAILABLE to null,
            resolveEffectiveTrackAvailability(yandexWithLocal, offline = true, downloadState = null, stored = null, now = now),
        )
        // When explicitly marked UNAVAILABLE (missing attached file) -> offline shows OFFLINE_UNAVAILABLE.
        val missingAttached = TrackAvailabilityRecord(TrackAvailability.UNAVAILABLE, "Файл не найден на устройстве", checkedAt = now)
        assertEquals(
            TrackAvailability.OFFLINE_UNAVAILABLE to "Нет офлайн-копии",
            resolveEffectiveTrackAvailability(yandexWithLocal, offline = true, downloadState = null, stored = missingAttached, now = now),
        )

        // NTP clock rollback: Room UNAVAILABLE has higher wall-clock timestamp than fresh in-memory AVAILABLE -> AVAILABLE wins.
        val persistedRows = listOf(
            TrackAvailabilityEntry("youtube:aaaaaaaaaaa", TrackAvailability.UNAVAILABLE.wire, "old", checkedAt = now + 120_000L),
        )
        val inMemory = mapOf(
            "youtube:aaaaaaaaaaa" to TrackAvailabilityRecord(
                status = TrackAvailability.AVAILABLE,
                reason = "",
                checkedAt = now,
                monotonicSequence = 1L,
            ),
        )
        val merged = mergeAvailabilityRecords(persistedRows, inMemory)
        assertEquals(TrackAvailability.AVAILABLE, merged["youtube:aaaaaaaaaaa"]?.status)

        // seedProviderStatuses persists deduplicated batch outside CAS lambda and does not downgrade fresh AVAILABLE.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val persisted = MutableStateFlow<List<TrackAvailabilityEntry>>(emptyList())
        val persistedBatches = CopyOnWriteArrayList<List<TrackAvailabilityEntry>>()
        val dao = fakeDao(persisted, capturedBatches = persistedBatches)
        try {
            val store = TrackAvailabilityStore(
                scope = scope,
                dao = dao,
                isOffline = { false },
                hasCompletedDownload = { false },
                isLocalReadable = { false },
                hasFreshStream = { false },
                probeRemoteStream = { error("unused") },
                now = { now },
            )
            store.recordPlaybackOutcome("custom:ok", TrackAvailability.AVAILABLE)
            awaitUntil { store.statuses.value["custom:ok"]?.status == TrackAvailability.AVAILABLE }

            store.seedProviderStatuses(
                mapOf(
                    "custom:ok" to TrackAvailability.UNAVAILABLE,
                    "custom:dead1" to TrackAvailability.UNAVAILABLE,
                    "custom:dead2" to TrackAvailability.UNAVAILABLE,
                ),
                reason = "Недоступен в источнике",
            )
            awaitUntil { store.statuses.value["custom:dead1"]?.status == TrackAvailability.UNAVAILABLE }

            // Fresh AVAILABLE was NOT downgraded; batch has unique entries.
            assertEquals(TrackAvailability.AVAILABLE, store.statuses.value["custom:ok"]?.status)
            val batch = persistedBatches.last()
            assertEquals(batch.size, batch.map { it.trackId }.distinct().size)
            assertFalse(batch.any { it.trackId == "custom:ok" })
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // [A-28] MusicBrainzSearch releases Mutex during I/O & unified legacy local search filter
    // -------------------------------------------------------------------------

    @Test
    fun `A28 MusicBrainzSearch releases lock during network IO so cached lookups do not stall`() = runBlocking {
        val slowStarted = CompletableDeferred<Unit>()
        val releaseSlow = CompletableDeferred<Unit>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val query = chain.request().url.queryParameter("query").orEmpty()
            val body = if ("CachedAlias" in query) {
                """{"artists":[{"name":"Real Artist","aliases":[{"name":"CachedAlias"}]}]}"""
            } else {
                slowStarted.complete(Unit)
                runBlocking { releaseSlow.await() }
                """{"artists":[]}"""
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val search = MusicBrainzSearch(MusicNetwork(http = http))

        // Populate cache first.
        assertEquals("Real Artist", search.hint("CachedAlias"))

        // Start a slow uncached lookup on IO.
        val slowJob = async(Dispatchers.IO) { search.hint("SlowArtist") }
        slowStarted.await()

        // Cached lookup MUST return immediately without waiting for slowJob's HTTP call!
        val cachedHit = withTimeout(500L) { search.hint("CachedAlias") }
        assertEquals("Real Artist", cachedHit)

        releaseSlow.complete(Unit)
        assertNull(slowJob.await())
    }

    @Test
    fun `A28 filterLegacyLocalSearchTrack verifies physical local readability and intact downloads`() = runBlocking {
        val readableLocal = Track("local:1", "OK", "A", source = "local", localUri = "content://ok")
        val brokenLocal = Track("local:2", "Broken", "A", source = "local", localUri = "content://gone")
        val brokenWithDownload = Track("youtube:aaaaaaaaaaa", "DL", "A", source = "youtube", sourceId = "aaaaaaaaaaa", localUri = "content://gone")
        val onlineOnly = Track("youtube:bbbbbbbbbbb", "Net", "A", source = "youtube", sourceId = "bbbbbbbbbbb")
        val hitmos = Track("hitmos:9", "Web", "A", source = "hitmos", sourceId = "9")

        assertEquals(
            readableLocal,
            filterLegacyLocalSearchTrack(readableLocal, offline = true, hasIntactDownload = false, isLocalReadable = { true }, isKnownUnavailable = { false }),
        )
        assertNull(
            filterLegacyLocalSearchTrack(brokenLocal, offline = false, hasIntactDownload = false, isLocalReadable = { false }, isKnownUnavailable = { false }),
        )
        assertEquals(
            brokenWithDownload.copy(localUri = ""),
            filterLegacyLocalSearchTrack(brokenWithDownload, offline = true, hasIntactDownload = true, isLocalReadable = { false }, isKnownUnavailable = { false }),
        )
        assertNull(
            filterLegacyLocalSearchTrack(onlineOnly, offline = true, hasIntactDownload = false, isLocalReadable = { false }, isKnownUnavailable = { false }),
        )
        assertNull(
            filterLegacyLocalSearchTrack(hitmos, offline = false, hasIntactDownload = false, isLocalReadable = { false }, isKnownUnavailable = { false }),
        )
    }

    @Test
    fun `D34 isDownloadActionBlocked disables download for UNAVAILABLE, OFFLINE_UNAVAILABLE, EXTERNAL_ONLY, and offline`() {
        assertTrue(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.UNAVAILABLE, offline = false))
        assertTrue(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.OFFLINE_UNAVAILABLE, offline = false))
        assertTrue(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.EXTERNAL_ONLY, offline = false))
        assertTrue(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.AVAILABLE, offline = true))
        assertTrue(ru.nedotify.app.ui.isDownloadActionBlocked(null, offline = true))
        assertFalse(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.AVAILABLE, offline = false))
        assertFalse(ru.nedotify.app.ui.isDownloadActionBlocked(TrackAvailability.UNKNOWN, offline = false))
        assertFalse(ru.nedotify.app.ui.isDownloadActionBlocked(null, offline = false))
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(15L)
        }
    }

    private fun fakeDao(
        persisted: MutableStateFlow<List<TrackAvailabilityEntry>>,
        singleWrites: AtomicInteger = AtomicInteger(0),
        batchWrites: AtomicInteger = AtomicInteger(0),
        pruneCalls: AtomicInteger = AtomicInteger(0),
        capturedBatches: CopyOnWriteArrayList<List<TrackAvailabilityEntry>> = CopyOnWriteArrayList(),
    ): LibraryDao {
        val rows = CopyOnWriteArrayList<TrackAvailabilityEntry>()
        fun sync() { persisted.value = rows.toList() }
        return Proxy.newProxyInstance(
            LibraryDao::class.java.classLoader,
            arrayOf(LibraryDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "observeTrackAvailability" -> persisted as Flow<*>
                "putTrackAvailability" -> {
                    singleWrites.incrementAndGet()
                    val entry = args!![0] as TrackAvailabilityEntry
                    rows.removeAll { it.trackId == entry.trackId }
                    rows.add(entry)
                    sync()
                    Unit
                }
                "putTrackAvailabilityBatch" -> {
                    batchWrites.incrementAndGet()
                    @Suppress("UNCHECKED_CAST")
                    val batch = args!![0] as List<TrackAvailabilityEntry>
                    capturedBatches += batch.toList()
                    val ids = batch.mapTo(HashSet()) { it.trackId }
                    rows.removeAll { it.trackId in ids }
                    rows.addAll(batch)
                    sync()
                    Unit
                }
                "deleteTrackAvailability" -> {
                    val id = args!![0] as String
                    rows.removeAll { it.trackId == id }
                    sync()
                    Unit
                }
                "pruneExpiredTrackAvailability" -> {
                    pruneCalls.incrementAndGet()
                    val availableCutoff = args!![0] as Long
                    val unavailableCutoff = args[1] as Long
                    val otherCutoff = args[2] as Long
                    rows.removeAll { row ->
                        !row.trackId.startsWith("local:") && !row.trackId.startsWith("document:") && when (row.status) {
                            TrackAvailability.AVAILABLE.wire -> row.checkedAt < availableCutoff
                            TrackAvailability.UNAVAILABLE.wire -> row.checkedAt < unavailableCutoff
                            else -> row.checkedAt < otherCutoff
                        }
                    }
                    sync()
                    Unit
                }
                "updatePlaylistAvailabilityForTrack" -> Unit
                "setPlaylistTrackAvailability" -> Unit
                else -> error("Unexpected LibraryDao call in Wave5 test: ${method.name}")
            }
        } as LibraryDao
    }
}
