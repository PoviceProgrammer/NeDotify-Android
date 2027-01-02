package ru.nedotify.app.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.atomic.AtomicInteger

class SoundCloudFormatTest {
    @Test fun resolverNeverFollowsTranscodingApiRedirectWithClientId()=runBlocking {
        val requests=mutableListOf<Request>()
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            val request=chain.request();synchronized(requests){requests+=request}
            val text=when {
                request.url.host=="soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                request.url.host=="a-v2.sndcdn.com"->"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                request.url.encodedPath.startsWith("/tracks/")->"""{"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/123","format":{"protocol":"progressive"}}]}}"""
                else->""
            }
            val redirect=request.url.encodedPath=="/media/123"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(if(redirect)302 else 200).message("test")
                .apply {if(redirect)header("Location","https://outside.invalid/audio")}
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val failure=try {SoundCloudClient(network,scope).resolve(Track("soundcloud:123","Track",source="soundcloud",sourceId="123"));null}
                catch(error:SourceFailure){error}
            assertEquals(302,failure?.httpCode)
            assertFalse(requests.any {it.url.host=="outside.invalid"})
            assertEquals("abcdefghijklmnopqrstuvwxyz123456",requests.single {it.url.encodedPath=="/media/123"}.url.queryParameter("client_id"))
        } finally {scope.cancel()}
    }

    @Test fun malformedSearchIsNotCachedAndValidArraysAreDeduplicated()=runBlocking {
        val searches = AtomicInteger()
        val network=MusicNetwork(OkHttpClient.Builder().addInterceptor {chain->
            val request=chain.request()
            val text=when(request.url.host) {
                "soundcloud.com"->"<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                "a-v2.sndcdn.com"->"client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                else -> if (searches.incrementAndGet() == 1) "{}" else
                    """[{"id":123,"title":"Track","streamable":true,"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/123","format":{"protocol":"progressive"}}]}},{"id":123,"title":"Track duplicate","streamable":true,"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/123","format":{"protocol":"progressive"}}]}}]"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try {
            val client=SoundCloudClient(network,scope)
            assertTrue(runCatching { client.search("track") }.exceptionOrNull() is SourceFailure)
            assertEquals(listOf("soundcloud:123"),client.search("track").map {it.id})
            assertEquals(listOf("soundcloud:123"),client.search("track").map {it.id})
            assertEquals(2, searches.get())
        } finally {scope.cancel()}
    }
    @Test fun unavailableRecordingsAreOmittedFromBrowseAndCandidateSearch() = runBlocking {
        val rows = """[
            {"id":1,"title":"Preview","streamable":true,"policy":"SNIP"},
            {"id":2,"title":"Blocked","streamable":true,"policy":"BLOCK"},
            {"id":3,"title":"Snipped rendition","streamable":true,"policy":"ALLOW","media":{"transcodings":[
                {"url":"https://api-v2.soundcloud.com/media/3","snipped":true,"format":{"protocol":"progressive"}}]}},
            {"id":4,"title":"Full recording","streamable":true,"policy":"ALLOW","media":{"transcodings":[
                {"url":"https://api-v2.soundcloud.com/media/4","format":{"protocol":"hls"}}]}},
            {"id":5,"title":"Unknown until resolved","streamable":true}
        ]""".trimIndent()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = when {
                request.url.host == "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                request.url.host == "a-v2.sndcdn.com" -> "client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                request.url.encodedPath == "/tracks/5/related" -> """{"collection":$rows}"""
                request.url.encodedPath == "/tracks/1" -> """{"policy":"SNIP"}"""
                else -> rows
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            // [A-14]: row 5 has no media/transcodings and must not be accepted as playable.
            assertEquals(listOf("4"), client.search("fixture").map { it.sourceId })
            assertEquals(listOf("4"), client.related("5").map { it.sourceId })
            val error = runCatching { client.renditions(Track("soundcloud:1", "Preview", source = "soundcloud", sourceId = "1"), "high") }
                .exceptionOrNull()
            assertTrue(error is SourceFailure && error.message.orEmpty().contains("превью"))
        } finally {
            scope.cancel()
        }
    }
    @Test fun transcodingEndpointMustBeHttpsAndSoundCloudOwned() {
        for(url in listOf("garbage","http://api.soundcloud.com/a","https://api.soundcloud.com.evil.test/a","https://user@api.soundcloud.com/a","https://api.soundcloud.com:444/a","https://127.0.0.1/a"))
            assertThrows(SourceFailure::class.java){soundCloudEndpoint(url)}
        assertEquals("api-v2.soundcloud.com",soundCloudEndpoint("https://api-v2.soundcloud.com/media/1").host)
    }
    private fun format(protocol:String)=JSONObject().put("format",JSONObject().put("protocol",protocol))
    @Test fun `format remains compatible with the prepared MediaSource`() {
        val hls=format("hls");val progressive=format("progressive")
        assertSame(hls,soundCloudTranscoding(listOf(progressive,hls),"application/x-mpegURL"))
        assertSame(progressive,soundCloudTranscoding(listOf(hls,progressive),""))
    }
    @Test fun `changed provider format is an explicit failure rather than an extractor crash`() {
        try {soundCloudTranscoding(listOf(format("hls")),"");fail("Expected SourceFailure")}
        catch(error:SourceFailure){assertTrue(error.message!!.contains("формат"))}
    }
    @Test fun `a protected track is not reported as a changed format`() {
        val protectedFormat=JSONObject().put("format",JSONObject().put("protocol","ctr-hls"))
        val otherProtected=JSONObject().put("format",JSONObject().put("protocol","cbc-mp3"))
        try {soundCloudTranscoding(listOf(protectedFormat,otherProtected),"");fail("Expected SourceFailure")}
        catch(error:SourceFailure){
            assertTrue(error.message!!.contains("DRM"))
            assertFalse(error.message!!.contains("формат"))
        }
        assertTrue(soundCloudFormatFailure(listOf(protectedFormat)).contains("DRM"))
        assertTrue(soundCloudFormatFailure(listOf(protectedFormat,format("progressive"))).contains("формат"))
    }

    @Test fun `high quality ranks hq hls ahead of sq progressive while keeping fallback`() = runBlocking {
        val network = soundCloudNetwork(
            transcodings = """[
                {"url":"https://api.soundcloud.com/sq-prog","quality":"sq","format":{"protocol":"progressive"}},
                {"url":"https://api.soundcloud.com/hq-hls","quality":"hq","format":{"protocol":"hls"}}
            ]""",
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val track = Track("soundcloud:10", "Track", source = "soundcloud", sourceId = "10")

            val high = client.renditions(track, quality = "high", preferHls = false)
            assertEquals(
                listOf("https://api.soundcloud.com/hq-hls", "https://api.soundcloud.com/sq-prog"),
                high.map { it.endpoint },
            )
            assertEquals("application/x-mpegURL", high.first().mimeType)
            assertNull(high.last().mimeType)

            val resolvedHigh = client.resolve(track, quality = "high", forDownload = true)
            assertEquals("https://cf-media.sndcdn.com/hq-hls.m3u8", resolvedHigh.url)
            assertEquals("application/x-mpegURL", resolvedHigh.mimeType)

            val standard = client.renditions(track, quality = "standard", preferHls = false)
            assertEquals(
                listOf("https://api.soundcloud.com/sq-prog", "https://api.soundcloud.com/hq-hls"),
                standard.map { it.endpoint },
            )
            val saver = client.renditions(track, quality = "dataSaver", preferHls = false)
            assertEquals(
                listOf("https://api.soundcloud.com/sq-prog", "https://api.soundcloud.com/hq-hls"),
                saver.map { it.endpoint },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test fun `same quality tier keeps progressive ahead of hls when preferHls is false`() = runBlocking {
        val network = soundCloudNetwork(
            transcodings = """[
                {"url":"https://api.soundcloud.com/sq-prog","format":{"protocol":"progressive"}},
                {"url":"https://api.soundcloud.com/sq-hls","format":{"protocol":"hls"}}
            ]""",
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val track = Track("soundcloud:11", "Track", source = "soundcloud", sourceId = "11")
            assertEquals(
                listOf("https://api.soundcloud.com/sq-prog", "https://api.soundcloud.com/sq-hls"),
                client.renditions(track, quality = "high", preferHls = false).map { it.endpoint },
            )
            assertEquals(
                listOf("https://api.soundcloud.com/sq-hls", "https://api.soundcloud.com/sq-prog"),
                client.renditions(track, quality = "high", preferHls = true).map { it.endpoint },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test fun `search upgrades track artwork to https t500x500 and drops literal null`() = runBlocking {
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = when (request.url.host) {
                "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                "a-v2.sndcdn.com" -> "client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                else -> """[
                    {"id":1,"title":"Large","streamable":true,"artwork_url":"http://i1.sndcdn.com/artworks-1-large.jpg","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/1","format":{"protocol":"progressive"}}]}},
                    {"id":2,"title":"Medium","streamable":true,"artwork_url":"https://i1.sndcdn.com/artworks-2-t200x200.png?v=2","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/2","format":{"protocol":"progressive"}}]}},
                    {"id":3,"title":"Missing","streamable":true,"artwork_url":null,"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/3","format":{"protocol":"progressive"}}]}},
                    {"id":4,"title":"StringNull","streamable":true,"artwork_url":"null","media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/4","format":{"protocol":"progressive"}}]}}
                ]"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val tracks = SoundCloudClient(network, scope).search("art")
            assertEquals(
                listOf(
                    "https://i1.sndcdn.com/artworks-1-t500x500.jpg",
                    "https://i1.sndcdn.com/artworks-2-t500x500.png?v=2",
                    "",
                    "",
                ),
                tracks.map { it.coverUrl },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test fun `renditions diagnoses non-streamable tracks and extended drm markers`() = runBlocking {
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = when {
                request.url.host == "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
                request.url.host == "a-v2.sndcdn.com" -> "client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
                request.url.encodedPath == "/tracks/100" -> """{"streamable":false,"policy":"ALLOW","media":{"transcodings":[]}}"""
                request.url.encodedPath == "/tracks/101" -> """{"streamable":false,"policy":"SNIP","media":{"transcodings":[]}}"""
                request.url.encodedPath == "/tracks/102" -> """{"streamable":false,"policy":"BLOCK","media":{"transcodings":[]}}"""
                request.url.encodedPath == "/tracks/103" -> """{"streamable":true,"media":{"transcodings":[{"url":"https://api.soundcloud.com/drm","preset":"aac_encrypted","format":{"protocol":"hls"}}]}}"""
                else -> "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val disabled = runCatching {
                client.renditions(Track("soundcloud:100", "Disabled", source = "soundcloud", sourceId = "100"), "high")
            }.exceptionOrNull()
            assertTrue(disabled is SourceFailure)
            assertTrue(disabled?.message.orEmpty().contains("отключил стриминг"))
            assertFalse(disabled?.message.orEmpty().contains("изменил формат"))

            val snipped = runCatching {
                client.renditions(Track("soundcloud:101", "Snip", source = "soundcloud", sourceId = "101"), "high")
            }.exceptionOrNull()
            assertTrue(snipped?.message.orEmpty().contains("превью"))

            val blocked = runCatching {
                client.renditions(Track("soundcloud:102", "Block", source = "soundcloud", sourceId = "102"), "high")
            }.exceptionOrNull()
            assertTrue(blocked?.message.orEmpty().contains("ограничил доступ"))

            val encrypted = runCatching {
                client.renditions(Track("soundcloud:103", "DRM", source = "soundcloud", sourceId = "103"), "high")
            }.exceptionOrNull()
            assertTrue(encrypted?.message.orEmpty().contains("DRM"))

            assertTrue(soundCloudDrmFormat(JSONObject().put("format", JSONObject().put("protocol", "hls-drm"))))
            assertTrue(soundCloudDrmFormat(JSONObject().put("preset", "ctr-mp3").put("format", JSONObject().put("protocol", "progressive"))))
            assertTrue(soundCloudDrmFormat(JSONObject().put("preset", "cbc-hls").put("format", JSONObject().put("protocol", "hls"))))
            assertTrue(soundCloudDrmFormat(JSONObject().put("format", JSONObject().put("protocol", "encrypted-hls"))))
        } finally {
            scope.cancel()
        }
    }

    @Test fun `high14 playlist hydrates stub tracks in isolated chunks and propagates transient hydration errors`() = runBlocking {
        val paths = mutableListOf<String>()
        val stubIds = (1..55).joinToString(",") { """{"id":$it}""" }
        var firstChunkCode = 404
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            paths += request.url.encodedPath
            val (code, body) = when {
                request.url.host == "soundcloud.com" -> 200 to """<script src="https://a-v2.sndcdn.com/assets/app.js"></script>"""
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id = 'abcdefghijklmnopqrstuvwxyz123456'"""
                request.url.encodedPath == "/resolve" -> 200 to """{"id":99,"kind":"playlist","title":"Big Set","track_count":60,"tracks":[$stubIds]}"""
                request.url.encodedPath == "/tracks" -> {
                    val ids = request.url.queryParameter("ids").orEmpty().split(',')
                    if ("1" in ids) firstChunkCode to "chunk error"
                    else 200 to ids.joinToString(",", "[", "]") { id ->
                        """{"id":$id,"streamable":true,"policy":"ALLOW","title":"Song $id","permalink_url":"https://soundcloud.com/artist/song-$id","user":{"username":"Artist"},"media":{"transcodings":[{"url":"https://api-v2.soundcloud.com/media/$id","format":{"protocol":"progressive"}}]}}"""
                    }
                }
                else -> 404 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            // Missing/404 chunk is isolated without calling nonexistent /playlists/99/tracks.
            val preview = client.playlist("https://soundcloud.com/artist/sets/big")
            assertFalse("Must never call nonexistent /playlists/99/tracks", paths.any { it.contains("/playlists/99/tracks") })
            assertEquals(5, preview.tracks.size)
            assertEquals("51", preview.tracks.first().id)

            // [A-14]: Transient 500 error during chunk hydration must propagate instead of silently truncating.
            firstChunkCode = 500
            val failure = runCatching { client.playlist("https://soundcloud.com/artist/sets/big") }.exceptionOrNull() as? SourceFailure
            assertEquals(500, failure?.httpCode)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `high15 and med13 pass track_authorization keep client_id on 403 and rank presets`() = runBlocking {
        var authParamSeen: String? = null
        var scrapes = 0
        val transcodings = """[
            {"url":"https://api-v2.soundcloud.com/opus","preset":"opus_0_0","quality":"sq","format":{"protocol":"hls"}},
            {"url":"https://api-v2.soundcloud.com/mp3","preset":"mp3_1_0","quality":"sq","format":{"protocol":"hls"}},
            {"url":"https://api-v2.soundcloud.com/aac160","preset":"aac_160k","quality":"sq","format":{"protocol":"hls"}},
            {"url":"https://api-v2.soundcloud.com/aac256","preset":"aac_256k","quality":"sq","format":{"protocol":"hls"}}
        ]"""
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = when {
                request.url.host == "soundcloud.com" -> {
                    scrapes++
                    200 to """<script src="https://a-v2.sndcdn.com/assets/app.js"></script>"""
                }
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                request.url.encodedPath == "/tracks/77" ->
                    200 to """{"streamable":true,"track_authorization":"auth-token-77","media":{"transcodings":$transcodings}}"""
                request.url.encodedPath == "/aac256" -> {
                    authParamSeen = request.url.queryParameter("track_authorization")
                    200 to """{"url":"https://cf-media.sndcdn.com/aac256.m3u8"}"""
                }
                request.url.encodedPath == "/denied" -> 403 to "{}"
                else -> 404 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val track = Track("soundcloud:77", "Song", source = "soundcloud", sourceId = "77")
            val highRenditions = client.renditions(track, "high", preferHls = true)
            assertEquals("https://api-v2.soundcloud.com/aac256", highRenditions.first().endpoint)
            assertEquals("auth-token-77", highRenditions.first().trackAuthorization)
            val dataSaverRenditions = client.renditions(track, "dataSaver", preferHls = true)
            assertEquals("https://api-v2.soundcloud.com/opus", dataSaverRenditions.first().endpoint)

            val stream = client.resolve(highRenditions.first())
            assertEquals("https://cf-media.sndcdn.com/aac256.m3u8", stream.url)
            assertEquals("auth-token-77", authParamSeen)

            val forbidden = runCatching {
                client.resolve(SoundCloudRendition("https://api-v2.soundcloud.com/denied", null))
            }.exceptionOrNull() as? SourceFailure
            assertEquals(403, forbidden?.httpCode)
            assertFalse("Track-level 403 must not invalidate cached client_id", client.needsClientId())
            assertEquals(1, scrapes)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `filters unplayable abr master transcodings so lq tracks resolve directly and sq tracks keep aac_96k fallback`() = runBlocking {
        val requestedPaths = mutableListOf<String>()
        val lqOnlyTranscodings = """[
            {"url":"https://api-v2.soundcloud.com/media/aac96","preset":"aac_96k","quality":"lq","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
            {"url":"https://api-v2.soundcloud.com/media/abr404","preset":"abr_sq","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mpegurl"}}
        ]"""
        val sqAndLqTranscodings = """[
            {"url":"https://api-v2.soundcloud.com/media/aac160","preset":"aac_160k","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
            {"url":"https://api-v2.soundcloud.com/media/aac96","preset":"aac_96k","quality":"lq","format":{"protocol":"hls","mime_type":"audio/mp4; codecs=\"mp4a.40.2\""}},
            {"url":"https://api-v2.soundcloud.com/media/abr404","preset":"abr_sq","quality":"sq","format":{"protocol":"hls","mime_type":"audio/mpegurl"}}
        ]"""
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requestedPaths += request.url.encodedPath
            val (code, body) = when {
                request.url.host == "soundcloud.com" -> 200 to """<script src="https://a-v2.sndcdn.com/assets/app.js"></script>"""
                request.url.host == "a-v2.sndcdn.com" -> 200 to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                request.url.encodedPath == "/tracks/1374224023" ->
                    200 to """{"id":1374224023,"streamable":true,"policy":"ALLOW","media":{"transcodings":$lqOnlyTranscodings}}"""
                request.url.encodedPath == "/tracks/1349507095" ->
                    200 to """{"id":1349507095,"streamable":true,"policy":"ALLOW","media":{"transcodings":$sqAndLqTranscodings}}"""
                request.url.encodedPath == "/media/aac96" ->
                    200 to """{"url":"https://playback.media-streaming.soundcloud.cloud/aac96/playlist.m3u8"}"""
                request.url.encodedPath == "/media/abr404" -> 404 to "{}"
                else -> 404 to "{}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = SoundCloudClient(network, scope)
            val lqTrack = Track("soundcloud:1374224023", "Break The Rules (Hardstyle)", "Ryan Mcdermid", source = "soundcloud", sourceId = "1374224023")
            val resolved = client.resolve(lqTrack, quality = "standard")
            assertEquals("https://playback.media-streaming.soundcloud.cloud/aac96/playlist.m3u8", resolved.url)
            assertFalse("Must never request dead abr_sq endpoint", "/media/abr404" in requestedPaths)

            val sqTrack = Track("soundcloud:1349507095", "BREAK THE RULES HARDSTYLE", "SICK LEGEND", source = "soundcloud", sourceId = "1349507095")
            val renditions = client.renditions(sqTrack, quality = "high", preferHls = true)
            assertEquals(
                listOf("https://api-v2.soundcloud.com/media/aac160", "https://api-v2.soundcloud.com/media/aac96"),
                renditions.map { it.endpoint },
            )
        } finally {
            scope.cancel()
        }
    }

    private fun soundCloudNetwork(transcodings: String) = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val text = when {
            request.url.host == "soundcloud.com" -> "<script src=\"https://a-v2.sndcdn.com/assets/main.js\"></script>"
            request.url.host == "a-v2.sndcdn.com" -> "client_id:\"abcdefghijklmnopqrstuvwxyz123456\""
            request.url.encodedPath.startsWith("/tracks/") -> """{"streamable":true,"media":{"transcodings":$transcodings}}"""
            request.url.encodedPath == "/hq-hls" -> """{"url":"https://cf-media.sndcdn.com/hq-hls.m3u8"}"""
            request.url.encodedPath == "/sq-prog" -> """{"url":"https://cf-media.sndcdn.com/sq-prog.mp3"}"""
            else -> "{}"
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("test")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }.build())
}
