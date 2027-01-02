package ru.nedotify.app.data

import androidx.media3.common.C
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import ru.nedotify.app.downloads.DeterministicAudioDefect
import ru.nedotify.app.downloads.DownloadOriginCooldown
import ru.nedotify.app.downloads.downloadPrefix
import ru.nedotify.app.downloads.isCompletePackageIntactInCache
import ru.nedotify.app.downloads.mediaOriginRequestsDelay
import ru.nedotify.app.downloads.resolveExistingCacheKey
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@UnstableApi
class Wave4DownloadsAndAvailabilityTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun configureMedia3ForJvm() {
            // Avoid ParsableByteArray.isRunningInTest() NPE when android.os.Build.FINGERPRINT is null on pure JVM.
            ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
        }
    }

    // -------------------------------------------------------------------------
    // [A-04] confirmWaveAudio & warmSearchTrack cache revalidation
    // -------------------------------------------------------------------------

    @Test
    fun `A04 confirmWaveAudio rejects Gateway Timeout, text with 0x47, and SAMPLE-AES while accepting valid MPEG-TS and audio signatures`() = runBlocking {
        val validMpegTs = ByteArray(376).apply {
            this[0] = 0x47.toByte()
            this[1] = 0x40.toByte()
            this[188] = 0x47.toByte()
            this[189] = 0x00.toByte()
        }
        val validId3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 0, 0)
        val validFtyp = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val validOgg = "OggS\u0000\u0002\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        val validWebm = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0, 0, 0, 0)
        val validAdts = byteArrayOf(0xff.toByte(), 0xf1.toByte(), 0x50, 0x80.toByte(), 0, 0, 0, 0)

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val builder = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            when (path) {
                "/gateway-no-ct" -> builder.body("Gateway Timeout".toResponseBody())
                "/gateway-audio-ct" -> builder.header("Content-Type", "audio/mpeg")
                    .body("Gateway Timeout".toResponseBody("audio/mpeg".toMediaType()))
                "/html-with-g" -> builder.header("Content-Type", "text/html; charset=utf-8")
                    .body("Geo-blocked <html>denied</html>".toResponseBody("text/html".toMediaType()))
                "/json-with-g" -> builder.header("Content-Type", "application/json")
                    .body("Gone {\"error\":true}".toResponseBody("application/json".toMediaType()))
                "/valid.ts" -> builder.header("Content-Type", "application/octet-stream")
                    .body(validMpegTs.toResponseBody("application/octet-stream".toMediaType()))
                "/valid.mp3" -> builder.body(validId3.toResponseBody())
                "/valid.m4a" -> builder.body(validFtyp.toResponseBody())
                "/valid.ogg" -> builder.body(validOgg.toResponseBody())
                "/valid.webm" -> builder.body(validWebm.toResponseBody())
                "/valid.aac" -> builder.body(validAdts.toResponseBody())
                "/sample-aes.m3u8" -> builder.header("Content-Type", "application/vnd.apple.mpegurl")
                    .body(
                        """
                        #EXTM3U
                        #EXT-X-MAP:URI="valid.m4a"
                        #EXT-X-KEY:METHOD=SAMPLE-AES,URI="https://cf-media.sndcdn.com/key"
                        #EXTINF:5.0,
                        seg.m4s
                        #EXT-X-ENDLIST
                        """.trimIndent().toResponseBody("application/vnd.apple.mpegurl".toMediaType()),
                    )
                else -> builder.code(404).body("".toResponseBody())
            }.build()
        }.build()
        val network = MusicNetwork(mediaHttp = http)
        fun s(path: String) = ResolvedStream("https://cf-media.sndcdn.com$path")

        assertFalse("Gateway Timeout 200 OK without Content-Type must be rejected", network.confirmWaveAudio(s("/gateway-no-ct"), "soundcloud"))
        assertFalse("Gateway Timeout 200 OK advertised as audio/mpeg must be rejected", network.confirmWaveAudio(s("/gateway-audio-ct"), "soundcloud"))
        assertFalse("HTML starting with G (0x47) must be rejected", network.confirmWaveAudio(s("/html-with-g"), "soundcloud"))
        assertFalse("JSON starting with G (0x47) must be rejected", network.confirmWaveAudio(s("/json-with-g"), "soundcloud"))
        assertFalse("HLS with SAMPLE-AES even with unencrypted EXT-X-MAP must be rejected", network.confirmWaveAudio(s("/sample-aes.m3u8"), "soundcloud"))

        assertTrue("Valid MPEG-TS with 2 sync bytes at 0 and 188 must be accepted", network.confirmWaveAudio(s("/valid.ts"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(s("/valid.mp3"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(s("/valid.m4a"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(s("/valid.ogg"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(s("/valid.webm"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(s("/valid.aac"), "soundcloud"))
    }

    @Test
    fun `A04 confirmCachedSearchStream invalidates on 401 403 404 410 and false but preserves cache on 1s timeout`() = runBlocking {
        val stream = ResolvedStream("https://cf-media.sndcdn.com/track.mp3")

        for (code in listOf(401, 403, 404, 410)) {
            var invalidated = 0
            val ok = confirmCachedSearchStream(
                resolved = stream,
                confirm = { throw MediaAccessFailure(code) },
                invalidate = { invalidated++ },
            )
            assertFalse(ok)
            assertEquals("HTTP $code must invalidate StreamCache", 1, invalidated)
        }

        run {
            var invalidated = 0
            val ok = confirmCachedSearchStream(
                resolved = stream,
                confirm = { false },
                invalidate = { invalidated++ },
            )
            assertFalse(ok)
            assertEquals("confirm == false must invalidate StreamCache", 1, invalidated)
        }

        run {
            var invalidated = 0
            val ok = confirmCachedSearchStream(
                resolved = stream,
                confirm = { null }, // 1-second timeout on slow CDN
                invalidate = { invalidated++ },
            )
            assertFalse(ok)
            assertEquals("1s timeout on slow CDN must NOT invalidate StreamCache", 0, invalidated)
        }

        run {
            var invalidated = 0
            val ok = confirmCachedSearchStream(
                resolved = stream,
                confirm = { throw SourceFailure("Temporary", 503) },
                invalidate = { invalidated++ },
            )
            assertFalse(ok)
            assertEquals("Transient 503 must NOT invalidate StreamCache", 0, invalidated)
        }

        run {
            var invalidated = 0
            val ok = confirmCachedSearchStream(
                resolved = stream,
                confirm = { true },
                invalidate = { invalidated++ },
            )
            assertTrue(ok)
            assertEquals(0, invalidated)
        }
    }

    // -------------------------------------------------------------------------
    // [D-16] & [D-26] Mp3StreamDuration, probeMp3DurationDetailed, MediaUrlPolicy, LMusic
    // -------------------------------------------------------------------------

    private fun buildMp3Frame(bitrateIndex: Int, sampleRateIndex: Int = 0, payloadSetter: ((ByteArray) -> Unit)? = null): ByteArray {
        // MPEG-1 Layer III, no CRC (protection=1), Stereo (channelMode=0 -> 32-byte side info)
        val bitrates = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        val sampleRates = intArrayOf(44100, 48000, 32000, 0)
        val frameSize = (144 * bitrates[bitrateIndex] * 1000) / sampleRates[sampleRateIndex]
        val frame = ByteArray(frameSize)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte() // MPEG-1, Layer III, no CRC
        frame[2] = ((bitrateIndex shl 4) or (sampleRateIndex shl 2)).toByte()
        frame[3] = 0x00.toByte() // Stereo
        payloadSetter?.invoke(frame)
        return frame
    }

    @Test
    fun `D16 mp3StreamDurationProbe distinguishes VBR without Xing from MP3 with Xing header`() {
        // 1) VBR MP3 without Xing/Info/VBRI: varying bitrates across frames
        val vbrNoXing = ByteArrayOutputStream().apply {
            val indices = listOf(9, 11, 13, 10, 12, 9, 14, 11, 10, 13, 9, 12)
            repeat(3) {
                for (bi in indices) write(buildMp3Frame(bi))
            }
        }.toByteArray()
        val vbrProbe = mp3StreamDurationProbe(ByteArrayInputStream(vbrNoXing), contentLength = 3_500_000L)
        assertNotNull("CBR estimate duration should still be computed when contentLength > 0", vbrProbe.durationMs)
        assertFalse("VBR MP3 without Xing/VBRI must report hasSeekHeader == false", vbrProbe.hasSeekHeader)

        // 2) MP3 WITH Xing header declaring 5000 frames (~130.6s at 1152 samples / 44100 Hz)
        val withXing = ByteArrayOutputStream().apply {
            write(buildMp3Frame(bitrateIndex = 9) { frame ->
                val xingOffset = 4 + 32 // MPEG-1 stereo side info = 32 bytes
                frame[xingOffset] = 'X'.code.toByte()
                frame[xingOffset + 1] = 'i'.code.toByte()
                frame[xingOffset + 2] = 'n'.code.toByte()
                frame[xingOffset + 3] = 'g'.code.toByte()
                // Flags = 0x00000001 (FRAMES_FLAG)
                frame[xingOffset + 7] = 0x01.toByte()
                val frames = 5000
                frame[xingOffset + 8] = ((frames ushr 24) and 0xFF).toByte()
                frame[xingOffset + 9] = ((frames ushr 16) and 0xFF).toByte()
                frame[xingOffset + 10] = ((frames ushr 8) and 0xFF).toByte()
                frame[xingOffset + 11] = (frames and 0xFF).toByte()
            })
            repeat(10) { write(buildMp3Frame(bitrateIndex = 11)) }
        }.toByteArray()
        val xingProbe = mp3StreamDurationProbe(ByteArrayInputStream(withXing), contentLength = 3_500_000L)
        assertTrue("MP3 with Xing header must report hasSeekHeader == true", xingProbe.hasSeekHeader)
        assertNotNull(xingProbe.durationMs)
        assertTrue("Xing duration should reflect 5000 frames (~130s), got ${xingProbe.durationMs}", xingProbe.durationMs!! in 125_000L..135_000L)
    }

    @Test
    fun `D26 probeMp3DurationDetailed rejects HTTP 200 and text_html in one call and parses valid 206`() = runBlocking {
        val hits = AtomicInteger()
        var mode = "200"
        val xingStream = ByteArrayOutputStream().apply {
            write(buildMp3Frame(bitrateIndex = 9) { frame ->
                val off = 36
                frame[off] = 'X'.code.toByte()
                frame[off + 1] = 'i'.code.toByte()
                frame[off + 2] = 'n'.code.toByte()
                frame[off + 3] = 'g'.code.toByte()
                frame[off + 7] = 0x01.toByte()
                val frames = 4000
                frame[off + 8] = ((frames ushr 24) and 0xFF).toByte()
                frame[off + 9] = ((frames ushr 16) and 0xFF).toByte()
                frame[off + 10] = ((frames ushr 8) and 0xFF).toByte()
                frame[off + 11] = (frames and 0xFF).toByte()
            })
            repeat(5) { write(buildMp3Frame(9)) }
        }.toByteArray()

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            hits.incrementAndGet()
            val req = chain.request()
            when (mode) {
                "200" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "audio/mpeg")
                    .body(xingStream.toResponseBody("audio/mpeg".toMediaType())).build()
                "html" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                    .header("Content-Type", "text/html; charset=utf-8")
                    .header("Content-Range", "bytes 0-15/1000")
                    .body("<html>error</html>".toResponseBody("text/html".toMediaType())).build()
                else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial")
                    .header("Content-Type", "audio/mpeg")
                    .header("Content-Range", "bytes 0-${xingStream.size - 1}/2000000")
                    .body(xingStream.toResponseBody("audio/mpeg".toMediaType())).build()
            }
        }.build()
        val network = MusicNetwork(mediaHttp = http)
        val url = "https://lmusic.kz/api/stream/42"

        mode = "200"
        val r200 = network.probeMp3DurationDetailed(url, "lmusic")
        assertNull(r200.durationMs)
        assertFalse(r200.hasSeekHeader)
        assertEquals(1, hits.get())

        mode = "html"
        val rHtml = network.probeMp3DurationDetailed(url, "lmusic")
        assertNull(rHtml.durationMs)
        assertFalse(rHtml.hasSeekHeader)
        assertEquals(2, hits.get())

        mode = "206"
        val r206 = network.probeMp3DurationDetailed(url, "lmusic")
        assertNotNull(r206.durationMs)
        assertTrue(r206.hasSeekHeader)
        assertEquals(3, hits.get())
    }

    @Test
    fun `D16 D26 MediaUrlPolicy separates lmusic entry validation from redirect allowlist and sends referer`() {
        assertTrue(MediaUrlPolicy.accepts("lmusic", "https://lmusic.kz/api/stream/42"))
        assertFalse(MediaUrlPolicy.accepts("lmusic", "https://lmusic.kz/api/stream/42?sig=1"))
        assertFalse(MediaUrlPolicy.accepts("lmusic", "https://s3.rs-cont.ru/track.mp3"))

        assertTrue(MediaUrlPolicy.acceptsRedirect("lmusic", "https://lmusic.kz/dl/42.mp3?token=abc"))
        assertTrue(MediaUrlPolicy.acceptsRedirect("lmusic", "https://s3.rs-cont.ru/audio/42.mp3?sig=1"))
        assertFalse(MediaUrlPolicy.acceptsRedirect("lmusic", "https://evil.test/42.mp3"))
        assertEquals("https://lmusic.kz/", MediaUrlPolicy.refererFor("lmusic"))

        // Verify MediaHttp redirect chain follows lmusic.kz -> s3.rs-cont.ru with Referer and blocks evil host
        val seen = mutableListOf<Pair<String, String?>>()
        val mediaHttp = MediaHttp.client(OkHttpClient()).newBuilder().addInterceptor { chain ->
            val req = chain.request()
            seen += req.url.toString() to req.header("Referer")
            when (req.url.host) {
                "lmusic.kz" -> {
                    val loc = if (req.url.encodedPath == "/api/stream/42") {
                        "https://s3.rs-cont.ru/audio/42.mp3?sig=ok"
                    } else {
                        "https://evil.test/steal.mp3"
                    }
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", loc).body("".toResponseBody()).build()
                }
                "s3.rs-cont.ru" -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .header("Content-Type", "audio/mpeg").body("ID3ok".toResponseBody()).build()
                else -> error("Refused host must never be contacted: ${req.url}")
            }
        }.build()
        mediaHttp.newCall(Request.Builder().url("https://lmusic.kz/api/stream/42").build()).execute().use { res ->
            assertEquals(200, res.code)
            assertEquals("https://s3.rs-cont.ru/audio/42.mp3?sig=ok", res.request.url.toString())
        }
        assertTrue(seen.any { (u, ref) -> u == "https://s3.rs-cont.ru/audio/42.mp3?sig=ok" && ref == "https://lmusic.kz/" })

        assertThrows(SourceFailure::class.java) {
            mediaHttp.newCall(Request.Builder().url("https://lmusic.kz/api/stream/99").build()).execute()
        }
    }

    @Test
    fun `D16 D26 direct lmusic download uses offerRefreshing and passes expectedDurationMs for fallback candidates`() = runBlocking {
        val lmusicTrack = Track("lmusic:42", "Night", "Artist", durationMs = 200_000L, source = "lmusic", sourceId = "42")
        val resolveCalls = AtomicInteger()
        var transferAttempt = 0
        var progressed = false
        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "yandex:guest:0" },
            soundCloudNeedsClientId = { false },
            searchTracks = { _, _ -> emptyList() },
            resolveDirect = { _, source, _ ->
                assertEquals("lmusic", source)
                resolveCalls.incrementAndGet()
                ResolvedStream("https://lmusic.kz/api/stream/42", "audio/mpeg", expiresAt = System.currentTimeMillis() + 600_000L)
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { error("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
        )
        val result = coordinator.resolveDownload(
            track = lmusicTrack,
            canTryNext = { false },
            rememberFallback = false,
            hasTransferProgress = { progressed },
            beforeTransfer = { progressed = false },
        ) {
            transferAttempt++
            if (transferAttempt == 1) {
                progressed = true
                throw MediaAccessFailure(403)
            }
        }
        assertEquals("https://lmusic.kz/api/stream/42", result.url)
        assertEquals("Direct lmusic 403 after progress must refresh in-flight", 2, resolveCalls.get())

        // Verify expectedDurationMs overrides candidate card durationMs when resolving lmusic fallback
        val seenDurations = mutableListOf<Long>()
        val target = Track("vk:1_2", "Song", "Artist", durationMs = 240_000L, source = "vk", sourceId = "1_2")
        val card = Track("lmusic:77", "Song", "Artist", durationMs = 235_000L, source = "lmusic", sourceId = "77")
        val fallbackCoordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "yandex:guest:0" },
            soundCloudNeedsClientId = { false },
            searchTracks = { source, _ -> if (source == "lmusic") listOf(card) else emptyList() },
            resolveDirect = { t, source, _ ->
                if (source == "lmusic") {
                    seenDurations += t.durationMs
                    ResolvedStream("https://lmusic.kz/api/stream/77", "audio/mpeg", expiresAt = System.currentTimeMillis() + 600_000L)
                } else {
                    throw SourceFailure("fail", 404)
                }
            },
            resolveSoundCloudRenditions = { _, _ -> throw SourceFailure("fail", 404) },
            resolveSoundCloudRendition = { error("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
        )
        fallbackCoordinator.resolveDownload(target, canTryNext = { true }, rememberFallback = false) {}
        assertEquals(listOf(240_000L), seenDurations)
    }

    // -------------------------------------------------------------------------
    // [D-15] & [A-15] VK single-flight, sibling stream cache, reloadKeys first,
    // challenge cooldown, probeHlsManifest Master HLS, content_restricted, MediaIdentity
    // -------------------------------------------------------------------------

    @Test
    fun `D15 A15 VkPlaylistClient coalesces playlist fetches, caches sibling streams, tries reloadKeys first, checks content_restricted and triggers challenge cooldown`() = runBlocking {
        MockWebServer().use { server ->
            val playlistFetches = AtomicInteger()
            val reloadFetches = AtomicInteger()
            val cookiesSeen = mutableListOf<String?>()
            val playlistUrl = "https://vk.com/music/playlist/10_20_h1"
            val htmlGate = CountDownLatch(1)
            val htmlEntered = CountDownLatch(1)
            var blockWithChallenge = false
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cookiesSeen += request.getHeader("Cookie")
                    if (blockWithChallenge) {
                        return MockResponse().setBody("<html><script>location='/challenge.html?hash429=abc'</script></html>")
                    }
                    return when (request.requestUrl?.encodedPath) {
                        "/music/playlist/10_20_h1" -> {
                            playlistFetches.incrementAndGet()
                            htmlEntered.countDown()
                            htmlGate.await(3, TimeUnit.SECONDS)
                            MockResponse()
                                .addHeader("Set-Cookie", "remixvk=shared123; Path=/")
                                .setBody(
                                    """
                                    <div data-audio='{"id":1,"owner_id":10,"title":"One","artist":"A","duration":180,"url":"https://cs1.vkuseraudio.net/s/v1/ac/tok1/one.mp3"}'></div>
                                    <div data-audio='{"id":2,"owner_id":10,"title":"Two","artist":"A","duration":180,"url":"https://cs2.vkuseraudio.net/s/v1/ac/tok2/two.mp3"}'></div>
                                    <div data-audio='{"id":3,"owner_id":10,"title":"Blocked","artist":"A","duration":180,"content_restricted":1,"url":"https://cs2.vkuseraudio.net/s/v1/ac/tok3/blocked.mp3"}'></div>
                                    """.trimIndent(),
                                )
                        }
                        "/al_audio.php" -> {
                            reloadFetches.incrementAndGet()
                            val row = JSONArray(listOf(1, 10, "https://cs3.vkuseraudio.net/s/v1/ac/tokNew/one.mp3", "One", "A", 180) + List(26) {
                                if (it == 7) "//act1///url1/" else ""
                            })
                            MockResponse().setBody(
                                JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(JSONArray().put(row)))).toString(),
                            )
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
            val t1 = Track("vk:10_1", "One", "A", source = "vk", sourceId = "10_1", sourceUrl = playlistUrl)
            val t2 = Track("vk:10_2", "Two", "A", source = "vk", sourceId = "10_2", sourceUrl = playlistUrl)
            val tRestricted = Track("vk:10_3", "Blocked", "A", source = "vk", sourceId = "10_3", sourceUrl = playlistUrl)

            // 1) Concurrent resolve of two tracks from same playlist -> single-flight 1 HTML fetch, sibling stream cached!
            val job1 = async(Dispatchers.IO) { client.resolve(t1) }
            assertTrue(htmlEntered.await(2, TimeUnit.SECONDS))
            val job2 = async(Dispatchers.IO) { client.resolve(t2) }
            delay(80)
            htmlGate.countDown()
            val (s1, s2) = awaitAll(job1, job2)
            assertEquals("https://cs1.vkuseraudio.net/s/v1/ac/tok1/one.mp3", s1.url)
            assertEquals("https://cs2.vkuseraudio.net/s/v1/ac/tok2/two.mp3", s2.url)
            assertEquals("Concurrent resolves for same playlist must coalesce into 1 HTML fetch", 1, playlistFetches.get())

            // 2) content_restricted: 1 must reject stream and throw TerminalRecordingFailure -> UNAVAILABLE
            val restrictedErr = runCatching { client.resolve(tRestricted) }.exceptionOrNull()
            assertTrue("Expected TerminalRecordingFailure, got $restrictedErr", restrictedErr is TerminalRecordingFailure)
            assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(restrictedErr!!, offline = false))

            // 3) 404 track page preserves 404 -> UNAVAILABLE
            val missingTrack = Track("vk:10_999", "Gone", "A", source = "vk", sourceId = "10_999")
            val missingErr = runCatching { client.resolve(missingTrack) }.exceptionOrNull() as? SourceFailure
            assertEquals(404, missingErr?.httpCode)
            assertEquals(TrackAvailability.UNAVAILABLE, classifyAvailabilityFailure(missingErr!!, offline = false))

            // 4) Challenge/hash429 throws VkChallengeFailure (403) and puts "vk" on cooldown in DownloadResolution
            blockWithChallenge = true
            client.invalidateStream(t1.id)
            val challengeErr = runCatching { client.resolve(t1) }.exceptionOrNull()
            assertTrue("Expected VkChallengeFailure, got $challengeErr", challengeErr is VkChallengeFailure)
            assertEquals(403, (challengeErr as SourceFailure).httpCode)
            assertTrue(mediaOriginRequestsDelay(challengeErr))

            var now = 10_000L
            val cooldown = DownloadOriginCooldown()
            val resolution = DownloadResolution(30_000L, "timeout", { true }, cooldown) { now }
            resolution.recordFailure("vk", challengeErr)
            assertTrue("VK must be placed on cooldown after challenge/hash429", resolution.isDelayed("vk"))
        }
    }

    @Test
    fun `A15 probeHlsManifest traverses Master HLS including EXT-X-MEDIA URI and checks DRM and duration`() = runBlocking {
        var mediaPlaylist = "#EXTM3U\n#EXTINF:90.0,\nseg1.ts\n#EXTINF:90.0,\nseg2.ts\n#EXT-X-ENDLIST\n"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = when (req.url.encodedPath) {
                "/master-media.m3u8" -> """
                    #EXTM3U
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Main",DEFAULT=YES,URI="audio/index.m3u8"
                """.trimIndent()
                "/audio/index.m3u8" -> mediaPlaylist
                else -> ""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .header("Content-Type", "application/x-mpegURL")
                .body(body.toResponseBody("application/x-mpegURL".toMediaType())).build()
        }.build()
        val client = VkPlaylistClient(MusicNetwork(mediaHttp = http))
        val masterUrl = "https://cs1.vkuseraudio.net/master-media.m3u8"

        assertTrue("Valid Master HLS with EXT-X-MEDIA audio playlist must pass", client.probeHlsManifest(masterUrl, 180_000L))

        // Short 30s preview inside media playlist must fail
        mediaPlaylist = "#EXTM3U\n#EXTINF:30.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        assertFalse("30s preview media playlist under Master HLS must fail", client.probeHlsManifest(masterUrl, 180_000L))

        // SAMPLE-AES DRM inside media playlist must fail
        mediaPlaylist = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:180.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        assertFalse("SAMPLE-AES DRM inside Master HLS child playlist must fail", client.probeHlsManifest(masterUrl, 180_000L))
    }

    @Test
    fun `D15 MediaIdentity normalizes VK rotating host and signed path while preserving legacy offline key fallback`() {
        val url1 = "https://cs1-85v4.vkuseraudio.net/s/v1/ac/ROTATING_TOKEN_AAA/index.m3u8?siren=1&extra=abc"
        val url2 = "https://cs9-2v4.vkuseraudio.net/s/v1/ac/ROTATING_TOKEN_BBB/index.m3u8?siren=1&extra=xyz"
        assertEquals(mediaIdentity(url1), mediaIdentity(url2))
        assertTrue(mediaIdentity(url1).startsWith("https://vkuseraudio.net/s/v1/ac/{token}/index.m3u8"))
        assertNotEquals(mediaIdentity(url1), mediaIdentity(url1, normaliseSignedPath = false))

        // Verify resolveExistingCacheKey & isCompletePackageIntactInCache still read pre-Wave-4 legacy VK HLS keys!
        val tempDir = Files.createTempDirectory("vk-legacy-cache-").toFile()
        try {
            val manifestText = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXTINF:10.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
            val manifestBytes = manifestText.toByteArray()
            val segBytes = ByteArray(1024) { 0x55 }
            val manifestFile = File(tempDir, "manifest.bin").apply { writeBytes(manifestBytes) }
            val segFile = File(tempDir, "seg.bin").apply { writeBytes(segBytes) }

            val trackId = "vk:10_1"
            val prefix = downloadPrefix(trackId)
            val legacyManifestUrl = "https://cs1-85v4.vkuseraudio.net/s/v1/ac/OLD_TOK/index.m3u8"
            val legacySegUrl = "https://cs1-85v4.vkuseraudio.net/s/v1/ac/OLD_TOK/seg1.ts"
            val legacyManifestKey = prefix + mediaIdentity(legacyManifestUrl, normaliseSignedPath = false)
            val legacySegKey = prefix + mediaIdentity(legacySegUrl, normaliseSignedPath = false)

            val fakeCache = fakeSimpleCache(
                spansByKey = mapOf(
                    legacyManifestKey to listOf(CacheSpan(legacyManifestKey, 0L, manifestBytes.size.toLong(), 1L, manifestFile)),
                    legacySegKey to listOf(CacheSpan(legacySegKey, 0L, segBytes.size.toLong(), 1L, segFile)),
                ),
                lengths = mapOf(
                    legacyManifestKey to manifestBytes.size.toLong(),
                    legacySegKey to segBytes.size.toLong(),
                ),
            )
            assertEquals(legacyManifestKey, resolveExistingCacheKey(fakeCache, prefix, legacyManifestUrl))

            val record = OfflineDownload(
                trackId = trackId,
                generation = "gen-1",
                state = "complete",
                uri = legacyManifestUrl,
                mimeType = "application/x-mpegURL",
                bytes = (manifestBytes.size + segBytes.size).toLong(),
            )
            val playlist = HlsMediaPlaylist(
                HlsMediaPlaylist.PLAYLIST_TYPE_VOD,
                legacyManifestUrl,
                emptyList(),
                0L,
                false,
                0L,
                false,
                0,
                0L,
                7,
                10_000_000L,
                0L,
                false,
                true,
                false,
                null,
                listOf(
                    HlsMediaPlaylist.Segment("seg1.ts", null, "", 10_000_000L, 0, 0L, null, null, null, 0L, C.LENGTH_UNSET.toLong(), false, emptyList()),
                ),
                emptyList(),
                HlsMediaPlaylist.ServerControl(0L, false, 0L, 0L, false),
                emptyMap(),
                emptyList(),
                null,
            )
            val intact = isCompletePackageIntactInCache(
                cache = fakeCache,
                record = record,
                readManifestBytes = { manifestBytes },
                parsePlaylist = { _, _ -> playlist },
                resolveUrl = { base, ref -> base.toHttpUrl().resolve(ref)!!.toString() },
            )
            assertTrue("Pre-Wave-4 VK HLS package stored under legacy unnormalised keys must remain intact", intact)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // [A-13], [A-14], [A-23] YouTube, SoundCloud, TrackAvailability
    // -------------------------------------------------------------------------

    @Test
    fun `A13 A14 TerminalRecordingFailure and DeterministicAudioDefect classify as UNAVAILABLE`() {
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(TerminalRecordingFailure("YouTube: Video unavailable"), offline = false),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(TerminalRecordingFailure("SoundCloud предоставляет только превью этой записи"), offline = false),
        )
        assertEquals(
            TrackAvailability.UNAVAILABLE,
            classifyAvailabilityFailure(DeterministicAudioDefect("Трек защищён DRM и не может быть воспроизведён"), offline = false),
        )
        assertEquals(
            TrackAvailability.UNKNOWN,
            classifyAvailabilityFailure(TerminalRecordingFailure("YouTube: Video unavailable"), offline = true),
        )
    }

    @Test
    fun `A13 resolveYouTubePlayback gives proportional head start so parallel SoundCloud fallback succeeds before budget expires`() = runBlocking {
        val ytTrack = Track("youtube:aaaaaaaaaaa", "Sky", "Artist", durationMs = 180_000L, source = "youtube", sourceId = "aaaaaaaaaaa")
        val scCandidate = Track("soundcloud:55", "Sky", "Artist", durationMs = 180_000L, source = "soundcloud", sourceId = "55")
        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "yandex:guest:0" },
            soundCloudNeedsClientId = { false },
            searchTracks = { source, _ -> if (source == "soundcloud") listOf(scCandidate) else emptyList() },
            resolveDirect = { _, source, _ ->
                if (source == "youtube") {
                    delay(5_000L) // stalls past 60% head start of 1000ms budget!
                    ResolvedStream("https://rr1---sn-a.googlevideo.com/videoplayback?id=1", "audio/mp4")
                } else {
                    delay(50L)
                    ResolvedStream("https://cf-media.sndcdn.com/sky.mp3", "audio/mpeg")
                }
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { error("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
        )
        val start = System.currentTimeMillis()
        val resolved = coordinator.resolveRemote(ytTrack, budgetMillis = 1_000L, rememberFallback = false)
        val elapsed = System.currentTimeMillis() - start
        assertEquals("https://cf-media.sndcdn.com/sky.mp3", resolved.url)
        assertTrue("Fallback must win before full 1000ms budget expires (took ${elapsed}ms)", elapsed < 950L)
    }

    @Test
    fun `A23 YouTubeMediaResolver coalesces concurrent visitor_id requests via SingleFlight`() = runBlocking {
        val visitorCalls = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = when {
                req.url.encodedPath.contains("visitor_id") -> {
                    visitorCalls.incrementAndGet()
                    entered.countDown()
                    release.await(3, TimeUnit.SECONDS)
                    """{"responseContext":{"visitorData":"Cgt2aXNpdG9yMTIzNDU2"}}"""
                }
                else -> """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"aaaaaaaaaaa","lengthSeconds":"180"},"streamingData":{"adaptiveFormats":[{"url":"https://rr1---sn-a.googlevideo.com/videoplayback?itag=251&clen=1000&lmt=1","mimeType":"audio/webm; codecs=\"opus\"","bitrate":128000}]}}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val resolver = YouTubeMediaResolver(MusicNetwork(http = http))
        val track = Track("youtube:aaaaaaaaaaa", "Song", "Artist", source = "youtube", sourceId = "aaaaaaaaaaa")

        val jobs = List(4) { async(Dispatchers.IO) { resolver.resolveCandidates(track) } }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        delay(80)
        release.countDown()
        val results = jobs.awaitAll()
        assertTrue(results.all { it.isNotEmpty() })
        assertEquals("Concurrent cold resolves must share 1 visitor_id request", 1, visitorCalls.get())
    }

    @Test
    fun `A23 InnerTubeClient filters UNAVAILABLE in probeArtist, warns on 100 percent GREY_OUT playlist, and skips live or unplayable related`() = runBlocking {
        val artistId = "UCnAcxgRZ065f_eXK1o85c1w"
        fun greyRow(id: String, title: String) = """
            {"musicResponsiveListItemRenderer":{
              "playlistItemData":{"videoId":"$id"},
              "musicItemRendererDisplayPolicy":"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT",
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
              ]
            }}
        """.trimIndent()

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val bodyText = okio.Buffer().apply { req.body?.writeTo(this) }.readUtf8()
            val responseJson = when {
                req.url.encodedPath.contains("/browse") && bodyText.contains(artistId) -> """
                    {"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Ghost Artist"}]}}},
                     "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                       {"musicShelfRenderer":{"title":{"runs":[{"text":"Top songs"}]},"contents":[${greyRow("aaaaaaaaaaa", "Dead Song")}]}}
                     ]}}}}]}}}
                """.trimIndent()
                req.url.encodedPath.contains("/browse") && bodyText.contains("VLPL_ALL_GREY") -> """
                    {"header":{"musicDetailHeaderRenderer":{"title":{"runs":[{"text":"Grey List"}]}}},
                     "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                       {"musicPlaylistShelfRenderer":{"contents":[${greyRow("bbbbbbbbbbb", "Gone 1")},${greyRow("ccccccccccc", "Gone 2")}]}}
                     ]}}}}]}}}
                """.trimIndent()
                req.url.encodedPath.contains("/next") -> """
                    {"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":{"contents":[
                      {"playlistPanelVideoRenderer":{"videoId":"ddddddddddd","title":{"runs":[{"text":"Unplayable"}]},"unplayableText":{"runs":[{"text":"Unavailable"}]},"shortBylineText":{"runs":[{"text":"A"}]}}},
                      {"playlistPanelVideoRenderer":{"videoId":"eeeeeeeeeee","title":{"runs":[{"text":"Live Stream"}]},"badges":[{"metadataBadgeRenderer":{"style":"BADGE_STYLE_TYPE_LIVE_NOW","label":"LIVE"}}],"shortBylineText":{"runs":[{"text":"A"}]}}},
                      {"playlistPanelVideoRenderer":{"videoId":"fffffffffff","title":{"runs":[{"text":"Good Track"}]},"lengthText":{"runs":[{"text":"3:00"}]},"shortBylineText":{"runs":[{"text":"Artist"}]}}}
                    ]}}}}}}]}}}}}
                """.trimIndent()
                else -> "{}"
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val yt = InnerTubeClient(MusicNetwork(http = http))

        val probe = yt.probeArtist(CatalogKey("youtube", artistId))
        assertTrue("Artist with 100% UNAVAILABLE tracks must be ConfirmedEmpty, got $probe", probe is ArtistCatalogProbeResult.ConfirmedEmpty)

        val greyPlaylist = yt.playlist("PL_ALL_GREY")
        assertNotNull("100% GREY_OUT playlist must emit explicit warning", greyPlaylist.warning)
        assertTrue(greyPlaylist.warning!!.contains("недоступна", ignoreCase = true) || greyPlaylist.warning!!.contains("недоступны", ignoreCase = true))

        val related = yt.related("aaaaaaaaaaa")
        assertEquals(listOf("youtube:fffffffffff"), related.map { it.id })
    }

    @Test
    fun `A14 SoundCloud track-level 403 does not wipe live client_id when public search succeeds`() = runBlocking {
        val scrapes = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val (code, body) = when {
                req.url.host == "soundcloud.com" -> {
                    scrapes.incrementAndGet()
                    200 to """<script src="https://a-v2.sndcdn.com/assets/app.js"></script>"""
                }
                req.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"liveClientId00000000000000000001""""
                req.url.encodedPath == "/tracks/999" -> 403 to """{"error":"geo-blocked"}"""
                req.url.encodedPath == "/search/tracks" -> 200 to """{"collection":[]}"""
                else -> 404 to "{}"
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(MusicNetwork(http = http), scope)
            assertTrue(client.search("warm").isEmpty())
            assertEquals(1, scrapes.get())

            val err = runCatching {
                client.renditions(Track("soundcloud:999", "Geo", source = "soundcloud", sourceId = "999"), "high")
            }.exceptionOrNull() as? SourceFailure
            assertEquals(403, err?.httpCode)
            assertFalse("Live client_id must survive track-level 403", client.needsClientId())
            assertEquals("Must NOT trigger client_id re-scrape on track-level 403", 1, scrapes.get())
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // [A-16] Hitmos externalOnly & BackupCodec, [A-20] Local UNKNOWN_LENGTH, [A-24] Deezer readable
    // -------------------------------------------------------------------------

    @Test
    fun `A16 hitmos history defaults externalOnly and BackupCodec rejects hitmos`() {
        val hitmos = Track("hitmos:79", "Song", "Artist", source = "hitmos", sourceId = "79", sourceUrl = "https://rus.hitmos.fm/song/79")
        val entry = SearchHistoryEntry.fromTrack(hitmos)
        assertTrue("Hitmos history entry must persist externalOnly = true", entry.externalOnly)
        assertEquals(
            TrackAvailability.EXTERNAL_ONLY to null,
            resolveEffectiveTrackAvailability(hitmos, offline = false, downloadState = null, stored = null),
        )
        val invalidBackup = LibraryBackup(
            libraryId = "2f958e2c-f8c1-4c88-bb50-f0b945e24acb",
            exportedAt = 1_700_000_000_000L,
            tracks = listOf(hitmos),
            playlists = emptyList(),
            history = emptyList(),
            smartPlaylists = emptyList(),
        )
        assertThrows(SourceFailure::class.java) {
            BackupCodec.encode(invalidBackup)
        }
    }

    @Test
    fun `A20 checkLocalAssetReadable verifies 1 byte when length is UNKNOWN_LENGTH`() {
        var reads = 0
        assertTrue(checkLocalAssetReadable(1024L) { reads++; 0x49 })
        assertEquals("Known positive length must not read stream", 0, reads)
        assertFalse(checkLocalAssetReadable(0L) { reads++; 0x49 })
        assertEquals("Known 0 length must return false without reading", 0, reads)
        assertFalse("UNKNOWN_LENGTH with 0-byte EOF stream must return false", checkLocalAssetReadable(-1L) { reads++; -1 })
        assertEquals(1, reads)
        assertTrue("UNKNOWN_LENGTH with readable byte must return true", checkLocalAssetReadable(-1L) { reads++; 0x49 })
        assertEquals(2, reads)
    }

    @Test
    fun `A24 deezerTrack drops unreadable zero-duration stubs while keeping full metadata for fallback`() {
        val stub = JSONObject("""{"id":1,"title":"Removed","duration":0,"readable":false,"artist":{"name":"Artist"}}""")
        assertNull("Unreadable 0-duration Deezer stub must be filtered", deezerTrack(stub))

        val geoblocked = JSONObject("""{"id":2,"title":"Geo Track","duration":200,"readable":false,"artist":{"name":"Artist"}}""")
        val parsed = deezerTrack(geoblocked)
        assertNotNull("Region-locked Deezer track with full metadata must be preserved for fallback", parsed)
        assertEquals("deezer:2", parsed!!.id)
        assertFalse(isDeezerTrackReadable(geoblocked))
    }

    @Test
    fun `D26 lmusic search follows same-origin redirect and rejects foreign redirect`() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            when {
                req.url.host == "lmusic.kz" && req.url.encodedPath == "/search" && req.url.queryParameter("q") == "same" ->
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "/search/results?q=same").body("".toResponseBody()).build()
                req.url.host == "lmusic.kz" && req.url.encodedPath == "/search/results" ->
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body("""<div class="c-card-mp3" data-mp3_id="77" data-url="/mp3/same/77/" data-song_name="Same" data-artist_name="Artist"></div>""".toResponseBody("text/html".toMediaType()))
                        .build()
                req.url.host == "lmusic.kz" && req.url.encodedPath == "/search" && req.url.queryParameter("q") == "foreign" ->
                    Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", "https://evil.test/search").body("".toResponseBody()).build()
                else -> error("Unexpected request: ${req.url}")
            }
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val sources = ExtraTrackSources(MusicNetwork(http = http), ProviderConnections(store, http))
        val sameOrigin = sources.search("lmusic", "same")
        assertEquals(listOf("lmusic:77"), sameOrigin.map { it.id })

        val foreignError = runCatching { sources.search("lmusic", "foreign") }.exceptionOrNull()
        assertTrue("Foreign redirect must fail with SourceFailure", foreignError is SourceFailure)
    }

    @Test
    fun `D15 VkPlaylistClient tries cached reloadKeys before re-fetching playlist HTML`() = runBlocking {
        MockWebServer().use { server ->
            val htmlHits = AtomicInteger()
            val reloadHits = AtomicInteger()
            val playlistUrl = "https://vk.com/music/playlist/55_1_h5"
            val rowWithReload = JSONArray(listOf(9, 55, "", "Reloadable", "Artist", 180) + List(26) {
                if (it == 7) "//act55///url55/" else ""
            })
            val rowWithUrl = JSONArray(rowWithReload.toString()).put(2, "https://cs1.vkuseraudio.net/s/v1/ac/t9/song.mp3")
            val section = JSONObject().put("ownerId", 55).put("id", 1).put("title", "PL")
                .put("hasMore", false).put("list", JSONArray().put(rowWithReload))
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.clone().readUtf8()
                    return when {
                        request.path == "/music/playlist/55_1_h5" -> {
                            htmlHits.incrementAndGet()
                            MockResponse().setBody("<html></html>")
                        }
                        request.path == "/al_audio.php" && body.contains("act=load_section") ->
                            MockResponse().setBody(JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(section))).toString())
                        request.path == "/al_audio.php?act=reload_audio" -> {
                            reloadHits.incrementAndGet()
                            MockResponse().setBody(JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(JSONArray().put(rowWithUrl)))).toString())
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
            val target = (PlaylistLink.parse(playlistUrl) as PlaylistLink.Vk).target
            client.playlistPreview(target) // populates reloadKeys["55_9"], htmlHits == 1
            assertEquals(1, htmlHits.get())

            val track = Track("vk:55_9", "Reloadable", "Artist", source = "vk", sourceId = "55_9", sourceUrl = playlistUrl)
            val stream = client.resolve(track)
            assertEquals("https://cs1.vkuseraudio.net/s/v1/ac/t9/song.mp3", stream.url)
            assertEquals("Must use cached reloadKeys before re-fetching playlist HTML", 1, htmlHits.get())
            assertEquals(1, reloadHits.get())
        }
    }

    @Test
    fun `A21 Yandex playback probe caps Yandex slice to half the budget leaving room for fallbacks`() = runBlocking {
        val yandexTrack = Track("yandex:123", "Song", "Artist", durationMs = 180_000L, source = "yandex", sourceId = "123")
        val scCandidate = Track("soundcloud:88", "Song", "Artist", durationMs = 180_000L, source = "soundcloud", sourceId = "88")
        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "yandex:guest:0" },
            soundCloudNeedsClientId = { false },
            searchTracks = { source, _ -> if (source == "soundcloud") listOf(scCandidate) else emptyList() },
            resolveDirect = { _, source, _ ->
                if (source == "yandex") {
                    delay(5_000L) // stalls past half of 1_000ms budget
                    ResolvedStream("https://storage.mds.yandex.net/get-mp3/a/1/t.mp3", "audio/mpeg")
                } else {
                    ResolvedStream("https://cf-media.sndcdn.com/song.mp3", "audio/mpeg")
                }
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { error("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
        )
        val start = System.currentTimeMillis()
        val resolved = coordinator.resolveRemote(yandexTrack, budgetMillis = 1_000L, rememberFallback = false)
        val elapsed = System.currentTimeMillis() - start
        assertEquals("https://cf-media.sndcdn.com/song.mp3", resolved.url)
        assertTrue("Yandex must yield at <= half budget so SoundCloud fallback succeeds (took ${elapsed}ms)", elapsed < 950L)
    }

    @Test
    fun `A23 InnerTubeClient artistPage merges more availability into profile`() = runBlocking {
        val artistId = "UCnAcxgRZ065f_eXK1o85c1w"
        fun row(id: String, title: String, grey: Boolean = false) = """
            {"musicResponsiveListItemRenderer":{
              "playlistItemData":{"videoId":"$id"},
              ${if (grey) "\"musicItemRendererDisplayPolicy\":\"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT\"," else ""}
              "flexColumns":[
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}
              ]
            }}
        """.trimIndent()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val bodyText = okio.Buffer().apply { req.body?.writeTo(this) }.readUtf8()
            val json = if (bodyText.contains("VLTOP_SONGS_1")) {
                """
                {"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                  {"musicPlaylistShelfRenderer":{"contents":[${row("aaaaaaaaaaa", "Track 1", grey = true)},${row("bbbbbbbbbbb", "Track 2")}]}}
                ]}}}}]}}}
                """.trimIndent()
            } else {
                """
                {"header":{"musicImmersiveHeaderRenderer":{"title":{"runs":[{"text":"Artist"}]}}},
                 "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                   {"musicShelfRenderer":{
                     "title":{"runs":[{"text":"Top songs"}]},
                     "bottomEndpoint":{"browseEndpoint":{"browseId":"VLTOP_SONGS_1"}},
                     "contents":[${row("aaaaaaaaaaa", "Track 1")}]
                   }}
                 ]}}}}]}}}
                """.trimIndent()
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val page = InnerTubeClient(MusicNetwork(http = http)).artistPage(CatalogKey("youtube", artistId))
        assertEquals(TrackAvailability.UNAVAILABLE, page.profile.trackAvailability["youtube:aaaaaaaaaaa"])
    }

    private fun fakeSimpleCache(
        spansByKey: Map<String, List<CacheSpan>>,
        lengths: Map<String, Long>,
    ): Cache = Proxy.newProxyInstance(
        Cache::class.java.classLoader,
        arrayOf(Cache::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getCachedSpans" -> {
                val key = args!![0] as String
                TreeSet(spansByKey[key].orEmpty()) as NavigableSet<CacheSpan>
            }
            "getContentMetadata" -> {
                val key = args!![0] as String
                val len = lengths[key]
                if (len != null) {
                    val bytes = ByteArray(8)
                    var v: Long = len
                    for (i in 7 downTo 0) {
                        bytes[i] = (v and 0xFFL).toByte()
                        v = v ushr 8
                    }
                    DefaultContentMetadata(mapOf(ContentMetadata.KEY_CONTENT_LENGTH to bytes))
                } else {
                    DefaultContentMetadata.EMPTY
                }
            }
            "isCached" -> {
                val key = args!![0] as String
                val pos = args[1] as Long
                val len = args[2] as Long
                val spans = spansByKey[key].orEmpty()
                spans.any { it.position <= pos && it.position + it.length >= pos + len }
            }
            else -> error("Unexpected Cache call: ${method.name}")
        }
    } as Cache
}
