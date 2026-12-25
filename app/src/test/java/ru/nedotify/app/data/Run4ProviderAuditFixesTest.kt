package ru.nedotify.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class Run4ProviderAuditFixesTest {

    // -------------------------------------------------------------------------
    // [HIGH-16] + [HIGH-17] VK session active origin, effectiveHash, GET warmup, offerRefreshing
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-16 HIGH-17 vk fetchPlaylist preserves extracted effectiveHash in track pageUrl and resolve warms session`() = runTest {
        val requests = CopyOnWriteArrayList<String>()
        val audioUrl = "https://cs9-1v4.vkuseraudio.net/p1/test.mp3?extra=1"
        val htmlWithHashAndTrack = """
            <html><head><meta property="og:title" content="Test VK Playlist"></head>
            <body>
            <script>
            window.__INITIAL_STATE__ = {
              "ownerId": "-2000123",
              "playlistId": "456",
              "accessHash": "extractedhash789",
              "hasMore": 0,
              "list": [
                [999, -2000123, "$audioUrl", "Warm Track", "Warm Artist", 210, 0, 0, "", 0, 0, 0, 0, "//act1///url1", "", 0, "", 0, 0, 0, 0, 0, 0, 0, ""]
              ]
            };
            </script>
            </body></html>
        """.trimIndent()

        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += "${request.method} ${request.path}"
                    return when {
                        request.method == "GET" && request.path?.startsWith("/music/playlist/-2000123_456") == true ->
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Set-Cookie", "remixnsid=warmed; Path=/")
                                .setBody(htmlWithHashAndTrack)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            val base = server.url("/")
            val endpoints = VkEndpoints(
                webBase = base,
                mobileBase = base,
                allowedHosts = VkEndpoints.DEFAULT_ALLOWED_HOSTS + base.host,
            )
            val client = VkPlaylistClient(MusicNetwork(), endpoints)
            val target = VkLinkTarget.Playlist(
                ownerId = "-2000123",
                playlistId = "456",
                accessHash = "",
                url = "https://vk.com/music/playlist/-2000123_456".toHttpUrl(),
            )
            val preview = client.playlistPreview(target)
            assertEquals(1, preview.tracks.size)
            val item = preview.tracks.single()
            assertTrue(
                "Extracted effectiveHash must be preserved in track pageUrl: ${item.pageUrl}",
                item.pageUrl.contains("-2000123_456_extractedhash789"),
            )

            // Fresh client to verify resolve() warms session with GET to playlist referer and extracts stream
            requests.clear()
            val freshClient = VkPlaylistClient(MusicNetwork(), endpoints)
            val track = Track(
                id = "vk:-2000123_999",
                title = "Warm Track",
                artist = "Warm Artist",
                durationMs = 210_000L,
                source = "vk",
                sourceId = "-2000123_999",
                sourceUrl = item.pageUrl,
            )
            val resolved = freshClient.resolve(track)
            assertEquals(audioUrl, resolved.url)
            assertTrue(
                "Expected warming GET request before any POST, got: $requests",
                requests.firstOrNull()?.startsWith("GET /music/playlist/-2000123_456_extractedhash789") == true,
            )
        }
    }

    @Test
    fun `HIGH-16 vk session updates active origin on vk_com to vk_ru redirect for al_audio POST`() = runTest {
        val postedUrls = CopyOnWriteArrayList<String>()
        val postedReferers = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url
                when {
                    req.method == "GET" && url.host == "vk.com" ->
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", "https://vk.ru${url.encodedPath}")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    req.method == "GET" && url.host == "vk.ru" ->
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Set-Cookie", "remixsid=vkru; Domain=vk.ru; Path=/")
                            .body("""<html><head><meta property="og:title" content="VK RU"></head><body></body></html>"""
                                .toResponseBody("text/html".toMediaType()))
                            .build()
                    req.method == "POST" && url.encodedPath == "/al_audio.php" -> {
                        postedUrls += url.toString()
                        postedReferers += req.header("Referer").orEmpty()
                        val ajax = """{"payload":[0,[{"ownerId":"-1","playlistId":"2","hasMore":0,"list":[[10,-1,"https://cs1.vkuseraudio.com/a.mp3","Title","Artist",180]]}]]}"""
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ajax.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    else ->
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(404)
                            .message("Not Found")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                }
            }.build()

        val client = VkPlaylistClient(MusicNetwork(http = http))
        val target = VkLinkTarget.Playlist(
            ownerId = "-1",
            playlistId = "2",
            accessHash = "abc",
            url = "https://vk.com/music/playlist/-1_2_abc".toHttpUrl(),
        )
        val preview = client.playlistPreview(target)
        assertEquals(1, preview.tracks.size)
        assertEquals(listOf("https://vk.ru/al_audio.php"), postedUrls)
        assertEquals(listOf("https://vk.ru/music/playlist/-1_2_abc"), postedReferers)
    }

    @Test
    fun `HIGH-17 vk download refreshes expired stream on 403 before progress`() = runTest {
        val resolveCalls = AtomicInteger(0)
        val invalidatedIds = CopyOnWriteArrayList<String>()
        val nowMs = 1_700_000_000_000L
        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "" },
            soundCloudNeedsClientId = { false },
            searchTracks = { _, _ -> emptyList() },
            resolveDirect = { _, source, _ ->
                assertEquals("vk", source)
                val call = resolveCalls.incrementAndGet()
                ResolvedStream(
                    url = "https://cs1.vkuseraudio.com/stream-$call.mp3",
                    mimeType = "audio/mpeg",
                    expiresAt = nowMs + 600_000L,
                )
            },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { throw AssertionError("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
            now = { nowMs },
            invalidateVkDownloadStream = { invalidatedIds += it },
        )
        val track = Track(
            id = "vk:-1_10",
            title = "Song",
            artist = "Artist",
            durationMs = 180_000L,
            source = "vk",
            sourceId = "-1_10",
            sourceUrl = "https://vk.com/audio-1_10",
        )
        val acceptedUrls = mutableListOf<String>()
        val result = coordinator.resolveDownload(
            track = track,
            canTryNext = { true },
            rememberFallback = false,
        ) { stream ->
            acceptedUrls += stream.url
            if (acceptedUrls.size == 1) {
                throw SourceFailure("HTTP 403", httpCode = 403)
            }
        }
        assertEquals("https://cs1.vkuseraudio.com/stream-2.mp3", result.url)
        assertEquals(2, resolveCalls.get())
        assertTrue("VK stream cache must be invalidated before refresh", "vk:-1_10" in invalidatedIds)
    }

    // -------------------------------------------------------------------------
    // [HIGH-18] VK links in PlaylistLink.parse
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-18 vk link parser prioritizes query playlist on audios page and supports 4-segment and access_hash`() {
        val fromAudiosQuery = PlaylistLink.parse("https://vk.com/audios12345?z=audio_playlist-2000123_456/hash789") as PlaylistLink.Vk
        val target1 = fromAudiosQuery.target as VkLinkTarget.Playlist
        assertEquals("-2000123", target1.ownerId)
        assertEquals("456", target1.playlistId)
        assertEquals("hash789", target1.accessHash)

        val fourSegment = PlaylistLink.parse("https://vk.ru/music/playlist/-2000123_456/hashXYZ") as PlaylistLink.Vk
        val target2 = fourSegment.target as VkLinkTarget.Playlist
        assertEquals("-2000123", target2.ownerId)
        assertEquals("456", target2.playlistId)
        assertEquals("hashXYZ", target2.accessHash)

        val queryAccessHash = PlaylistLink.parse("https://vk.com/music/album/-99_88?access_hash=myhash01") as PlaylistLink.Vk
        val target3 = queryAccessHash.target as VkLinkTarget.Playlist
        assertTrue(target3.isAlbum)
        assertEquals("-99", target3.ownerId)
        assertEquals("88", target3.playlistId)
        assertEquals("myhash01", target3.accessHash)

        val plainProfile = PlaylistLink.parse("https://vk.com/audios12345") as PlaylistLink.Vk
        assertTrue(plainProfile.target is VkLinkTarget.ProfileAudios)
    }

    // -------------------------------------------------------------------------
    // [MED-14] VK CDN allow-list, MediaIdentity, and VkGuestAudioUrl pipeline
    // -------------------------------------------------------------------------

    @Test
    fun `MED-14 vk cdn hosts allowed strictly over https and auth params stripped in mediaIdentity`() {
        val urls = listOf(
            "https://cs9-1v4.vkuseraudio.com/p1/track.mp3?extra=abc&s=1&token=xyz",
            "https://sun9-1.userapi.com/impf/track.mp3?sign=1&hash=2&k=v",
            "https://cdn1.vk-cdn.net/audio/track.m3u8?exp=9999&verify=aa",
            "https://edge.mycdn.me/audio/track.mp3?token_hash=123",
        )
        for (url in urls) {
            assertTrue("Should accept $url", MediaUrlPolicy.accepts("vk", url))
            assertFalse("Must reject HTTP for $url", MediaUrlPolicy.accepts("vk", url.replace("https://", "http://")))
        }
        val id1 = mediaIdentity("https://cs9-1v4.vkuseraudio.com/p1/track.mp3?extra=aaa&hash=1&keep=42")
        val id2 = mediaIdentity("https://cs9-1v4.vkuseraudio.com/p1/track.mp3?extra=bbb&hash=2&keep=42")
        assertEquals(id1, id2)
        assertEquals("https://cs9-1v4.vkuseraudio.com/p1/track.mp3?keep=42", id1)
    }

    @Test
    fun `MED-14 vk guest audio url supports mobile hosts and multi-operation tab pipeline`() {
        val target = "https://cs1.vkuseraudio.com/p1/song.mp3"
        // Operations applied by decoder in reverse order: v -> r -> x -> s
        // So encoder applies in forward order: s^-1 (shuffle), x, r^-1, v
        val xorKey = 'K'.code
        val shift = 7L
        val shuffled = encodeVkShuffle(target, 13L)
        val xored = buildString(shuffled.length) { shuffled.forEach { append((it.code xor xorKey).toChar()) } }
        val shifted = encodeVkShift(xored, shift)
        val reversed = shifted.reversed()

        val encodedSource = encodeVkAudioBase64(reversed)
        // Decoder executes operations.asReversed(): first v, then r, then x, then s
        val opsSpec = "s\u000B13\tx\u000BK\tr\u000B7\tv"
        val encodedOps = encodeVkAudioBase64(opsSpec)

        val mobileUrl = "https://m.vk.ru/mp3/audio_api_unavailable.mp3?extra=$encodedSource#$encodedOps".toHttpUrl()
        val decoded = decodeVkGuestAudioUrl(mobileUrl)
        assertEquals(target, decoded?.toString())
    }

    // -------------------------------------------------------------------------
    // [HIGH-19] LMusic duration tolerance, VBR without Xing, expiresAt, chunked 200, 206, CDN
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-19 lmusic duration tolerance, VBR without Xing, chunked 200, relaxed 206, expiresAt and CDN`() = kotlinx.coroutines.runBlocking {
        assertTrue(matchesLMusicRecordingDuration(200_000L, 191_000L))  // -4.5% within -5%
        assertTrue(matchesLMusicRecordingDuration(200_000L, 245_000L))  // +22.5% within +25%
        assertFalse(matchesLMusicRecordingDuration(200_000L, 150_000L)) // -25% rejected
        assertFalse(matchesLMusicRecordingDuration(200_000L, 260_000L)) // +30% rejected

        assertTrue(MediaUrlPolicy.accepts("lmusic", "https://cdn1.lmusic.kz/stream/42.mp3?sig=1"))
        assertFalse(MediaUrlPolicy.accepts("lmusic", "https://lmusic.kz/api/stream/42?sig=1"))
        assertFalse(MediaUrlPolicy.accepts("lmusic", "https://evil.example/42.mp3"))

        // Verify mp3ProbeLength handles chunked 200 OK (contentLength == -1) and relaxed 206 Content-Range (last > start + 64KB)
        val networkForLength = MusicNetwork()
        val dummyReq = okhttp3.Request.Builder().url("https://lmusic.kz/api/stream/42").build()
        val chunked200Resp = Response.Builder()
            .request(dummyReq)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(object : okhttp3.ResponseBody() {
                override fun contentType() = "audio/mpeg".toMediaType()
                override fun contentLength() = -1L
                override fun source() = okio.Buffer()
            })
            .build()
        assertEquals(0L, networkForLength.mp3ProbeLength(chunked200Resp, 0L))

        val relaxed206Resp = Response.Builder()
            .request(dummyReq)
            .protocol(Protocol.HTTP_1_1)
            .code(206)
            .message("Partial Content")
            .header("Content-Range", "bytes 0-131071/1000000")
            .body("ID3".toResponseBody("audio/mpeg".toMediaType()))
            .build()
        assertEquals(1_000_000L, networkForLength.mp3ProbeLength(relaxed206Resp, 0L))

        val validMp3Http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "audio/mpeg")
                .body("ID3validmp3bytes".toResponseBody("audio/mpeg".toMediaType()))
                .build()
        }.build()
        val store = InMemorySecretStore()
        val sources = ExtraTrackSources(MusicNetwork(mediaHttp = validMp3Http), ProviderConnections(store, validMp3Http))
        val before = System.currentTimeMillis()

        // 1) VBR without Xing/VBRI: duration estimate differs, hasSeekHeader = false -> must NOT reject
        val vbrStream = sources.resolveLMusic("42", expectedDurationMs = 200_000L) {
            Mp3DurationProbe(durationMs = 62_000L, hasSeekHeader = false)
        }
        assertEquals("https://lmusic.kz/api/stream/42", vbrStream.url)
        assertTrue("LMusic ResolvedStream must set expiresAt > now", vbrStream.expiresAt >= before + 14 * 60_000L)

        // 2) Authoritative Xing/VBRI within tolerant bounds (-4.5%) -> accepted
        val xingOk = sources.resolveLMusic("42", expectedDurationMs = 200_000L) {
            Mp3DurationProbe(durationMs = 191_000L, hasSeekHeader = true)
        }
        assertEquals("https://lmusic.kz/api/stream/42", xingOk.url)

        // 3) Authoritative Xing/VBRI far outside bounds (-70%) -> rejected
        val xingBad = assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking {
                sources.resolveLMusic("42", expectedDurationMs = 200_000L) {
                    Mp3DurationProbe(durationMs = 60_000L, hasSeekHeader = true)
                }
            }
        }
        assertTrue(xingBad.message.orEmpty().contains("полную запись"))

        // 4) Chunked 200 / unknown duration -> falls back to probeMp3(url) and succeeds for valid MP3
        val chunkedStream = sources.resolveLMusic("42", expectedDurationMs = 200_000L) {
            Mp3DurationProbe(durationMs = null, hasSeekHeader = false)
        }
        assertEquals("https://lmusic.kz/api/stream/42", chunkedStream.url)
        assertTrue(chunkedStream.expiresAt > before)
    }

    // -------------------------------------------------------------------------
    // [HIGH-21] + [HIGH-22] + [MED-17] Deezer timeout, short links, shared budget & quota error
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-21 deezer playlists fetch converts timeout into SourceConnectionFailure`() = runTest {
        val slowHttp = OkHttpClient.Builder().addInterceptor { chain ->
            while (!chain.call().isCanceled()) {
                Thread.sleep(20)
            }
            throw IOException("canceled")
        }.build()
        val budget = SearchProviderBudget()
        val playlists = DeezerPlaylists(MusicNetwork(http = slowHttp), budget)
        var caught: Throwable? = null
        try {
            playlists.playlist("123456")
        } catch (e: Throwable) {
            caught = e
        }
        assertTrue("Expected SourceConnectionFailure on timeout, got: $caught", caught is SourceConnectionFailure)
    }

    @Test
    fun `MED-17 deezer short link resolver enforces https allow-list and 4-hop limit`() = runTest {
        assertTrue(isDeezerShortLink("https://link.deezer.com/s/32abcXYZ"))
        assertFalse(isDeezerShortLink("http://link.deezer.com/s/32abcXYZ"))
        assertFalse(isDeezerShortLink("https://evil.example/s/32abcXYZ"))

        // Valid 2-hop redirect to www.deezer.com/playlist/987654
        val validHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            val loc = when (chain.request().url.toString()) {
                "https://link.deezer.com/s/step1" -> "https://link.deezer.com/s/step2"
                "https://link.deezer.com/s/step2" -> "https://www.deezer.com/en/playlist/987654?utm=1"
                else -> null
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (loc != null) 302 else 200)
                .message("OK")
                .apply { if (loc != null) header("Location", loc) }
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        val resolved = resolveDeezerShortLinkUrl(MusicNetwork(http = validHttp), "https://link.deezer.com/s/step1".toHttpUrl())
        assertEquals("https://www.deezer.com/en/playlist/987654?utm=1", resolved)

        // Foreign host rejected
        val foreignHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "https://evil.example/playlist/987654")
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking {
                resolveDeezerShortLinkUrl(MusicNetwork(http = foreignHttp), "https://link.deezer.com/s/bad".toHttpUrl())
            }
        }

        // > 4 hops rejected
        val loopHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "https://link.deezer.com/s/next")
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking {
                resolveDeezerShortLinkUrl(MusicNetwork(http = loopHttp), "https://link.deezer.com/s/next".toHttpUrl())
            }
        }
    }

    @Test
    fun `HIGH-22 WaveCatalog and HomeDeezerCatalog share SearchProviderBudget and detect deezer quota error`() = runTest {
        val hits = AtomicInteger(0)
        val quotaHttp = OkHttpClient.Builder().addInterceptor { chain ->
            hits.incrementAndGet()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"error":{"type":"QuotaException","code":4,"message":"Quota limit exceeded"}}"""
                    .toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        var clock = 10_000L
        val sharedBudget = SearchProviderBudget { clock }
        val network = MusicNetwork(http = quotaHttp)

        val homeCatalog = HomeDeezerCatalog(network, sharedBudget)
        val firstFailure = assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking { homeCatalog.popular() }
        }
        assertEquals(429, firstFailure.httpCode)
        assertEquals(1, hits.get())

        // WaveCatalog sharing the same budget must see cooldown and NOT perform a 2nd HTTP call
        val waveCatalog = WaveCatalog(network, WaveRankingConfig(), sharedBudget)
        val chart = waveCatalog.deezerChartTracks()
        assertTrue(chart.isEmpty())
        assertEquals("Shared SearchProviderBudget cooldown must block WaveCatalog HTTP hit", 1, hits.get())
    }

    // -------------------------------------------------------------------------
    // [HIGH-23] + [MED-18] MusicBrainz download/backup/label & negative nanoTime safety
    // -------------------------------------------------------------------------

    @Test
    fun `HIGH-23 musicbrainz is downloadable, round-trips in BackupCodec, and has label`() {
        val uuid = "12345678-1234-1234-1234-1234567890ab"
        val valid = Track(
            id = "musicbrainz:$uuid",
            title = "Recording",
            artist = "Artist",
            durationMs = 180_000L,
            source = "musicbrainz",
            sourceId = uuid,
        )
        val invalid = valid.copy(id = "musicbrainz:not-a-uuid", sourceId = "not-a-uuid")
        assertTrue(canDownloadTrack(valid))
        assertFalse(canDownloadTrack(invalid))
        assertEquals("MusicBrainz", CommonSourceUtils.sourceLabel("musicbrainz"))
        assertEquals("https://musicbrainz.org/recording/$uuid", canonicalTrackPage(valid))

        val backup = LibraryBackup(
            libraryId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            exportedAt = 1_700_000_000_000L,
            tracks = listOf(valid),
            playlists = emptyList(),
            history = emptyList(),
        )
        val decoded = BackupCodec.decode(BackupCodec.encode(backup))
        assertEquals(1, decoded.tracks.size)
        assertEquals("musicbrainz:$uuid", decoded.tracks.single().id)
        assertEquals("https://musicbrainz.org/recording/$uuid", decoded.tracks.single().sourceUrl)
    }

    // -------------------------------------------------------------------------
    // [MED-15] + [MED-16] + [MED-19] Spotify refresh race, revision, link formats, short links, coverArt
    // -------------------------------------------------------------------------

    @Test
    fun `MED-15 MED-16 MED-19 spotify parser supports user, embed, uri, short links, retryAfter, and coverArt fallback`() = runTest {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        assertEquals(PlaylistLink.Spotify(id), PlaylistLink.parse("https://open.spotify.com/user/spotify/playlist/$id"))
        assertEquals(PlaylistLink.Spotify(id), PlaylistLink.parse("https://open.spotify.com/intl-ru/user/alice_99/playlist/$id"))
        assertEquals(PlaylistLink.Spotify(id), PlaylistLink.parse("https://open.spotify.com/embed/playlist/$id"))
        assertEquals(PlaylistLink.Spotify(id), PlaylistLink.parse("spotify:user:spotify:playlist:$id"))

        val short1 = PlaylistLink.parse("https://spotify.link/abc123")
        assertTrue(short1 is PlaylistLink.SpotifyShortLink)
        val short2 = PlaylistLink.parse("https://spoti.fi/xyz987")
        assertTrue(short2 is PlaylistLink.SpotifyShortLink)

        // Resolve spotify.link -> open.spotify.com/playlist/<id>
        val spotifyShortHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            val loc = when (chain.request().url.host) {
                "spotify.link" -> "https://open.spotify.com/playlist/$id?si=abc"
                else -> null
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (loc != null) 302 else 200)
                .message("OK")
                .apply { if (loc != null) header("Location", loc) }
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        val resolvedId = resolveSpotifyShortLinkId(MusicNetwork(http = spotifyShortHttp), "https://spotify.link/abc123".toHttpUrl())
        assertEquals(id, resolvedId)

        // Foreign host rejected
        val foreignSpotifyHttp = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "https://evil.example/playlist/$id")
                .body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking {
                resolveSpotifyShortLinkId(MusicNetwork(http = foreignSpotifyHttp), "https://spotify.link/evil".toHttpUrl())
            }
        }

        // retryAfter propagated in spotifyFailure
        val mapped = spotifyFailure(SourceFailure("429", httpCode = 429, retryAfter = "120"))
        assertEquals(429, mapped.httpCode)
        assertEquals("120", mapped.retryAfter)

        // parseSpotifyEmbed coverArt.sources fallback
        val embedHtml = """
            <html><body><script id="__NEXT_DATA__" type="application/json">{
              "props":{"pageProps":{"state":{"data":{"entity":{
                "name":"Embed Mix",
                "coverArt":{"sources":[{"url":"https://i.scdn.co/image/cover123"}]},
                "trackList":[{"uri":"spotify:track:1111111111111111111111","title":"Song A","subtitle":"Artist A","duration":180000}]
              }}}}}
            }</script></body></html>
        """.trimIndent()
        val parsed = parseSpotifyEmbed(embedHtml)
        assertEquals("https://i.scdn.co/image/cover123", parsed.coverUrl)
        assertEquals(1, parsed.tracks.size)
    }

    @Test
    fun `MED-15 MED-16 providerConnections increments spotifyRevision on login and logout and guards refresh race`() = runTest {
        val store = InMemorySecretStore()
        var clock = 1_000_000L
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            when {
                url.contains("/api/token") -> {
                    val body = """{"token_type":"Bearer","access_token":"access_token_1","refresh_token":"refresh_token_1","expires_in":3600}"""
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                else -> Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(404)
                    .message("Not Found")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()
        val connections = ProviderConnections(store, http, now = { clock })
        connections.configureSpotify("0123456789abcdef0123456789abcdef")
        val revAfterConfig = connections.status.value.spotifyRevision
        val authUrl = connections.beginSpotifyLogin().toHttpUrl()
        val state = authUrl.queryParameter("state")!!
        connections.handleSpotifyRedirect("${AuthPkce.REDIRECT}?code=authcode1&state=$state")
        val revAfterLogin = connections.status.value.spotifyRevision
        assertTrue("spotifyRevision must increment on exchangeToken", revAfterLogin > revAfterConfig)

        connections.logout("spotify")
        val revAfterLogout = connections.status.value.spotifyRevision
        assertTrue("spotifyRevision must increment on logout(spotify)", revAfterLogout > revAfterLogin)
    }

    @Test
    fun `MED-15 spotify refresh race rejects stale generation instead of returning new account token`() = runTest {
        val store = InMemorySecretStore()
        var clock = 1_000_000L
        val refreshStarted = java.util.concurrent.CountDownLatch(1)
        val allowRefreshFinish = java.util.concurrent.CountDownLatch(1)
        val tokenCalls = AtomicInteger(0)

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            when {
                url.contains("/api/token") -> {
                    val call = tokenCalls.incrementAndGet()
                    val bodyStr = if (call == 1) {
                        // First login: already expired access token
                        """{"token_type":"Bearer","access_token":"old_tok","refresh_token":"old_ref","expires_in":1}"""
                    } else if (call == 2) {
                        // Refresh in flight: pause until logout + new login completes
                        refreshStarted.countDown()
                        allowRefreshFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        """{"token_type":"Bearer","access_token":"stale_refreshed","refresh_token":"old_ref","expires_in":3600}"""
                    } else {
                        // New account login
                        """{"token_type":"Bearer","access_token":"new_account_tok","refresh_token":"new_ref","expires_in":3600}"""
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(bodyStr.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                else -> Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"items":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }.build()

        val connections = ProviderConnections(store, http, now = { clock })
        connections.configureSpotify("0123456789abcdef0123456789abcdef")
        val state1 = connections.beginSpotifyLogin().toHttpUrl().queryParameter("state")!!
        connections.handleSpotifyRedirect("${AuthPkce.REDIRECT}?code=c1&state=$state1")
        // Advance clock past 1s expiry so next call triggers refreshSpotify
        clock += 120_000L

        val refreshError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val worker = Thread {
            try {
                kotlinx.coroutines.runBlocking { connections.spotify.playlists() }
            } catch (t: Throwable) {
                refreshError.set(t)
            }
        }
        worker.start()
        assertTrue("Refresh must start", refreshStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

        // While refresh is in flight, log out and sign into a new Spotify account
        connections.logout("spotify")
        val state2 = connections.beginSpotifyLogin().toHttpUrl().queryParameter("state")!!
        connections.handleSpotifyRedirect("${AuthPkce.REDIRECT}?code=c2&state=$state2")

        allowRefreshFinish.countDown()
        worker.join(5_000L)

        val err = refreshError.get()
        assertTrue("Stale refresh must throw SourceFailure(changed), got: $err", err is SourceFailure)
        assertTrue(err!!.message.orEmpty().contains("изменилось"))
    }

    @Test
    fun `MED-18 musicbrainz rate limiter initializes cleanly without delaying first request`() = runTest {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"artists":[]}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val network = MusicNetwork(http = http)
        val start = System.nanoTime()
        val res = network.waveCatalogResponse("https://musicbrainz.org/ws/2/artist/?query=test&fmt=json")
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertNotNull(res.json.optJSONArray("artists"))
        assertTrue("First MusicBrainz request must not stall (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)
    }

    // -------------------------------------------------------------------------
    // [LOW-04] Hitmos absolute href + data-src + empty playback route explicit error
    // -------------------------------------------------------------------------

    @Test
    fun `LOW-04 hitmos normalizes absolute href, reads data-src cover, and throws explicit playback error`() = runTest {
        val hit = parseWebTrackSearch(
            "hitmos",
            """
            <div class="track-item">
              <img data-src="https://static-c1.hitmos.fm/lazy.jpg">
              <a class="track-item__title" href="https://rus.hitmos.fm/song/12345/?ref=1">Hitmos Song</a>
              <span class="track-item__artist">Hitmos Artist</span>
              <span class="track-item__duration">3:05</span>
            </div>
            """.trimIndent(),
        ).single()
        assertEquals("https://rus.hitmos.fm/song/12345", hit.sourceUrl)
        assertEquals("https://static-c1.hitmos.fm/lazy.jpg", hit.coverUrl)

        val coordinator = StreamResolutionCoordinator(
            isOffline = { false },
            currentQuality = { "high" },
            yandexScope = { "" },
            soundCloudNeedsClientId = { false },
            searchTracks = { _, _ -> emptyList() },
            resolveDirect = { _, _, _ -> throw AssertionError("must not resolve") },
            resolveSoundCloudRenditions = { _, _ -> emptyList() },
            resolveSoundCloudRendition = { throw AssertionError("unused") },
            providerMappings = { emptyList() },
            putProviderMapping = {},
            deleteProviderMapping = { _, _, _ -> },
            freshStream = { null },
            invalidateStream = {},
        )
        var caught: SourceFailure? = null
        try {
            coordinator.resolveRemote(hit)
        } catch (e: SourceFailure) {
            caught = e
        }
        assertNotNull(caught)
        assertEquals("Для этого источника воспроизведение недоступно", caught?.message)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private class InMemorySecretStore : ProviderSecretStore {
        private val map = mutableMapOf<String, String>()
        override fun read(key: String): String? = map[key]
        override fun write(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private fun encodeVkAudioBase64(plain: String): String {
        val vkAlpha = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/"
        val stdAlpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val b64 = Base64.getEncoder().withoutPadding().encodeToString(plain.toByteArray(Charsets.ISO_8859_1))
        return buildString(b64.length) {
            for (ch in b64) {
                val idx = stdAlpha.indexOf(ch)
                append(if (idx >= 0) vkAlpha[idx] else ch)
            }
        }
    }

    private fun encodeVkShift(input: String, shift: Long): String {
        val alpha = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/="
        val len = alpha.length.toLong()
        return buildString(input.length) {
            for (ch in input) {
                val idx = alpha.indexOf(ch)
                if (idx >= 0) {
                    val shifted = (((idx.toLong() + shift) % len) + len) % len
                    append(alpha[shifted.toInt()])
                } else {
                    append(ch)
                }
            }
        }
    }

    private fun encodeVkShuffle(input: String, seed: Long): String {
        val chars = input.toCharArray()
        val size = chars.size
        val positions = IntArray(size)
        var state = abs(seed)
        for (index in positions.lastIndex downTo 0) {
            state = ((size.toLong() * (index + 1)) xor (state + index)) % size
            positions[index] = state.toInt()
        }
        // Inverse of decoder loop (for index in 1 until size: swap(index, positions[size - 1 - index]))
        for (index in size - 1 downTo 1) {
            val other = positions[size - 1 - index]
            val prev = chars[index]
            chars[index] = chars[other]
            chars[other] = prev
        }
        return chars.concatToString()
    }
}
