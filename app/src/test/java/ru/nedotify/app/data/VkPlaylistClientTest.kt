package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VkPlaylistClientTest {
    @Test fun resolvesGuestAudioFromSavedPlaylistInAFreshClient() = runBlocking {
        MockWebServer().use { server ->
            val playlistUrl = "https://vk.com/music/playlist/42_1_testhash"
            val encodedUrl = "https://vk.com/mp3/audio_api_unavailable.mp3?extra=ywXYC2zOB21Ozs91mw5ZCY4ZAhrPCguVCc9KlMuUDwnZl3q6DxzSDgS#AqSOmG"
            val audioRow = JSONArray(listOf(27, 42, "", "Guest track", "Artist", 66) + List(26) {
                if (it == 7) "//actionHash123///urlHash123/" else ""
            })
            val section = JSONObject().put("ownerId", 42).put("id", 1).put("title", "Guest playlist")
                .put("hasMore", false).put("list", JSONArray().put(audioRow))
            fun response(value: Any) = MockResponse().setBody(
                JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(value))).toString()
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when {
                        request.path == "/music/playlist/42_1_testhash" -> MockResponse().setBody("<html></html>")
                        request.path == "/al_audio.php" && request.body.clone().readUtf8().contains("act=load_section") ->
                            response(section)
                        request.path == "/al_audio.php?act=reload_audio" &&
                            request.body.clone().readUtf8().contains("ids=42_27_actionHash123_urlHash123") -> {
                            val rowWithAudio = JSONArray(audioRow.toString()).put(2, encodedUrl)
                            response(JSONArray().put(rowWithAudio))
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val base = server.url("/")
            val endpoints = VkEndpoints(base, base, setOf(base.host))
            val target = (PlaylistLink.parse(playlistUrl) as PlaylistLink.Vk).target
            val preview = VkPlaylistClient(MusicNetwork(), endpoints).playlistPreview(target)
            val item = preview.tracks.single()
            val track = Track(item.key, item.title, item.artist,
                source = "vk", sourceId = item.id, sourceUrl = item.pageUrl)

            val stream = VkPlaylistClient(MusicNetwork(), endpoints).resolve(track)

            assertEquals(playlistUrl, item.pageUrl)
            assertEquals("https://cs1.vkuseraudio.net/test/full.mp3", stream.url)
            assertEquals("audio/mpeg", stream.mimeType)
        }
    }

    @Test fun readsCyrillicFromGuestPlaylistResponse() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<html><title>ВКонтакте | ВКонтакте</title></html>"))
            val row = listOf(27, 42, "", "Моя песня", "Исполнитель", 66) + List(26) { "" }
            val playlist = JSONObject()
                .put("ownerId", 42)
                .put("id", 1)
                .put("title", "Мой плейлист")
                .put("totalCount", 1)
                .put("list", JSONArray().put(JSONArray(row)))
            val payload = JSONObject()
                .put("payload", JSONArray().put(0).put(JSONArray().put(playlist)))
                .toString()
            val charset = charset("windows-1251")
            server.enqueue(MockResponse()
                .setHeader("Content-Type", "application/json; charset=windows-1251")
                .setBody(Buffer().write(payload.toByteArray(charset))))
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
            val target = VkLinkTarget.Playlist("42", "1", "testhash", server.url("/music/playlist/42_1_testhash"))

            val preview = client.playlistPreview(target)

            assertEquals("Моя песня", preview.tracks.single().title)
            assertEquals("Исполнитель", preview.tracks.single().artist)
            assertEquals("Мой плейлист", preview.title)
        }
    }

    @Test fun followsAllowedRedirectsWithSessionCookiesAndPaginatesAlAudio() = runBlocking {
        MockWebServer().use { server ->
            val seenCookies = mutableListOf<String?>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    seenCookies += request.getHeader("Cookie")
                    return when (request.requestUrl?.encodedPath) {
                        "/cTest" -> MockResponse().setResponseCode(302)
                            .addHeader("Set-Cookie", "remixlhk=guest123; Path=/")
                            .addHeader("Location", "/music/playlist/-12_34_hash1")
                        "/music/playlist/-12_34_hash1" -> MockResponse().setBody("""
                            <html>
                            <head>
                              <meta property="og:title" content="Вечерний VK">
                              <meta property="og:image" content="https://sun9-1.userapi.com/c850000/cover.jpg">
                            </head>
                            <body>
                              <div data-audio='{"id":101,"owner_id":-12,"title":"Track One","artist":"Artist A","duration":180,"url":"https://cs1.vkuseraudio.net/p1/one.mp3?extra=sig1"}'></div>
                              <script>
                                window.__INITIAL_STATE__ = {"audioPlaylist":{"ownerId":-12,"id":34,"totalCount":2,"hasMore":true,"nextOffset":1,"accessHash":"hash1"}};
                              </script>
                            </body>
                            </html>
                        """.trimIndent())
                        "/al_audio.php" -> {
                            val body = request.body.readUtf8()
                            assertTrue(body.contains("act=load_section"))
                            assertTrue(body.contains("access_hash=hash1"))
                            assertTrue(body.contains("offset=1"))
                            MockResponse().setBody("""<!--{"payload":[0,[{"hasMore":false,"nextOffset":2,"list":[[102,-12,"","Track Two","Artist B",210,0,0,"",0,0,"","",""]]}]]}-->""")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
            val extractedCounts = mutableListOf<Int>()
            val preview = client.playlistPreview(VkLinkTarget.ShortLink(server.url("/cTest")), extractedCounts::add)

            assertEquals("Вечерний VK", preview.title)
            assertEquals("https://sun9-1.userapi.com/c850000/cover.jpg", preview.coverUrl)
            assertEquals(listOf("-12_101", "-12_102"), preview.tracks.map { it.id })
            assertEquals(listOf(1, 2), extractedCounts)
            assertTrue(seenCookies.last().orEmpty().contains("remixlhk=guest123"))

            // Direct cached stream from extraction must resolve without an extra HTTP call.
            val vkTrack = Track("vk:-12_101", "Track One", "Artist A", source = "vk", sourceId = "-12_101")
            val stream = client.resolve(vkTrack)
            assertEquals("https://cs1.vkuseraudio.net/p1/one.mp3?extra=sig1", stream.url)
            assertEquals("audio/mpeg", stream.mimeType)
        }
    }

    @Test fun paginatesGuestPlaylistWithNumericHasMore() = runBlocking {
        MockWebServer().use { server ->
            fun section(ids: List<Int>, hasMore: Int, nextOffset: Int): MockResponse {
                val rows = ids.map { id -> listOf(id, 42, "", "Track $id", "Artist", 180) }
                val playlist = JSONObject()
                    .put("ownerId", 42)
                    .put("id", 2)
                    .put("totalCount", 188)
                    .put("list", JSONArray(rows))
                    .put("hasMore", hasMore)
                    .put("nextOffset", nextOffset)
                return MockResponse().setBody(
                    JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(playlist))).toString()
                )
            }
            server.enqueue(MockResponse().setBody("<html></html>"))
            server.enqueue(section((1..99).toList() + 99, hasMore = 1, nextOffset = 100))
            server.enqueue(section((100..187).toList(), hasMore = 0, nextOffset = 2100))
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
            val target = (PlaylistLink.parse("https://vk.ru/music?z=audio_playlist42_2/testhash") as PlaylistLink.Vk).target

            val preview = client.playlistPreview(target)

            assertEquals(187, preview.tracks.size)
            assertEquals((1..187).map { "42_$it" }, preview.tracks.map { it.id })
            assertEquals(3, server.requestCount)
            server.takeRequest()
            assertTrue(server.takeRequest().body.readUtf8().split('&').contains("offset=0"))
            assertTrue(server.takeRequest().body.readUtf8().split('&').contains("offset=100"))
        }
    }

    @Test fun rejectsRedirectToUntrustedOriginWithoutContactingIt() = runBlocking {
        MockWebServer().use { trusted ->
            MockWebServer().use { untrusted ->
                trusted.start()
                untrusted.start()
                trusted.enqueue(MockResponse().setResponseCode(302).addHeader("Location", untrusted.url("/steal")))
                val base = trusted.url("/")
                val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))
                val target = VkLinkTarget.Playlist("-12", "34", "", trusted.url("/music/playlist/-12_34"))
                val failure = runCatching { client.playlistPreview(target) }.exceptionOrNull()
                assertTrue(failure is SourceFailure)
                assertEquals(0, untrusted.requestCount)
            }
        }
    }

    @Test fun classifiesLoginAndChallengePagesForFallback() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/music/playlist/-1_1" -> MockResponse().setResponseCode(302).addHeader("Location", "/login")
                    "/login" -> MockResponse().setBody("<html>Login</html>")
                    "/music/playlist/-1_2" -> MockResponse().setResponseCode(302).addHeader("Location", "/challenge.html")
                    "/challenge.html" -> MockResponse().setBody("<html>Challenge</html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))

            val loginErr = runCatching {
                client.playlistPreview(VkLinkTarget.Playlist("-1", "1", "", server.url("/music/playlist/-1_1")))
            }.exceptionOrNull() as SourceFailure
            assertEquals(401, loginErr.httpCode)
            assertTrue(loginErr.message.orEmpty().contains("M3U"))

            val challengeErr = runCatching {
                client.playlistPreview(VkLinkTarget.Playlist("-1", "2", "", server.url("/music/playlist/-1_2")))
            }.exceptionOrNull() as SourceFailure
            assertEquals(403, challengeErr.httpCode)
            assertTrue(challengeErr.message.orEmpty().contains("M3U"))
        }
    }

    @Test fun resolveRejectsPreviewDrmUnavailableAndUntrustedStreamHosts() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                    "/audio-1_1" -> MockResponse().setBody("""<div data-audio='{"id":1,"owner_id":-1,"title":"A","artist":"B","is_preview":true,"url":"https://cs1.vkuseraudio.net/preview.mp3"}'></div>""")
                    "/audio-1_2" -> MockResponse().setBody("""<div data-audio='{"id":2,"owner_id":-1,"title":"A","artist":"B","has_drm":true,"url":"https://cs1.vkuseraudio.net/drm.m3u8"}'></div>""")
                    "/audio-1_3" -> MockResponse().setBody("""<div data-audio='{"id":3,"owner_id":-1,"title":"A","artist":"B","url":"https://evil.test/track.mp3"}'></div>""")
                    "/audio-1_4" -> MockResponse().setBody("""<div data-audio='{"id":4,"owner_id":-1,"title":"A","artist":"B","url":"https://cs2.vkuseraudio.net/stream/index.m3u8?extra=abc"}'></div>""")
                    else -> MockResponse().setBody("{}")
                }
            }
            server.start()
            val base = server.url("/")
            val client = VkPlaylistClient(MusicNetwork(), VkEndpoints(base, base, setOf(base.host)))

            for (id in listOf("-1_1", "-1_2", "-1_3")) {
                assertThrows(SourceFailure::class.java) {
                    runBlocking { client.resolve(Track("vk:$id", "A", "B", source = "vk", sourceId = id)) }
                }
            }
            val hls = client.resolve(Track("vk:-1_4", "A", "B", source = "vk", sourceId = "-1_4"))
            assertEquals("application/x-mpegURL", hls.mimeType)
            assertEquals("https://cs2.vkuseraudio.net/stream/index.m3u8?extra=abc", hls.url)
        }
    }

    @Test fun `AUD-030 propagates 429 and 403 rate limits from section reload and playableOrNull`() = runBlocking {
        MockWebServer().use { server ->
            val playlistUrl = "https://vk.com/music/playlist/42_2_hash"
            val audioRow = JSONArray(listOf(77, 42, "", "Track", "Artist", 180) + List(26) {
                if (it == 7) "//actHash///urlHash/" else ""
            })
            val section = JSONObject().put("ownerId", 42).put("id", 2).put("title", "List")
                .put("hasMore", false).put("list", JSONArray().put(audioRow))
            val sectionJson = JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(section))).toString()
            var mode = "429_section"
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.clone().readUtf8()
                    return when {
                        request.path == "/music/playlist/42_2_hash" -> MockResponse().setBody("<html></html>")
                        request.path == "/audio42_77" -> MockResponse().setResponseCode(403)
                        request.path == "/al_audio.php" && body.contains("act=load_section") -> when (mode) {
                            "429_section" -> MockResponse().setResponseCode(429).setHeader("Retry-After", "12")
                            else -> MockResponse().setBody(sectionJson)
                        }
                        request.path == "/al_audio.php?act=reload_audio" -> when (mode) {
                            "403_reload" -> MockResponse().setResponseCode(403)
                            else -> MockResponse().setResponseCode(429).setHeader("Retry-After", "9")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val base = server.url("/")
            val endpoints = VkEndpoints(base, base, setOf(base.host))
            val client = VkPlaylistClient(MusicNetwork(), endpoints)
            val catalog = CatalogTrack("vk", "42_77", "Track", listOf("Artist"), durationMs = 180_000L, pageUrl = playlistUrl)
            val track = Track(catalog.key, catalog.title, catalog.artist, durationMs = catalog.durationMs,
                source = "vk", sourceId = catalog.id, sourceUrl = catalog.pageUrl)

            val rateLimited = assertThrows(SourceFailure::class.java) { runBlocking { client.resolve(track) } }
            assertEquals(429, rateLimited.httpCode)
            assertEquals("12", rateLimited.retryAfter)

            mode = "403_reload"
            // Note: resolve handles 403 in reloadAudioStream inside playlist scan -> propagates SourceFailure(403)
            val forbidden = assertThrows(SourceFailure::class.java) { runBlocking { client.resolve(track) } }
            assertEquals(403, forbidden.httpCode)

            // HIGH-09: track-level 403 in playableOrNull returns null so CatalogMatcher can fall back,
            // while 429 rate limits still propagate to pause the import.
            assertNull(client.playableOrNull(catalog))

            mode = "429_reload"
            val catalogRateLimited = assertThrows(SourceFailure::class.java) { runBlocking { client.playableOrNull(catalog) } }
            assertEquals(429, catalogRateLimited.httpCode)
        }
    }

    @Test fun `AUD-030 falls back to track page with remembered access key and validates HLS manifest`() = runBlocking {
        MockWebServer().use { server ->
            val playlistUrl = "https://vk.com/music/playlist/42_3_hash"
            val hlsUrl = "https://cs2.vkuseraudio.net/stream/index.m3u8?extra=hls"
            val audioRow = JSONArray(listOf(88, 42, "", "Track HLS", "Artist", 120) + List(26) {
                when (it) {
                    7 -> "//actKey///urlKey/"
                    else -> ""
                }
            })
            val rowWithKey = JSONArray(audioRow.toString()).put(24, "secretAccess")
            val emptySection = JSONObject().put("ownerId", 42).put("id", 3).put("title", "List")
                .put("hasMore", false).put("list", JSONArray())
            val firstSection = JSONObject().put("ownerId", 42).put("id", 3).put("title", "List")
                .put("hasMore", false).put("list", JSONArray().put(rowWithKey))
            var phase = 1
            var manifestBody = "#EXTM3U\n#EXTINF:60.0,\nseg1.ts\n#EXTINF:60.0,\nseg2.ts\n#EXT-X-ENDLIST\n"

            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.clone().readUtf8()
                    return when {
                        request.path == "/music/playlist/42_3_hash" -> MockResponse().setBody("<html></html>")
                        request.path == "/al_audio.php" && body.contains("act=load_section") -> {
                            val sec = if (phase == 1) firstSection else emptySection
                            MockResponse().setBody(JSONObject().put("payload", JSONArray().put(0).put(JSONArray().put(sec))).toString())
                        }
                        request.path == "/audio42_88_secretAccess" -> {
                            val pageRow = JSONArray(rowWithKey.toString()).put(2, hlsUrl)
                            val payload = JSONObject().put("list", JSONArray().put(pageRow)).toString()
                            MockResponse().setBody("<html><script>window.__INITIAL_STATE__ = $payload;</script></html>")
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val mediaClient = OkHttpClient.Builder().addInterceptor { chain ->
                val req = chain.request()
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(manifestBody.toResponseBody("application/x-mpegURL".toMediaType())).build()
            }.build()
            val base = server.url("/")
            val endpoints = VkEndpoints(base, base, setOf(base.host))
            val client = VkPlaylistClient(MusicNetwork(mediaHttp = mediaClient), endpoints)
            val target = (PlaylistLink.parse(playlistUrl) as PlaylistLink.Vk).target
            client.playlistPreview(target) // remembers accessKey "secretAccess" for 42_88

            phase = 2 // playlist stops returning track 42_88 -> must fall back to /audio42_88_secretAccess
            val item = CatalogTrack("vk", "42_88", "Track HLS", listOf("Artist"), durationMs = 120_000L, pageUrl = playlistUrl)
            assertNotNull(client.playableOrNull(item))

            // Invalidate stream cache & simulate truncated HLS manifest without #EXT-X-ENDLIST -> playableOrNull rejects it.
            client.invalidateStream(item.key)
            manifestBody = "#EXTM3U\n#EXTINF:20.0,\nseg1.ts\n"
            assertNull(client.playableOrNull(item))
        }
    }
}
