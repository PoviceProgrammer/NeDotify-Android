package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DeezerPlaylistsTest {
    @Test fun searchParsesDedupesValidatesAndBuildsUrlFromId() {
        val page = parseDeezerPlaylistSearch(JSONObject(SEARCH_JSON), index = 0, limit = 25)
        assertEquals(2, page.items.size)
        val rock = page.items[0]
        assertEquals("deezer", rock.source)
        assertEquals("7712423182", rock.id)
        assertEquals("rock", rock.title)
        assertEquals("Yupii", rock.owner)
        assertEquals(35, rock.trackCount)
        // Payload link is never trusted; the URL is built from the validated id.
        assertEquals("https://www.deezer.com/playlist/7712423182", rock.url)
        assertEquals("https://cdn-images.dzcdn.net/images/playlist/abc/500x500-000000-80-0-0.jpg", rock.artwork)
        assertFalse(rock.smart)

        val evil = page.items[1]
        assertEquals("456", evil.id)
        assertEquals("Owner2", evil.owner)
        assertNull(evil.trackCount)
        // Non-dzcdn cover is rejected and the next dzcdn candidate wins.
        assertEquals("https://cdn-images.dzcdn.net/ok.jpg", evil.artwork)
        assertEquals("https://www.deezer.com/playlist/456", evil.url)
    }

    @Test fun searchPaginationUsesNextUrlThenTotal() {
        val fromNext = parseDeezerPlaylistSearch(JSONObject(SEARCH_JSON), index = 0, limit = 25)
        assertEquals(300, fromNext.total)
        assertEquals(25, fromNext.nextIndex)
        assertTrue(fromNext.hasMore)

        val totalOnly = parseDeezerPlaylistSearch(
            JSONObject("""{"data":[{"id":1,"title":"A"},{"id":2,"title":"B"}],"total":5}"""), index = 0, limit = 2)
        assertEquals(2, totalOnly.nextIndex)

        val lastPage = parseDeezerPlaylistSearch(
            JSONObject("""{"data":[{"id":5,"title":"E"}],"total":5}"""), index = 4, limit = 2)
        assertNull(lastPage.nextIndex)
        assertFalse(lastPage.hasMore)
    }

    @Test fun tracksParseThroughDeezerTrackWithoutSubstitution() {
        val page = parseDeezerTrackPage(JSONObject(TRACKS_JSON), index = 0, limit = 100)
        assertEquals(listOf("deezer:85986323"), page.items.map { it.id })
        val track = page.items.single()
        assertEquals("deezer", track.source)
        assertEquals("Song One", track.title)
        assertEquals(226_000L, track.durationMs)
        assertEquals("https://cdn-images.dzcdn.net/cover.jpg", track.coverUrl)
        assertEquals(35, page.total)
        assertEquals(100, page.nextIndex)
    }

    @Test fun quotaErrorMapsTo429AndBudgetCooldownBlocksSecondRequest() = runBlocking {
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { QUOTA_JSON }
        var clock = 1_000L
        val client = DeezerPlaylists(network, SearchProviderBudget { clock }) { clock }

        val first = assertThrows(SourceFailure::class.java) {
            runBlocking { client.search("rock") }
        }
        assertEquals(429, first.httpCode)
        assertEquals(1, hits.get())

        val second = assertThrows(SourceFailure::class.java) {
            runBlocking { client.search("other") }
        }
        assertEquals(429, second.httpCode)
        assertEquals("Cooldown must block second HTTP request", 1, hits.get())
    }

    @Test fun genericErrorIsThrownNotSwallowed() = runBlocking {
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { """{"error":{"type":"Exception","code":700,"message":"boom"}}""" }
        val client = DeezerPlaylists(network, SearchProviderBudget())
        val failure = assertThrows(SourceFailure::class.java) {
            runBlocking { client.search("rock") }
        }
        assertNull(failure.httpCode)
        assertEquals(1, hits.get())
    }

    @Test fun successfulSearchIsCachedUntilTtlExpires() = runBlocking {
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { SEARCH_JSON }
        var clock = 10_000L
        val client = DeezerPlaylists(network, SearchProviderBudget { clock }) { clock }

        val first = client.searchPage("rock", limit = 25, index = 0)
        val second = client.searchPage("  Rock ", limit = 25, index = 0)
        assertEquals(first, second)
        assertEquals("normalized repeat query must hit the cache", 1, hits.get())

        clock += 300_001L
        client.searchPage("rock", limit = 25, index = 0)
        assertEquals("expired entry must be refetched", 2, hits.get())
    }

    @Test fun playlistMetadataAndNotFound() = runBlocking {
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { path ->
            if (path.startsWith("/playlist/999")) NOT_FOUND_JSON else DETAIL_JSON
        }
        val client = DeezerPlaylists(network, SearchProviderBudget())
        val info = client.playlist("7712423182")!!
        assertEquals("rock", info.title)
        assertEquals("Yupii", info.owner)
        assertEquals(35, info.trackCount)
        assertEquals("https://www.deezer.com/playlist/7712423182", info.url)
        assertEquals(info.id, info.toHit().id)

        assertNull(client.playlist("999999999999999"))
        val afterNotFound = hits.get()
        assertNull(client.playlist("abc"))
        assertEquals("malformed id must not reach the network", afterNotFound, hits.get())
    }

    @Test fun `A-24 repeated missing playlists have httpCode 404 and do not trip budget cooldown`() = runBlocking {
        assertEquals(404, DeezerPlaylistNotFound().httpCode)
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { path ->
            when {
                path.startsWith("/playlist/999") -> NOT_FOUND_JSON
                path.startsWith("/search/playlist") -> SEARCH_JSON
                else -> DETAIL_JSON
            }
        }
        var clock = 10_000L
        val budget = SearchProviderBudget { clock }
        val client = DeezerPlaylists(network, budget) { clock }

        repeat(5) { idx ->
            assertNull(client.playlist("999000$idx"))
        }
        assertEquals(5, hits.get())
        assertTrue("404 not-found must not trip Deezer circuit breaker", budget.available("deezer"))

        // Also verify tracksPage propagating DeezerPlaylistNotFound(404) does not trip cooldown.
        val notFound = assertThrows(DeezerPlaylistNotFound::class.java) {
            runBlocking { client.tracksPage("999099") }
        }
        assertEquals(404, notFound.httpCode)
        assertTrue(budget.available("deezer"))

        val existing = client.playlist("7712423182")
        assertEquals("rock", existing?.title)
        assertEquals(2, client.search("rock").size)
    }

    @Test fun playlistIdMismatchIsRejected() = runBlocking {
        val network = fakeNetwork(AtomicInteger(0)) { DETAIL_JSON }
        val client = DeezerPlaylists(network, SearchProviderBudget())
        assertNull(client.playlist("12345"))
        assertEquals("7712423182", client.playlist("7712423182")!!.id)
    }

    @Test fun tracksEndpointAndInvalidId() = runBlocking {
        val hits = AtomicInteger(0)
        val network = fakeNetwork(hits) { path ->
            if (path.endsWith("/tracks")) TRACKS_JSON else DETAIL_JSON
        }
        val client = DeezerPlaylists(network, SearchProviderBudget())
        assertEquals(listOf("deezer:85986323"), client.tracks("7712423182", limit = 100).map { it.id })
        assertEquals(1, hits.get())
        assertTrue(client.tracks("not-a-number").isEmpty())
        assertEquals("malformed id must not reach the network", 1, hits.get())
    }

    @Test fun blankQueryCostsNoRequest() = runBlocking {
        val hits = AtomicInteger(0)
        val client = DeezerPlaylists(fakeNetwork(hits) { SEARCH_JSON }, SearchProviderBudget())
        assertTrue(client.search("   ").isEmpty())
        assertEquals(0, hits.get())
    }

    @Test fun deezerPlaylistUrlParsing() {
        assertEquals("7712423182", deezerPlaylistIdFromUrl("https://www.deezer.com/playlist/7712423182"))
        assertEquals("123", deezerPlaylistIdFromUrl("https://www.deezer.com/en/playlist/123?utm_source=deezer"))
        assertEquals("123", deezerPlaylistIdFromUrl("https://deezer.com/playlist/123"))
        assertNull(deezerPlaylistIdFromUrl("https://www.deezer.com/track/123"))
        assertNull(deezerPlaylistIdFromUrl("https://evil.deezer.com/playlist/123"))
        assertNull(deezerPlaylistIdFromUrl("http://www.deezer.com/playlist/123"))
        assertNull(deezerPlaylistIdFromUrl("https://www.deezer.com/playlist/abc"))
    }

    private fun fakeNetwork(hits: AtomicInteger, body: (String) -> String): MusicNetwork {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            hits.incrementAndGet()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body(chain.request().url.encodedPath).toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return MusicNetwork(http = http)
    }

    private companion object {
        const val SEARCH_JSON = """{"data":[
            {"id":7712423182,"title":"rock","nb_tracks":35,"link":"https://evil.example/phish",
             "picture_big":"https://cdn-images.dzcdn.net/images/playlist/abc/500x500-000000-80-0-0.jpg",
             "user":{"name":"Yupii"}},
            {"id":7712423182,"title":"rock duplicate","nb_tracks":35,"user":{"name":"Yupii"}},
            {"id":"abc","title":"bad id","nb_tracks":3},
            {"id":0,"title":"zero id","nb_tracks":3},
            {"id":123,"title":"  ","nb_tracks":3},
            {"id":456,"title":"Evil cover","nb_tracks":0,"cover_big":"https://evil.example/x.jpg",
             "picture_medium":"https://cdn-images.dzcdn.net/ok.jpg","creator":{"name":"Owner2"}}
        ],"total":300,"next":"https://api.deezer.com/search/playlist?q=rock&limit=25&index=25"}"""
        const val TRACKS_JSON = """{"data":[
            {"id":85986323,"title":"Song One","duration":226,"artist":{"name":"Noir"},
             "album":{"title":"Alb","cover_big":"https://cdn-images.dzcdn.net/cover.jpg"}},
            {"id":85986323,"title":"Dup","duration":10,"artist":{"name":"Noir"},"album":{"title":"Alb"}},
            {"id":42,"title":"No artist","duration":10,"artist":{"name":""},"album":{"title":"Alb"}},
            {"id":"x","title":"Bad","duration":10,"artist":{"name":"A"}}
        ],"total":35,"next":"https://api.deezer.com/playlist/7712423182/tracks?limit=100&index=100"}"""
        const val DETAIL_JSON = """{"id":7712423182,"title":"rock","nb_tracks":35,
            "picture_big":"https://cdn-images.dzcdn.net/p.jpg","creator":{"name":"Yupii"},"type":"playlist"}"""
        const val QUOTA_JSON = """{"error":{"type":"Exception","code":4,"message":"Quota limit exceeded"}}"""
        const val NOT_FOUND_JSON = """{"error":{"type":"DataException","message":"no data","code":800}}"""
    }
}
