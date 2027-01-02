package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WaveRankingTest {
    private val now = 100_000_000L
    private val ready = WavePlaybackRoute("fixture", Long.MAX_VALUE, true)
    private val verified = ready.copy(ready = false)

    @Test fun threeHundredTransitionsMaintainClusterWindowAndArtistGapAcrossRefills() = runTest {
        val config = WaveRankingConfig()
        val blocked = 1L
        val tracks = (1..180).map { i ->
            candidate(i.toLong(), "artist-${i % 24}", taste = (i % 10) / 10.0, affinity = (i % 11) / 11.0)
        } + candidate(blocked, "artist-1", id = "another-upload", taste = 1.0, affinity = 1.0)
        suspend fun run(): List<Long> {
            val history = mutableListOf<WaveExposure>()
            val queue = ArrayDeque<WaveCandidate>()
            val batch = WaveBatch(WaveRanking(config, Random(20261210)), config, { now + history.size }) { null }
            repeat(300) { index ->
                if (queue.size <= 4) {
                    val state = WaveSelection(history.toList(), queue.map(WaveCandidate::exposure), setOf(blocked))
                    queue.addAll(batch.refill(tracks.take(60), { tracks.subList(60, 120) },
                        { tracks.subList(120, 180) }, { tracks.drop(180) }, state, 8 - queue.size))
                }
                assertTrue("Queue emptied at $index", queue.isNotEmpty())
                val next = queue.removeFirst()
                assertFalse(history.takeLast(100).any { it.recordingId == next.recordingId })
                assertFalse(history.takeLast(3).any { it.artistKey == next.artistKey })
                assertNotEquals(blocked, next.recordingId)
                history += next.exposure()
            }
            return history.map { it.recordingId }
        }
        assertEquals(run(), run())
    }

    @Test fun configuredReadinessBreaksTiesAndOnlyCurrentConfirmedRoutesQualify() {
        val rows = listOf(
            candidate(1, "a", route = verified, taste = 1.0),
            candidate(2, "b"),
            candidate(3, "c", route = null, taste = 1.0, affinity = 1.0),
            candidate(4, "d", route = ready.copy(validUntilMs = now), affinity = 1.0),
        )
        val low = WaveRankingConfig(tieJitter = 0.0, readinessWeight = 0.0)
        val high = low.copy(readinessWeight = 1.0)
        assertEquals(listOf(1L, 2L), WaveRanking(low, Random(1)).next(rows, WaveSelection(), now, 4).map { it.recordingId })
        assertEquals(listOf(2L, 1L), WaveRanking(high, Random(1)).next(rows, WaveSelection(), now, 4).map { it.recordingId })
    }

    @Test fun sessionWeightsDecayEarlySkipUsesThresholdAndWindowStaysStrict() {
        val config = WaveRankingConfig(tieJitter = 0.0, sessionWeight = 1.0, readinessWeight = 0.0)
        val ranker = WaveRanking(config, Random(1))
        val rows = listOf(candidate(1, "a", affinity = 0.8), candidate(2, "b"))
        fun order(age: Long, kind: WaveEventKind, listened: Long? = null) =
            ranker.next(rows, WaveSelection(feedback = listOf(WaveFeedback(2, "b", kind, now - age, listened))), now, 2)
                .map { it.recordingId }
        assertEquals(listOf(2L, 1L), order(0, WaveEventKind.LIKE))
        assertEquals(listOf(1L, 2L), order(10 * config.sessionHalfLifeMs, WaveEventKind.LIKE))
        assertEquals(listOf(1L), order(0, WaveEventKind.EARLY_SKIP, 2_000))
        assertEquals(listOf(1L, 2L), order(0, WaveEventKind.EARLY_SKIP, config.maximumEarlySkipMs))
        val history = listOf(rows[1].exposure(), WaveExposure(9, "c"), WaveExposure(8, "d"), rows[0].exposure())
        val state = WaveSelection(history = history)
        assertTrue(ranker.next(rows, state, now, 1).isEmpty())
        val shorterWindow = config.copy(recordingWindow = 3)
        assertEquals(2L, WaveRanking(shorterWindow, Random(1)).next(rows, state, now, 1).single().recordingId)
    }

    @Test fun mmrAndPreferredGapUseConfiguredDiversity() {
        val row1 = candidate(1, "a", affinity = 0.6).copy(relatedArtists = setOf("seed-x"))
        val row2 = candidate(2, "b", affinity = 0.2).copy(relatedArtists = setOf("seed-y"))
        val history = listOf(WaveExposure(9, "c", setOf("seed-x")))
        val state = WaveSelection(history = history)
        val config = WaveRankingConfig(tieJitter = 0.0, readinessWeight = 0.0)
        assertEquals(2L, WaveRanking(config, Random(1)).next(listOf(row1, row2), state, now, 1).single().recordingId)
        assertEquals(1L, WaveRanking(config.copy(mmrRelevance = 1.0), Random(1))
            .next(listOf(row1, row2), state, now, 1).single().recordingId)
        val recent = WaveSelection(history = listOf(WaveExposure(9, "a"), WaveExposure(8, "c"),
            WaveExposure(7, "d"), WaveExposure(6, "e")))
        assertEquals(2L, WaveRanking(config.copy(mmrRelevance = 1.0), Random(1))
            .next(listOf(row1, row2), recent, now, 1).single().recordingId)
    }

    @Test fun batchUsesParallelCatalogsAndOnlyAdmitsVerifiedOrAlreadyResolvedRoutes() = runTest {
        val config = WaveRankingConfig(maximumRouteChecks = 2, tieJitter = 0.0)
        val checked = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val deezerRunning = CompletableDeferred<Unit>()
        val batch = WaveBatch(WaveRanking(config, Random(1)), config, { now }) { track ->
            checked += track.id
            ready.takeIf { track.id == "4" }
        }
        val result = batch.refill(
            cachedAndLocal = listOf(candidate(1, "a")),
            listenBrainz = {
                started.complete(Unit)
                deezerRunning.await()
                listOf(candidate(2, "b", route = null, affinity = 1.0))
            },
            deezer = {
                started.await()
                deezerRunning.complete(Unit)
                listOf(candidate(3, "c", route = null))
            },
            reserve = { listOf(candidate(4, "d", route = null), candidate(5, "e", route = null)) },
            selection = WaveSelection(history = listOf(WaveExposure(3, "c")), blocked = setOf(5)),
            limit = 3,
        )
        assertEquals(listOf("2", "4"), checked)
        assertEquals(listOf(1L, 4L), result.map { it.recordingId })
    }

    @Test fun startupUsesReadyTracksWithoutRequestingCatalogs() = runTest {
        val config = WaveRankingConfig(tieJitter = 0.0)
        val batch = WaveBatch(WaveRanking(config, Random(1)), config, { now }) { error("Unexpected route probe") }
        val result = withTimeout(1_000) {
            batch.refill(listOf(candidate(1, "a"), candidate(2, "b")), { awaitCancellation() },
                { awaitCancellation() }, { awaitCancellation() }, WaveSelection(), 2, startWhenReady = true)
        }
        assertEquals(setOf(1L, 2L), result.map { it.recordingId }.toSet())
    }

    @Test fun startupUsesTheFirstTwoVerifiedRoutesWhileOtherRequestsArePending() = runTest {
        val config = WaveRankingConfig(tieJitter = 0.0)
        val canceledProbe = CompletableDeferred<Unit>()
        val batch = WaveBatch(WaveRanking(config, Random(1)), config, { now }) { track ->
            if (track.id == "4") try { awaitCancellation() } finally { canceledProbe.complete(Unit) }
            delay(100)
            ready
        }
        val result = withTimeout(1_000) {
            batch.refill(emptyList(), { awaitCancellation() },
                { listOf(candidate(2, "b", route = null), candidate(3, "c", route = null), candidate(4, "d", route = null)) },
                { awaitCancellation() }, WaveSelection(), 2, startWhenReady = true)
        }
        assertEquals(setOf(2L, 3L), result.map { it.recordingId }.toSet())
        assertTrue(canceledProbe.isCompleted)
    }

    @Test fun audioProbeUsesRangeForProgressiveAndConfirmsFmp4Aes128AndWebm() = runBlocking {
        val requests = mutableListOf<Pair<String, String?>>()
        val fmp4Init = byteArrayOf(0, 0, 0, 24, 's'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val webmHeader = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0, 0, 0, 0)
        val encryptedSeg = byteArrayOf(0x55, 0x11, 0x22, 0x33, 0x44, 0x66, 0x77, 0x88.toByte())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requests += path to request.header("Range")
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            when (path) {
                "/denied" -> response.code(403).body("Denied".toResponseBody())
                "/playlist.m3u8" -> response.code(200).request(request.newBuilder()
                    .url("https://cf-media.sndcdn.com/redirected/list.m3u8").build())
                    .body("#EXTM3U\n#EXTINF:5,\nsegment.aac\n".toResponseBody())
                "/redirected/segment.aac" -> response.code(200).body("ID3media".toResponseBody())
                "/fmp4.m3u8" -> response.code(200)
                    .body("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:5,\nseg.m4s\n".toResponseBody())
                "/init.mp4" -> response.code(200).body(fmp4Init.toResponseBody())
                "/aes.m3u8" -> response.code(200)
                    .body("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5,\nseg.ts\n".toResponseBody())
                "/seg.ts" -> response.code(200).body(encryptedSeg.toResponseBody())
                "/audio.webm" -> response.code(200).body(webmHeader.toResponseBody())
                else -> response.code(200).body("<html>error</html>".toResponseBody())
            }.build()
        }.build()
        val network = MusicNetwork(mediaHttp = client)
        fun stream(path: String) = ResolvedStream("https://cf-media.sndcdn.com/$path")
        val failure = runCatching { network.confirmWaveAudio(stream("denied"), "soundcloud") }.exceptionOrNull()
        assertEquals(403, (failure as? SourceFailure)?.httpCode)
        assertFalse(network.confirmWaveAudio(stream("html"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(stream("playlist.m3u8"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(stream("fmp4.m3u8"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(stream("aes.m3u8"), "soundcloud"))
        assertTrue(network.confirmWaveAudio(stream("audio.webm"), "soundcloud"))
        assertEquals(
            listOf(
                "/denied" to "bytes=0-4095",
                "/html" to "bytes=0-4095",
                "/playlist.m3u8" to null,
                "/redirected/segment.aac" to "bytes=0-4095",
                "/fmp4.m3u8" to null,
                "/init.mp4" to "bytes=0-4095",
                "/aes.m3u8" to null,
                "/seg.ts" to "bytes=0-4095",
                "/audio.webm" to "bytes=0-4095",
            ),
            requests,
        )
    }

    @Test fun confirmWaveAudioRejectsYouTubeStreamThatReturns403PastOpeningWindow() = runBlocking {
        val totalBytes = 4_945_400L
        val webmHeader = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0, 0, 0, 0)
        val seenRanges = mutableListOf<Pair<String, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val clientTag = request.url.queryParameter("c").orEmpty()
            val range = request.header("Range")
            seenRanges += clientTag to range
            val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
            val end = range?.substringAfter('-')?.toLongOrNull() ?: (totalBytes - 1L)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
            if (clientTag == "IOS" && start >= 1_310_720L) {
                response.code(403).body("Forbidden".toResponseBody())
            } else {
                val payload = if (start == 0L) webmHeader else byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
                response.code(206)
                    .header("Content-Type", "audio/webm")
                    .header("Content-Range", "bytes $start-$end/$totalBytes")
                    .body(payload.toResponseBody())
            }.build()
        }.build()
        val network = MusicNetwork(mediaHttp = client)

        val iosUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=IDu3_PvS3NU&itag=251&c=IOS"
        val iosResult = runCatching { network.confirmWaveAudio(ResolvedStream(iosUrl, "audio/webm"), "youtube") }
        val iosRejected = iosResult.isFailure || iosResult.getOrNull() == false
        assertTrue("Truncated c=IOS stream must be rejected before entering My Wave", iosRejected)

        val visionOsUrl = "https://rr1---sn-test.googlevideo.com/videoplayback?id=IDu3_PvS3NU&itag=251&c=VISIONOS"
        assertTrue(network.confirmWaveAudio(ResolvedStream(visionOsUrl, "audio/webm"), "youtube"))
        assertTrue(
            "Tail range probe must be sent for large progressive YouTube streams",
            seenRanges.any { (clientTag, range) -> clientTag == "VISIONOS" && range == "bytes=4941304-4945399" },
        )
    }

    @Test fun networkRefillKeepsRoomForOtherArtistsAndSkipsDeniedRoutes() = runTest {
        val config = WaveRankingConfig(tieJitter = 0.0)
        val probes = mutableListOf<String>()
        val candidates = (10L..20L).map { candidate(it, "current", route = null, affinity = 1.0) } +
            listOf(candidate(21, "other", route = null), candidate(22, "another", route = null),
                candidate(23, "third", route = null))
        val batch = WaveBatch(WaveRanking(config, Random(1)), config, { now }) { track ->
            probes += track.id
            ready.takeUnless { track.id == "21" }
        }
        val queued = batch.refill(emptyList(), { candidates }, { emptyList() }, { emptyList() },
            WaveSelection(history = listOf(WaveExposure(1, "current"))), 2)
        assertEquals(listOf("21", "22", "23"), probes)
        assertEquals(listOf(22L, 23L), queued.map { it.recordingId })
    }

    @Test fun opensWithDiscoveryThenAdmitsPositiveFamiliarTracks() {
        val config = WaveRankingConfig(tieJitter = 0.0)
        val familiar = (1L..8L).map { candidate(it, "familiar-$it", taste = 1.0, affinity = 1.0).copy(familiar = true, returnReason = "В избранном") }
        val new = (11L..16L).map { candidate(it, "new-$it", route = verified) }
        val ranked = WaveRanking(config, Random(1)).next(familiar + new, WaveSelection(), now, 8)
        assertFalse(ranked.first().familiar)
        assertEquals(new.map { it.recordingId }, ranked.filterNot { it.familiar }.map { it.recordingId })
        assertEquals(2, ranked.count { it.familiar })
        assertTrue(ranked.take(5).any { it.familiar })
    }

    private fun candidate(
        cluster: Long,
        artist: String,
        route: WavePlaybackRoute? = ready,
        id: String = cluster.toString(),
        taste: Double = 0.0,
        affinity: Double = 0.0,
    ) = WaveCandidate(cluster, artist, Track(id, "track-$id", artist = artist, source = "fixture"),
        taste, affinity, route)
}
