package ru.nedotify.app.downloads

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.DefaultContentMetadata
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.nedotify.app.data.InnerTubeClient
import ru.nedotify.app.data.MediaAccessFailure
import ru.nedotify.app.data.MusicNetwork
import ru.nedotify.app.data.OfflineDownload
import ru.nedotify.app.data.ProviderMapping
import ru.nedotify.app.data.ResolvedStream
import ru.nedotify.app.data.SoundCloudClient
import ru.nedotify.app.data.SoundCloudRendition
import ru.nedotify.app.data.SourceConnectionFailure
import ru.nedotify.app.data.SourceFailure
import ru.nedotify.app.data.SourceInfrastructureFailure
import ru.nedotify.app.data.StreamResolutionCoordinator
import ru.nedotify.app.data.TerminalRecordingFailure
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.YouTubeClientProfile
import ru.nedotify.app.data.YouTubeGuestAudioUnavailable
import ru.nedotify.app.data.YouTubeMediaResolver
import ru.nedotify.app.data.isTerminalResolveFailure
import ru.nedotify.app.data.mediaIdentity
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
class Wave3YouTubeSoundCloudCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val nowMs = 1_700_000_000_000L
    private val ytTrack = Track(
        id = "youtube:TW9d8vYrVFQ",
        title = "Sky High",
        artist = "Elektronomia",
        durationMs = 236_000L,
        source = "youtube",
        sourceId = "TW9d8vYrVFQ",
    )
    private val scTrack = Track(
        id = "soundcloud:77",
        title = "Sky High",
        artist = "Elektronomia",
        durationMs = 236_000L,
        source = "soundcloud",
        sourceId = "77",
    )
    private val spotifyTrack = Track(
        id = "spotify:sp001",
        title = "Sky High",
        artist = "Elektronomia",
        durationMs = 236_000L,
        source = "spotify",
        sourceId = "sp001",
    )

    // -------------------------------------------------------------------------
    // [D-01] Duration defect pre-download + defect separation from transport IO
    // -------------------------------------------------------------------------

    @Test
    fun `d01 evaluatePlayerResponse rejects mismatched lengthSeconds before download`() = runBlocking {
        val calls = AtomicInteger(0)
        val payload = """
            {
              "responseContext": {"visitorData": "Cg1URVNUX1ZJU0lUT1I="},
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"videoId": "TW9d8vYrVFQ", "lengthSeconds": "30"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "https://rr1---sn-test.googlevideo.com/videoplayback?id=a&itag=251&expire=2000000000"}
                ]
              }
            }
        """.trimIndent()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            calls.incrementAndGet()
            200 to payload
        }) { nowMs }

        val err = runCatching { resolver.resolveCandidates(ytTrack) }.exceptionOrNull()
        assertTrue("Expected DeterministicAudioDefect, got $err", err is DeterministicAudioDefect)
        assertEquals("Should abort immediately on first player response", 1, calls.get())
    }

    @Test
    fun `d01 recording defects break out of YouTube itag loop immediately and proceed to fallback`() = runBlocking {
        val itag1 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=a&itag=251&expire=2000000000", "audio/webm")
        val itag2 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=a&itag=140&expire=2000000000", "audio/mp4")
        val scFallbackUrl = "https://cf-media.sndcdn.com/skyhigh.mp3"
        val tried = mutableListOf<String>()
        val cleaned = mutableListOf<String>()

        for (defect in listOf(
            DeterministicAudioDefect("Скачанная запись короче трека из каталога"),
            InvalidDownloadedAudio("Файл повреждён"),
        )) {
            tried.clear()
            cleaned.clear()
            val coordinator = makeCoordinator(
                searchTracks = { source, _ ->
                    if (source == "soundcloud") listOf(scTrack) else emptyList()
                },
                resolveSoundCloudRenditions = { _, _ ->
                    listOf(SoundCloudRendition("https://api.soundcloud.com/prog", null, "progressive"))
                },
                resolveSoundCloudRendition = { ResolvedStream(scFallbackUrl, null, nowMs + 600_000L) },
                resolveYouTubeCandidates = { _, _, _ -> listOf(itag1, itag2) },
            )
            val chosen = coordinator.resolveDownload(
                track = ytTrack,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
                rememberFallback = false,
                cleanupFailedFormat = { cleaned += it.url },
            ) { stream ->
                tried += stream.url
                if (stream.url == itag1.url) throw defect
            }
            assertEquals(scFallbackUrl, chosen.url)
            assertEquals("Must not try second YouTube itag after recording defect", listOf(itag1.url, scFallbackUrl), tried)
            assertEquals(listOf(itag1.url), cleaned)
        }
    }

    // -------------------------------------------------------------------------
    // [D-02] CDN 403/401 on VISIONOS (0 bytes) -> switch playbackCascade client
    // -------------------------------------------------------------------------

    @Test
    fun `d02 CDN 403 on VISIONOS switches to ANDROID_VR reusing same itag without cycling`() = runBlocking {
        val visionUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-VIS1&itag=251&lmt=100&clen=50000&c=VISIONOS&expire=2000000000"
        val visionAac = "https://rr1---sn.googlevideo.com/videoplayback?id=o-VIS2&itag=140&lmt=100&clen=45000&c=VISIONOS&expire=2000000000"
        val vrUrl = "https://rr2---sn.googlevideo.com/videoplayback?id=o-VR1&itag=251&lmt=100&clen=50000&c=ANDROID_VR&expire=2000000000"

        val seenExcludedClients = mutableListOf<Set<YouTubeClientProfile>>()
        val seenExcludedIds = mutableListOf<Set<String>>()
        val transfers = mutableListOf<String>()

        val coordinator = makeCoordinator(
            resolveYouTubeCandidatesWithClients = { _, _, excludedIds, excludedClients ->
                seenExcludedIds += excludedIds.toSet()
                seenExcludedClients += excludedClients.toSet()
                if (YouTubeClientProfile.VISIONOS !in excludedClients) {
                    listOf(
                        ResolvedStream(visionUrl, "audio/webm", nowMs + 600_000L),
                        ResolvedStream(visionAac, "audio/mp4", nowMs + 600_000L),
                    )
                } else {
                    listOf(ResolvedStream(vrUrl, "audio/webm", nowMs + 600_000L))
                }
            },
        )

        val chosen = coordinator.resolveDownload(
            track = ytTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = false,
            hasTransferProgress = { false },
        ) { stream ->
            transfers += stream.url
            if ("c=VISIONOS" in stream.url) throw MediaAccessFailure(403)
        }

        assertEquals(vrUrl, chosen.url)
        assertEquals(listOf(visionUrl, vrUrl), transfers)
        assertEquals(listOf(emptySet(), setOf(YouTubeClientProfile.VISIONOS)), seenExcludedClients)
        assertTrue("Switching client must not exclude itag=251 from ANDROID_VR", seenExcludedIds[1].isEmpty())

        // Verify YouTubeMediaResolver skips VISIONOS and VISIONOS_MUSIC when VISIONOS is excluded.
        val requestedProfiles = mutableListOf<String>()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { request ->
            val buf = okio.Buffer()
            request.body?.writeTo(buf)
            val client = JSONObject(buf.readUtf8()).getJSONObject("context").getJSONObject("client").getString("clientName")
            requestedProfiles += "${request.url.host}:$client"
            200 to """
                {
                  "responseContext": {"visitorData": "Cg1URVNUX1ZJU0lUT1I="},
                  "playabilityStatus": {"status": "OK"},
                  "streamingData": {
                    "adaptiveFormats": [
                      {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "url": "$vrUrl"}
                    ]
                  }
                }
            """.trimIndent()
        }) { nowMs }
        val resolved = resolver.resolveCandidates(ytTrack, excludedClients = setOf(YouTubeClientProfile.VISIONOS))
        assertEquals(listOf(vrUrl), resolved.map(ResolvedStream::url))
        assertEquals(listOf("www.youtube.com:IOS"), requestedProfiles)
    }

    @Test
    fun `d02 CDN 403 across all YouTube client profiles terminates bounded without infinite loop`() = runBlocking {
        val attempts = mutableListOf<String>()
        val coordinator = makeCoordinator(
            resolveYouTubeCandidatesWithClients = { _, _, _, excludedClients ->
                val next = listOf(
                    YouTubeClientProfile.VISIONOS to "VISIONOS",
                    YouTubeClientProfile.ANDROID_VR to "ANDROID_VR",
                    YouTubeClientProfile.IOS to "IOS",
                    YouTubeClientProfile.ANDROID_MUSIC to "ANDROID_MUSIC",
                ).firstOrNull { it.first !in excludedClients }
                if (next == null) emptyList()
                else listOf(
                    ResolvedStream(
                        "https://rr1---sn.googlevideo.com/videoplayback?id=o-${next.second}&itag=251&lmt=10&clen=1000&c=${next.second}&expire=2000000000",
                        "audio/webm",
                        nowMs + 600_000L,
                    )
                )
            },
        )
        runCatching {
            coordinator.resolveDownload(
                track = ytTrack,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
                rememberFallback = false,
            ) { stream ->
                attempts += stream.url
                throw MediaAccessFailure(403)
            }
        }
        assertEquals(StreamResolutionCoordinator.MAX_YOUTUBE_FORMAT_ATTEMPTS, attempts.size)
        assertEquals(4, attempts.distinct().size)
    }

    // -------------------------------------------------------------------------
    // [D-07] & [D-08] Mid-transfer progress preservation & queue refresh dedup
    // -------------------------------------------------------------------------

    @Test
    fun `d07 direct YouTube IO or 5xx after progress is rethrown without wiping partial bytes`() = runBlocking {
        val itag1 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-A&itag=251&lmt=1&clen=1000&expire=2000000000", "audio/webm")
        val itag2 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-B&itag=140&lmt=1&clen=900&expire=2000000000", "audio/mp4")
        val cleaned = mutableListOf<String>()
        val tried = mutableListOf<String>()
        var progressed = false
        val networkDrop = IOException("Connection reset at 75%")

        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ -> listOf(itag1, itag2) },
        )

        val err = runCatching {
            coordinator.resolveDownload(
                track = ytTrack,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
                rememberFallback = false,
                hasTransferProgress = { progressed },
                beforeTransfer = { progressed = false },
                cleanupFailedFormat = { cleaned += it.url },
            ) { stream ->
                tried += stream.url
                progressed = true
                throw networkDrop
            }
        }.exceptionOrNull()

        assertSame(networkDrop, err)
        assertEquals(listOf(itag1.url), tried)
        assertTrue("Partial bytes must not be cleaned up on mid-transfer IO drop", cleaned.isEmpty())
    }

    @Test
    fun `d08 mid-transfer refresh replaces stale queue URLs by identity and preserves bytes on empty refresh`() = runBlocking {
        // Case 1: Fresh URL for itag=140 replaces stale itag=140 in queue instead of sitting behind it.
        val stale251 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-S1&itag=251&lmt=1&clen=1000&sig=stale1", "audio/webm")
        val stale140 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-S2&itag=140&lmt=1&clen=900&sig=stale2", "audio/mp4")
        val fresh140 = ResolvedStream("https://rr2---sn.googlevideo.com/videoplayback?id=o-F2&itag=140&lmt=1&clen=900&sig=fresh2", "audio/mp4")
        var calls = 0
        val tried = mutableListOf<String>()
        var progressed = false
        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ ->
                calls++
                if (calls == 1) listOf(stale251, stale140) else listOf(fresh140)
            },
        )
        val chosen = coordinator.resolveDownload(
            track = ytTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
            rememberFallback = false,
            hasTransferProgress = { progressed },
            beforeTransfer = { progressed = false },
        ) { stream ->
            tried += stream.url
            if (stream.url == stale251.url) {
                progressed = true
                throw MediaAccessFailure(403)
            }
            if ("sig=stale" in stream.url) throw MediaAccessFailure(403)
        }
        assertEquals(fresh140.url, chosen.url)
        assertEquals("Stale itag=140 must be replaced by fresh itag=140", listOf(stale251.url, fresh140.url), tried)

        // Case 2: Empty refresh result preserves partial bytes (does NOT call cleanupFailedFormat).
        val cleaned = mutableListOf<String>()
        var emptyCalls = 0
        progressed = false
        val emptyRefreshCoordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ ->
                emptyCalls++
                if (emptyCalls == 1) listOf(stale251, stale140) else emptyList()
            },
        )
        val err = runCatching {
            emptyRefreshCoordinator.resolveDownload(
                track = ytTrack,
                canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
                rememberFallback = false,
                hasTransferProgress = { progressed },
                beforeTransfer = { progressed = false },
                cleanupFailedFormat = { cleaned += it.url },
            ) {
                progressed = true
                throw MediaAccessFailure(403)
            }
        }.exceptionOrNull()
        assertTrue(err is MediaAccessFailure)
        assertTrue("Empty refresh must NOT wipe partial bytes: $cleaned", cleaned.isEmpty())
    }

    // -------------------------------------------------------------------------
    // [D-09] tryCachedYouTube: alreadyRefreshed, exhausted target dedup
    // -------------------------------------------------------------------------

    @Test
    fun `d09 tryCachedYouTube keeps mid-transfer refresh after 0-byte cache 403 and avoids repeating dead mapping`() = runBlocking {
        // Part 1: 0-byte 403 on cached URL must pass alreadyRefreshed=false so real transfer still gets 1 mid-transfer refresh.
        val cachedUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-C1&itag=251&lmt=10&clen=5000&sig=old"
        val firstFresh = "https://rr1---sn.googlevideo.com/videoplayback?id=o-F1&itag=251&lmt=10&clen=5000&sig=fresh1"
        val secondFresh = "https://rr2---sn.googlevideo.com/videoplayback?id=o-F2&itag=251&lmt=10&clen=5000&sig=fresh2"
        var resolveCalls = 0
        var progressed = false
        val transfers = mutableListOf<String>()
        val coordinator = makeCoordinator(
            freshStream = { ResolvedStream(cachedUrl, "audio/webm", nowMs + 600_000L) },
            resolveYouTubeCandidates = { _, _, _ ->
                resolveCalls++
                listOf(
                    ResolvedStream(if (resolveCalls == 1) firstFresh else secondFresh, "audio/webm", nowMs + 600_000L)
                )
            },
        )
        val result = coordinator.resolveDownload(
            track = ytTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
            rememberFallback = false,
            hasTransferProgress = { progressed },
            beforeTransfer = { progressed = false },
        ) { stream ->
            transfers += stream.url
            when (stream.url) {
                cachedUrl -> throw MediaAccessFailure(403) // 0 bytes!
                firstFresh -> {
                    progressed = true
                    throw MediaAccessFailure(403) // mid-transfer expiry -> needs refresh!
                }
            }
        }
        assertEquals(secondFresh, result.url)
        assertEquals(listOf(cachedUrl, firstFresh, secondFresh), transfers)
        assertEquals(2, resolveCalls)

        // Part 2: Exhausted fallback mapping in tryCachedYouTube is NOT retried by tryMatchedSource("youtube").
        val deadYt = ytTrack.copy(id = "youtube:DEADVIDEO01", sourceId = "DEADVIDEO01")
        val freshYt = ytTrack.copy(id = "youtube:GOODVIDEO02", sourceId = "GOODVIDEO02")
        val mapping = ProviderMapping(spotifyTrack.id, "youtube", deadYt.sourceId, deadYt.title, deadYt.artist, "", deadYt.durationMs)
        val resolvedVideoIds = mutableListOf<String>()
        val goodUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-GOOD&itag=140&lmt=99&clen=8000"
        val fallbackCoordinator = makeCoordinator(
            freshStream = { ResolvedStream(cachedUrl, "audio/webm", nowMs + 600_000L) },
            providerMappings = { listOf(mapping) },
            searchTracks = { source, _ -> if (source == "youtube") listOf(deadYt, freshYt) else emptyList() },
            resolveYouTubeCandidates = { recording, _, _ ->
                resolvedVideoIds += recording.sourceId
                if (recording.sourceId == deadYt.sourceId) {
                    listOf(ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-D&itag=140&lmt=1&clen=100", "audio/mp4"))
                } else {
                    listOf(ResolvedStream(goodUrl, "audio/mp4"))
                }
            },
        )
        val chosen = fallbackCoordinator.resolveDownload(
            track = spotifyTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = true,
        ) { stream ->
            if (stream.url != goodUrl) throw MediaAccessFailure(403)
        }
        assertEquals(goodUrl, chosen.url)
        assertEquals(
            "Dead mapping videoId must only be resolved once (in tryCachedYouTube), not repeated in tryMatchedSource",
            listOf(deadYt.sourceId, freshYt.sourceId),
            resolvedVideoIds,
        )
    }

    // -------------------------------------------------------------------------
    // [D-10] Session id=o-... rotation & legacy offline cache backward compatibility
    // -------------------------------------------------------------------------

    @Test
    fun `d10 id o- rotation preserves identity and legacy pre-Wave3 offline packages remain intact`() {
        val legacyUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-OLDTOKEN&itag=140&mime=audio%2Fmp4&lmt=1700&clen=500000&sig=a"
        val rotatedUrl = "https://rr3---sn.googlevideo.com/videoplayback?id=o-NEWTOKEN&itag=140&mime=audio%2Fmp4&lmt=1700&clen=500000&sig=b"
        assertEquals(mediaIdentity(legacyUrl), mediaIdentity(rotatedUrl))
        assertEquals(downloadCacheKey(ytTrack.id, legacyUrl), downloadCacheKey(ytTrack.id, rotatedUrl))

        // Without lmt+clen, id=o-... is retained to avoid collisions.
        val noTupleA = "https://rr1---sn.googlevideo.com/videoplayback?id=o-OLD&itag=140"
        val noTupleB = "https://rr1---sn.googlevideo.com/videoplayback?id=o-NEW&itag=140"
        assertNotEquals(mediaIdentity(noTupleA), mediaIdentity(noTupleB))

        // Backward compatibility: pre-Wave-3 download stored under key WITH id=o-OLDTOKEN is still intact!
        val cache = InMemoryFileCache()
        val prefix = downloadPrefix(ytTrack.id)
        val oldKey = prefix + mediaIdentity(legacyUrl, stripGoogleVideoSessionId = false)
        val newKey = downloadCacheKey(ytTrack.id, legacyUrl)
        assertNotEquals(oldKey, newKey)

        val audioFile = tempFolder.newFile("legacy-yt.m4a").apply { writeBytes(ByteArray(2048) { 7 }) }
        cache.putComplete(oldKey, audioFile)

        assertEquals(oldKey, resolveExistingCacheKey(cache, prefix, legacyUrl))
        val record = OfflineDownload(
            trackId = ytTrack.id,
            generation = "gen-old",
            state = "complete",
            bytes = 2048L,
            total = 2048L,
            percent = 100f,
            uri = legacyUrl,
            mimeType = "audio/mp4",
        )
        assertTrue(
            "Already-downloaded pre-Wave-3 YouTube file must remain readable without re-downloading",
            isCompletePackageIntactInCache(
                cache = cache,
                record = record,
                readManifestBytes = { null },
                parsePlaylist = { _, _ -> error("progressive") },
            ),
        )
    }

    // -------------------------------------------------------------------------
    // Wave 2/3 contract: Repeated ProgressiveRestartRequiredException without loop
    // -------------------------------------------------------------------------

    @Test
    fun `wave2 contract repeated ProgressiveRestartRequiredException switches format without looping`() = runBlocking {
        val itag1 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-R1&itag=251&lmt=1&clen=1000", "audio/webm")
        val itag2 = ResolvedStream("https://rr1---sn.googlevideo.com/videoplayback?id=o-R2&itag=140&lmt=1&clen=900", "audio/mp4")
        val tried = mutableListOf<String>()
        val cleaned = mutableListOf<String>()
        val coordinator = makeCoordinator(
            resolveYouTubeCandidates = { _, _, _ -> listOf(itag1, itag2) },
        )
        val chosen = coordinator.resolveDownload(
            track = ytTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = true) },
            rememberFallback = false,
            hasTransferProgress = { true },
            cleanupFailedFormat = { cleaned += it.url },
        ) { stream ->
            tried += stream.url
            if (stream.url == itag1.url) throw ProgressiveRestartRequiredException()
        }
        assertEquals(itag2.url, chosen.url)
        assertEquals(listOf(itag1.url, itag2.url), tried)
        assertEquals(listOf(itag1.url), cleaned)
    }

    // -------------------------------------------------------------------------
    // [D-11], [D-12], [D-13], [D-14], [D-23], [D-24], [D-25] SoundCloud & Coordinator
    // -------------------------------------------------------------------------

    @Test
    fun `d11 failed SoundCloud reResolve cleans up partial HLS and falls back to next rendition and YouTube`() = runBlocking {
        val hls = SoundCloudRendition("https://api.soundcloud.com/hls", "application/x-mpegURL", "hls")
        val prog = SoundCloudRendition("https://api.soundcloud.com/prog", null, "progressive")
        val hlsUrl = "https://playback.media-streaming.soundcloud.cloud/r0.m3u8"
        val progUrl = "https://cf-media.sndcdn.com/r1.mp3"
        val cleaned = mutableListOf<String>()
        var progressed = false
        val tried = mutableListOf<String>()

        val coordinator = makeCoordinator(
            resolveSoundCloudRenditions = { _, _ -> listOf(hls, prog) },
            resolveSoundCloudRendition = { r ->
                if (r.protocol == "hls") ResolvedStream(hlsUrl, "application/x-mpegURL", nowMs + 600_000L)
                else ResolvedStream(progUrl, null, nowMs + 600_000L)
            },
            refreshSoundCloudRendition = { _, _, _ -> ResolvedStream("$hlsUrl?refreshed=1", "application/x-mpegURL", nowMs + 600_000L) },
        )

        val chosen = coordinator.resolveDownload(
            track = scTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
            rememberFallback = false,
            hasTransferProgress = { progressed },
            beforeTransfer = { progressed = false },
            cleanupFailedFormat = { cleaned += it.url },
        ) { stream ->
            tried += stream.url
            if (stream.url.startsWith(hlsUrl)) {
                progressed = true
                throw MediaAccessFailure(403)
            }
        }
        assertEquals(progUrl, chosen.url)
        assertTrue("Failed HLS rendition must be cleaned up before switching", hlsUrl in cleaned)
        assertEquals(listOf(hlsUrl, "$hlsUrl?refreshed=1", progUrl), tried)
    }

    @Test
    fun `d11 SoundCloud CDN IO failure on catalogue track falls back to YouTube`() = runBlocking {
        val ytUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-YT&itag=140&lmt=1&clen=5000"
        val hls = SoundCloudRendition("https://api.soundcloud.com/hls", "application/x-mpegURL", "hls")
        val hlsUrl = "https://playback.media-streaming.soundcloud.cloud/r0.m3u8"
        val coordinator = makeCoordinator(
            searchTracks = { source, _ ->
                when (source) {
                    "soundcloud" -> listOf(scTrack)
                    "youtube" -> listOf(ytTrack)
                    else -> emptyList()
                }
            },
            resolveSoundCloudRenditions = { _, _ -> listOf(hls) },
            resolveSoundCloudRendition = { ResolvedStream(hlsUrl, "application/x-mpegURL", nowMs + 600_000L) },
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(ytUrl, "audio/mp4", nowMs + 600_000L)) },
            isNetworkConnected = { true },
        )
        val chosen = coordinator.resolveDownload(
            track = spotifyTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = false,
        ) { stream ->
            if (stream.url == hlsUrl) throw IOException("DPI reset on sndcdn")
        }
        assertEquals(ytUrl, chosen.url)
    }

    @Test
    fun `d12 soundCloudFullAudio rejects HLS audio ogg opus and ranks aac_96 first in dataSaver`() = runBlocking {
        val transcodings = """[
            {"url":"https://api-v2.soundcloud.com/opus","preset":"opus_0_0","quality":"sq","format":{"protocol":"hls","mime_type":"audio/ogg; codecs=\"opus\""}},
            {"url":"https://api-v2.soundcloud.com/aac96","preset":"aac_96k","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
            {"url":"https://api-v2.soundcloud.com/mp3","preset":"mp3_1_0","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mpeg"}},
            {"url":"https://api-v2.soundcloud.com/aac160","preset":"aac_160k","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}}
        ]"""
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(mockSoundCloudJson("""{"id":77,"streamable":true,"media":{"transcodings":$transcodings}}"""), scope)
            val dataSaver = client.renditions(scTrack, quality = "dataSaver", preferHls = true)
            assertTrue("HLS audio/ogg opus_0_0 must be excluded", dataSaver.none { it.endpoint.endsWith("/opus") })
            assertEquals("https://api-v2.soundcloud.com/aac96", dataSaver.first().endpoint)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `d13 reResolve refreshes track_authorization via tracks endpoint without tearing down live client_id`() = runBlocking {
        val scrapes = AtomicInteger(0)
        val mediaAuths = mutableListOf<String?>()
        val liveClientId = "liveClientId00000000000000000001"
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = when {
                request.url.host == "soundcloud.com" -> {
                    scrapes.incrementAndGet()
                    200 to """<script src="https://a-v2.sndcdn.com/assets/main.js"></script>"""
                }
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"$liveClientId""""
                request.url.encodedPath == "/tracks/77" ->
                    200 to """{"id":77,"streamable":true,"track_authorization":"fresh-auth","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/1","quality":"sq","preset":"aac_160k","format":{"protocol":"hls","mime_type":"audio/mp4"}}]}}"""
                request.url.encodedPath == "/media/1" -> {
                    val auth = request.url.queryParameter("track_authorization")
                    mediaAuths += auth
                    if (auth == "stale-auth") 401 to "{}"
                    else 200 to """{"url":"https://cf-media.sndcdn.com/ok.m3u8?Expires=2000000000"}"""
                }
                else -> 404 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val stale = SoundCloudRendition("https://api-v2.soundcloud.com/media/1", "application/x-mpegURL", "hls", "sq", "aac_160k", trackAuthorization = "stale-auth")
            val stream = client.reResolve(scTrack, stale, "high", preferHls = true)
            assertEquals("https://cf-media.sndcdn.com/ok.m3u8?Expires=2000000000", stream.url)
            assertEquals("Must only scrape once (initial), never tear down live client_id on stale auth", 1, scrapes.get())
            assertEquals(listOf("fresh-auth"), mediaAuths)
            assertFalse(client.needsClientId())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `d14 titleReserve is capped to half of remaining budget so primary query is never skipped`() = runBlocking {
        // Verify source invariant + runtime behavior when primary query takes budget after remembered check.
        val queriesSeen = mutableListOf<String>()
        val ytUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-Q&itag=140&lmt=1&clen=5000"
        val coordinator = makeCoordinator(
            searchTracks = { source, query ->
                if (source == "soundcloud") {
                    queriesSeen += query
                    emptyList()
                } else listOf(ytTrack)
            },
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(ytUrl, "audio/mp4")) },
        )
        val chosen = coordinator.resolveDownload(
            track = spotifyTrack,
            canTryNext = { true },
            rememberFallback = false,
        ) {}
        assertEquals(ytUrl, chosen.url)
        assertEquals("Primary Artist+Title query must execute first", "Elektronomia Sky High", queriesSeen.first())
    }

    @Test
    fun `d17 terminal resolve failures delete dead ProviderMapping while transient failures preserve it`() = runBlocking {
        assertTrue(isTerminalResolveFailure(SourceFailure("Not found", 404)))
        assertTrue(isTerminalResolveFailure(SourceFailure("Gone", 410)))
        assertTrue(isTerminalResolveFailure(DeterministicAudioDefect("Wrong duration")))
        assertTrue(isTerminalResolveFailure(TerminalRecordingFailure("SoundCloud предоставляет только превью этой записи")))
        assertTrue(isTerminalResolveFailure(SourceFailure("YouTube: Video unavailable")))
        assertFalse(isTerminalResolveFailure(SourceConnectionFailure("Timeout", IOException())))
        assertFalse(isTerminalResolveFailure(SourceInfrastructureFailure("HTTP 500", 500)))
        assertFalse(isTerminalResolveFailure(YouTubeGuestAudioUnavailable()))
        assertFalse(isTerminalResolveFailure(SourceFailure("Rate limit", 429)))

        val mapping = ProviderMapping(spotifyTrack.id, "soundcloud", "77", scTrack.title, scTrack.artist, "", scTrack.durationMs)
        val deleted = mutableListOf<Triple<String, String, String>>()
        val ytUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-YT&itag=140&lmt=1&clen=5000"
        val coordinator = makeCoordinator(
            providerMappings = { listOf(mapping) },
            deleteProviderMapping = { id, s, sid -> deleted += Triple(id, s, sid) },
            resolveSoundCloudRenditions = { _, _ -> throw TerminalRecordingFailure("SoundCloud предоставляет только превью этой записи") },
            searchTracks = { source, _ -> if (source == "youtube") listOf(ytTrack) else emptyList() },
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(ytUrl, "audio/mp4")) },
        )
        val chosen = coordinator.resolveDownload(
            track = spotifyTrack,
            canTryNext = { true },
            rememberFallback = true,
        ) {}
        assertEquals(ytUrl, chosen.url)
        assertEquals(listOf(Triple(spotifyTrack.id, "soundcloud", "77")), deleted)
    }

    @Test
    fun `d19 InnerTubeClient search uses musicRequest with Songs params and falls back to unfiltered only on empty`() = runBlocking {
        val requests = mutableListOf<Pair<Request, JSONObject>>()
        val songPayload = """
            {"items":[{"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"TW9d8vYrVFQ"},
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sky High"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Elektronomia"},{"text":"•"},{"text":"3:56"}]}}}
                ]
            }}]}
        """.trimIndent()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val buf = okio.Buffer()
            req.body?.writeTo(buf)
            val json = JSONObject(buf.readUtf8())
            requests += req to json
            val body = if (json.optString("query") == "rare" && json.has("params")) "{}" else songPayload
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()

        val client = InnerTubeClient(MusicNetwork(http))
        val hits = client.search("Sky High")
        assertEquals(1, hits.size)
        assertEquals(1, requests.size)
        assertEquals("false", requests[0].first.url.queryParameter("prettyPrint"))
        assertEquals("67", requests[0].first.header("X-YouTube-Client-Name"))
        assertEquals("EgWKAQIIAWoMEA4QChADEAQQCRAF", requests[0].second.optString("params"))

        requests.clear()
        val fallbackHits = client.search("rare")
        assertEquals(1, fallbackHits.size)
        assertEquals("Must issue Songs search first then unfiltered fallback on 0 matches", 2, requests.size)
        assertTrue(requests[0].second.has("params"))
        assertFalse(requests[1].second.has("params"))
    }

    @Test
    fun `d20 archived live VOD with lengthSeconds continues playbackCascade while true live fails immediately`() = runBlocking {
        val archiveTrack = ytTrack.copy(durationMs = 3_600_000L)
        val clients = mutableListOf<String>()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork { request ->
            val buf = okio.Buffer()
            request.body?.writeTo(buf)
            val client = JSONObject(buf.readUtf8()).getJSONObject("context").getJSONObject("client").getString("clientName")
            clients += client
            if (client == "VISIONOS") {
                200 to """
                    {
                      "responseContext": {"visitorData": "Cg1URVNUX1ZJU0lUT1I="},
                      "playabilityStatus": {"status": "OK"},
                      "videoDetails": {"videoId": "TW9d8vYrVFQ", "isLive": false, "isLiveContent": true, "lengthSeconds": "3600"},
                      "streamingData": {"hlsManifestUrl": "https://manifest.googlevideo.com/archive.m3u8"}
                    }
                """.trimIndent()
            } else {
                200 to """
                    {
                      "responseContext": {"visitorData": "Cg1URVNUX1ZJU0lUT1I="},
                      "playabilityStatus": {"status": "OK"},
                      "videoDetails": {"videoId": "TW9d8vYrVFQ", "isLive": false, "isLiveContent": true, "lengthSeconds": "3600"},
                      "streamingData": {
                        "adaptiveFormats": [
                          {"mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "contentLength": "57600000", "url": "https://rr2---sn.googlevideo.com/videoplayback?id=vod&itag=140&c=IOS&expire=2000000000"}
                        ]
                      }
                    }
                """.trimIndent()
            }
        }) { nowMs }

        val resolved = resolver.resolveCandidates(archiveTrack)
        assertEquals(listOf("VISIONOS", "IOS"), clients)
        assertTrue(resolved.single().url.contains("c=IOS"))
    }

    @Test
    fun `d21 and d22 resolver rejects invalid videoId, filters untrusted hosts and surround codecs, and minimizes muxed bitrate`() = runBlocking {
        val networkHits = AtomicInteger(0)
        val payload = """
            {
              "playabilityStatus": {"status": "OK"},
              "streamingData": {
                "adaptiveFormats": [
                  {"mimeType": "audio/mp4; codecs=\"ec-3\"", "bitrate": 384000, "audioChannels": 6, "url": "https://rr1---sn.googlevideo.com/videoplayback?id=1&itag=328&expire=2000000000"},
                  {"mimeType": "audio/mp4; codecs=\"iamf.001\"", "bitrate": 320000, "audioChannels": 2, "url": "https://rr1---sn.googlevideo.com/videoplayback?id=2&itag=774&expire=2000000000"},
                  {"mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "audioChannels": 2, "url": "https://evil.example/videoplayback?id=3&itag=140"},
                  {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "audioChannels": 2, "url": "https://rr1---sn.googlevideo.com/videoplayback?id=4&itag=251&expire=2000000000"}
                ],
                "formats": [
                  {"mimeType": "video/mp4; codecs=\"avc1.64001F, mp4a.40.2\"", "bitrate": 2500000, "audioChannels": 2, "url": "https://rr1---sn.googlevideo.com/videoplayback?id=5&itag=22&expire=2000000000"},
                  {"mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"", "bitrate": 500000, "audioChannels": 2, "url": "https://rr1---sn.googlevideo.com/videoplayback?id=6&itag=18&expire=2000000000"}
                ]
              }
            }
        """.trimIndent()
        val resolver = YouTubeMediaResolver.createForTest(mockYouTubeNetwork {
            networkHits.incrementAndGet()
            200 to payload
        }) { nowMs }

        val badTrack = ytTrack.copy(id = "youtube:unavailable_12345", sourceId = "unavailable_12345")
        assertTrue(runCatching { resolver.resolveCandidates(badTrack) }.exceptionOrNull() is TerminalRecordingFailure)
        assertEquals("Invalid videoId must not perform any HTTP calls", 0, networkHits.get())

        val candidates = resolver.resolveCandidates(ytTrack, quality = "high")
        assertEquals(
            listOf(
                "https://rr1---sn.googlevideo.com/videoplayback?id=4&itag=251&expire=2000000000",
                "https://rr1---sn.googlevideo.com/videoplayback?id=6&itag=18&expire=2000000000",
                "https://rr1---sn.googlevideo.com/videoplayback?id=5&itag=22&expire=2000000000",
            ),
            candidates.map(ResolvedStream::url),
        )
    }

    @Test
    fun `d21 invalidateStreamIfUrl targets exact url and beforeTransfer resets progress before TTL check`() = runBlocking {
        val expiredUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-EXP&itag=251&lmt=1&clen=1000&expire=1"
        val invalidated = mutableListOf<Pair<String, String>>()
        var progressed = true
        val coordinator = makeCoordinator(
            invalidateStreamIfUrl = { k, u -> invalidated += k to u },
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(expiredUrl, "audio/webm", expiresAt = nowMs - 1_000L)) },
        )
        runCatching {
            coordinator.resolveDownload(
                track = ytTrack,
                canTryNext = { true },
                rememberFallback = false,
                hasTransferProgress = { progressed },
                beforeTransfer = { progressed = false },
            ) {}
        }
        assertFalse("beforeTransfer must reset progress before expired TTL check", progressed)
        assertTrue("invalidateStreamIfUrl must be called with exact rejected URL", invalidated.any { it.second == expiredUrl })
    }

    @Test
    fun `d24 SoundCloudClient id converts foreign cancelPending to SourceConnectionFailure and cancels scrape when all waiters leave`() = runBlocking {
        // Part 1: Foreign cancellation from cancelPending() becomes SourceConnectionFailure, not CancellationException.
        run {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = SoundCloudClient(MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
                if (chain.request().url.host == "soundcloud.com") {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("".toResponseBody("text/html".toMediaType())).build()
            }.build()), scope)
            try {
                val job = async { runCatching { client.search("test") } }
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                client.cancelPending()
                release.countDown()
                val err = withTimeout(5_000L) { job.await().exceptionOrNull() }
                assertTrue("Expected SourceConnectionFailure, got $err", err is SourceConnectionFailure)
                assertFalse("Foreign cancellation must not leak CancellationException", err is CancellationException)
            } finally {
                release.countDown()
                scope.cancel()
            }
        }

        // Part 2: Cancelling the sole waiter cancels the underlying scrapeId OkHttp call (ref-count -> 0).
        run {
            val entered = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val client = SoundCloudClient(MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
                if (chain.request().url.host == "soundcloud.com") {
                    entered.countDown()
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (!chain.call().isCanceled() && System.currentTimeMillis() < deadline) {
                        Thread.sleep(15)
                    }
                    if (chain.call().isCanceled()) cancelled.countDown()
                    throw IOException("canceled")
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("".toResponseBody("text/html".toMediaType())).build()
            }.build()), scope)
            try {
                val waiter = async { client.search("wifi-only-cancel") }
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                waiter.cancelAndJoin()
                assertTrue("scrapeId call must be cancelled when waiter ref-count drops to 0", withContext(Dispatchers.IO) { cancelled.await(5, TimeUnit.SECONDS) })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `d25 SoundCloud preview url and duration mismatch rejected, and validateHlsMediaPlaylist rejects SAMPLE-AES`() = runBlocking {
        // SoundCloud preview URL & duration < full_duration
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val previewUrlClient = SoundCloudClient(
                mockSoundCloudJson("""{"id":77,"streamable":true,"policy":"ALLOW","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/preview/hls","format":{"protocol":"hls","mime_type":"audio/mp4"}}]}}"""),
                scope,
            )
            val err1 = runCatching { previewUrlClient.renditions(scTrack, "high") }.exceptionOrNull()
            assertTrue("Expected preview TerminalRecordingFailure, got $err1", err1 is TerminalRecordingFailure && err1.message.orEmpty().contains("превью"))

            val shortDurationClient = SoundCloudClient(
                mockSoundCloudJson("""{"id":77,"streamable":true,"policy":"ALLOW","duration":30000,"full_duration":236000,"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/full","duration":30000,"format":{"protocol":"hls","mime_type":"audio/mp4"}}]}}"""),
                scope,
            )
            val err2 = runCatching { shortDurationClient.renditions(scTrack, "high") }.exceptionOrNull()
            assertTrue("Expected preview TerminalRecordingFailure for duration < full_duration, got $err2", err2 is TerminalRecordingFailure && err2.message.orEmpty().contains("превью"))
        } finally {
            scope.cancel()
        }

        // validateHlsMediaPlaylist: SAMPLE-AES rejected, NONE & AES-128 accepted
        val base = "https://playback.media-streaming.soundcloud.cloud/track/"
        val seg = HlsMediaPlaylist.Segment("seg0.aac", null, "", 5_000_000L, 0, 0L, null, null, null, 0L, C.LENGTH_UNSET.toLong(), false, emptyList())
        val playlist = HlsMediaPlaylist(
            HlsMediaPlaylist.PLAYLIST_TYPE_VOD, base + "index.m3u8", emptyList(), 0L, false, 0L, false, 0, 0L, 7,
            5_000_000L, 0L, false, true, false, null, listOf(seg), emptyList(),
            HlsMediaPlaylist.ServerControl(0L, false, 0L, 0L, false), emptyMap(), emptyList(), null,
        )
        val resolveUrl: (String, String) -> String = { b, r -> URI(b).resolve(r).toString() }

        val sampleAesManifest = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"https://playback.media-streaming.soundcloud.cloud/k\"\n#EXTINF:5.0,\nseg0.aac\n#EXT-X-ENDLIST\n"
        val drmErr = runCatching { validateHlsMediaPlaylist(playlist, "soundcloud", resolveUrl, sampleAesManifest) }.exceptionOrNull()
        assertTrue("SAMPLE-AES must throw DeterministicAudioDefect(DrmProtected), got $drmErr", drmErr is DeterministicAudioDefect)
        assertEquals(streamVerdictMessage(StreamVerdict.DrmProtected), drmErr?.message)

        val aes128Manifest = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://playback.media-streaming.soundcloud.cloud/k\"\n#EXTINF:5.0,\nseg0.aac\n#EXT-X-ENDLIST\n"
        val noneManifest = "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:5.0,\nseg0.aac\n#EXT-X-ENDLIST\n"
        assertEquals(1, validateHlsMediaPlaylist(playlist, "soundcloud", resolveUrl, aes128Manifest).size)
        assertEquals(1, validateHlsMediaPlaylist(playlist, "soundcloud", resolveUrl, noneManifest).size)
    }

    @Test
    fun `d27 recordingQueries uses cleanMatchingTitle to strip Remastered and Explicit tags`() {
        val remastered = Track("spotify:r1", "Bohemian Rhapsody (Remastered 2011) [Explicit]", "Queen", source = "spotify", sourceId = "r1")
        val queries = StreamResolutionCoordinator.recordingQueries(remastered)
        assertEquals("Queen Bohemian Rhapsody", queries.first())
        assertEquals("Bohemian Rhapsody", queries[1])
    }

    @Test
    fun `d23 non-IO resolveSoundCloudRendition failure enables fallback after rendition 0 IO failure`() = runBlocking {
        val r0 = SoundCloudRendition("https://api.soundcloud.com/r0", "application/x-mpegURL", "hls")
        val r1 = SoundCloudRendition("https://api.soundcloud.com/r1", null, "progressive")
        val r0Url = "https://playback.media-streaming.soundcloud.cloud/r0.m3u8"
        val ytUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-FB&itag=140&lmt=1&clen=5000"
        val cleaned = mutableListOf<String>()
        val coordinator = makeCoordinator(
            resolveSoundCloudRenditions = { _, _ -> listOf(r0, r1) },
            resolveSoundCloudRendition = { r ->
                if (r.endpoint.endsWith("/r0")) ResolvedStream(r0Url, "application/x-mpegURL", nowMs + 600_000L)
                else throw SourceFailure("Rendition gone", 404)
            },
            searchTracks = { source, _ -> if (source == "youtube") listOf(ytTrack) else emptyList() },
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(ytUrl, "audio/mp4")) },
        )
        val chosen = coordinator.resolveDownload(
            track = scTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = false) },
            rememberFallback = false,
            cleanupFailedFormat = { cleaned += it.url },
        ) { stream ->
            if (stream.url == r0Url) throw IOException("transient reset")
        }
        assertEquals(ytUrl, chosen.url)
        assertTrue("HLS rendition 0 must be cleaned up on switch", r0Url in cleaned)
    }

    @Test
    fun `d11 vk failed reResolve after progress cleans up and falls back to YouTube`() = runBlocking {
        val vkTrack = Track("vk:-1_10", "Sky High", "Elektronomia", durationMs = 236_000L, source = "vk", sourceId = "-1_10")
        val vkUrl1 = "https://cs1.vkuseraudio.net/v1.mp3"
        val vkUrl2 = "https://cs1.vkuseraudio.net/v2.mp3"
        val ytUrl = "https://rr1---sn.googlevideo.com/videoplayback?id=o-VKFB&itag=140&lmt=1&clen=5000"
        var vkCalls = 0
        var progressed = false
        val cleaned = mutableListOf<String>()
        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "" },
            soundCloudNeedsClientId = { false },
            searchTracks = { source, _ -> if (source == "youtube") listOf(ytTrack) else emptyList() },
            resolveDirect = { _, source, _ ->
                assertEquals("vk", source)
                vkCalls++
                ResolvedStream(if (vkCalls == 1) vkUrl1 else vkUrl2, "audio/mpeg", nowMs + 600_000L)
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { throw AssertionError("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
            now = { nowMs },
            downloadCooldown = DownloadOriginCooldown(now = { nowMs }),
            resolveYouTubeCandidates = { _, _, _ -> listOf(ResolvedStream(ytUrl, "audio/mp4")) },
        )
        val chosen = coordinator.resolveDownload(
            track = vkTrack,
            canTryNext = { canTryAnotherDownloadCandidate(it, madeProgress = progressed) },
            rememberFallback = false,
            hasTransferProgress = { progressed },
            beforeTransfer = { progressed = false },
            cleanupFailedFormat = { cleaned += it.url },
        ) { stream ->
            if (stream.url.startsWith("https://cs1.vkuseraudio.net/")) {
                progressed = true
                throw MediaAccessFailure(403)
            }
        }
        assertEquals(ytUrl, chosen.url)
        assertEquals(2, vkCalls)
        assertTrue(vkUrl1 in cleaned)
    }

    @Test
    fun `d11 d21 d23 d25 TrackDownloadWorker source contracts for delta progress, HLS cleanup, and early HLS duration check`() {
        var root: File? = File("").absoluteFile
        var src: String? = null
        while (root != null) {
            val file = File(root, "src/main/java/ru/nedotify/app/downloads/TrackDownloadWorker.kt")
            if (file.isFile) {
                src = file.readText()
                break
            }
            root = root.parentFile
        }
        val worker = checkNotNull(src) { "TrackDownloadWorker.kt not found" }
        assertTrue("Progressive must measure delta bytesBefore", worker.contains("downloads.storage.cachedBytes(key) > bytesBefore"))
        assertTrue("HLS must measure delta mediaBytesBefore", worker.contains("mediaBytesAfter > mediaBytesBefore"))
        assertTrue("beforeTransfer must reset transferMadeProgress", worker.contains("beforeTransfer = {\n                        transferMadeProgress = false"))
        assertTrue("cleanupFailedFormat must clean up HLS packages", worker.contains("downloads.storage.removeHlsPackageResources(trackId, pack)"))
        val afterVerifyVod = worker.substringAfter("storage.verifyVod(")
        val earlyDurationIdx = afterVerifyVod.indexOf("audioDurationDefect(track.durationMs, pack.durationUs / 1_000L)")
        val transferAssetIdx = afterVerifyVod.indexOf("transferAsset(pack.url")
        assertTrue("HLS audioDurationDefect must run after verifyVod and before transferAsset", earlyDurationIdx in 0 until transferAssetIdx)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun makeCoordinator(
        searchTracks: suspend (String, String) -> List<Track> = { _, _ -> emptyList() },
        resolveSoundCloudRenditions: suspend (Track, String) -> List<SoundCloudRendition> = { _, _ -> emptyList() },
        resolveSoundCloudRendition: suspend (SoundCloudRendition) -> ResolvedStream = { throw AssertionError("unexpected SC resolve") },
        refreshSoundCloudRendition: (suspend (Track, SoundCloudRendition, String) -> ResolvedStream)? = null,
        providerMappings: suspend (String) -> List<ProviderMapping> = { emptyList() },
        deleteProviderMapping: suspend (String, String, String) -> Unit = { _, _, _ -> },
        freshStream: suspend (String) -> ResolvedStream? = { null },
        invalidateStreamIfUrl: (suspend (String, String) -> Unit)? = null,
        resolveYouTubeCandidates: (suspend (Track, String, Set<String>) -> List<ResolvedStream>)? = null,
        resolveYouTubeCandidatesWithClients: (suspend (Track, String, Set<String>, Set<YouTubeClientProfile>) -> List<ResolvedStream>)? = null,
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
        freshStream = freshStream,
        invalidateStream = {},
        now = { nowMs },
        downloadCooldown = DownloadOriginCooldown(now = { nowMs }),
        refreshSoundCloudRendition = refreshSoundCloudRendition,
        resolveYouTubeCandidates = resolveYouTubeCandidates,
        isNetworkConnected = isNetworkConnected,
        invalidateStreamIfUrl = invalidateStreamIfUrl,
        resolveYouTubeCandidatesWithClients = resolveYouTubeCandidatesWithClients,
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

    private fun mockSoundCloudJson(trackJson: String): MusicNetwork =
        MusicNetwork(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val (mime, body) = when (request.url.host to request.url.encodedPath) {
                    "soundcloud.com" to "/" -> "text/html" to """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                    "a-v2.sndcdn.com" to "/assets/player.js" -> "application/javascript" to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                    "api-v2.soundcloud.com" to "/tracks/77" -> "application/json" to trackJson
                    else -> error("Unexpected request: ${request.url}")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody(mime.toMediaType())).build()
            }.build(),
        )

    private class InMemoryFileCache : Cache {
        private val spansByKey = mutableMapOf<String, TreeSet<CacheSpan>>()
        private val metadataByKey = mutableMapOf<String, DefaultContentMetadata>()

        fun putComplete(key: String, file: File) {
            val len = file.length()
            val span = CacheSpan(key, 0L, len, System.currentTimeMillis(), file)
            spansByKey.getOrPut(key) { TreeSet() }.add(span)
            applyContentMetadataMutations(key, ContentMetadataMutations().apply {
                ContentMetadataMutations.setContentLength(this, len)
            })
        }

        override fun getUid(): Long = 0L
        override fun release() = Unit
        override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
        override fun removeListener(key: String, listener: Cache.Listener) = Unit
        override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet(spansByKey[key].orEmpty())
        override fun getKeys(): MutableSet<String> = spansByKey.keys
        override fun getCacheSpace(): Long = spansByKey.values.flatten().sumOf { it.length }
        override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = error("unused")
        override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
        override fun startFile(key: String, position: Long, length: Long): File = error("unused")
        override fun commitFile(file: File, length: Long) = Unit
        override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
        override fun removeResource(key: String) { spansByKey.remove(key); metadataByKey.remove(key) }
        override fun removeSpan(span: CacheSpan) { spansByKey[span.key]?.remove(span) }
        override fun isCached(key: String, position: Long, length: Long): Boolean {
            val spans = spansByKey[key] ?: return false
            val neededEnd = position + length
            var covered = position
            for (span in spans) {
                if (span.position > covered) return false
                covered = maxOf(covered, span.position + span.length)
                if (covered >= neededEnd) return true
            }
            return covered >= neededEnd
        }
        override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
        override fun getCachedBytes(key: String, position: Long, length: Long): Long = spansByKey[key]?.sumOf { it.length } ?: 0L
        override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {
            val base = metadataByKey[key] ?: DefaultContentMetadata.EMPTY
            metadataByKey[key] = base.copyWithMutationsApplied(mutations)
        }
        override fun getContentMetadata(key: String): ContentMetadata = metadataByKey[key] ?: DefaultContentMetadata.EMPTY
    }
}
