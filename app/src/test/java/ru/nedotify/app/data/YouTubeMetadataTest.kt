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
}
