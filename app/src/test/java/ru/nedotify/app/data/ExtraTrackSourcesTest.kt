package ru.nedotify.app.data

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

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
        assertEquals(listOf("youtube", "soundcloud", "lmusic"), catalogueAudioSources(deezer.source))
        assertEquals(listOf("youtube", "soundcloud", "lmusic"), catalogueAudioSources(itunes.source))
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

    @Test fun `AUD-023 deezer json quota error triggers 429 and SearchProviderBudget cooldown`() = runTest {
        var hits = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            hits++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"error":{"type":"Exception","code":4,"message":"Quota limit exceeded"}}"""
                    .toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val network = MusicNetwork(http = http)
        val sources = ExtraTrackSources(network, ProviderConnections(store, http))
        var clock = 1_000L
        val budget = SearchProviderBudget { clock }

        val first = assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking { budget.request("deezer") { sources.search("deezer", "song") } }
        }
        assertEquals(429, first.httpCode)
        assertEquals(1, hits)

        val second = assertThrows(SourceFailure::class.java) {
            kotlinx.coroutines.runBlocking { budget.request("deezer") { sources.search("deezer", "song") } }
        }
        assertEquals(429, second.httpCode)
        assertEquals("Cooldown must block second HTTP request", 1, hits)
    }

    @Test fun `hitmos and lmusic web searches run from two characters`() = runTest {
        var hits = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            hits++
            val body = if (chain.request().url.host.contains("hitmos")) {
                """<div class="track-item"><a class="track-item__title" href="/song/79">Two</a><span class="track-item__artist">Artist</span></div>"""
            } else {
                """<div class="c-card-mp3" data-mp3_id="42" data-url="/mp3/two/42/" data-song_name="Two" data-artist_name="Artist"></div>"""
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("text/html".toMediaType()))
                .build()
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val sources = ExtraTrackSources(MusicNetwork(http = http), ProviderConnections(store, http))

        assertTrue(sources.search("hitmos", "a").isEmpty())
        assertTrue(sources.search("lmusic", "a").isEmpty())
        assertEquals("one-character queries must not reach the network", 0, hits)

        assertEquals(1, sources.search("hitmos", "ab").size)
        assertEquals(1, sources.search("lmusic", "ab").size)
        assertEquals(2, hits)
    }

    @Test fun `AUD-035 resolveLMusic wraps slow probe timeout in SourceConnectionFailure`() = runTest {
        val media = OkHttpClient.Builder().addInterceptor { chain ->
            while (!chain.call().isCanceled()) {
                Thread.sleep(20)
            }
            throw IOException("canceled")
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val network = MusicNetwork(mediaHttp = media)
        val sources = ExtraTrackSources(network, ProviderConnections(store, network.http))

        var caught: Exception? = null
        try {
            sources.resolveLMusic("42", 180_000L)
        } catch (failure: Exception) {
            caught = failure
        }
        assertTrue(caught is SourceConnectionFailure)
    }

    @Test fun `resolveLMusic verifies HTTP 200 MP3 in one request and rejects HTTP 200 HTML in one request`() = kotlinx.coroutines.runBlocking {
        var mp3Calls = 0
        var htmlCalls = 0
        val media = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            when (path) {
                "/api/stream/467822" -> {
                    mp3Calls++
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "audio/mpeg")
                        .body("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000audio-bytes".toResponseBody("audio/mpeg".toMediaType()))
                        .build()
                }
                "/api/stream/999999" -> {
                    htmlCalls++
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "audio/mpeg")
                        .body("<html><body>Not audio</body></html>".toResponseBody("audio/mpeg".toMediaType()))
                        .build()
                }
                else -> error("Unexpected path $path")
            }
        }.build()
        val store = object : ProviderSecretStore {
            override fun read(key: String): String? = null
            override fun write(key: String, value: String) = Unit
            override fun remove(key: String) = Unit
        }
        val network = MusicNetwork(mediaHttp = media)
        val sources = ExtraTrackSources(network, ProviderConnections(store, network.http))

        val stream = sources.resolveLMusic("467822", 146_000L)
        assertEquals("https://lmusic.kz/api/stream/467822", stream.url)
        assertEquals("HTTP 200 MP3 must be verified in a single request without a second probeMp3 call", 1, mp3Calls)

        val err = runCatching { sources.resolveLMusic("999999", 146_000L) }.exceptionOrNull()
        assertTrue(err is SourceFailure)
        assertEquals("HTTP 200 HTML must be rejected in a single request without a second probeMp3 call", 1, htmlCalls)
    }
}
