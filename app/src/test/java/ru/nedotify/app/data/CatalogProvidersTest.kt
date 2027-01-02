package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.CatalogBrowserState
import ru.nedotify.app.ui.importableCatalogTracks
import ru.nedotify.app.ui.isCatalogTrackBlocked

class CatalogProvidersTest {
    private val spotify="""{"id":"1234567890123456789012","name":"Север","type":"track","duration_ms":210000,"artists":[{"name":"Артист"}],"album":{"name":"Альбом","images":[{"url":"https://i.scdn.co/image/cover"}]},"preview_url":"https://cdn/preview"}"""
    @Test fun `Spotify parser retains metadata but never consumes preview or credentials`() {
        val track=CatalogParsers.spotifyTrack(JSONObject(spotify))!!
        assertEquals("Север",track.title);assertEquals("Артист",track.artist);assertEquals(210000L,track.durationMs)
        assertEquals("https://open.spotify.com/track/1234567890123456789012",track.pageUrl)
        assertFalse(track.toString().contains("preview"))
        assertNull(CatalogParsers.spotifyTrack(JSONObject(spotify).put("is_local",true)))
        assertNull(CatalogParsers.spotifyTrack(JSONObject(spotify).put("type","episode")))
        assertEquals("",CatalogParsers.spotifyTrack(JSONObject(spotify).put("album",JSONObject("""{"images":[{"url":"https://cover.test/a?token=secret"}]}""")))!!.coverUrl)
    }
    @Test fun `Yandex parser preserves version and ignores podcasts`() {
        val json=JSONObject("""{"id":1234,"title":"Север","version":"Remix","durationMs":120000,"artists":[{"name":"Артист"}],"albums":[{"title":"Альбом"}],"coverUri":"avatars.yandex.net/get-music/%%"}""")
        val track=CatalogParsers.yandexTrack(json)!!
        assertEquals("1234",track.id);assertEquals("Север (Remix)",track.title)
        assertEquals("https://avatars.yandex.net/get-music/400x400",track.coverUrl)
        assertNull(CatalogParsers.yandexTrack(json.put("type","podcast-episode")))
    }
    @Test fun `matcher requires title artist version and similar duration`() {
        val catalog=CatalogTrack("spotify","123","Север",listOf("Артист"),durationMs=180000)
        val match=Track("youtube:abcdefghijk","Артист - Север (Official Audio)","Артист",durationMs=181000,source="youtube",sourceId="abcdefghijk")
        assertEquals(match,CatalogMatcher.match(catalog,listOf(match))?.track)
        assertNull(CatalogMatcher.match(catalog,listOf(match.copy(artist="Чужой",title="Север"))))
        assertNull(CatalogMatcher.match(catalog,listOf(match.copy(title="Артист - Север (Remix)"))))
        assertNull(CatalogMatcher.match(catalog,listOf(match.copy(title="Артист - Север (ремикс)"))))
        assertNull(CatalogMatcher.match(catalog,listOf(match.copy(durationMs=240000))))
        assertNull(CatalogMatcher.match(catalog,listOf(match.copy(id="mismatched"))))
        assertNull(CatalogMatcher.match(catalog.copy(title="Другая песня"),listOf(match)))
    }
    @Test fun `only explicit full MP3 download descriptors can be selected`() {
        fun variant(preview:Any,bitrate:Int=192,url:String="https://storage.mds.yandex.net/info"):JSONObject=JSONObject().put("codec","mp3").put("preview",preview).put("bitrateInKbps",bitrate).put("downloadInfoUrl",url)
        assertEquals(320,YandexDownloadInfo.select(listOf(variant(false),variant(false,320),variant(true,512))).bitrate)
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.select(listOf(variant(true)))}
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.select(listOf(variant("false")))}
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.select(listOf(variant(false,url="https://storage.mds.yandex.net.evil.test/info")))}
    }
    @Test fun `download address rejects credential origins ports and hostile XML`() {
        listOf("http://storage.mds.yandex.net/info","https://storage.mds.yandex.net:444/info","https://user@storage.mds.yandex.net/info","https://127.0.0.1/info","https://storage.yandex.net.evil.test/info").forEach {
            assertThrows(SourceFailure::class.java){YandexDownloadInfo.trustedUrl(it)}
        }
        val xml="<download-info><host>s123.storage.yandex.net</host><path>/resource.mp3</path><ts>1234</ts><s>salt</s></download-info>"
        val result=YandexDownloadInfo.directLink(xml)
        assertTrue(result.startsWith("https://s123.storage.yandex.net/get-mp3/"));assertTrue(result.endsWith("/1234/resource.mp3"))
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.directLink(xml.replace("s123.storage.yandex.net","evil.test"))}
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.directLink("<!DOCTYPE x [<!ENTITY external SYSTEM 'file:///private'>]>$xml")}
        assertThrows(SourceFailure::class.java){YandexDownloadInfo.directLink(xml.replace("/resource.mp3","/../private"))}
    }
    @Test fun `catalog text bounds preserve Unicode and remain exportable for large artist lists`() {
        assertEquals("Артист",CatalogParsers.text("Ар\u0000тист\u0001",300))
        assertEquals("a".repeat(499),CatalogParsers.text("a".repeat(499)+"🎵",500))
        assertEquals("🎵",CatalogParsers.text("🎵",2))
        val metadata=CatalogTrack("yandex","123","Трек",List(20){"🎵".repeat(150)})
        assertTrue(metadata.artist.length<=2048)
        assertFalse(Character.isHighSurrogate(metadata.artist.last()))
    }
    @Test fun `actual song names are not erased as video decorations`() {
        for(title in listOf("Official","Lyrics","HD","4K","Official Audio")) {
            val catalog=CatalogTrack("spotify","123",title,listOf("Artist"),durationMs=180000)
            val candidate=Track("youtube:abcdefghijk","Artist - $title","Artist",durationMs=180000,source="youtube",sourceId="abcdefghijk")
            assertEquals("Actual title $title must remain matchable",candidate,CatalogMatcher.match(catalog,listOf(candidate))?.track)
        }
    }
    @Test fun `official inside the actual title cannot collapse to another song`() {
        val catalog=CatalogTrack("spotify","123","Love Official",listOf("Artist"),durationMs=180000)
        val candidate=Track("youtube:abcdefghijk","Love","Artist",durationMs=180000,source="youtube",sourceId="abcdefghijk")
        assertNull(CatalogMatcher.match(catalog,listOf(candidate)))
        assertNull(CatalogMatcher.match(catalog.copy(title="Love"),listOf(candidate.copy(title="Love Official"))))
    }
    @Test fun `recognizable trailing video annotations still match without changing song identity`() {
        val catalog=CatalogTrack("spotify","123","Love",listOf("Artist"),durationMs=180000)
        for(title in listOf("Artist - Love (Official Audio)","Artist - Love [Lyrics] (HD)","Artist - Love - Official Video")) {
            val candidate=Track("youtube:abcdefghijk",title,"Artist",durationMs=180000,source="youtube",sourceId="abcdefghijk")
            assertEquals(candidate,CatalogMatcher.match(catalog,listOf(candidate))?.track)
        }
    }
    @Test fun `different named remixes remain different recordings`() {
        val original = "Keep Dancing Through The Night"
        val catalog = CatalogTrack("spotify", "123", "$original (DJ Alice Remix)", listOf("Artist"), durationMs = 180_000)
        val candidate = Track("soundcloud:42", "$original (DJ Bruno Remix)", "Artist", durationMs = 180_000,
            source = "soundcloud", sourceId = "42")
        assertNull(CatalogMatcher.match(catalog, listOf(candidate)))
        assertNull(CatalogMatcher.match(catalog, listOf(candidate.copy(title = "$original (Remix)"))))
        val same = candidate.copy(title = "Artist - $original [DJ Alice Remix] (Official Audio)")
        assertEquals(same, CatalogMatcher.match(catalog, listOf(same))?.track)
    }

    @Test fun `source annotations and flattened artist credits preserve recording identity`() {
        val source = Track("youtube:abcdefghijk", "Sky High (Official Video)", "Alice, Bruno",
            durationMs = 180_000, source = "youtube", sourceId = "abcdefghijk")
        val candidate = Track("soundcloud:42", "Sky High", "Alice", durationMs = 180_000,
            source = "soundcloud", sourceId = "42")
        assertEquals(candidate, ResolutionIdentity.admitted(source, listOf(candidate)))
        assertNull(ResolutionIdentity.admitted(source, listOf(candidate.copy(artist = "Charlie"))))
        assertNull(ResolutionIdentity.admitted(source, listOf(candidate.copy(title = "Sky High (Live)"))))
    }

    @Test fun `AUD-017 yandex playlist and favorites skip podcasts and empty-artist items but still fail on missing api rows`(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val store = object : ProviderSecretStore {
                private val values = mutableMapOf("yandex_token" to YandexCredential("ya-secret", "123", "User").json())
                override fun read(key: String) = values[key]
                override fun write(key: String, value: String) { values[key] = value }
                override fun remove(key: String) { values.remove(key) }
            }
            val endpoints = ProviderEndpoints(
                server.url("/spotify/"), server.url("/token"), server.url("/authorize"), server.url("/yandex/"),
            )
            val connections = ProviderConnections(store, OkHttpClient(), endpoints)

            // 1. Playlist with embedded podcast, unembedded empty-artist track fetched via POST tracks, and valid music tracks.
            val playlistBody = JSONObject().put("result", JSONObject()
                .put("title", "Mix")
                .put("trackCount", 4)
                .put("tracks", JSONArray()
                    .put(JSONObject().put("id", "101").put("track", JSONObject()
                        .put("id", 101).put("title", "Song One").put("durationMs", 180000)
                        .put("artists", JSONArray().put(JSONObject().put("name", "Artist A")))))
                    .put(JSONObject().put("id", "102").put("track", JSONObject()
                        .put("id", 102).put("type", "podcast-episode").put("title", "Episode 1")))
                    .put(JSONObject().put("id", "103"))
                    .put(JSONObject().put("id", "104"))
                ))
            server.enqueue(MockResponse().setBody(playlistBody.toString()))
            val fetchedTracks = JSONObject().put("result", JSONArray()
                .put(JSONObject().put("id", 103).put("title", "No Artist Track").put("artists", JSONArray()))
                .put(JSONObject().put("id", 104).put("title", "Song Two").put("durationMs", 200000)
                    .put("artists", JSONArray().put(JSONObject().put("name", "Artist B")))))
            server.enqueue(MockResponse().setBody(fetchedTracks.toString()))

            val playlist = connections.yandex.playlistTracks("123:77")
            assertEquals(listOf("101", "104"), playlist.map { it.id })

            // 2. Liked tracks with a podcast-episode returned in POST tracks succeeds while dropping only the podcast.
            val likedRoot = JSONObject().put("result", JSONObject().put("library", JSONObject()
                .put("tracks", JSONArray()
                    .put(JSONObject().put("id", "201"))
                    .put(JSONObject().put("id", "202")))))
            server.enqueue(MockResponse().setBody(likedRoot.toString()))
            val likedDetails = JSONObject().put("result", JSONArray()
                .put(JSONObject().put("id", 201).put("type", "podcast").put("title", "Podcast Show"))
                .put(JSONObject().put("id", 202).put("title", "Liked Song").put("durationMs", 190000)
                    .put("artists", JSONArray().put(JSONObject().put("name", "Artist C")))))
            server.enqueue(MockResponse().setBody(likedDetails.toString()))

            val liked = connections.yandex.likedTracks()
            assertEquals(listOf("202"), liked.map { it.id })

            // 3. Missing ID in successful POST /tracks succeeds with omittedCount instead of crashing; broken POST without result still throws.
            server.enqueue(MockResponse().setBody(likedRoot.toString()))
            val incompleteDetails = JSONObject().put("result", JSONArray()
                .put(JSONObject().put("id", 202).put("title", "Liked Song").put("durationMs", 190000)
                    .put("artists", JSONArray().put(JSONObject().put("name", "Artist C")))))
            server.enqueue(MockResponse().setBody(incompleteDetails.toString()))

            val likedWithOmitted = connections.yandex.likedTracksCollection()
            assertEquals(listOf("202"), likedWithOmitted.items.map { it.id })
            assertEquals(1, likedWithOmitted.omittedCount)

            server.enqueue(MockResponse().setBody(likedRoot.toString()))
            server.enqueue(MockResponse().setBody("""{"error":"broken"}"""))
            assertThrows(SourceFailure::class.java) { runBlocking { connections.yandex.likedTracksCollection() } }

            server.enqueue(MockResponse().setBody(likedRoot.toString()))
            server.enqueue(MockResponse().setBody("""{"result":["not-an-object"]}"""))
            assertThrows(SourceFailure::class.java) { runBlocking { connections.yandex.likedTracksCollection() } }
        }
    }

    @Test fun `AUD-062 allowPartial caps large Spotify and Yandex collections at 1000 items with truncated flag`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val store = object : ProviderSecretStore {
                private val values = mutableMapOf(
                    "spotify_config" to "a".repeat(32),
                    "spotify_token" to ProviderToken("sp-access", "sp-refresh", 9_999_999_999_999L).json(),
                    "yandex_token" to YandexCredential("ya-secret", "123", "User").json(),
                )
                override fun read(key: String) = values[key]
                override fun write(key: String, value: String) { values[key] = value }
                override fun remove(key: String) { values.remove(key) }
            }
            val endpoints = ProviderEndpoints(
                server.url("/spotify/"), server.url("/token"), server.url("/authorize"), server.url("/yandex/"),
            )
            val connections = ProviderConnections(store, OkHttpClient(), endpoints)

            // Enqueue 20 pages of 50 Spotify playlist tracks where page 20 still reports next != null.
            for (page in 0 until 20) {
                val items = JSONArray()
                repeat(50) { idx ->
                    val global = page * 50 + idx
                    val id = global.toString().padStart(22, 'a')
                    items.put(JSONObject().put("track", JSONObject()
                        .put("id", id)
                        .put("name", "Track $global")
                        .put("type", "track")
                        .put("duration_ms", 180000)
                        .put("artists", JSONArray().put(JSONObject().put("name", "Artist")))))
                }
                server.enqueue(MockResponse().setBody(JSONObject()
                    .put("items", items)
                    .put("total", 1200)
                    .put("next", "https://api.spotify.com/v1/next").toString()))
            }

            val spotifyCollection = connections.spotify.playlistTracksCollection("b".repeat(22), allowPartial = true)
            assertEquals(1000, spotifyCollection.items.size)
            assertTrue(spotifyCollection.truncated)
            assertEquals(1200, spotifyCollection.totalCount)

            // Yandex 1050-track embedded playlist with allowPartial = true keeps first 1000 and marks truncated.
            val yandexRows = JSONArray()
            repeat(1050) { idx ->
                val id = (1000 + idx).toString()
                yandexRows.put(JSONObject().put("id", id).put("track", JSONObject()
                    .put("id", 1000 + idx)
                    .put("title", "YaTrack $idx")
                    .put("durationMs", 180000)
                    .put("artists", JSONArray().put(JSONObject().put("name", "YaArtist")))))
            }
            val yandexPlaylist = JSONObject().put("result", JSONObject()
                .put("title", "Huge")
                .put("trackCount", 1050)
                .put("tracks", yandexRows))
            server.enqueue(MockResponse().setBody(yandexPlaylist.toString()))
            val yandexCollection = connections.yandex.playlistTracksCollection("123:88", allowPartial = true)
            assertEquals(1000, yandexCollection.items.size)
            assertTrue(yandexCollection.truncated)

            // Strict call still throws above 1000.
            server.enqueue(MockResponse().setBody(yandexPlaylist.toString()))
            assertThrows(SourceFailure::class.java) { runBlocking { connections.yandex.playlistTracks("123:88") } }
            Unit
        }
    }

    @Test fun `AUD-031 guest resolution plan passes signed params and exposes multiple bitrate variants`() = runBlocking {
        val seenRequests = mutableListOf<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seenRequests += request
            val body = when (request.url.encodedPath) {
                "/yandex/tracks/42/download-info" -> JSONObject().put("result", JSONArray()
                    .put(JSONObject().put("codec", "mp3").put("preview", false).put("bitrateInKbps", 320)
                        .put("downloadInfoUrl", "https://storage.mds.yandex.net/info320"))
                    .put(JSONObject().put("codec", "mp3").put("preview", false).put("bitrateInKbps", 192)
                        .put("downloadInfoUrl", "https://storage.mds.yandex.net/info192"))
                ).toString().toResponseBody("application/json".toMediaType())
                "/info320", "/info192" -> "<download-info><host>storage.mds.yandex.net</host><path>${request.url.encodedPath}.mp3</path><ts>123</ts><s>salt</s></download-info>"
                    .toResponseBody("application/xml".toMediaType())
                else -> "{}".toResponseBody("application/json".toMediaType())
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val endpoints = ProviderEndpoints(yandexApi = okhttp3.HttpUrl.Builder().scheme("https").host("api.music.yandex.net").encodedPath("/yandex/").build())
        val connections = ProviderConnections(store, client, endpoints)
        val track = Track("yandex:42", "Track", "Artist", durationMs = 180_000L, source = "yandex", sourceId = "42")

        val plan = connections.yandex.resolutionPlan(track)
        assertEquals(listOf(320, 192), plan.variants.map { it.bitrate })
        val infoRequest = seenRequests.single { it.url.encodedPath == "/yandex/tracks/42/download-info" }
        assertNull(infoRequest.header("Authorization"))
        assertNotNull(infoRequest.header("X-Yandex-Music-Client"))
        assertEquals("true", infoRequest.url.queryParameter("can_use_streaming"))
        assertFalse(infoRequest.url.queryParameter("ts").isNullOrBlank())
        assertFalse(infoRequest.url.queryParameter("sign").isNullOrBlank())

        val stream = connections.yandex.resolveVariant(plan.variants[1], plan.expectedDurationMs) { 180_000L }
        assertTrue(stream.url.contains("/info192.mp3"))
    }

    @Test fun `A-11 yandex deleted stubs and omitted playlist ids are skipped with preview warning`() = runBlocking {
        assertTrue(CatalogParsers.isUnsupportedYandexEntity(JSONObject("""{"id":"105","available":false,"error":"not-found"}""")))
        assertTrue(CatalogParsers.isUnsupportedYandexEntity(JSONObject("""{"id":"106","available":false}""")))
        assertTrue(CatalogParsers.isUnsupportedYandexEntity(JSONObject("""{"id":"107","title":"","artists":[]}""")))
        assertFalse(CatalogParsers.isUnsupportedYandexEntity(JSONObject("""{"id":"108","title":"Playable Via Fallback","available":false,"artists":[{"name":"Artist"}]}""")))

        MockWebServer().use { server ->
            server.start()
            val store = object : ProviderSecretStore {
                private val values = mutableMapOf("yandex_token" to YandexCredential("ya-secret", "123", "User").json())
                override fun read(key: String) = values[key]
                override fun write(key: String, value: String) { values[key] = value }
                override fun remove(key: String) { values.remove(key) }
            }
            val endpoints = ProviderEndpoints(
                server.url("/spotify/"), server.url("/token"), server.url("/authorize"), server.url("/yandex/"),
            )
            val connections = ProviderConnections(store, OkHttpClient(), endpoints)

            val playlistBody = JSONObject().put("result", JSONObject()
                .put("title", "Mix")
                .put("trackCount", 4)
                .put("tracks", JSONArray()
                    .put(JSONObject().put("id", "101").put("track", JSONObject()
                        .put("id", 101).put("title", "Song One").put("durationMs", 180000)
                        .put("artists", JSONArray().put(JSONObject().put("name", "Artist A")))))
                    .put(JSONObject().put("id", "105").put("track", JSONObject()
                        .put("id", "105").put("available", false).put("error", "not-found")))
                    .put(JSONObject().put("id", "106"))
                    .put(JSONObject().put("id", "107"))
                ))
            val batchBody = JSONObject().put("result", JSONArray()
                .put(JSONObject().put("id", 106).put("title", "Song Two").put("durationMs", 190000)
                    .put("artists", JSONArray().put(JSONObject().put("name", "Artist B")))))

            server.enqueue(MockResponse().setBody(playlistBody.toString()))
            server.enqueue(MockResponse().setBody(batchBody.toString()))

            val collection = connections.yandex.playlistTracksCollection("123:55")
            assertEquals(listOf("101", "106"), collection.items.map { it.id })
            assertEquals(1, collection.omittedCount)
            server.takeRequest()
            val postBody = server.takeRequest().body.readUtf8()
            assertFalse("Deleted embedded stub must not be re-fetched", postBody.contains("105"))

            server.enqueue(MockResponse().setBody(playlistBody.toString()))
            server.enqueue(MockResponse().setBody(batchBody.toString()))
            val preview = connections.yandex.playlistLinkPreview("users/123/playlists/55") {}
            assertEquals(listOf("101", "106"), preview.tracks.map { it.id })
            assertTrue(preview.warning.orEmpty().contains("удалена или недоступна"))
        }
    }

    @Test fun `A-21 yandex resolveVariant follows trusted redirect without oauth and blocks untrusted host`() = runBlocking {
        val seenRequests = mutableListOf<okhttp3.Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seenRequests += request
            when (request.url.host) {
                "storage.mds.yandex.net" -> {
                    val location = if (request.url.encodedPath == "/good") {
                        "https://s1.storage.yandex.net/resolved-info"
                    } else {
                        "https://evil.test/steal"
                    }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                        .header("Location", location)
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                "s1.storage.yandex.net" -> {
                    val xml = "<download-info><host>s1.storage.yandex.net</host><path>/track.mp3</path><ts>123</ts><s>salt</s></download-info>"
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(xml.toResponseBody("application/xml".toMediaType()))
                        .build()
                }
                else -> error("Untrusted host must never be contacted: ${request.url}")
            }
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val connections = ProviderConnections(store, client)

        val stream = connections.yandex.resolveVariant(
            YandexDownloadVariant("https://storage.mds.yandex.net/good", 320),
            180_000L,
        ) { 180_000L }
        assertTrue(stream.url.startsWith("https://s1.storage.yandex.net/get-mp3/"))
        assertEquals(listOf("storage.mds.yandex.net", "s1.storage.yandex.net"), seenRequests.map { it.url.host })
        assertTrue(seenRequests.all { it.header("Authorization") == null })

        seenRequests.clear()
        assertThrows(SourceFailure::class.java) {
            runBlocking {
                connections.yandex.resolveVariant(
                    YandexDownloadVariant("https://storage.mds.yandex.net/evil", 320),
                    180_000L,
                ) { 180_000L }
            }
        }
        assertEquals(listOf("storage.mds.yandex.net"), seenRequests.map { it.url.host })
    }

    @Test fun `A-12 spotifyTrack keeps is_playable false non-local tracks while rejecting local and non-tracks`() {
        val unplayable = JSONObject(spotify).put("is_playable", false)
        val parsed = CatalogParsers.spotifyTrack(unplayable)
        assertNotNull(parsed)
        assertEquals("1234567890123456789012", parsed!!.id)
        assertEquals("Север", parsed.title)

        assertNull(CatalogParsers.spotifyTrack(JSONObject(spotify).put("is_local", true).put("is_playable", false)))
        assertNull(CatalogParsers.spotifyTrack(JSONObject(spotify).put("type", "episode").put("is_playable", false)))
    }

    @Test fun `A-21 catalog browser blocking aligns with cross-provider fallback and importable tracks`() {
        val availableYandex = CatalogTrack("yandex", "1", "Available", listOf("Artist"))
        val fallbackYandex = CatalogTrack("yandex", "2", "Fallback", listOf("Artist"), availability = TrackAvailability.UNAVAILABLE)
        val confirmedDeadYandex = CatalogTrack("yandex", "3", "Dead", listOf("Artist"), availability = TrackAvailability.UNAVAILABLE)
        val yandexState = CatalogBrowserState(
            provider = "yandex",
            tracks = listOf(availableYandex, fallbackYandex, confirmedDeadYandex),
            trackAvailability = mapOf(confirmedDeadYandex.key to TrackAvailability.UNAVAILABLE),
        )
        assertFalse(isCatalogTrackBlocked(yandexState, availableYandex))
        assertFalse(isCatalogTrackBlocked(yandexState, fallbackYandex))
        assertTrue(isCatalogTrackBlocked(yandexState, confirmedDeadYandex))
        assertEquals(listOf(availableYandex, fallbackYandex), importableCatalogTracks(yandexState))

        val noFallbackUnavailable = CatalogTrack("hitmos", "9", "External", listOf("Artist"), availability = TrackAvailability.UNAVAILABLE)
        val noFallbackState = CatalogBrowserState(provider = "hitmos", tracks = listOf(noFallbackUnavailable))
        assertTrue(isCatalogTrackBlocked(noFallbackState, noFallbackUnavailable))
        assertTrue(importableCatalogTracks(noFallbackState).isEmpty())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `A-11 catalog import skips ProviderRequestRejectedFailure and normalizes yandex-public key`() = runTest {
        assertEquals("yandex:42", catalogAvailabilityTrackId(CatalogTrack("yandex-public", "42", "Song", listOf("Artist"))))
        assertEquals("yandex:42", catalogAvailabilityTrackId(CatalogTrack("yandex", "42", "Song", listOf("Artist"))))
        assertEquals("vk:-1_2", catalogAvailabilityTrackId(CatalogTrack("vk", "-1_2", "Song", listOf("Artist"))))
        assertNull(catalogAvailabilityTrackId(CatalogTrack("spotify", "1".repeat(22), "Song", listOf("Artist"))))

        val journal = object : CatalogImportJournal {
            var saved: CatalogImportCheckpoint? = null
            override fun read() = saved
            override fun write(checkpoint: CatalogImportCheckpoint) { saved = checkpoint }
            override fun clear() { saved = null }
        }
        val committed = mutableListOf<String>()
        val items = listOf(
            CatalogTrack("yandex", "10", "Rejected", listOf("Artist")),
            CatalogTrack("yandex", "11", "Accepted", listOf("Artist")),
        )
        val controller = CatalogImportController(
            scope = backgroundScope,
            journal = journal,
            resolve = { item ->
                if (item.id == "10") throw ProviderRequestRejectedFailure("Яндекс Музыка отклонила запрос", 401)
                Track("yandex:${item.id}", item.title, item.artist, source = "yandex", sourceId = item.id)
            },
            commit = { _, track -> committed += track.id },
        )
        controller.start("yandex", "Mix", items)
        runCurrent()
        assertFalse(controller.state.value.paused)
        assertNull(controller.state.value.error)
        assertEquals(1, controller.state.value.completed)
        assertEquals(1, controller.state.value.unavailable)
        assertEquals(listOf("yandex:11"), committed)

        // Plain SourceFailure(401) (DROP) still pauses the import.
        val dropJournal = object : CatalogImportJournal {
            var saved: CatalogImportCheckpoint? = null
            override fun read() = saved
            override fun write(checkpoint: CatalogImportCheckpoint) { saved = checkpoint }
            override fun clear() { saved = null }
        }
        val dropController = CatalogImportController(
            scope = backgroundScope,
            journal = dropJournal,
            resolve = { throw SourceFailure("Токен Яндекс Музыки отклонён", 401) },
            commit = { _, _ -> fail("No commit expected on DROP 401") },
        )
        dropController.start("yandex", "Mix", items)
        runCurrent()
        assertTrue(dropController.state.value.paused)
        assertEquals(401, dropController.state.value.errorCode)
        assertEquals(0, dropController.state.value.unavailable)
    }
}
