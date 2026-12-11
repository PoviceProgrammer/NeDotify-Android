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
                      {"mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 132000, "url": "https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=ANDROID_VR&expire=2000000000"}
                    ]
                  }
                }
            """.trimIndent()
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("c=ANDROID_VR"))
        assertEquals("ANDROID_VR", capturedBodyClientName)
        assertEquals(YouTubeClientProfile.ANDROID_VR.userAgent, capturedUa)
        assertEquals(YouTubeClientProfile.ANDROID_VR.clientHeaderId, capturedClientNameHeader)
        assertEquals(YouTubeClientProfile.ANDROID_VR.clientVersion, capturedClientVersionHeader)
        assertNull(capturedReferer)
        assertNotEquals(MediaUrlPolicy.USER_AGENT, capturedUa)
    }

    @Test
    fun cascadesClientProfilesAndCachesVisitorDataWithTtl() = runBlocking {
        var clockMs = 1_000L
        val calls = mutableListOf<Triple<String, String?, String?>>()
        val network = resolverNetwork { request ->
            val body = requestJson(request)
            val client = body.getJSONObject("context").getJSONObject("client")
            val clientName = client.getString("clientName")
            val bodyVisitor = client.optString("visitorData").ifBlank { null }
            val headerVisitor = request.header("X-Goog-Visitor-Id")
            calls += Triple(clientName, bodyVisitor, headerVisitor)

            if (request.url.encodedPath == "/youtubei/v1/visitor_id") {
                return@resolverNetwork 200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"}}"""
            }
            when (clientName) {
                "ANDROID_VR" -> {
                    if (calls.count { it.first == "ANDROID_VR" } == 1) {
                        200 to """{"responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},"playabilityStatus":{"status":"LOGIN_REQUIRED"}}"""
                    } else {
                        200 to """
                            {
                              "responseContext":{"visitorData":"Cg1TRUNPTkRfVklTSVRPUg=="},
                              "playabilityStatus":{"status":"OK"},
                              "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":128000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=2&itag=251&expire=2000000000"}]}
                            }
                        """.trimIndent()
                    }
                }
                "IOS" -> {
                    assertEquals(YouTubeClientProfile.IOS.userAgent, request.header("User-Agent"))
                    assertEquals(YouTubeClientProfile.IOS.clientHeaderId, request.header("X-YouTube-Client-Name"))
                    assertEquals("Cg1GSVJTVF9WSVNJVE9S", bodyVisitor)
                    assertEquals("Cg1GSVJTVF9WSVNJVE9S", headerVisitor)
                    200 to """
                        {
                          "responseContext":{"visitorData":"Cg1GSVJTVF9WSVNJVE9S"},
                          "playabilityStatus":{"status":"OK"},
                          "streamingData":{"adaptiveFormats":[{"mimeType":"audio/mp4","bitrate":128000,"url":"https://rr2---sn-test.googlevideo.com/videoplayback?id=1&itag=140&c=IOS&expire=2000000000"}]}
                        }
                    """.trimIndent()
                }
                else -> error("Unexpected client $clientName")
            }
        }

        val resolver = YouTubeMediaResolver.createForTest(network) { clockMs }
        val first = resolver.resolve(sampleTrack)
        assertTrue(first.url.contains("c=IOS"))
        assertEquals(2, calls.size)

        // Second call within TTL sends cached visitorData on the very first request.
        clockMs += 60_000L
        val second = resolver.resolve(sampleTrack)
        assertEquals("https://rr1---sn-test.googlevideo.com/videoplayback?id=2&itag=251&expire=2000000000", second.url)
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
                "music.youtube.com:ANDROID_VR" -> 403 to "{}"
                "www.youtube.com:ANDROID_VR" -> 200 to """
                    {
                      "playabilityStatus":{"status":"OK"},
                      "streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","bitrate":140000,"url":"https://rr1---sn-test.googlevideo.com/videoplayback?id=1&itag=251&c=ANDROID_VR&expire=2000000000"}]}
                    }
                """.trimIndent()
                else -> error("Unexpected request ${request.url.host}:$client")
            }
        }

        val stream = YouTubeMediaResolver(network).resolve(sampleTrack)
        assertTrue(stream.url.contains("itag=251"))
        assertEquals(listOf("music.youtube.com:ANDROID_VR", "www.youtube.com:ANDROID_VR"), seenHostsAndClients)
    }

    @Test
    fun bareLoginRequiredStubStopsAfterSingleRequestForGuestDownloadCompatibility() = runBlocking {
        val calls = AtomicInteger()
        val network = resolverNetwork {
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
        val network = resolverNetwork {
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
            val resolver = YouTubeMediaResolver(resolverNetwork { liveCalls.incrementAndGet(); 200 to payload })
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
        val resolved = YouTubeMediaResolver(resolverNetwork { 200 to vodArchive }).resolve(sampleTrack)
        assertTrue(resolved.url.contains("id=vod"))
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
        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("id=o-ABC", "id=o-XYZ")))
        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("clen=500000", "clen=500001")))
        assertNotEquals(mediaIdentity(first), mediaIdentity(first.replace("lmt=1700", "lmt=1701")))

        val scTokenA = "https://playback.media-streaming.soundcloud.cloud/abc/seg1.m4s?token=t1&hdnts=h1&hmac=m1&verify=v1&md5=d1&token_hash=th1"
        val scTokenB = "https://playback.media-streaming.soundcloud.cloud/abc/seg1.m4s?token=t2&hdnts=h2&hmac=m2&verify=v2&md5=d2&token_hash=th2"
        assertEquals(mediaIdentity(scTokenA), mediaIdentity(scTokenB))
        assertNotEquals(mediaIdentity("https://unknown.example/audio?token=1"), mediaIdentity("https://unknown.example/audio?token=2"))
    }
}
