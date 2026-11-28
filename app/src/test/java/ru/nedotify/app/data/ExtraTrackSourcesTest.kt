package ru.nedotify.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtraTrackSourcesTest {
    @Test fun catalogueTracksKeepIdentityWithoutUsingPreviewUrls() {
        val deezer = deezerTrack(JSONObject("""
            {"id":42,"title":"Song","duration":200,"preview":"https://example.org/preview.mp3",
             "artist":{"name":"Artist"},"album":{"title":"Album","cover_big":"https://cdn-images.dzcdn.net/cover.jpg"}}
        """.trimIndent()))!!
        val itunes = itunesTrack(JSONObject("""
            {"trackId":52,"trackName":"Song","artistName":"Artist","trackTimeMillis":201000,
             "previewUrl":"https://example.org/preview.m4a","artworkUrl100":"https://is1-ssl.mzstatic.com/100x100bb.jpg"}
        """.trimIndent()))!!
        assertEquals("deezer:42", deezer.id)
        assertEquals("https://www.deezer.com/track/42", deezer.sourceUrl)
        assertEquals(200_000L, deezer.durationMs)
        assertEquals("spotify:itunes_52", itunes.id)
        assertEquals("https://music.apple.com/song/52", itunes.sourceUrl)
        assertEquals("https://is1-ssl.mzstatic.com/600x600bb.jpg", itunes.coverUrl)
        assertEquals(listOf("youtube", "soundcloud"), catalogueAudioSources(deezer.source))
        assertEquals(listOf("youtube", "soundcloud"), catalogueAudioSources(itunes.source))
    }

    @Test fun webSearchValidatesPageOriginAndKeepsHitmosExternal() {
        val hit = parseWebTrackSearch("hitmos", """
            <div class="track-item"><img src="https://static-c1.hitmos.fm/art.jpg">
            <a class="track-item__title" href="/song/79">Rock &amp; Roll</a>
            <span class="track-item__artist">Artist</span><span class="track-item__duration">3:17</span></div>
        """.trimIndent()).single()
        assertEquals("Rock & Roll", hit.title)
        assertEquals(197_000L, hit.durationMs)
        assertEquals("https://rus.hitmos.fm/song/79", hit.sourceUrl)
        assertFalse(canDownloadTrack(hit))
        val lm = parseWebTrackSearch("lmusic", """
            <div class="c-card-mp3" data-mp3_id="42" data-url="/mp3/song/42/" data-song_name="Song"></div>
            <div class="c-card-mp3" data-mp3_id="43" data-url="https://example.org/mp3/song/43/" data-song_name="Wrong"></div>
            <div class="c-card-mp3" data-mp3_id="44" data-url="/mp3/song/45/" data-song_name="Wrong ID"></div>
        """.trimIndent()).single()
        assertEquals("lmusic:42", lm.id)
        assertTrue(canDownloadTrack(lm))
        assertTrue(MediaUrlPolicy.accepts("lmusic", "https://lmusic.kz/api/stream/42"))
        assertFalse(MediaUrlPolicy.acceptsAnySource(lm.sourceUrl))
        assertFalse(MediaUrlPolicy.acceptsAnySource("https://lmusic.kz/api/stream/42?target=other"))
    }

    @Test fun mp3ProbeRejectsHtmlEvenWhenAdvertisedAsAudio() = runTest {
        MockWebServer().use { server ->
            val network = MusicNetwork(mediaHttp = OkHttpClient())
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("<html>"))
            server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("ID3audio"))
            val url = server.url("/audio").toString()
            assertFalse(network.probeMp3(url))
            assertTrue(network.probeMp3(url))
            assertEquals("bytes=0-4095", server.takeRequest().getHeader("Range"))
        }
    }
}
