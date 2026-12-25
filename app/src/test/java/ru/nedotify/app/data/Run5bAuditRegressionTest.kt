package ru.nedotify.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.nedotify.app.downloads.DownloadCommandLocks
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger

class Run5bAuditRegressionTest {

    // -------------------------------------------------------------------------
    // [MED-01] No AB/BA deadlock between trackLocks and commandLocks
    // -------------------------------------------------------------------------

    @Test
    fun `MED-01 concurrent worker postAction and deleteTrack never deadlock under commandLocks to trackLocks order`(): Unit = runBlocking {
        val commandLocks = DownloadCommandLocks()
        val trackLocks = DownloadCommandLocks()
        val trackId = "youtube:deadlock123"
        val completed = AtomicInteger(0)

        withTimeout(5_000L) {
            val workerJob = async(Dispatchers.Default) {
                repeat(200) {
                    // Worker executes under trackLocks, then runs postAction (commandLocks) strictly outside trackLocks
                    val postAction: suspend () -> Unit = trackLocks.withLock(trackId) {
                        { commandLocks.withLock(trackId) { completed.incrementAndGet() } }
                    }
                    postAction()
                }
            }
            val deleteJob = async(Dispatchers.Default) {
                repeat(200) {
                    // deleteTrack strictly acquires commandLocks -> trackLocks
                    commandLocks.withLock(trackId) {
                        trackLocks.withLock(trackId) {
                            completed.incrementAndGet()
                        }
                    }
                }
            }
            awaitAll(workerJob, deleteJob)
        }
        assertEquals(400, completed.get())

        // Verify production code structure upholds the exact lock hierarchy
        val workerSrc = readMainSource("ru/nedotify/app/downloads/TrackDownloadWorker.kt")
        val executeBody = workerSrc.substringAfter("private suspend fun executeTrack(")
            .substringBefore("private suspend fun cacheTrackArtwork(")
        assertFalse(
            "triggerPendingAudioExport must only be scheduled via postAction, never called directly before return",
            executeBody.contains("downloads.triggerPendingAudioExport(trackId)\n"),
        )
        assertTrue(
            "executeTrack must defer triggerPendingAudioExport to postAction",
            executeBody.contains("postAction = { downloads.triggerPendingAudioExport(trackId) }"),
        )
        assertTrue(
            "executeTrack must defer clearPendingAudioExportOnFailure to postAction",
            executeBody.contains("postAction = { downloads.clearPendingAudioExportOnFailure(trackId, track.title, message) }"),
        )
        val slotBody = workerSrc.substringAfter("private suspend fun runSlotWorker(")
            .substringBefore("private suspend fun executeTrack(")
        val lockStart = slotBody.indexOf("downloads.trackLocks.withLock(trackId)")
        val regPos = slotBody.indexOf("downloads.registerActiveTrackJob(")
        assertTrue("runSlotWorker must register activeTrackJob inside trackLocks.withLock", lockStart >= 0 && regPos > lockStart)

        val downloadsSrc = readMainSource("ru/nedotify/app/downloads/Downloads.kt")
        assertTrue(
            "pendingExportState must not synchronously read SharedPreferences in constructor",
            downloadsSrc.contains("MutableStateFlow<Set<String>>(emptySet())"),
        )
    }

    // -------------------------------------------------------------------------
    // [HIGH-20] Media3-wrapped IOException -> ExecutionException -> MediaAccessFailure(403)
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-20 tryCachedYouTube catches Media3-wrapped 403 when mapping is missing and falls through to matched youtube`(): Unit = runBlocking {
        val nowMs = 1_700_000_000_000L
        val track = Track(
            id = "spotify:track123",
            title = "Midnight City",
            artist = "M83",
            durationMs = 243_000L,
            source = "spotify",
            sourceId = "track123",
        )
        val matchedYt = Track(
            id = "youtube:dX3k_QDnzHE",
            title = "Midnight City",
            artist = "M83",
            durationMs = 243_000L,
            source = "youtube",
            sourceId = "dX3k_QDnzHE",
        )
        val warmUrl = "https://rr1---sn-a.googlevideo.com/videoplayback?id=stale"
        val freshUrl = "https://rr2---sn-b.googlevideo.com/videoplayback?id=fresh"
        val searchCalls = AtomicInteger(0)

        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "" },
            soundCloudNeedsClientId = { false },
            searchTracks = { source, _ ->
                if (source == "youtube") {
                    searchCalls.incrementAndGet()
                    listOf(matchedYt)
                } else emptyList()
            },
            resolveDirect = { candidate, source, _ ->
                assertEquals("youtube", source)
                assertEquals(matchedYt.id, candidate.id)
                ResolvedStream(freshUrl, "audio/mp4", expiresAt = nowMs + 600_000L)
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { throw AssertionError("unused") },
            providerMappings = { emptyList() }, // missingMapping = true
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { ResolvedStream(warmUrl, "audio/mp4", expiresAt = nowMs + 600_000L) },
            invalidateStream = {},
            now = { nowMs },
        )

        val seenUrls = mutableListOf<String>()
        val result = coordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
            hasTransferProgress = { seenUrls.isNotEmpty() },
        ) { stream ->
            seenUrls += stream.url
            if (stream.url == warmUrl) {
                throw IOException("Media3 download failed", ExecutionException(MediaAccessFailure(403)))
            }
        }

        assertEquals(freshUrl, result.url)
        assertEquals(listOf(warmUrl, freshUrl), seenUrls)
        assertEquals(1, searchCalls.get())
    }

    // -------------------------------------------------------------------------
    // [HIGH-11] confirmWaveAudio rejects HTML/JSON 200 on AES-128 HLS & bounds line length
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-11 confirmWaveAudio rejects text_html and application_json for AES-128 HLS and rejects oversized line without newline`(): Unit = runBlocking {
        val aesManifest = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-KEY:METHOD=AES-128,URI="https://cs1.vkuseraudio.com/key"
            #EXTINF:6.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val giantLine = "#EXTM3U" + "A".repeat(20 * 1024)

        var segmentContentType = "text/html; charset=utf-8"
        var segmentBody = "<html>Access Denied</html>"
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                val (type, body) = when (path) {
                    "/aes.m3u8" -> "application/vnd.apple.mpegurl" to aesManifest
                    "/giant.m3u8" -> "application/vnd.apple.mpegurl" to giantLine
                    "/seg0.ts" -> segmentContentType to segmentBody
                    else -> "text/plain" to ""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", type)
                    .body(body.toResponseBody(type.toMediaType()))
                    .build()
            }.build()
        val network = MusicNetwork(mediaHttp = http)

        // 1) AES-128 segment returns 200 text/html error page -> must reject
        assertFalse(
            "text/html error page must not be confirmed as AES-128 audio segment",
            network.confirmWaveAudio(ResolvedStream("https://cs1.vkuseraudio.com/aes.m3u8", "application/x-mpegURL"), "vk"),
        )

        // 2) AES-128 segment returns 200 application/json error -> must reject
        segmentContentType = "application/json"
        segmentBody = """{"error":"expired"}"""
        assertFalse(
            "application/json error must not be confirmed as AES-128 audio segment",
            network.confirmWaveAudio(ResolvedStream("https://cs1.vkuseraudio.com/aes.m3u8", "application/x-mpegURL"), "vk"),
        )

        // 3) Valid binary AES-128 segment -> still confirmed
        segmentContentType = "video/mp2t"
        segmentBody = "encrypted-bytes"
        assertTrue(
            "Valid binary AES-128 segment must still be confirmed",
            network.confirmWaveAudio(ResolvedStream("https://cs1.vkuseraudio.com/aes.m3u8", "application/x-mpegURL"), "vk"),
        )

        // 4) Malformed #EXTM3U with single 20KB line without newline -> must reject safely without OOM
        assertFalse(
            "Oversized manifest line without newline must be rejected safely",
            network.confirmWaveAudio(ResolvedStream("https://cs1.vkuseraudio.com/giant.m3u8", "application/x-mpegURL"), "vk"),
        )
    }

    // -------------------------------------------------------------------------
    // [HIGH-22] Deezer foreground requests do not starve behind background bursts
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-22 foreground deezer request completes immediately while background burst is running and shares 429 cooldown`(): Unit = runBlocking {
        var clock = 10_000L
        val budget = SearchProviderBudget { clock }
        val bgStarted = CompletableDeferred<Unit>()
        val releaseBg = CompletableDeferred<Unit>()

        // Launch 3 slow background requests on "deezer" (capped by background Semaphore(1))
        val bgJobs = (1..3).map { index ->
            async(Dispatchers.Default) {
                budget.request("deezer", timeoutMs = 5_000L, background = true) {
                    bgStarted.complete(Unit)
                    releaseBg.await()
                    "bg-$index"
                }
            }
        }
        withTimeout(2_000L) { bgStarted.await() }

        // While background request holds its background slot, foreground request MUST complete immediately
        val fgResult = withTimeout(1_000L) {
            budget.request("deezer", timeoutMs = 1_000L, background = false) {
                "foreground-ok"
            }
        }
        assertEquals("foreground-ok", fgResult)

        releaseBg.complete(Unit)
        assertEquals(listOf("bg-1", "bg-2", "bg-3"), bgJobs.awaitAll())

        // Shared 429 cooldown: background 429 still cools down foreground
        assertThrows(SourceFailure::class.java) {
            runBlocking {
                budget.request("deezer", background = true) {
                    throw SourceFailure("Quota", 429)
                }
            }
        }
        val fgAfterCooldown = assertThrows(SourceFailure::class.java) {
            runBlocking {
                budget.request("deezer", background = false) { "should-not-run" }
            }
        }
        assertEquals(429, fgAfterCooldown.httpCode)

        // Verify RiffDiscovery has zero unbudgeted repository.search(..., "deezer") calls
        val riffSrc = readMainSource("ru/nedotify/app/data/RiffDiscovery.kt")
        assertTrue("RiffDiscovery search(deezer) must use deezerBudget", riffSrc.contains("\"deezer\" -> deezerBudget.request(\"deezer\""))
        assertTrue("RiffDiscovery moodTagTracks(deezer) must use deezerBudget", riffSrc.contains("deezerBudget.request(\"deezer\", timeoutMs = 6_000L, background = true)"))
    }

    // -------------------------------------------------------------------------
    // [MED-19] Spotify short link non-playlist fast fail & embed same-host locale redirect
    // -------------------------------------------------------------------------

    @Test
    fun `MED-19 spotify short link rejects open_spotify_com non-playlist immediately and fetchSpotifyEmbedHtml follows same-host redirect`(): Unit = runBlocking {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        val hits = AtomicInteger(0)
        val nonPlaylistHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                hits.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://open.spotify.com/track/1111111111111111111111")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }.build()

        val err = assertThrows(SourceFailure::class.java) {
            runBlocking {
                resolveSpotifyShortLinkId(MusicNetwork(http = nonPlaylistHttp), "https://spotify.link/notplaylist".toHttpUrl())
            }
        }
        assertEquals(1, hits.get())
        assertTrue(
            "Expected playlist-specific error, got: ${err.message}",
            err.message.orEmpty().contains("не ведёт на плейлист"),
        )

        // Embed same-host locale redirect: /embed/playlist/<id> -> /intl-ru/embed/playlist/<id>
        val embedHtml = """
            <html><body><script id="__NEXT_DATA__" type="application/json">{
              "props":{"pageProps":{"state":{"data":{"entity":{
                "name":"Locale Embed",
                "coverArt":{"sources":[{"url":"https://i.scdn.co/image/locale1"}]},
                "trackList":[{"uri":"spotify:track:2222222222222222222222","title":"Track 1","subtitle":"Artist 1","duration":190000}]
              }}}}}
            }</script></body></html>
        """.trimIndent()
        val embedRequests = mutableListOf<String>()
        val embedHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                embedRequests += url
                if (url == "https://open.spotify.com/embed/playlist/$id") {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://open.spotify.com/intl-ru/embed/playlist/$id")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(embedHtml.toResponseBody("text/html".toMediaType()))
                        .build()
                }
            }.build()

        val fetched = fetchSpotifyEmbedHtml(embedHttp, id)
        assertEquals(
            listOf(
                "https://open.spotify.com/embed/playlist/$id",
                "https://open.spotify.com/intl-ru/embed/playlist/$id",
            ),
            embedRequests,
        )
        val preview = parseSpotifyEmbed(fetched)
        assertEquals("Locale Embed", preview.title)
        assertEquals("https://i.scdn.co/image/locale1", preview.coverUrl)

        // Foreign host embed redirect must be rejected
        val evilEmbedHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://evil.example/embed/playlist/$id")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }.build()
        assertThrows(SourceFailure::class.java) {
            runBlocking { fetchSpotifyEmbedHtml(evilEmbedHttp, id) }
        }
    }

    // -------------------------------------------------------------------------
    // [MED-08] & [MED-13] minors: "(Remastered)" blank-guard & scrapeId network IOException
    // -------------------------------------------------------------------------

    @Test
    fun `MED-08 catalog matcher preserves non-blank title for standalone Remastered titles`() {
        assertEquals("(Remastered)", CatalogMatcher.cleanMatchingTitle("(Remastered)"))
        assertEquals("[2011 Remaster]", CatalogMatcher.cleanMatchingTitle("[2011 Remaster]"))
        assertEquals("Remastered", CatalogMatcher.cleanMatchingTitle("Remastered"))
        assertEquals("Heroes", CatalogMatcher.cleanMatchingTitle("Heroes (2017 Remaster)"))
    }

    @Test
    fun `MED-13 soundcloud scrapeId throws transient SourceConnectionFailure when all script fetches fail with IOException`(): Unit = runBlocking {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url == "https://soundcloud.com/") {
                    val html = """<html><script src="https://a-v2.sndcdn.com/assets/1-abc.js"></script></html>"""
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(html.toResponseBody("text/html".toMediaType()))
                        .build()
                } else {
                    throw IOException("connection reset")
                }
            }.build()
        val client = SoundCloudClient(MusicNetwork(http = http))
        var caught: Throwable? = null
        try {
            client.search("daft punk")
        } catch (t: Throwable) {
            caught = t
        }
        assertNotNull(caught)
        assertTrue("Expected transient SourceConnectionFailure, got: $caught", caught is SourceConnectionFailure)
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
