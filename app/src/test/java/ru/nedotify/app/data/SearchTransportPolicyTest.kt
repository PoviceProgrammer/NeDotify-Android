package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SearchTransportPolicyTest {
    @Test fun noExcludedProviderRequestReachesTransportWithinSearch() = runBlocking {
        val calls = AtomicInteger()
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw java.io.IOException("Unexpected transport")
        }.build())
        val result = runCatching { withContext(SearchTransport) { network.get("https://api.music.yandex.net/search") } }
        assertTrue(result.exceptionOrNull() is SourceFailure)
        assertEquals(0, calls.get())
    }

    @Test fun searchDoesNotFollowMetadataRedirectToExcludedOrigin() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://api.music.yandex.net/search"))
            val calls = AtomicInteger()
            val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
                if (SearchSourcePolicy.forbiddenHost(chain.request().url.host)) {
                    calls.incrementAndGet()
                    throw AssertionError("Forbidden host reached search transport")
                }
                chain.proceed(chain.request())
            }.build())
            val result = runCatching { withContext(SearchTransport) { network.get(server.url("/search").toString()) } }
            assertEquals(302, (result.exceptionOrNull() as SourceFailure).httpCode)
            assertEquals(1, server.requestCount)
            assertEquals(0, calls.get())
        }
    }

    @Test fun searchPolicyAllowsOnlyConfirmedLocalYandexCopies() {
        val track = Track("yandex:1", "Song", "Artist", source = "yandex", sourceId = "1",
            coverUrl = "https://avatars.yandex.net/image")
        assertNull(SearchSourcePolicy.admit(MusicSearchHit.Recording(track), false))
        val local = MusicSearchHit.Recording(track, cataloguePlayable = true, availability = SearchAvailability.LOCAL_VERIFIED)
        val admitted = SearchSourcePolicy.admit(local, true) as MusicSearchHit.Recording
        assertEquals("", admitted.track.coverUrl)
        assertEquals(track.id, admitted.track.id)
    }
}
