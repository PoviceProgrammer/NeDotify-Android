package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class YouTubeMetadataTest {
    private fun text(value:String)=JSONObject().put("text",value)
    private fun artist(value:String)=text(value).put("navigationEndpoint",JSONObject().put("browseEndpoint",JSONObject().put("browseId","UC_artist")))
    @Test fun `typed song metadata does not become part of the artist`() {
        assertEquals("Unknown Brain и Chris Linton",youtubeArtist(listOf(text("Композиция"),text(" • "),artist("Unknown Brain"),text(" и "),artist("Chris Linton"))))
    }
    @Test fun `artist without type prefix is not truncated`() {
        assertEquals("Исполнитель",youtubeArtist(listOf(artist("Исполнитель"),text(" • "),text("Альбом"))))
    }
    @Test fun `plain fallback recognizes typed metadata and keeps artist only metadata`() {
        assertEquals("Artist",youtubeArtist(listOf(text("Song"),text(" • "),text("Artist"),text(" • "),text("Album"))))
        assertEquals("Два имени",youtubeArtist(listOf(text("Два имени"))))
    }

    @Test fun fallbackSearchKeepsTheDurationUsedToRejectWrongVersions() = runBlocking {
        val body = """
            {"items":[{"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"TW9d8vYrVFQ"},
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sky High"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Elektronomia"},{"text":"•"},{"text":"4:51"}]}}}
                ]
            }}]}
        """.trimIndent()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val matches = InnerTubeClient(MusicNetwork(http)).search("Elektronomia Sky High")
        val catalogue = Track("deezer:42", "Sky High", "Elektronomia", durationMs = 236_000,
            source = "deezer", sourceId = "42")
        assertEquals(291_000L, matches.single().durationMs)
        assertNull(ResolutionIdentity.admitted(catalogue, matches))
    }

    @Test fun `searchTrack strips localized type prefixes and skips duration or view count tokens`() {
        fun row(videoId: String, title: String, runs: List<JSONObject>): JSONObject = JSONObject().put(
            "musicResponsiveListItemRenderer",
            JSONObject()
                .put("playlistItemData", JSONObject().put("videoId", videoId))
                .put(
                    "flexColumns",
                    org.json.JSONArray(
                        listOf(
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer",
                                JSONObject().put("text", JSONObject().put("runs", org.json.JSONArray(listOf(text(title)))))
                            ),
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer",
                                JSONObject().put("text", JSONObject().put("runs", org.json.JSONArray(runs)))
                            ),
                        )
                    )
                )
        )

        val ruSong = YouTubeCatalog.searchTrack(
            row("aaaaaaaaaaa", "Track One", listOf(text("Композиция"), text(" • "), text("Real Artist"), text(" • "), text("3:45")))
        )!!
        assertEquals("Real Artist", ruSong.artist)
        assertEquals(225_000L, ruSong.durationMs)

        val ruVideo = YouTubeCatalog.searchTrack(
            row("bbbbbbbbbbb", "Track Two", listOf(text("Видео"), text(" • "), text("Video Artist"), text(" • "), text("1,2 млн просмотров"), text(" • "), text("4:10")))
        )!!
        assertEquals("Video Artist", ruVideo.artist)
        assertEquals(250_000L, ruVideo.durationMs)

        val viewsBeforeArtist = YouTubeCatalog.searchTrack(
            row("ccccccccccc", "Track Three", listOf(text("Композиция"), text(" • "), text("450 тыс. просмотров"), text(" • "), text("Actual Band"), text(" • "), text("2:55")))
        )!!
        assertEquals("Actual Band", viewsBeforeArtist.artist)

        val onlyCounts = YouTubeCatalog.searchTrack(
            row("ddddddddddd", "Track Four", listOf(text("Видео"), text(" • "), text("1.5M views"), text(" • "), text("3:12")))
        )!!
        assertEquals("", onlyCounts.artist)

        val numericArtist = YouTubeCatalog.searchTrack(
            row("eeeeeeeeeee", "Track Five", listOf(text("Композиция"), text(" • "), text("21 Savage"), text(" • "), text("3:00")))
        )!!
        assertEquals("21 Savage", numericArtist.artist)
    }

    @Test fun `artist preserves SINGLE release type on singles shelves even without Single subtitle`() {
        val artistId = "UCnAcxgRZ065f_eXK1o85c1w"
        fun browse(id: String, type: String) = JSONObject().put(
            "browseEndpoint",
            JSONObject().put("browseId", id).put(
                "browseEndpointContextSupportedConfigs",
                JSONObject().put("browseEndpointContextMusicConfig", JSONObject().put("pageType", "MUSIC_PAGE_TYPE_$type"))
            )
        )
        fun card(id: String, title: String, subtitle: String) = JSONObject().put(
            "musicTwoRowItemRenderer",
            JSONObject()
                .put("navigationEndpoint", browse(id, "ALBUM"))
                .put("title", JSONObject().put("runs", org.json.JSONArray(listOf(text(title)))))
                .put("subtitle", JSONObject().put("runs", org.json.JSONArray(listOf(text(subtitle)))))
        )
        fun shelf(title: String, vararg items: JSONObject) = JSONObject().put(
            "musicCarouselShelfRenderer",
            JSONObject()
                .put("header", JSONObject().put("musicCarouselShelfBasicHeaderRenderer", JSONObject().put("title", JSONObject().put("runs", org.json.JSONArray(listOf(text(title)))))))
                .put("contents", org.json.JSONArray(items.toList()))
        )

        val response = JSONObject()
            .put("header", JSONObject().put("musicImmersiveHeaderRenderer", JSONObject().put("title", JSONObject().put("runs", org.json.JSONArray(listOf(text("Artist")))))))
            .put(
                "contents",
                JSONObject().put(
                    "singleColumnBrowseResultsRenderer",
                    JSONObject().put(
                        "tabs",
                        org.json.JSONArray(
                            listOf(
                                JSONObject().put(
                                    "tabRenderer",
                                    JSONObject().put(
                                        "content",
                                        JSONObject().put(
                                            "sectionListRenderer",
                                            JSONObject().put(
                                                "contents",
                                                org.json.JSONArray(
                                                    listOf(
                                                        shelf("Albums", card("MPREb_album1", "Full Album", "2024")),
                                                        shelf("Singles & EPs", card("MPREb_single1", "Lead Single", "2025"), card("MPREb_ep1", "Mini EP", "EP")),
                                                    )
                                                )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )

        val page = YouTubeCatalog.artist(response, CatalogKey("youtube", artistId))
        val byId = page.releases.associateBy { it.key.id }
        assertEquals(ReleaseType.ALBUM, byId.getValue("MPREb_album1").type)
        assertEquals(ReleaseType.SINGLE, byId.getValue("MPREb_single1").type)
        assertEquals(ReleaseType.EP, byId.getValue("MPREb_ep1").type)
    }
}
