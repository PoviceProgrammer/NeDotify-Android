package ru.nedotify.app.downloads

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.data.DownloadResolution
import ru.nedotify.app.data.MediaAccessFailure
import ru.nedotify.app.data.MusicNetwork
import ru.nedotify.app.data.ProviderHttp
import ru.nedotify.app.data.ProviderMapping
import ru.nedotify.app.data.ResolvedStream
import ru.nedotify.app.data.SoundCloudClient
import ru.nedotify.app.data.SoundCloudRendition
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.StreamResolutionCoordinator
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.YouTubeMediaResolver
import ru.nedotify.app.data.mediaCacheKey
import ru.nedotify.app.data.mediaIdentity
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
class DownloadAuditFixesRegressionTest {
    private val fixedNowMs = 1_700_000_000_000L
    private val youtubeTrack = Track(
        id = "youtube:TW9d8vYrVFQ",
        title = "Sky High",
        artist = "Elektronomia",
        durationMs = 236_000L,
        source = "youtube",
        sourceId = "TW9d8vYrVFQ",
    )
    private val resolveUrl: (String, String) -> String = { baseUrl, ref -> URI(baseUrl).resolve(ref).toString() }

    // -------------------------------------------------------------------------
    // 1. YouTube regression tests
    // -------------------------------------------------------------------------

    @Test
    fun `youtube resolveCandidates discards expired format before ranking and returns valid second format first`() = runBlocking {
        val expiredUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=exp1&itag=251&expire=1"
        val validUrl = "https://rr2---sn-test.googlevideo.com/videoplayback?id=ok2&itag=140&expire=2000000000"
        val payload = """
            {
              "playabilityStatus": {"status": "OK"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 256000, "url": "$expiredUrl"},
                  {"mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "$validUrl"}
                ]
              }
            }
        """.trimIndent()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { 200 to payload }) { fixedNowMs }

        val candidates = resolver.resolveCandidates(youtubeTrack, quality = "high")

        assertEquals(listOf(validUrl), candidates.map(ResolvedStream::url))
    }

    @Test
    fun `youtube resolveCandidates throws MediaAccessFailure 401 when all formats are expired without responseContext`() = runBlocking {
        val playerCalls = AtomicInteger(0)
        val payload = """
            {
              "playabilityStatus": {"status": "OK"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://rr1---sn-test.googlevideo.com/videoplayback?id=a&itag=251&expire=1"},
                  {"mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "url": "https://rr1---sn-test.googlevideo.com/videoplayback?id=b&itag=140&expire=1"}
                ]
              }
            }
        """.trimIndent()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            playerCalls.incrementAndGet()
            200 to payload
        }) { fixedNowMs }

        val failure = runCatching { resolver.resolveCandidates(youtubeTrack) }.exceptionOrNull()

        assertTrue("Expected MediaAccessFailure, got $failure", failure is MediaAccessFailure)
        assertEquals(401, (failure as MediaAccessFailure).httpCode)
        assertTrue(isMediaAccessFailure(failure))
        assertEquals(1, playerCalls.get())
    }

    @Test
    fun `youtube resolveDownload falls back from one 403 to two 200 in single round and cleans up one`() = runBlocking {
        val first = ResolvedStream(
            "https://rr1.googlevideo.com/one?id=abc&itag=251&expire=2000000000",
            "audio/webm",
            expiresAt = fixedNowMs + 600_000L,
        )
        val second = ResolvedStream(
            "https://rr1.googlevideo.com/two?id=abc&itag=140&expire=2000000000",
            "audio/mp4",
            expiresAt = fixedNowMs + 600_000L,
        )
        val resolveCalls = AtomicInteger(0)
        val transferAttempts = mutableListOf<String>()
        val cleanedUp = mutableListOf<String>()
        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ ->
                resolveCalls.incrementAndGet()
                listOf(first, second)
            },
        )

        val chosen = coordinator.resolveDownload(
            track = youtubeTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = false,
            hasTransferProgress = { false },
            cleanupFailedFormat = { cleanedUp += it.url },
        ) { stream ->
            transferAttempts += stream.url
            if (stream.url == first.url) throw MediaAccessFailure(403)
        }

        assertEquals(second.url, chosen.url)
        assertEquals(1, resolveCalls.get())
        assertEquals(listOf(first.url, second.url), transferAttempts)
        assertEquals(listOf(first.url), cleanedUp)
    }

    @Test
    fun `youtube mediaIdentity distinguishes itag path and xtags while ignoring signed parameters`() {
        val base = "https://rr1---sn-test.googlevideo.com/videoplayback" +
            "?id=o-ABC&itag=251&mime=audio%2Fwebm&lmt=1700&clen=500000&source=youtube&xtags=acont%3Doriginal" +
            "&sig=sig1&expire=1000&lsig=lsig1&spc=spc1&sparams=id,itag&lsparams=ip&ip=1.2.3.4&pot=p1&n=n1"
        val reSigned = "https://rr5---sn-other.googlevideo.com/videoplayback" +
            "?xtags=acont%3Doriginal&source=youtube&clen=500000&lmt=1700&mime=audio%2Fwebm&itag=251&id=o-ABC" +
            "&sig=sig2&expire=2000&lsig=lsig2&spc=spc2&sparams=id,itag,clen&lsparams=mh&ip=9.8.7.6&pot=p2&n=n2"

        assertEquals(mediaIdentity(base), mediaIdentity(reSigned))
        assertEquals(mediaCacheKey(youtubeTrack.id, base), mediaCacheKey(youtubeTrack.id, reSigned))

        val differentItag = base.replace("itag=251", "itag=140")
        val differentPath = base.replace("/videoplayback", "/videoplayback/alt")
        val differentXtags = base.replace("xtags=acont%3Doriginal", "xtags=acont%3Ddubbed-auto")
        val missingXtags = base.replace("&xtags=acont%3Doriginal", "")

        assertNotEquals(mediaIdentity(base), mediaIdentity(differentItag))
        assertNotEquals(mediaCacheKey(youtubeTrack.id, base), mediaCacheKey(youtubeTrack.id, differentItag))
        assertNotEquals(mediaIdentity(base), mediaIdentity(differentPath))
        assertNotEquals(mediaCacheKey(youtubeTrack.id, base), mediaCacheKey(youtubeTrack.id, differentPath))
        assertNotEquals(mediaIdentity(base), mediaIdentity(differentXtags))
        assertNotEquals(mediaCacheKey(youtubeTrack.id, base), mediaCacheKey(youtubeTrack.id, differentXtags))
        assertNotEquals(mediaIdentity(base), mediaIdentity(missingXtags))
        assertNotEquals(mediaCacheKey(youtubeTrack.id, base), mediaCacheKey(youtubeTrack.id, missingXtags))
    }

    @Test
    fun `youtube rate limit 429 on first format stops trying other formats and throws DownloadDeferredFailure`() = runBlocking {
        val first = ResolvedStream(
            "https://rr1.googlevideo.com/one?id=abc&itag=251&expire=2000000000",
            "audio/webm",
            expiresAt = fixedNowMs + 600_000L,
        )
        val second = ResolvedStream(
            "https://rr1.googlevideo.com/two?id=abc&itag=140&expire=2000000000",
            "audio/mp4",
            expiresAt = fixedNowMs + 600_000L,
        )
        val cooldown = DownloadOriginCooldown(now = { fixedNowMs })
        val transferAttempts = mutableListOf<String>()
        val cleanedUp = mutableListOf<String>()
        val coordinator = makeCoordinator(
            cooldown = cooldown,
            resolveYouTubeCandidates = { _, _, _ -> listOf(first, second) },
        )

        val failure = runCatching {
            coordinator.resolveDownload(
                track = youtubeTrack,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
                rememberFallback = false,
                hasTransferProgress = { false },
                cleanupFailedFormat = { cleanedUp += it.url },
            ) { stream ->
                transferAttempts += stream.url
                throw SourceFailure("Too many requests", 429, "120")
            }
        }.exceptionOrNull()

        assertTrue("Expected DownloadDeferredFailure, got $failure", failure is DownloadDeferredFailure)
        assertEquals(429, (failure as DownloadDeferredFailure).httpCode)
        assertEquals(listOf(first.url), transferAttempts)
        assertTrue(cleanedUp.isEmpty())
        assertEquals(fixedNowMs + 120_000L, cooldown.until("youtube", fixedNowMs))
    }

    @Test
    fun `youtube malformed HTTP 200 responses produce sanitized SourceFailure without httpCode or body leak`() = runBlocking {
        val cases = listOf(
            Triple("application/json", "not-json", "not-json"),
            Triple("application/json", """{"playabilityStatus":""", "playabilityStatus"),
            Triple("text/html", "<html><body>err https://rr1.googlevideo.com/secret</body></html>", "<html>"),
            Triple("application/json", "x".repeat(4 * 1024 * 1024 + 1024), "xxxx"),
        )
        for ((mime, body, forbiddenToken) in cases) {
            val network = MusicNetwork(
                OkHttpClient.Builder().addInterceptor { chain ->
                    val req = chain.request()
                    val responseBody = if (req.url.encodedPath == "/youtubei/v1/visitor_id") "{}" else body
                    val responseMime = if (req.url.encodedPath == "/youtubei/v1/visitor_id") "application/json" else mime
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(responseBody.toResponseBody(responseMime.toMediaType()))
                        .build()
                }.build(),
            )
            val resolver = YouTubeMediaResolver.createForTest(network) { fixedNowMs }

            val failure = runCatching { resolver.resolveCandidates(youtubeTrack) }.exceptionOrNull()

            assertTrue("Expected SourceFailure for mime=$mime, got $failure", failure is SourceFailure)
            val sourceFailure = failure as SourceFailure
            assertEquals("YouTube вернул некорректные данные", sourceFailure.message)
            assertNull(sourceFailure.httpCode)
            val msg = sourceFailure.message.orEmpty()
            assertFalse(msg.contains("HTTP 200"))
            assertFalse(msg.contains(forbiddenToken))
            assertFalse(msg.contains("googlevideo.com"))
            assertFalse(msg.contains("https://"))
        }
    }

    @Test
    fun `youtube conflicting videoDetails videoId throws DeterministicAudioDefect while absent videoId is accepted`() = runBlocking {
        val streamUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=ok&itag=251&expire=2000000000"
        val conflictingPayload = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"videoId": "OTHER_ID_12", "lengthSeconds": "236"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 128000, "url": "$streamUrl"}
                ]
              }
            }
        """.trimIndent()
        val conflictingResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { 200 to conflictingPayload }) { fixedNowMs }

        val failure = runCatching { conflictingResolver.resolveCandidates(youtubeTrack) }.exceptionOrNull()
        assertTrue("Expected DeterministicAudioDefect, got $failure", failure is DeterministicAudioDefect)

        val conflictingWithContext = """
            {
              "responseContext": {"visitorData": "Cg1URVNUX1ZJU0lUT1I="},
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"videoId": "OTHER_ID_12", "lengthSeconds": "236"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 128000, "url": "$streamUrl"}
                ]
              }
            }
        """.trimIndent()
        val contextResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { 200 to conflictingWithContext }) { fixedNowMs }
        val contextFailure = runCatching { contextResolver.resolveCandidates(youtubeTrack) }.exceptionOrNull()
        assertTrue("Expected DeterministicAudioDefect with responseContext, got $contextFailure", contextFailure is DeterministicAudioDefect)

        val absentIdPayload = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"lengthSeconds": "236"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 128000, "url": "$streamUrl"}
                ]
              }
            }
        """.trimIndent()
        val acceptedResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { 200 to absentIdPayload }) { fixedNowMs }
        val accepted = acceptedResolver.resolveCandidates(youtubeTrack)
        assertEquals(listOf(streamUrl), accepted.map(ResolvedStream::url))
    }

    @Test
    fun `youtube resolveVideoMetadata rejects conflicting videoDetails videoId`() = runBlocking {
        val conflictingResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            200 to """{"videoDetails":{"videoId":"OTHER_ID_12","lengthSeconds":"236","isLive":false}}"""
        }) { fixedNowMs }
        val conflicting = conflictingResolver.resolveVideoMetadata("TW9d8vYrVFQ")
        assertEquals(0L, conflicting.durationMs)
        assertFalse(conflicting.isLiveOrUpcoming)

        val absentIdResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            200 to """{"videoDetails":{"lengthSeconds":"236","isLive":false}}"""
        }) { fixedNowMs }
        assertEquals(236_000L, absentIdResolver.resolveVideoMetadata("TW9d8vYrVFQ").durationMs)

        val matchingIdResolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            200 to """{"videoDetails":{"videoId":"TW9d8vYrVFQ","lengthSeconds":"236","isLive":false}}"""
        }) { fixedNowMs }
        assertEquals(236_000L, matchingIdResolver.resolveVideoMetadata("TW9d8vYrVFQ").durationMs)
    }

    // -------------------------------------------------------------------------
    // 2. SoundCloud & HLS regression tests
    // -------------------------------------------------------------------------

    @Test
    fun `soundcloud renditions rejects conflicting track id and accepts absent id`() = runBlocking {
        val track = Track("soundcloud:42", "Sky High", "Elektronomia", durationMs = 180_000L, source = "soundcloud", sourceId = "42")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val conflictingClient = SoundCloudClient(
                mockSoundCloudNetwork("""{"id":999,"streamable":true,"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}"""),
                scope = scope,
            )
            val failure = runCatching { conflictingClient.renditions(track, "high") }.exceptionOrNull()
            assertTrue("Expected DeterministicAudioDefect, got $failure", failure is DeterministicAudioDefect)

            val absentIdClient = SoundCloudClient(
                mockSoundCloudNetwork("""{"streamable":true,"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}"""),
                scope = scope,
            )
            val renditions = absentIdClient.renditions(track, "high")
            assertEquals(1, renditions.size)
            assertEquals("https://api.soundcloud.com/audio", renditions.single().endpoint)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `validateHlsMediaPlaylist tags initialization encryption key and media segment roles`() {
        val base = "https://playback.media-streaming.soundcloud.cloud/track/"
        val initSegment = HlsMediaPlaylist.Segment(
            "init.mp4",
            null,
            "",
            0L,
            0,
            0L,
            null,
            null,
            null,
            0L,
            512L,
            false,
            emptyList(),
        )
        val mediaSegment = HlsMediaPlaylist.Segment(
            "seg0.m4s",
            initSegment,
            "",
            5_000_000L,
            0,
            0L,
            null,
            "key.bin",
            null,
            512L,
            4_096L,
            false,
            emptyList(),
        )
        val playlist = HlsMediaPlaylist(
            HlsMediaPlaylist.PLAYLIST_TYPE_VOD,
            base + "index.m3u8",
            emptyList(),
            0L,
            false,
            0L,
            false,
            0,
            0L,
            7,
            5_000_000L,
            0L,
            false,
            true,
            false,
            null,
            listOf(mediaSegment),
            emptyList(),
            HlsMediaPlaylist.ServerControl(0L, false, 0L, 0L, false),
            emptyMap(),
            emptyList(),
            null,
        )

        val resources = validateHlsMediaPlaylist(playlist, "soundcloud", resolveUrl)

        assertEquals(
            listOf(
                HlsResource(base + "init.mp4", offset = 0L, length = 512L, role = HlsResourceRole.INITIALIZATION),
                HlsResource(base + "seg0.m4s", offset = 512L, length = 4_096L, role = HlsResourceRole.MEDIA_SEGMENT),
                HlsResource(base + "key.bin", offset = 0L, length = 16L, role = HlsResourceRole.ENCRYPTION_KEY),
            ),
            resources,
        )
    }

    @Test
    fun `sumHlsMediaBytes excludes init and key bytes across separate and shared byte-ranged URLs`() {
        val base = "https://playback.media-streaming.soundcloud.cloud/track/"
        val initUrl = base + "init.mp4"
        val keyUrl = base + "key.bin"
        val segUrl = base + "seg0.m4s"
        val sharedUrl = base + "shared.mp4"

        // Case 1: Separate URLs where only INITIALIZATION and ENCRYPTION_KEY are cached.
        val separateResources = listOf(
            HlsResource(initUrl, 0L, 512L, HlsResourceRole.INITIALIZATION),
            HlsResource(keyUrl, 0L, 16L, HlsResourceRole.ENCRYPTION_KEY),
            HlsResource(segUrl, 0L, 4_096L, HlsResourceRole.MEDIA_SEGMENT),
        )
        val separateCached = mapOf(
            initUrl to listOf(0L until 512L),
            keyUrl to listOf(0L until 16L),
        )
        assertEquals(
            0L,
            sumHlsMediaBytes(separateResources, { it }) { key, offset, length ->
                cachedRangeOverlap(separateCached[key].orEmpty(), offset, length)
            },
        )

        // Case 2: Shared URL with disjoint byte ranges (init 0..511 cached, segment 512..4607 uncached -> cached).
        val disjointResources = listOf(
            HlsResource(sharedUrl, 0L, 512L, HlsResourceRole.INITIALIZATION),
            HlsResource(sharedUrl, 512L, 4_096L, HlsResourceRole.MEDIA_SEGMENT),
        )
        assertEquals(
            0L,
            sumHlsMediaBytes(disjointResources, { it }) { _, offset, length ->
                cachedRangeOverlap(listOf(0L until 512L), offset, length)
            },
        )
        val afterSegmentBytes = sumHlsMediaBytes(disjointResources, { it }) { _, offset, length ->
            cachedRangeOverlap(listOf(0L until 1_536L), offset, length)
        }
        assertTrue("Expected > 0 media bytes after 512.. is cached, got $afterSegmentBytes", afterSegmentBytes > 0L)
        assertEquals(1_024L, afterSegmentBytes)

        // Case 3: Finite init (0..511) with unbounded segment (0..UNSET).
        val unboundedResources = listOf(
            HlsResource(sharedUrl, 0L, 512L, HlsResourceRole.INITIALIZATION),
            HlsResource(sharedUrl, 0L, C.LENGTH_UNSET.toLong(), HlsResourceRole.MEDIA_SEGMENT),
        )
        assertEquals(
            0L,
            sumHlsMediaBytes(unboundedResources, { it }) { _, offset, length ->
                cachedRangeOverlap(listOf(0L until 512L), offset, length)
            },
        )
        assertEquals(
            512L,
            sumHlsMediaBytes(unboundedResources, { it }) { _, offset, length ->
                cachedRangeOverlap(listOf(0L until 1_024L), offset, length)
            },
        )

        // Case 4: Identical shared init/segment range (0..511 / 0..511 -> 0L).
        val identicalRangeResources = listOf(
            HlsResource(sharedUrl, 0L, 512L, HlsResourceRole.INITIALIZATION),
            HlsResource(sharedUrl, 0L, 512L, HlsResourceRole.MEDIA_SEGMENT),
        )
        assertEquals(
            0L,
            sumHlsMediaBytes(identicalRangeResources, { it }) { _, offset, length ->
                cachedRangeOverlap(listOf(0L until 512L), offset, length)
            },
        )
    }

    @Test
    fun `canTrySameRecordingFormat gates transport IO fallback strictly`() {
        val io = IOException("Connection reset")
        val connection = SourceConnectionFailure("Timeout", IOException("Socket timeout"))

        assertTrue(canTrySameRecordingFormat(io, madeProgress = false, networkConnected = true))
        assertTrue(canTrySameRecordingFormat(connection, madeProgress = false, networkConnected = true))

        assertFalse(canTrySameRecordingFormat(io, madeProgress = true, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(connection, madeProgress = true, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(io, madeProgress = false, networkConnected = false))
        assertFalse(canTrySameRecordingFormat(connection, madeProgress = false, networkConnected = false))
        assertFalse(canTrySameRecordingFormat(SourceFailure("Limited", 429), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(SourceFailure("Busy", 503, "60"), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(DiskFullException("No space"), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(IOException("Wrapped", DiskFullException("No space")), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(FreeSpaceUnknownException(), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(CancellationException("Cancelled"), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(MeteredNetworkCancellationException(), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(MeteredNetworkDeferredException(), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(IOException("Wrapped", MeteredNetworkDeferredException()), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(FileNotFoundException("Missing"), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(OfflineReadLeaseTimeoutException("Timed out"), madeProgress = false, networkConnected = true))
        assertFalse(canTrySameRecordingFormat(SourceFailure("Not a connection failure"), madeProgress = false, networkConnected = true))
    }

    @Test
    fun `soundcloud HLS to progressive switches immediately on first segment IOException when connected and stops when offline`() = runBlocking {
        val track = Track("soundcloud:42", "Sky High", "Elektronomia", durationMs = 180_000L, source = "soundcloud", sourceId = "42")
        val hlsRendition = SoundCloudRendition("https://api.soundcloud.com/hls", "application/x-mpegURL", "hls")
        val progressiveRendition = SoundCloudRendition("https://api.soundcloud.com/prog", null, "progressive")
        val hlsUrl = "https://playback.media-streaming.soundcloud.cloud/index.m3u8"
        val progressiveUrl = "https://cf-media.sndcdn.com/audio.mp3"

        // Connected: switches immediately from HLS to progressive without backoff.
        val onlineCooldown = DownloadOriginCooldown(now = { fixedNowMs })
        val onlineAttempts = mutableListOf<String>()
        val onlineSearchCalls = AtomicInteger(0)
        val onlineCoordinator = makeCoordinator(
            cooldown = onlineCooldown,
            searchTracks = { _, _ -> onlineSearchCalls.incrementAndGet(); emptyList() },
            resolveSoundCloudRenditions = { _, _ -> listOf(hlsRendition, progressiveRendition) },
            resolveSoundCloudRendition = { rendition ->
                if (rendition.protocol == "hls") ResolvedStream(hlsUrl, "application/x-mpegURL", fixedNowMs + 600_000L)
                else ResolvedStream(progressiveUrl, null, fixedNowMs + 600_000L)
            },
            isNetworkConnected = { true },
        )
        val chosen = onlineCoordinator.resolveDownload(
            track = track,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = false,
            hasTransferProgress = { false },
        ) { stream ->
            onlineAttempts += stream.url
            if (stream.url == hlsUrl) throw IOException("reset on first segment")
        }
        assertEquals(progressiveUrl, chosen.url)
        assertEquals(listOf(hlsUrl, progressiveUrl), onlineAttempts)
        assertEquals(0, onlineSearchCalls.get())
        assertEquals(0L, onlineCooldown.until("soundcloud", fixedNowMs))

        // Disconnected: must NOT try progressive and must rethrow the IOException.
        val offlineAttempts = mutableListOf<String>()
        val offlineSearchCalls = AtomicInteger(0)
        val offlineIo = IOException("network lost")
        val offlineCoordinator = makeCoordinator(
            searchTracks = { _, _ -> offlineSearchCalls.incrementAndGet(); emptyList() },
            resolveSoundCloudRenditions = { _, _ -> listOf(hlsRendition, progressiveRendition) },
            resolveSoundCloudRendition = { rendition ->
                if (rendition.protocol == "hls") ResolvedStream(hlsUrl, "application/x-mpegURL", fixedNowMs + 600_000L)
                else ResolvedStream(progressiveUrl, null, fixedNowMs + 600_000L)
            },
            isNetworkConnected = { false },
        )
        val offlineFailure = runCatching {
            offlineCoordinator.resolveDownload(
                track = track,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
                rememberFallback = false,
                hasTransferProgress = { false },
            ) { stream ->
                offlineAttempts += stream.url
                throw offlineIo
            }
        }.exceptionOrNull()
        assertSame(offlineIo, offlineFailure)
        assertEquals(listOf(hlsUrl), offlineAttempts)
        assertEquals(0, offlineSearchCalls.get())
    }

    @Test
    fun `single rendition soundcloud IOException skips soundcloud search and mapping delete while allowing provider fallback`() = runBlocking {
        val track = Track("spotify:sp42", "Sky High", "Elektronomia", durationMs = 180_000L, source = "spotify", sourceId = "sp42")
        val mapping = ProviderMapping(track.id, "soundcloud", "42", track.title, track.artist, track.album, track.durationMs)
        val hlsRendition = SoundCloudRendition("https://api.soundcloud.com/hls", "application/x-mpegURL", "hls")
        val hlsUrl = "https://playback.media-streaming.soundcloud.cloud/index.m3u8"
        val searchedSources = mutableListOf<String>()
        val deletedMappings = mutableListOf<Triple<String, String, String>>()
        val transferAttempts = mutableListOf<String>()
        val ioFailure = IOException("Connection reset by peer")
        val coordinator = makeCoordinator(
            searchTracks = { source, _ -> searchedSources += source; emptyList() },
            resolveSoundCloudRenditions = { _, _ -> listOf(hlsRendition) },
            resolveSoundCloudRendition = { ResolvedStream(hlsUrl, "application/x-mpegURL", fixedNowMs + 600_000L) },
            providerMappings = { listOf(mapping) },
            deleteProviderMapping = { id, source, sourceId -> deletedMappings += Triple(id, source, sourceId) },
            isNetworkConnected = { true },
        )

        val thrown = runCatching {
            coordinator.resolveDownload(
                track = track,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
                rememberFallback = true,
                hasTransferProgress = { false },
            ) { stream ->
                transferAttempts += stream.url
                throw ioFailure
            }
        }.exceptionOrNull()

        assertSame(ioFailure, thrown)
        assertEquals(listOf(hlsUrl), transferAttempts)
        assertFalse("Must not search soundcloud again on CDN IO failure", "soundcloud" in searchedSources)
        assertTrue("Must attempt fallback provider youtube on non-last provider CDN IO ([D-11])", "youtube" in searchedSources)
        assertTrue(deletedMappings.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 3. Unmetered / Wi-Fi restriction regression tests
    // -------------------------------------------------------------------------

    @Test
    fun `metered network exceptions are never retried and never advance candidates`() {
        val directDeferred = MeteredNetworkDeferredException()
        val wrappedDeferred = IOException("Media3 wrapper", MeteredNetworkDeferredException())
        val deeplyWrappedDeferred = IOException("Outer", RuntimeException("Mid", MeteredNetworkDeferredException()))
        val cancelledMetered = MeteredNetworkCancellationException()

        assertFalse(downloadRetry(directDeferred, 0, null))
        assertFalse(downloadRetry(wrappedDeferred, 0, null))
        assertFalse(downloadRetry(deeplyWrappedDeferred, 0, null))

        for (error in listOf(directDeferred, wrappedDeferred, deeplyWrappedDeferred, cancelledMetered)) {
            assertFalse("canTryAnotherDownloadCandidate should be false for $error",
                canTryAnotherDownloadCandidate(error, madeProgress = false))
            assertFalse("canTryAnotherDownloadCandidate(progressed) should be false for $error",
                canTryAnotherDownloadCandidate(error, madeProgress = true))
            assertFalse("canTrySameRecordingFormat should be false for $error",
                canTrySameRecordingFormat(error, madeProgress = false, networkConnected = true))
            assertFalse("canTrySameRecordingFormat(progressed) should be false for $error",
                canTrySameRecordingFormat(error, madeProgress = true, networkConnected = true))
        }
    }

    @Test
    fun `resolveDownload rethrows MeteredNetworkDeferredException from beforeTransfer and transfer without fallback or cooldown`() = runBlocking {
        val first = ResolvedStream(
            "https://rr1.googlevideo.com/one?id=abc&itag=251&expire=2000000000",
            "audio/webm",
            expiresAt = fixedNowMs + 600_000L,
        )
        val second = ResolvedStream(
            "https://rr1.googlevideo.com/two?id=abc&itag=140&expire=2000000000",
            "audio/mp4",
            expiresAt = fixedNowMs + 600_000L,
        )

        // From beforeTransfer
        run {
            val cooldown = DownloadOriginCooldown(now = { fixedNowMs })
            val searchCalls = AtomicInteger(0)
            val invalidateCalls = AtomicInteger(0)
            val transferCalls = AtomicInteger(0)
            val cleanedUp = mutableListOf<String>()
            val coordinator = makeCoordinator(
                cooldown = cooldown,
                searchTracks = { _, _ -> searchCalls.incrementAndGet(); emptyList() },
                invalidateStream = { invalidateCalls.incrementAndGet() },
                resolveYouTubeCandidates = { _, _, _ -> listOf(first, second) },
            )
            val thrown = runCatching {
                coordinator.resolveDownload(
                    track = youtubeTrack,
                    canTryNext = { true },
                    rememberFallback = false,
                    beforeTransfer = { throw MeteredNetworkDeferredException() },
                    cleanupFailedFormat = { cleanedUp += it.url },
                ) {
                    transferCalls.incrementAndGet()
                }
            }.exceptionOrNull()
            assertTrue("Expected MeteredNetworkDeferredException, got $thrown", thrown is MeteredNetworkDeferredException)
            assertEquals(0, transferCalls.get())
            assertEquals(0, searchCalls.get())
            assertEquals(0, invalidateCalls.get())
            assertTrue(cleanedUp.isEmpty())
            assertEquals(0L, cooldown.until("youtube", fixedNowMs))
        }

        // Direct from transfer
        run {
            val cooldown = DownloadOriginCooldown(now = { fixedNowMs })
            val searchCalls = AtomicInteger(0)
            val invalidateCalls = AtomicInteger(0)
            val transferCalls = AtomicInteger(0)
            val cleanedUp = mutableListOf<String>()
            val coordinator = makeCoordinator(
                cooldown = cooldown,
                searchTracks = { _, _ -> searchCalls.incrementAndGet(); emptyList() },
                invalidateStream = { invalidateCalls.incrementAndGet() },
                resolveYouTubeCandidates = { _, _, _ -> listOf(first, second) },
            )
            val thrown = runCatching {
                coordinator.resolveDownload(
                    track = youtubeTrack,
                    canTryNext = { true },
                    rememberFallback = false,
                    cleanupFailedFormat = { cleanedUp += it.url },
                ) {
                    transferCalls.incrementAndGet()
                    throw MeteredNetworkDeferredException()
                }
            }.exceptionOrNull()
            assertTrue("Expected MeteredNetworkDeferredException, got $thrown", thrown is MeteredNetworkDeferredException)
            assertEquals(1, transferCalls.get())
            assertEquals(0, searchCalls.get())
            assertEquals(0, invalidateCalls.get())
            assertTrue(cleanedUp.isEmpty())
            assertEquals(0L, cooldown.until("youtube", fixedNowMs))
        }

        // Wrapped in IOException from transfer
        run {
            val cooldown = DownloadOriginCooldown(now = { fixedNowMs })
            val searchCalls = AtomicInteger(0)
            val invalidateCalls = AtomicInteger(0)
            val transferCalls = AtomicInteger(0)
            val cleanedUp = mutableListOf<String>()
            val wrapped = IOException("Media3 wrapper", MeteredNetworkDeferredException())
            val coordinator = makeCoordinator(
                cooldown = cooldown,
                searchTracks = { _, _ -> searchCalls.incrementAndGet(); emptyList() },
                invalidateStream = { invalidateCalls.incrementAndGet() },
                resolveYouTubeCandidates = { _, _, _ -> listOf(first, second) },
            )
            val thrown = runCatching {
                coordinator.resolveDownload(
                    track = youtubeTrack,
                    canTryNext = { true },
                    rememberFallback = false,
                    cleanupFailedFormat = { cleanedUp += it.url },
                ) {
                    transferCalls.incrementAndGet()
                    throw wrapped
                }
            }.exceptionOrNull()
            assertSame(wrapped, thrown)
            assertEquals(1, transferCalls.get())
            assertEquals(0, searchCalls.get())
            assertEquals(0, invalidateCalls.get())
            assertTrue(cleanedUp.isEmpty())
            assertEquals(0L, cooldown.until("youtube", fixedNowMs))
        }
    }

    // -------------------------------------------------------------------------
    // 4. Source contract checks
    // -------------------------------------------------------------------------

    @Test
    fun `PlaybackService onPlayerError delegates corruption invalidation without direct storage removal`() {
        val playbackSrc = readMainSource("ru/nedotify/app/player/PlaybackService.kt")
        val onPlayerErrorBody = playbackSrc
            .substringAfter("override fun onPlayerError(error:PlaybackException) {")
            .substringBefore("val restoreVersion=")

        assertTrue(
            "onPlayerError must call app.downloads.invalidateCorruptedOfflineCopy(",
            onPlayerErrorBody.contains("app.downloads.invalidateCorruptedOfflineCopy("),
        )
        assertFalse(
            "onPlayerError must not directly call app.downloads.storage.remove(",
            onPlayerErrorBody.contains("app.downloads.storage.remove("),
        )
    }

    @Test
    fun `Downloads enqueues export worker before clearing pending export marker in all paths`() {
        val downloadsSrc = readMainSource("ru/nedotify/app/downloads/Downloads.kt")

        val requestBody = downloadsSrc
            .substringAfter("internal suspend fun requestAudioExport(")
            .substringBefore("internal suspend fun triggerPendingAudioExport(")
        val firstEnqueue = requestBody.indexOf("enqueueExportWorkerLocked(id)")
        val firstClear = requestBody.indexOf("exporter.clearPendingExport(id)")
        assertTrue(firstEnqueue >= 0 && firstClear > firstEnqueue)
        val secondEnqueue = requestBody.indexOf("enqueueExportWorkerLocked(id)", startIndex = firstEnqueue + 1)
        val secondClear = requestBody.indexOf("exporter.clearPendingExport(id)", startIndex = firstClear + 1)
        assertTrue(secondEnqueue >= 0 && secondClear > secondEnqueue)
        assertEquals(-1, requestBody.indexOf("enqueueExportWorkerLocked(id)", startIndex = secondEnqueue + 1))
        assertEquals(-1, requestBody.indexOf("exporter.clearPendingExport(id)", startIndex = secondClear + 1))

        val triggerBody = downloadsSrc
            .substringAfter("internal suspend fun triggerPendingAudioExport(")
            .substringBefore("internal suspend fun clearPendingAudioExportOnFailure(")
        val triggerEnqueue = triggerBody.indexOf("enqueueExportWorkerLocked(id)")
        val triggerClear = triggerBody.indexOf("exporter.clearPendingExport(id)")
        assertTrue(triggerEnqueue >= 0 && triggerClear > triggerEnqueue)

        val reconcileBody = downloadsSrc
            .substringAfter("suspend fun reconcile()")
            .substringBefore("private suspend fun reconcileTrackLocked(")
        val completeBranch = reconcileBody
            .substringAfter("\"complete\" -> {")
            .substringBefore("\"queued\"")
        val reconcileEnqueue = completeBranch.indexOf("enqueueExportWorkerLocked(id)")
        val reconcileClear = completeBranch.indexOf("exporter.clearPendingExport(id)")
        assertTrue(reconcileEnqueue >= 0 && reconcileClear > reconcileEnqueue)
    }

    @Test
    fun `Downloads invalidateCorruptedOfflineCopy enforces commandLocks to trackLocks order and gates storage removal`() {
        val downloadsSrc = readMainSource("ru/nedotify/app/downloads/Downloads.kt")
        val invalidateBody = downloadsSrc
            .substringAfter("internal suspend fun invalidateCorruptedOfflineCopy(")
            .substringBefore("internal suspend fun rescheduleSlotForUnmetered(")

        val commandLock = invalidateBody.indexOf("commandLocks.withLock(id)")
        val trackLock = invalidateBody.indexOf("trackLocks.withLock(id)")
        val failAndReset = invalidateBody.indexOf("dao.failAndResetDownload(id, generation, reason) > 0")
        val storageRemove = invalidateBody.indexOf("storage.remove(id)")

        assertTrue("Expected commandLocks.withLock(id)", commandLock >= 0)
        assertTrue("Expected trackLocks.withLock(id) after commandLocks", trackLock > commandLock)
        assertTrue("Expected dao.failAndResetDownload(id, generation, reason) > 0 after trackLocks", failAndReset > trackLock)
        assertTrue("Expected storage.remove(id) after failAndResetDownload > 0 check", storageRemove > failAndReset)
    }

    // -------------------------------------------------------------------------
    // Independent audit follow-up regressions (HIGH #1, MEDIUM #2–3, LOW #4–6)
    // -------------------------------------------------------------------------

    @Test
    fun `ProviderHttp preserves MeteredNetworkDeferredException without wrapping in SourceConnectionFailure`(): Unit = runBlocking {
        val failureClient = OkHttpClient.Builder()
            .addInterceptor { throw MeteredNetworkDeferredException() }
            .build()
        val thrown = runCatching {
            ProviderHttp(failureClient).textResponse(
                Request.Builder().url("https://playback.media-streaming.soundcloud.cloud/index.m3u8").build(),
                maxBytes = 1024,
            )
        }.exceptionOrNull()
        assertTrue("Expected bare MeteredNetworkDeferredException, got $thrown", thrown is MeteredNetworkDeferredException)
    }

    @Test
    fun `DownloadResolution resolve rethrows wrapped MeteredNetworkDeferredException`(): Unit = runBlocking {
        val resolution = DownloadResolution(
            budgetMillis = 5_000L,
            deadlineMessage = "timeout",
            canTryNext = { true },
            cooldown = DownloadOriginCooldown(now = { fixedNowMs }),
            now = { fixedNowMs },
        )
        val thrown = runCatching {
            resolution.resolve("soundcloud", 5_000L) {
                throw SourceConnectionFailure("wrapped", MeteredNetworkDeferredException())
            }
        }.exceptionOrNull()
        assertTrue("Expected wrapped metered error to propagate, got $thrown", thrown != null && isMeteredDeferredError(thrown))
        assertFalse(resolution.isDelayed("soundcloud"))
    }

    @Test
    fun `canTrySameRecordingFormat rejects wrapped non-transport fatal errors`() {
        assertFalse(canTrySameRecordingFormat(IOException("wrap", FreeSpaceUnknownException())))
        assertFalse(canTrySameRecordingFormat(IOException("wrap", java.io.FileNotFoundException("gone"))))
        assertFalse(canTrySameRecordingFormat(IOException("wrap", OfflineReadLeaseTimeoutException("busy"))))
        assertFalse(canTrySameRecordingFormat(IOException("wrap", MeteredNetworkDeferredException())))
        assertFalse(canTrySameRecordingFormat(IOException("wrap", MeteredNetworkCancellationException())))
    }

    @Test
    fun `youtube post-403 resume transient IOException preserves partial bytes and rethrows`(): Unit = runBlocking {
        val cleaned = mutableListOf<String>()
        var resolveCalls = 0
        var transfers = 0
        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ ->
                resolveCalls++
                listOf(ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=resume&itag=140&sig=$resolveCalls", "audio/mp4"))
            },
        )
        val thrown = runCatching {
            coordinator.resolveDownload(
                track = youtubeTrack,
                canTryNext = { false },
                rememberFallback = false,
                hasTransferProgress = { true },
                cleanupFailedFormat = { cleaned += it.url },
            ) {
                transfers++
                if (transfers == 1) throw MediaAccessFailure(403)
                throw IOException("Network dropped mid-resume")
            }
        }.exceptionOrNull()
        assertTrue("Expected IOException to propagate, got $thrown", thrown is IOException && thrown !is SourceFailure)
        assertTrue("Partial bytes must not be cleaned up on transient resume IOException: $cleaned", cleaned.isEmpty())
        assertEquals(2, resolveCalls)
    }

    @Test
    fun `youtube format attempts remain capped at MAX_YOUTUBE_FORMAT_ATTEMPTS across refresh recursion`(): Unit = runBlocking {
        var resolveCalls = 0
        val tried = mutableListOf<String>()
        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, excluded ->
                resolveCalls++
                if (resolveCalls == 1) {
                    listOf(
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=a&itag=140", "audio/mp4"),
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=b&itag=251", "audio/webm"),
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=c&itag=250", "audio/webm"),
                    ).filterNot { mediaIdentity(it.url) in excluded }
                } else {
                    listOf(
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=d&itag=249", "audio/webm"),
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=e&itag=139", "audio/mp4"),
                        ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=f&itag=18", "video/mp4"),
                    ).filterNot { mediaIdentity(it.url) in excluded }
                }
            },
        )
        runCatching {
            coordinator.resolveDownload(
                track = youtubeTrack,
                canTryNext = { false },
                rememberFallback = false,
                hasTransferProgress = { false },
            ) { stream ->
                tried += stream.url
                throw IOException("Stream failed")
            }
        }
        assertEquals(StreamResolutionCoordinator.MAX_YOUTUBE_FORMAT_ATTEMPTS, tried.size)
    }

    @Test
    fun `youtube offline IOException rethrows without searching fallback sources`(): Unit = runBlocking {
        var searchedFallback = false
        val coordinator = makeCoordinator(
            isNetworkConnected = { false },
            searchTracks = { _, _ -> searchedFallback = true; emptyList() },
            resolveYouTubeCandidates = { _, _, _ ->
                listOf(
                    ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=1&itag=140", "audio/mp4"),
                    ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=2&itag=251", "audio/webm"),
                )
            },
        )
        val thrown = runCatching {
            coordinator.resolveDownload(
                track = youtubeTrack,
                canTryNext = { false },
                rememberFallback = false,
            ) {
                throw IOException("Network unreachable")
            }
        }.exceptionOrNull()
        assertTrue("Expected IOException, got $thrown", thrown is IOException && thrown !is SourceFailure)
        assertFalse("Must not search fallback sources when offline", searchedFallback)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun makeCoordinator(
        cooldown: DownloadOriginCooldown = DownloadOriginCooldown(now = { fixedNowMs }),
        searchTracks: suspend (String, String) -> List<Track> = { _, _ -> emptyList() },
        resolveSoundCloudRenditions: suspend (Track, String) -> List<SoundCloudRendition> = { _, _ -> emptyList() },
        resolveSoundCloudRendition: suspend (SoundCloudRendition) -> ResolvedStream = { throw AssertionError("unexpected SC resolve") },
        providerMappings: suspend (String) -> List<ProviderMapping> = { emptyList() },
        deleteProviderMapping: suspend (String, String, String) -> Unit = { _, _, _ -> },
        invalidateStream: suspend (String) -> Unit = {},
        resolveYouTubeCandidates: (suspend (Track, String, Set<String>) -> List<ResolvedStream>)? = null,
        isNetworkConnected: () -> Boolean = { true },
    ): StreamResolutionCoordinator = StreamResolutionCoordinator(
        isOffline = { false },
        currentQuality = { "high" },
        yandexScope = { "" },
        soundCloudNeedsClientId = { false },
        searchTracks = searchTracks,
        resolveDirect = { _, _, _ -> throw AssertionError("unexpected resolveDirect") },
        resolveSoundCloudRenditions = resolveSoundCloudRenditions,
        resolveSoundCloudRendition = resolveSoundCloudRendition,
        providerMappings = providerMappings,
        putProviderMapping = {},
        deleteProviderMapping = deleteProviderMapping,
        freshStream = { null },
        invalidateStream = invalidateStream,
        now = { fixedNowMs },
        downloadCooldown = cooldown,
        resolveYouTubeCandidates = resolveYouTubeCandidates,
        isNetworkConnected = isNetworkConnected,
    )

    private fun mockYouTubeNetwork(handler: (Request) -> Pair<Int, String>): MusicNetwork =
        MusicNetwork(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val (code, body) = if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                    200 to "{}"
                } else {
                    handler(request)
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Fixture")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
        )

    private fun mockSoundCloudNetwork(trackJson: String): MusicNetwork =
        MusicNetwork(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val (mime, body) = when (request.url.host to request.url.encodedPath) {
                    "soundcloud.com" to "/" ->
                        "text/html" to """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                    "a-v2.sndcdn.com" to "/assets/player.js" ->
                        "application/javascript" to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                    "api-v2.soundcloud.com" to "/tracks/42" ->
                        "application/json" to trackJson
                    else -> error("Unexpected request: ${request.url}")
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody(mime.toMediaType()))
                    .build()
            }.build(),
        )

    private fun cachedRangeOverlap(cached: List<LongRange>, offset: Long, length: Long): Long {
        val reqStart = offset.coerceAtLeast(0L)
        val reqEnd = if (length == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else reqStart + length
        var total = 0L
        for (range in cached) {
            val start = maxOf(reqStart, range.first)
            val end = minOf(reqEnd, range.last + 1L)
            if (end > start) total += end - start
        }
        return total
    }

    private fun readMainSource(path: String): String {
        var root: File? = File("").absoluteFile
        while (root != null) {
            val file = File(root, "src/main/java/$path")
            if (file.isFile) return file.readText()
            root = root.parentFile
        }
        throw AssertionError("Source file $path not found")
    }
}
