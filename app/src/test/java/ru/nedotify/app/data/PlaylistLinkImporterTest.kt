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

    @Test fun youtubeBrowseUsesPlaylistIdAndContinuation() = runBlocking {
        val requestPaths = mutableListOf<String?>()
        fun item(id: String, title: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist"}]}}}]}}"""
        val client = InnerTubeClient(network { request ->
            assertEquals("/youtubei/v1/browse", request.url.encodedPath)
            assertEquals("VLPL12345", JSONObject(Buffer().apply { request.body?.writeTo(this) }.readUtf8()).getString("browseId"))
            val continuation = request.url.queryParameter("continuation")
            requestPaths += continuation
            if (continuation == null) """
                {"header":{"musicDetailHeaderRenderer":{"title":{"runs":[{"text":"Your playlist"}]}}},
                 "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                 {"musicPlaylistShelfRenderer":{"contents":[${item("video000001", "First")}],"continuations":[{"nextContinuationData":{"continuation":"page-2"}}]}}
                 ]}}}}]}}}
            """.trimIndent()
            else """{"continuationContents":{"musicPlaylistShelfContinuation":{"contents":[${item("video000002", "Second")}]}}}"""
        })
        val result = client.playlist("PL12345")
        assertEquals(listOf(null, "page-2"), requestPaths)
        assertEquals("Your playlist", result.title)
        assertEquals(listOf("First", "Second"), result.tracks.map { it.directPlaylistTrack().title })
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

    private fun network(body: (Request) -> String) = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body(chain.request()).toResponseBody()).build()
    }.build())
}
