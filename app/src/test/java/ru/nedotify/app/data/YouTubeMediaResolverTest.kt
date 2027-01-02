package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.downloads.StreamVerdict
import ru.nedotify.app.downloads.streamVerdictMessage
import java.util.concurrent.atomic.AtomicInteger

class YouTubeMediaResolverTest {
    private val sampleTrack = Track("youtube:TW9d8vYrVFQ", "Sky High", "Elektronomia",
        durationMs = 236_000, source = "youtube", sourceId = "TW9d8vYrVFQ")

    private fun resolverNetwork(handler: (Request) -> Pair<Int, String>): MusicNetwork =
        MusicNetwork(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val (code, body) = handler(request)
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Fixture")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
        )

    private fun requestJson(request: Request): JSONObject {
        val buffer = okio.Buffer()
        request.body?.writeTo(buffer)
        return JSONObject(buffer.readUtf8())
    }

    @Test
    fun primaryRequestAlignsHeadersWithClientProfileAndDoesNotSendChromeUaForAndroid() = runBlocking {
        var capturedUa: String? = null
        var capturedClientNameHeader: String? = null
        var capturedClientVersionHeader: String? = null
        var capturedBodyClientName: String? = null
        var capturedReferer: String? = null

        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to "{}"
            }
            capturedUa = request.header("User-Agent")
            capturedClientNameHeader = request.header("X-YouTube-Client-Name")
            capturedClientVersionHeader = request.header("X-YouTube-Client-Version")
            capturedReferer = request.header("Referer")
            capturedBodyClientName = requestJson(request)
                .getJSONObject("context")
                .getJSONObject("client")
                .getString("clientName")
            200 to """
                {
                  "responseContext": {"visitorData": "CgtWRl9WSVNJVE9SXzE%3D"},
                  "playabilityStatus": {"status": "OK"},
                  "streamingData": {
                    "adaptiveFormats": [
                      {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 132000, "url": "https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=VISIONOS&expire=2000000000"}
                    ]
                  }
                }
            """.trimIndent()
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("c=VISIONOS"))
        assertEquals("VISIONOS", capturedBodyClientName)
        assertEquals(YouTubeClientProfile.VISIONOS.userAgent, capturedUa)
        assertEquals(YouTubeClientProfile.VISIONOS.clientHeaderId, capturedClientNameHeader)
        assertEquals(YouTubeClientProfile.VISIONOS.clientVersion, capturedClientVersionHeader)
        assertNull(capturedReferer)
        assertNotEquals(MediaUrlPolicy.USER_AGENT, capturedUa)
    }

    @Test
    fun cascadesClientProfilesAndCachesVisitorDataWithTtl() = runBlocking {
        var clockMs = 1_000L
        val calls = mutableListOf<Triple<String, String?, String?>>()
        var visitorFetches = 0
        var allowPrimary = false
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                visitorFetches++
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"}}"""
            }
            val body = requestJson(request)
            val client = body.getJSONObject("context").getJSONObject("client")
            val clientName = client.getString("clientName")
            val bodyVisitor = client.optString("visitorData").ifBlank { null }
            val headerVisitor = request.header("X-Goog-Visitor-Id")
            calls += Triple(clientName, bodyVisitor, headerVisitor)

            when (clientName) {
                "VISIONOS" -> {
                    if (!allowPrimary) {
                        200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                    } else {
                        200 to """
                            {
                              "responseContext":{"visitorData":"Cg1TRUNPTkRfVklTSVRPUg=="},
                              "playabilityStatus":{"status":"OK"},
                              "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=2&itag=251&c=VISIONOS&expire=2000000000"}]}
                            }
                        """.trimIndent()
                    }
                }
                "IOS" -> {
                    assertEquals(YouTubeClientProfile.IOS.userAgent, request.header("User-Agent"))
                    assertEquals(YouTubeClientProfile.IOS.clientHeaderId, request.header("X-YouTube-Client-Name"))
                    assertEquals("Cg1GSVJTVF9WSVNJVE9S", bodyVisitor)
                    assertEquals("Cg1GSVJTVF9WSVNJVE9S", headerVisitor)
                    200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                }
                "ANDROID_VR" -> {
                    if (request.url.host == "music.youtube.com") {
                        200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                    } else {
                        200 to """
                            {
                              "responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},
                              "playabilityStatus":{"status":"OK"},
                              "streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","bitrate":128000,"url":"https://rr2---sn-test.googlevideo.com/videoplayback?id=1&itag=140&c=ANDROID_VR&expire=2000000000"}]}
                            }
                        """.trimIndent()
                    }
                }
                else -> error("Unexpected client $clientName")
            }
        }

        val resolver = YouTubeMediaResolver.createForTest(network) { clockMs }
        val first = resolver.resolve(sampleTrack)
        assertTrue(first.url.contains("c=ANDROID_VR"))
        assertEquals(1, visitorFetches)
        assertEquals(listOf("VISIONOS", "IOS", "ANDROID_VR", "ANDROID_VR"), calls.map { it.first })

        // Second call within TTL reuses cached visitorData on the very first request without re-fetching visitor_id.
        allowPrimary = true
        clockMs += 60_000L
        val second = resolver.resolve(sampleTrack)
        assertEquals("https://rr1---sn-test.googlevideo.com/videoplayback?id=2&itag=251&c=VISIONOS&expire=2000000000", second.url)
        assertEquals(1, visitorFetches)
        assertEquals("Cg1GSVJTVF9WSVNJVE9S", calls.last().second)
        assertEquals("Cg1GSVJTVF9WSVNJVE9S", calls.last().third)

        // After 30 minute TTL expires, stale visitorData is cleared before the next request.
        clockMs += 31 * 60_000L
        assertNull(resolver.currentVisitorData())
    }

    @Test
    fun http403OnPrimaryFallsBackAcrossProfilesWithoutFailing() = runBlocking {
        val seenHostsAndClients = mutableListOf<String>()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1IVFRQXzQwM19WSVNJVA=="}}"""
            }
            val client = requestJson(request).getJSONObject("context").getJSONObject("client").getString("clientName")
            seenHostsAndClients += "${request.url.host}:$client"
            when ("${request.url.host}:$client") {
                "www.youtube.com:VISIONOS" -> 403 to "{}"
                "music.youtube.com:VISIONOS" -> 200 to """
                    {
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":140000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=VISIONOS&expire=2000000000"}]}
                    }
                """.trimIndent()
                else -> error("Unexpected request ${request.url.host}:$client")
            }
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("itag=251"))
        assertEquals(listOf("www.youtube.com:VISIONOS", "music.youtube.com:VISIONOS"), seenHostsAndClients)
    }

    @Test
    fun connectionFailureOfFirstClientStillResolvesTheSameVideo() = runBlocking {
        val seen = mutableListOf<String>()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"}}"""
            }
            val payload = requestJson(request)
            assertEquals(sampleTrack.sourceId, payload.getString("videoId"))
            val profile = payload.getJSONObject("context").getJSONObject("client").getString("clientName")
            seen += "${request.url.host}:$profile"
            if (profile == "VISIONOS") throw java.io.IOException("Timeout")
            assertEquals("IOS", profile)
            200 to """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","url":"https://rr1.googlevideo.com/videoplayback?id=recording"}]}}"""
        }
        val resolved = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(resolved.url.contains("id=recording"))
        assertEquals(
            listOf("www.youtube.com:VISIONOS", "music.youtube.com:VISIONOS", "www.youtube.com:IOS"),
            seen,
        )
    }

    @Test
    fun bareLoginRequiredStubStopsAfterSingleRequestForGuestDownloadCompatibility() = runBlocking {
        val calls = AtomicInteger()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to "{}"
            }
            calls.incrementAndGet()
            200 to """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Выполните вход"}}"""
        }
        val error = try {
            YouTubeMediaResolver(network).resolve(sampleTrack)
            null
        } catch (failure: YouTubeGuestAudioUnavailable) {
            failure
        }
        assertNotNull(error)
        assertEquals(1, calls.get())
    }

    @Test
    fun rateLimitedResponseStopsCascadeImmediately() = runBlocking {
        val calls = AtomicInteger()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to "{}"
            }
            calls.incrementAndGet()
            429 to "{}"
        }
        val failure = try {
            YouTubeMediaResolver(network).resolve(sampleTrack)
            null
        } catch (error: SourceFailure) {
            error
        }
        assertEquals(429, failure?.httpCode)
        assertEquals(1, calls.get())
    }

    @Test
    fun rejectsLiveAndUpcomingStreamsAndPermitsCompletedLiveVodArchives() = runBlocking {
        val liveCalls = AtomicInteger()
        val livePayloads = listOf(
            """{"playabilityStatus":{"status":"OK"},"videoDetails":{"isLive":true},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1"}]}}""",
            """{"playabilityStatus":{"status":"OK"},"videoDetails":{"isUpcoming":true},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1"}]}}""",
            """{"playabilityStatus":{"status":"LIVE_STREAM_OFFLINE"},"responseContext":{"visitorData":"Cg1MSVZFX1ZJU0lUT1JfMQ=="}}""",
            """{"playabilityStatus":{"status":"OK"},"videoDetails":{"isLiveContent":true},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1"}]}}""",
            """{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/live.m3u8"}}""",
        )
        for (payload in livePayloads) {
            liveCalls.set(0)
            val resolver = YouTubeMediaResolver(resolverNetwork { request ->
                if (request.url.encodedPath == "/youtubei/v1/visitor_id") return@resolverNetwork 200 to "{}"
                liveCalls.incrementAndGet()
                200 to payload
            })
            val error = try {
                resolver.resolve(sampleTrack)
                null
            } catch (failure: SourceFailure) {
                failure
            }
            assertEquals(streamVerdictMessage(StreamVerdict.Live), error?.message)
            assertEquals(1, liveCalls.get())
        }

        val vodArchive = """
            {
              "playabilityStatus":{"status":"OK"},
              "videoDetails":{"isLive":false,"isLiveContent":true,"lengthSeconds":"3600"},
              "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"contentLength":"57600000","url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=vod&itag=251&expire=2000000000"}]}
            }
        """.trimIndent()
        val resolved = YouTubeMediaResolver(resolverNetwork { 200 to vodArchive })
            .resolve(sampleTrack.copy(durationMs = 3_600_000L))
        assertTrue(resolved.url.contains("id=vod"))
    }

    @Test
    fun high12VodArchiveWithHlsManifestAndBoundedAudioIsNotLiveAndHlsOnlyVodCascades() = runBlocking {
        val vodArchiveWithHls = """
            {
              "playabilityStatus":{"status":"OK"},
              "videoDetails":{"isLive":false,"isLiveContent":true,"lengthSeconds":"3600"},
              "streamingData":{
                "hlsManifestUrl":"https://manifest.googlevideo.com/vod.m3u8",
                "adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"contentLength":"57600000","url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=vod2&itag=251&expire=2000000000"}]
              }
            }
        """.trimIndent()
        val archiveStream = YouTubeMediaResolver(resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") 200 to "{}" else 200 to vodArchiveWithHls
        }).resolve(sampleTrack.copy(durationMs = 3_600_000L))
        assertTrue(archiveStream.url.contains("id=vod2"))

        var attempts = 0
        val cascaded = YouTubeMediaResolver(resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") return@resolverNetwork 200 to "{}"
            attempts++
            if (attempts == 1) {
                200 to """
                    {
                      "responseContext":{"visitorData":"Cg1WT0RfVklTSVRPUg=="},
                      "playabilityStatus":{"status":"OK"},
                      "videoDetails":{"isLive":false,"isUpcoming":false,"isLiveContent":false,"lengthSeconds":"210"},
                      "streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/vod-only.m3u8"}
                    }
                """.trimIndent()
            } else {
                200 to """
                    {
                      "responseContext":{"visitorData":"Cg1WT0RfVklTSVRPUg=="},
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=fallback-vod&itag=140&expire=2000000000"}]}
                    }
                """.trimIndent()
            }
        }).resolve(sampleTrack.copy(durationMs = 210_000L))
        assertTrue(attempts >= 2)
        assertTrue(cascaded.url.contains("id=fallback-vod"))
    }

    @Test
    fun med11CascadeSurvives500404BadJsonWarmsVisitorDataAndTriesAndroidVrYoutube() = runBlocking {
        val seen = mutableListOf<Triple<String, String, String?>>()
        var playerCalls = 0
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1XQVJNRURfVklTSVRPUg=="}}"""
            }
            val body = requestJson(request)
            val clientName = body.getJSONObject("context").getJSONObject("client").getString("clientName")
            seen += Triple(request.url.host, clientName, request.header("X-Goog-Visitor-Id"))
            playerCalls++
            when (playerCalls) {
                1 -> 200 to """{"responseContext":{"visitorData":"Cg1XQVJNRURfVklTSVRPUg=="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                2 -> 200 to """{"responseContext":{"visitorData":"Cg1XQVJNRURfVklTSVRPUg=="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                3 -> 500 to "server error"
                4 -> 200 to "not-json"
                else -> 200 to """
                    {
                      "responseContext":{"visitorData":"Cg1XQVJNRURfVklTSVRPUg=="},
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=survived&itag=251&expire=2000000000"}]}
                    }
                """.trimIndent()
            }
        }
        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("id=survived"))
        assertEquals("Cg1XQVJNRURfVklTSVRPUg==", seen.first().third)
        assertEquals("www.youtube.com", seen[3].first)
        assertEquals("ANDROID_VR", seen[3].second)
    }

    @Test
    fun excludesAutoDubbedAudioAndPrefersOriginalDefaultTrack() = runBlocking {
        val payload = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {"mimeType":"audio/webm; codecs=\"opus\"","bitrate":160000,"audioTrack":{"displayName":"Russian (auto-dubbed)","isAutoDubbed":true,"audioIsDefault":false},"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=dub"},
                  {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128000,"audioTrack":{"displayName":"Spanish","isAutoDubbed":false,"audioIsDefault":false},"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=es"},
                  {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":128000,"audioTrack":{"displayName":"English original","isAutoDubbed":false,"audioIsDefault":true},"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=orig"}
                ]
              }
            }
        """.trimIndent()
        val stream = YouTubeMediaResolver(resolverNetwork { 200 to payload }).resolve(sampleTrack, "high")
        assertTrue(stream.url.contains("id=orig"))
    }

    @Test
    fun ranksOpusEfficiencyOverCloseAacBitrateAndFallsBackToMuxedAudio() = runBlocking {
        val codecCompetition = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":131000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=140"},
                  {"mimeType":"audio/webm; codecs=\"opus\"","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=251"}
                ]
              }
            }
        """.trimIndent()
        val highOpus = YouTubeMediaResolver(resolverNetwork { 200 to codecCompetition }).resolve(sampleTrack, "high")
        assertTrue(highOpus.url.contains("itag=251"))

        val highBitrateAacBeatsLowOpus = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {"mimeType":"audio/webm; codecs=\"opus\"","bitrate":64000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=250"},
                  {"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":256000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=141"}
                ]
              }
            }
        """.trimIndent()
        val resolver = YouTubeMediaResolver(resolverNetwork { 200 to highBitrateAacBeatsLowOpus })
        assertTrue(resolver.resolve(sampleTrack, "high").url.contains("itag=141"))
        assertTrue(resolver.resolve(sampleTrack, "dataSaver").url.contains("itag=250"))

        val muxedOnly = """
            {
              "playabilityStatus":{"status":"OK"},
              "streamingData":{
                "adaptiveFormats":[
                  {"mimeType":"video/mp4; codecs=\"avc1.64001F\"","bitrate":1000000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=137"}
                ],
                "formats":[
                  {"mimeType":"video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"","bitrate":500000,"audioChannels":2,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?itag=18"}
                ]
              }
            }
        """.trimIndent()
        val muxed = YouTubeMediaResolver(resolverNetwork { 200 to muxedOnly }).resolve(sampleTrack, "high")
        assertTrue(muxed.url.contains("itag=18"))
    }

    @Test
    fun unplayableStatusPreservesSanitizedReasonWithoutLeakingUrls() = runBlocking {
        val network = resolverNetwork {
            200 to """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Видео недоступно в вашей стране https://internal.invalid/secret"}}"""
        }
        val error = try {
            YouTubeMediaResolver(network).resolve(sampleTrack)
            null
        } catch (failure: SourceFailure) {
            failure
        }
        assertEquals("YouTube: Видео недоступно в вашей стране", error?.message)
        assertFalse(error?.message.orEmpty().contains("https://"))
    }

    @Test
    fun resolvesVideoDurationMsSafelyAndReturnsZeroOnFailureOrLive() = runBlocking {
        val okResolver = YouTubeMediaResolver(resolverNetwork {
            200 to """{"videoDetails":{"lengthSeconds":"236","isLive":false}}"""
        })
        assertEquals(236_000L, okResolver.resolveVideoDurationMs("TW9d8vYrVFQ"))

        val liveResolver = YouTubeMediaResolver(resolverNetwork {
            200 to """{"videoDetails":{"lengthSeconds":"0","isLive":true}}"""
        })
        assertEquals(0L, liveResolver.resolveVideoDurationMs("TW9d8vYrVFQ"))

        val failingResolver = YouTubeMediaResolver(resolverNetwork { 500 to "error" })
        assertEquals(0L, failingResolver.resolveVideoDurationMs("TW9d8vYrVFQ"))
        assertEquals(0L, okResolver.resolveVideoDurationMs("invalid-id"))
    }

    @Test
    fun canonicalizesGoogleVideoHostsAndStripsEphemeralAndCdnSignatureQueryParameters() {
        val first = "https://rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?id=o-ABC&itag=140&mime=audio%2Fmp4&lmt=1700&clen=500000&source=youtube&ei=e1&mt=1&n=n1&mh=de&mm=31&mn=sn&mv=m&mvi=1&pl=24&initcwndbps=1200&fexp=99&ip=1.2.3.4&ipbits=0&cver=1&rbuf=0&rn=1&cpn=c1&pot=p1&bypassdts=1&txp=55&ratebypass=yes&gir=yes&c=ANDROID_VR&expire=1000&sig=s1"
        val second = "https://rr4---sn-99999.googlevideo.com/videoplayback?itag=140&clen=500000&lmt=1700&id=o-ABC&source=youtube&mime=audio%2Fmp4&ei=e2&mt=2&n=n2&c=IOS&expire=2000&sig=s2"
        assertEquals(mediaIdentity(first), mediaIdentity(second))
        assertTrue(mediaIdentity(first).startsWith("https://googlevideo.com/videoplayback?"))

        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("itag=140", "itag=251")))
        // [D-10] Rotating session id=o-... preserves identity when stable itag+lmt+clen tuple is present,
        // while legacy stripGoogleVideoSessionId=false retains it for backward-compatible offline cache reads.
        assertEquals(mediaIdentity(first), mediaIdentity(first.replace("id=o-ABC", "id=o-XYZ")))
        assertNotEquals(
            mediaIdentity(first, stripGoogleVideoSessionId = false),
            mediaIdentity(first.replace("id=o-ABC", "id=o-XYZ"), stripGoogleVideoSessionId = false),
        )
        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("clen=500000", "clen=500001")))
        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("lmt=1700", "lmt=1701")))

        val scTokenA = "https://playback.media-streaming.soundcloud.cloud/abc/seg1.m4s?token=t1&hdnts=h1&hmac=m1&verify=v1&md5=d1&token_hash=th1"
        val scTokenB = "https://playback.media-streaming.soundcloud.cloud/abc/seg1.m4s?token=t2&hdnts=h2&hmac=m2&verify=v2&md5=d2&token_hash=th2"
        assertEquals(mediaIdentity(scTokenA), mediaIdentity(scTokenB))
        assertNotEquals(mediaIdentity("https://unknown.example/audio?token=1"), mediaIdentity("https://unknown.example/audio?token=2"))
    }

    @Test
    fun primaryProfileIsVisionOsAndRecoversColdStartVisitorDataFromResponseContext() = runBlocking {
        val expectedUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        val playerCalls = mutableListOf<Triple<String, String?, String?>>()
        var capturedHost: String? = null
        var capturedUa: String? = null
        var capturedClientNameHeader: String? = null
        var capturedClientVersionHeader: String? = null
        var capturedReferer: String? = null

        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 500 to "visitor unavailable"
            }
            val body = requestJson(request)
            val client = body.getJSONObject("context").getJSONObject("client")
            val clientName = client.getString("clientName")
            val bodyVisitor = client.optString("visitorData").ifBlank { null }
            val headerVisitor = request.header("X-Goog-Visitor-Id")
            playerCalls += Triple(clientName, bodyVisitor, headerVisitor)
            if (playerCalls.size == 1) {
                capturedHost = request.url.host
                capturedUa = request.header("User-Agent")
                capturedClientNameHeader = request.header("X-YouTube-Client-Name")
                capturedClientVersionHeader = request.header("X-YouTube-Client-Version")
                capturedReferer = request.header("Referer")
                200 to """{"responseContext":{"visitorData":"Cg1DT0xEX1ZJU0lUT1JfMQ=="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            } else {
                200 to """
                    {
                      "responseContext":{"visitorData":"Cg1DT0xEX1ZJU0lUT1JfMQ=="},
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm; codecs=\"opus\"","bitrate":132000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=cold&itag=251&c=VISIONOS&expire=2000000000"}]}
                    }
                """.trimIndent()
            }
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("c=VISIONOS"))
        assertEquals("www.youtube.com", capturedHost)
        assertEquals(expectedUa, capturedUa)
        assertEquals("101", capturedClientNameHeader)
        assertEquals("1.02", capturedClientVersionHeader)
        assertNull(capturedReferer)
        assertEquals(
            listOf(
                Triple("VISIONOS", null, null),
                Triple("VISIONOS", "Cg1DT0xEX1ZJU0lUT1JfMQ==", "Cg1DT0xEX1ZJU0lUT1JfMQ=="),
            ),
            playerCalls,
        )
    }

    @Test
    fun visitorIdFallsBackFromMusicHostToMainYouTubeHost() = runBlocking {
        val visitorHosts = mutableListOf<String>()
        var firstPlayerVisitor: String? = null
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                visitorHosts += request.url.host
                return@resolverNetwork if (request.url.host == "music.youtube.com") {
                    500 to "error"
                } else {
                    200 to """{"responseContext":{"visitorData":"Cg1GQUxMQkFDS19WSVNJVA=="}}"""
                }
            }
            firstPlayerVisitor = request.header("X-Goog-Visitor-Id")
            200 to """
                {
                  "responseContext":{"visitorData":"Cg1GQUxMQkFDS19WSVNJVA=="},
                  "playabilityStatus":{"status":"OK"},
                  "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=VISIONOS&expire=2000000000"}]}
                }
            """.trimIndent()
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("c=VISIONOS"))
        assertEquals(listOf("music.youtube.com", "www.youtube.com"), visitorHosts)
        assertEquals("Cg1GQUxMQkFDS19WSVNJVA==", firstPlayerVisitor)
    }

    @Test
    fun visionOsConnectionFailureIsNotMaskedByLegacyClientLoginRequired() = runBlocking {
        val seen = mutableListOf<String>()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1LRUNIX1ZJU0lUT1JfMQ=="}}"""
            }
            val client = requestJson(request).getJSONObject("context").getJSONObject("client").getString("clientName")
            seen += "${request.url.host}:$client"
            when (client) {
                "VISIONOS" -> throw java.io.IOException("TLS handshake timeout")
                "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> 403 to "{}"
                else -> 200 to """{"responseContext":{"visitorData":"Cg1LRUNIX1ZJU0lUT1JfMQ=="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            }
        }

        val resolver = YouTubeMediaResolver(network)
        val failure = try {
            resolver.resolve(sampleTrack)
            null
        } catch (error: SourceFailure) {
            error
        }

        assertTrue("Expected SourceConnectionFailure but got $failure", failure is SourceConnectionFailure)
        assertEquals("Cg1LRUNIX1ZJU0lUT1JfMQ==", resolver.currentVisitorData())
        assertTrue(seen.contains("www.youtube.com:VISIONOS"))
        assertTrue(seen.contains("music.youtube.com:VISIONOS"))
    }

    @Test
    fun rotatedVisitorDataOnGuestUnavailableRetriesPrimaryProfileOnce() = runBlocking {
        val seen = mutableListOf<Pair<String, String?>>()
        val network = resolverNetwork { request ->
            val body = requestJson(request)
            val client = body.getJSONObject("context").getJSONObject("client")
            val clientName = client.getString("clientName")
            val visitor = client.optString("visitorData").ifBlank { null }
            seen += clientName to visitor
            if (seen.size == 1) {
                200 to """{"responseContext":{"visitorData":"Cg1GUkVTSF9WSVNJVE9SXzI="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            } else {
                200 to """
                    {
                      "responseContext":{"visitorData":"Cg1GUkVTSF9WSVNJVE9SXzI="},
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm; codecs=\"opus\"","bitrate":132000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=rot&itag=251&c=VISIONOS&expire=2000000000"}]}
                    }
                """.trimIndent()
            }
        }

        val resolver = YouTubeMediaResolver(network)
        resolver.recordVisitorData("Cg1TVEFMRV9WSVNJVE9SXzE=")
        val stream = resolver.resolve(sampleTrack)
        assertTrue(stream.url.contains("id=rot"))
        assertEquals(
            listOf(
                "VISIONOS" to "Cg1TVEFMRV9WSVNJVE9SXzE=",
                "VISIONOS" to "Cg1GUkVTSF9WSVNJVE9SXzI=",
            ),
            seen,
        )
    }

    @Test
    fun visitorIdFallsBackToMainYouTubeHostWhenMusicHostStalls() = runBlocking {
        val visitorHosts = mutableListOf<String>()
        var playerVisitor: String? = null
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                visitorHosts += request.url.host
                if (request.url.host == "music.youtube.com") {
                    Thread.sleep(2_200L)
                    return@resolverNetwork 500 to "slow"
                }
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1XWVdfVklTSVRPUl9GQUxM"}}"""
            }
            playerVisitor = request.header("X-Goog-Visitor-Id")
            200 to """
                {
                  "responseContext":{"visitorData":"Cg1XWVdfVklTSVRPUl9GQUxM"},
                  "playabilityStatus":{"status":"OK"},
                  "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=VISIONOS&expire=2000000000"}]}
                }
            """.trimIndent()
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("c=VISIONOS"))
        assertEquals(listOf("music.youtube.com", "www.youtube.com"), visitorHosts)
        assertEquals("Cg1XWVdfVklTSVRPUl9GQUxM", playerVisitor)
    }

    @Test
    fun acceptsLongProtobufVisitorDataOver512Chars() = runBlocking {
        val longVisitor = "Cg" + "A".repeat(620) + "=="
        val seenVisitors = mutableListOf<String?>()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"$longVisitor"}}"""
            }
            seenVisitors += request.header("X-Goog-Visitor-Id")
            200 to """
                {
                  "responseContext":{"visitorData":"$longVisitor"},
                  "playabilityStatus":{"status":"OK"},
                  "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=longvd&itag=251&c=VISIONOS&expire=2000000000"}]}
                }
            """.trimIndent()
        }

        val resolver = YouTubeMediaResolver(network)
        val stream = resolver.resolve(sampleTrack)
        assertTrue(stream.url.contains("id=longvd"))
        assertEquals(longVisitor, resolver.currentVisitorData())
        assertEquals(listOf(longVisitor), seenVisitors)
    }

    @Test
    fun iosRunsImmediatelyAfterVisionOsBeforeLegacyAndroidVr() = runBlocking {
        val clients = mutableListOf<String>()
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1JT1NfRkFMTEJBQ0s="}}"""
            }
            val client = requestJson(request).getJSONObject("context").getJSONObject("client").getString("clientName")
            clients += client
            when (client) {
                "VISIONOS" -> 200 to """{"responseContext":{"visitorData":"Cg1JT1NfRkFMTEJBQ0s="},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                "IOS" -> 200 to """
                    {
                      "responseContext":{"visitorData":"Cg1JT1NfRkFMTEJBQ0s="},
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=ios2&itag=140&c=IOS&expire=2000000000"}]}
                    }
                """.trimIndent()
                else -> error("Should reach IOS before legacy client $client")
            }
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("id=ios2"))
        assertEquals(listOf("VISIONOS", "IOS"), clients)
    }

    @Test
    fun fallsBackToVodHlsManifestOnlyWhenNoClientYieldsDirectAudio() = runBlocking {
        val hlsUrl = "https://manifest.googlevideo.com/api/manifest/hls_variant/expire/2000000000/c/VISIONOS/file/index.m3u8"
        val network = resolverNetwork { request ->
            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1ITFNfVk9EX0ZBTExC"}}"""
            }
            val client = requestJson(request).getJSONObject("context").getJSONObject("client").getString("clientName")
            if (client == "VISIONOS") {
                200 to """
                    {
                      "responseContext":{"visitorData":"Cg1ITFNfVk9EX0ZBTExC"},
                      "playabilityStatus":{"status":"OK"},
                      "videoDetails":{"videoId":"TW9d8vYrVFQ","isLive":false,"isUpcoming":false,"isLiveContent":false,"lengthSeconds":"236"},
                      "streamingData":{"hlsManifestUrl":"$hlsUrl"}
                    }
                """.trimIndent()
            } else {
                200 to """{"responseContext":{"visitorData":"Cg1ITFNfVk9EX0ZBTExC"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
            }
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertEquals(hlsUrl, stream.url)
        assertEquals("application/x-mpegURL", stream.mimeType)
        assertEquals(YouTubeClientProfile.VISIONOS.userAgent, stream.userAgent)
    }
}
