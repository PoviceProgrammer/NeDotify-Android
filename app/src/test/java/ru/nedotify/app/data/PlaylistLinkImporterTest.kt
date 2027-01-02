package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistLinkImporterTest {
    @Test fun vkAndYandexLinksAcceptKnownFormsOnly() {
        assertEquals(PlaylistPlatform.VK, PlaylistLink.parse("https://vk.com/music/playlist/-12_34_abcd").platform)
        assertEquals("/music/playlist/-12_34_abcd", (PlaylistLink.parse("https://vk.com/audio?z=audio_playlist-12_34_abcd") as PlaylistLink.Vk).url.encodedPath)
        assertEquals("/music/playlist/-12_34_hash99", (PlaylistLink.parse("https://vk.com/audio?z=audio_playlist-12_34/hash99") as PlaylistLink.Vk).url.encodedPath)
        assertEquals("/music/playlist/-12_34_abc", (PlaylistLink.parse("https://vk.com/audio?act=audio_playlist-12_34&access_hash=abc") as PlaylistLink.Vk).url.encodedPath)
        assertEquals("/music/album/-12_34_abc", (PlaylistLink.parse("https://vk.com/music/album/-12_34_abc") as PlaylistLink.Vk).url.encodedPath)
        assertEquals("/audios-12", (PlaylistLink.parse("https://vk.com/audios-12") as PlaylistLink.Vk).url.encodedPath)
        val shortVk = PlaylistLink.parse("https://vk.cc/cAb12") as PlaylistLink.Vk
        assertEquals("vk.cc", shortVk.url.host)
        assertEquals("/cAb12", shortVk.url.encodedPath)
        assertThrows(SourceFailure::class.java) { PlaylistLink.parse("https://vk.com.evil.test/music/playlist/-12_34") }
        assertThrows(SourceFailure::class.java) { PlaylistLink.parse("http://vk.com/music/playlist/-12_34") }
        assertEquals(PlaylistLink.Yandex("users/test.user/playlists/103"), PlaylistLink.parse("https://music.yandex.ru/users/test.user/playlists/103"))
        assertEquals(PlaylistLink.Yandex("playlist/b0a55e85-65c6-ce15-1478-6c693d6c525c"),
            PlaylistLink.parse("https://music.yandex.ru/playlists/b0a55e85-65c6-ce15-1478-6c693d6c525c"))
        assertThrows(SourceFailure::class.java) { PlaylistLink.parse("https://music.yandex.ru.fake.invalid/users/a/playlists/103") }
    }

    @Test fun extractsVkTracksAndReportsDeduplicatedCounts() {
        val counts = mutableListOf<Int>()
        val preview = parseVkPlaylist("""
            <meta property="og:title" content="Подборка">
            <div data-audio='[42,-1,null,"First","Artist",100]'></div>
            <div data-audio='[42,-1,null,"First","Artist",100]'></div>
            <div data-audio='[59,-1,null,"Second","Artist",110]'></div>
        """.trimIndent(), counts::add)
        assertEquals("Подборка", preview.title)
        assertEquals(listOf("First", "Second"), preview.tracks.map { it.title })
        assertEquals(listOf(1, 2), counts)
        assertThrows(SourceFailure::class.java) { parseVkPlaylist("<html>Login required</html>") }
    }

    @Test fun parsesYandexGuestMetadataWithoutAccountDependentTracks() {
        val preview = parsePublicYandexPlaylist("""{"result":{"title":"Guest","trackCount":2,"tracks":[
            {"track":{"id":"123","title":"Song","artists":[{"name":"Artist"}]}},{"id":"456"}]}}""")
        assertEquals("yandex-public", preview.tracks.single().provider)
        assertEquals("Song", preview.tracks.single().title)
        assertTrue(preview.warning.orEmpty().contains("1 из 2"))
    }
    @Test fun youtubeShortLinkImportsOneVideoUnlessItIncludesAPlaylist() = runBlocking {
        val id = "Flb1BEM4f60"
        val link = PlaylistLink.parse("https://youtu.be/$id?si=shared") as PlaylistLink.YouTubeVideo
        assertEquals(PlaylistLink.YouTube("PL12345"), PlaylistLink.parse("https://youtu.be/$id?list=PL12345&si=shared"))
        assertEquals(link, PlaylistLink.parse("https://www.youtube.com/watch?v=$id"))
        val client = InnerTubeClient(network { request ->
            when (request.url.encodedPath) {
                "/oembed" -> {
                    assertEquals("www.youtube.com", request.url.host)
                    assertEquals("https://www.youtube.com/watch?v=$id", request.url.queryParameter("url"))
                    """{"title":"Shared video","author_name":"Artist - Topic"}"""
                }
                "/youtubei/v1/player" -> """{"videoDetails":{"lengthSeconds":"215"}}"""
                else -> error("Unexpected request: ${request.url}")
            }
        })
        val preview = client.singleVideoPlaylist(link.id)
        val track = preview.tracks.single().directPlaylistTrack()
        assertEquals("Shared video", preview.title)
        assertEquals("youtube:$id", track.id)
        assertEquals("Artist", track.artist)
        assertEquals(215_000L, track.durationMs)
    }

    @Test fun acceptsKnownPlaylistUrlsAndRejectsForeignOrigins() {
        val spotify = "0aBcDeFgHiJkLmNoPqRsTu"
        assertEquals(PlaylistLink.Spotify(spotify), PlaylistLink.parse("spotify:playlist:$spotify"))
        assertEquals(PlaylistLink.Spotify(spotify), PlaylistLink.parse("https://open.spotify.com/intl-ru/playlist/$spotify?si=x"))
        assertEquals(PlaylistLink.YouTube("PL12345"), PlaylistLink.parse("https://music.youtube.com/watch?v=example&list=PL12345"))
        assertTrue(PlaylistLink.parse("https://on.soundcloud.com/test") is PlaylistLink.SoundCloud)
        listOf("https://youtube.com.invalid/playlist?list=PL12345",
            "https://soundcloud.com@other.invalid/artist/sets/playlist",
            "https://soundcloud.com:1234/a/sets/b",
            "https://soundcloud.com/a/a-single-track",
            "https://open.spotify.com/track/$spotify").forEach { url ->
            assertThrows(SourceFailure::class.java) { PlaylistLink.parse(url) }
        }
    }

    @Test fun pastedSoundCloudShareTextResolvesToTheSingleCleanLink() {
        val short = "https://on.soundcloud.com/ExampleShare123"
        assertEquals(PlaylistLink.parse(short),
            PlaylistLink.parse(normalizePlaylistShare("Мой плейлист\n\u200B<$short>\uFEFF")))
        assertEquals(short, normalizePlaylistShare("[Поделиться]($short)"))
        assertThrows(SourceFailure::class.java) {
            normalizePlaylistShare("$short https://on.soundcloud.com/AnotherShare")
        }
    }

    @Test fun yandexImportIsHiddenWhileTheExistingLinkParserIsRetained() {
        assertFalse(PlaylistPlatform.YANDEX in PlaylistPlatform.importOptions)
        assertFalse(PlaylistPlatform.collectionImportEnabled("yandex"))
        assertEquals(listOf(PlaylistPlatform.SPOTIFY, PlaylistPlatform.YOUTUBE, PlaylistPlatform.SOUNDCLOUD,
            PlaylistPlatform.VK, PlaylistPlatform.DEEZER), PlaylistPlatform.importOptions)
        assertTrue(PlaylistLink.parse("https://music.yandex.ru/users/test/playlists/103") is PlaylistLink.Yandex)
    }

    @Test fun spotifyEmbedParsesTracksAndReportsATruncatedList() {
        val html = """
            <script type="application/json" id="__NEXT_DATA__">
              {"props":{"pageProps":{"state":{"data":{"entity":{"name":"Early albums","totalCount":25,"trackList":[
                {"uri":"spotify:track:0aBcDeFgHiJkLmNoPqRsTu","title":"Opening","subtitle":"The band","duration":215000}
              ]}}}}}}
            </script>
        """.trimIndent()
        val preview = parseSpotifyEmbed(html)
        assertEquals("Early albums", preview.title)
        assertEquals("The band", preview.tracks.single().artist)
        assertEquals(215_000L, preview.tracks.single().durationMs)
        assertTrue(preview.warning.orEmpty().contains("1 из 25"))
        val error = assertThrows(SourceFailure::class.java) { parseSpotifyEmbed("<html>Changed</html>") }
        assertTrue(error.message.orEmpty().contains("подключите", ignoreCase = true))
    }

    @Test fun `A-12 spotifyEmbed filters out local tracks across all local markers`() {
        val html = """
            <script type="application/json" id="__NEXT_DATA__">
              {"props":{"pageProps":{"state":{"data":{"entity":{"name":"Mixed","totalCount":5,"trackList":[
                {"uri":"spotify:track:0aBcDeFgHiJkLmNoPqRsTu","title":"Real Song","subtitle":"Real Artist","duration":210000},
                {"uri":"spotify:track:1aBcDeFgHiJkLmNoPqRsTu","title":"Local Camel","subtitle":"Local Artist","duration":180000,"isLocal":true},
                {"uri":"spotify:track:2aBcDeFgHiJkLmNoPqRsTu","title":"Local Snake","subtitle":"Local Artist","duration":180000,"is_local":true},
                {"uri":"SPOTIFY:LOCAL:Artist:Album:Title:180","title":"Local URI","subtitle":"Local Artist","duration":180000},
                {"track":{"id":"3aBcDeFgHiJkLmNoPqRsTu","name":"Nested Local","type":"track","isLocal":true,"artists":[{"name":"Nested Artist"}]}}
              ]}}}}}}
            </script>
        """.trimIndent()
        val preview = parseSpotifyEmbed(html)
        assertEquals(listOf("0aBcDeFgHiJkLmNoPqRsTu"), preview.tracks.map { it.id })
        assertEquals("Real Song", preview.tracks.single().title)
    }

    @Test fun youtubeBrowseUsesPlaylistIdAndContinuation() = runBlocking {
        val requestContinuations = mutableListOf<String?>()
        fun item(id: String, title: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}]}}"""
        val client = InnerTubeClient(network { request ->
            assertEquals("/youtubei/v1/browse", request.url.encodedPath)
            assertNull(request.url.queryParameter("continuation"))
            assertNull(request.url.queryParameter("ctoken"))
            assertEquals("67", request.header("X-YouTube-Client-Name"))
            assertEquals("https://music.youtube.com", request.header("Origin"))
            val body = JSONObject(Buffer().apply { request.body?.writeTo(this) }.readUtf8())
            val continuation = body.optString("continuation").ifBlank { null }
            requestContinuations += continuation
            if (continuation == null) {
                assertEquals("VLPL12345", body.getString("browseId"))
                """
                {"header":{"musicDetailHeaderRenderer":{"title":{"runs":[{"text":"Your playlist"}]}}},
                 "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                 {"musicPlaylistShelfRenderer":{"contents":[${item("video000001", "First")}],"continuations":[{"nextContinuationData":{"continuation":"page-2"}}]}}
                 ]}}}}]}}}
                """.trimIndent()
            } else {
                assertFalse("Continuation request must omit browseId", body.has("browseId"))
                """{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[${item("video000002", "Second")}]}}}"""
            }
        })
        val result = client.playlist("VLPL12345")
        assertEquals(listOf(null, "page-2"), requestContinuations)
        assertEquals("Your playlist", result.title)
        assertEquals(listOf("First", "Second"), result.tracks.map { it.directPlaylistTrack().title })
    }

    @Test fun youtubeShortsEmptyListRdMixAndSoundCloudDiscoverSetsParseCleanly() {
        val id = "Flb1BEM4f60"
        assertEquals(PlaylistLink.YouTubeVideo(id), PlaylistLink.parse("https://www.youtube.com/shorts/$id?feature=share"))
        assertEquals(PlaylistLink.YouTubeVideo(id), PlaylistLink.parse("https://www.youtube.com/watch?v=$id&list="))
        assertEquals(PlaylistLink.YouTubeVideo(id), PlaylistLink.parse("https://music.youtube.com/watch?v=$id&list=RDAMVM$id"))
        assertEquals(PlaylistLink.YouTubeVideo(id), PlaylistLink.parse("https://music.youtube.com/playlist?list=RDAMVM$id"))
        val scDiscover = PlaylistLink.parse("https://soundcloud.com/discover/sets/personalized-tracks::user:12345") as PlaylistLink.SoundCloud
        assertEquals("/discover/sets/personalized-tracks::user:12345", scDiscover.url.encodedPath)
    }

    @Test fun youtubeSingleVideoPlaylistValidatesHttpsThumbnailAndRejectsLive() = runBlocking {
        val id = "Flb1BEM4f60"
        val httpThumbClient = InnerTubeClient(network { request ->
            when (request.url.encodedPath) {
                "/oembed" -> """{"title":"Clip","author_name":"Artist","thumbnail_url":"http://insecure.example/thumb.jpg"}"""
                "/youtubei/v1/player" -> """{"videoDetails":{"lengthSeconds":"180","isLive":false}}"""
                else -> "{}"
            }
        })
        val preview = httpThumbClient.singleVideoPlaylist(id)
        assertEquals("https://i.ytimg.com/vi/$id/hqdefault.jpg", preview.tracks.single().coverUrl)

        val liveClient = InnerTubeClient(network { request ->
            when (request.url.encodedPath) {
                "/oembed" -> """{"title":"Live Stream","author_name":"Artist"}"""
                "/youtubei/v1/player" -> """{"videoDetails":{"lengthSeconds":"0","isLive":true}}"""
                else -> "{}"
            }
        })
        val error = runCatching { liveClient.singleVideoPlaylist(id) }.exceptionOrNull()
        assertTrue(error is SourceFailure)
    }

    @Test fun soundCloudResolvesAndEnrichesTracksById() = runBlocking {
        val soundCloud = SoundCloudClient(network { request ->
            when (request.url.encodedPath) {
                "/" -> """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                "/assets/player.js" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "/resolve" -> {
                    assertEquals("https://soundcloud.com/artist/sets/test", request.url.queryParameter("url"))
                    """{"id":33,"kind":"playlist","title":"The set","track_count":1,"tracks":[{"id":42}]}"""
                }
                "/tracks" -> {
                    assertEquals("42", request.url.queryParameter("ids"))
                    """[{"id":42,"streamable":true,"title":"First","permalink_url":"https://soundcloud.com/artist/first","user":{"username":"Artist"}}]"""
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })
        val result = soundCloud.playlist("https://soundcloud.com/artist/sets/test")
        assertEquals("The set", result.title)
        assertEquals("soundcloud:42", result.tracks.single().directPlaylistTrack().id)
    }

    @Test fun soundCloudUnavailablePlaylistReportsHowToGetAnAccessibleLink() = runBlocking {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val soundCloud = SoundCloudClient(MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = when (request.url.encodedPath) {
                "/" -> 200 to """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                "/assets/player.js" -> 200 to """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "/resolve" -> {
                    requests.incrementAndGet()
                    404 to """{"errors":[{"error_message":"404 - Not Found"}]}"""
                }
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()))
        val failure = runCatching { soundCloud.playlist("https://soundcloud.com/artist/sets/unavailable") }
            .exceptionOrNull() as SourceFailure
        assertEquals(404, failure.httpCode)
        assertTrue(failure.message.orEmpty().contains("общедоступ", ignoreCase = true))
        assertTrue(failure.message.orEmpty().contains("ссылк", ignoreCase = true))
        assertEquals(1, requests.get())
    }

    @Test fun soundCloudPlaylistKeepsPublicTrackMetadataWhenFullAudioIsUnavailable() = runBlocking {
        fun row(id: Int, policy: String, protocol: String, sharing: String = "public") =
            """{"id":$id,"streamable":true,"policy":"$policy","sharing":"$sharing","title":"Track $id","duration":${if (policy == "SNIP") 30000 else 180000},"full_duration":180000,"permalink_url":"https://soundcloud.com/artist/track-$id","user":{"username":"Artist"},"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"$protocol"}}]}}"""
        val rows = listOf(row(1, "ALLOW", "progressive"), row(2, "BLOCK", "hls"),
            row(3, "SNIP", "hls"), row(4, "ALLOW", "ctr-hls"), row(5, "BLOCK", "hls", "private")).joinToString(",")
        val soundCloud = SoundCloudClient(network { request ->
            when (request.url.encodedPath) {
                "/" -> """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
                "/assets/player.js" -> """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
                "/resolve" -> """{"id":42,"kind":"playlist","title":"Full set","track_count":5,"tracks":[$rows]}"""
                "/search/tracks" -> """{"collection":[$rows]}"""
                else -> error("Unexpected request")
            }
        })
        val preview = soundCloud.playlist("https://soundcloud.com/artist/sets/test")
        assertEquals(listOf("1", "2", "3", "4"), preview.tracks.map { it.id })
        assertEquals(180_000L, preview.tracks[2].durationMs)
        assertTrue(preview.warning.orEmpty().contains("3 из 4"))
        assertTrue(preview.warning.orEmpty().contains("4 из 5"))
        assertEquals(listOf("soundcloud:1"), soundCloud.search("Artist").map { it.id })
    }

    private fun network(body: (Request) -> String) = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body(chain.request()).toResponseBody()).build()
    }.build())
}
