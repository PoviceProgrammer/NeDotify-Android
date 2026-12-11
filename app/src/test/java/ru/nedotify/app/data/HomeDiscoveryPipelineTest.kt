package ru.nedotify.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class HomeDiscoveryPipelineTest {
    @get:Rule val folder = TemporaryFolder()
    private open class Gateway : RiffDiscoveryGateway {
        override suspend fun search(source: String, query: String) = emptyList<Track>()
        override suspend fun relatedSoundCloud(sourceId: String) = emptyList<Track>()
        override suspend fun relatedYouTube(videoId: String) = emptyList<Track>()
        override suspend fun lastFmSimilar(artist: String, title: String) = emptyList<DiscoveryHint>()
        override suspend fun deezerRelatedAndRadio(artist: String) = emptyList<DiscoveryHint>()
    }

    @Test fun crossCatalogSearchOnlySuppliesVerifiedAnchorsEvenWhenFirstRadioIsFull() = runBlocking {
        val seed = RiffTasteSeed("youtube:anchor", "Home", "Port", "youtube", "anchor", 4.0, true, 180_000)
        val anchor = Track("soundcloud:123", "Home (Official Audio)", "Port", durationMs = 180_000, source = "soundcloud", sourceId = "123")
        val decoy = anchor.copy(id = "soundcloud:999", artist = "Someone", sourceId = "999")
        val newArtist = anchor.copy(id = "soundcloud:124", title = "Inlet", artist = "Tide", sourceId = "124")
        val radio = newArtist.copy(id = "deezer:125", source = "deezer", sourceId = "125", artist = "Estuary")
        var soundCloudAnchors = 0
        val gateway = object : Gateway() {
            override suspend fun search(source: String, query: String) = listOf(decoy, anchor)
            override suspend fun relatedYouTube(videoId: String) = (1..30).map {
                Track("youtube:$it", "Song $it", "Port", source = "youtube", sourceId = "$it")
            }
            override suspend fun relatedSoundCloud(sourceId: String): List<Track> {
                soundCloudAnchors++
                assertEquals("123", sourceId)
                return listOf(newArtist)
            }
            override suspend fun artistRadio(artist: String) = listOf(radio)
        }
        val old = RiffDiscoveryEngine(gateway, kotlin.random.Random(29)).recommendVibeTracks(emptyList(),
            RiffTasteProfile(listOf("Port"), false, listOf(seed), 1), listOf(seed), limit = 16)
        assertEquals(0, soundCloudAnchors)
        assertEquals(setOf("Port"), old.map { it.artist }.toSet())
        val tracks = collectHomeCandidates(gateway, listOf(seed)).map { it.track }
        assertEquals(1, soundCloudAnchors)
        assertEquals(32, tracks.size)
        assertEquals(setOf("Port", "Tide", "Estuary"), tracks.map { it.artist }.toSet())
        assertFalse(decoy in tracks || anchor in tracks)
    }

    @Test fun followsNativeReleaseAndFeaturedArtistIdsOnly() = runBlocking {
        val responses = mapOf(
            "/track/11" to """{"id":11,"artist":{"id":12},"album":{"id":13,"title":"Night"},
                "contributors":[{"id":12,"role":"Main"},{"id":14,"role":"Featured"},{"id":15,"role":"Producer"}]}""",
            "/album/13/tracks" to """{"data":[{"id":11,"title":"Seed","artist":{"name":"A"}},
                {"id":16,"title":"Sibling","artist":{"name":"A"}}]}""",
            "/artist/14/top" to """{"data":[{"id":17,"title":"Guest track","artist":{"name":"B"}}]}""",
        )
        val network = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
            val payload = responses.getValue(chain.request().url.encodedPath)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(payload.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val tracks = HomeDeezerCatalog(network).releaseAndCredits("11")
        assertEquals(listOf("deezer:16", "deezer:17"), tracks.map { it.id })
        assertEquals("Night", tracks.first().album)
    }

    @Test fun failedProviderAndUnmatchedSearchStillLeaveArtistRadio() = runBlocking {
        val seed = RiffTasteSeed("seed", "Home", "Port", "youtube", "anchor", 2.0, true)
        val radio = Track("deezer:42", "Inlet", "Tide", source = "deezer", sourceId = "42")
        val gateway = object : Gateway() {
            override suspend fun relatedYouTube(videoId: String): List<Track> = throw SourceFailure("offline")
            override suspend fun search(source: String, query: String) = listOf(
                Track("soundcloud:7", "Home", "Wrong Artist", source = "soundcloud", sourceId = "7"))
            override suspend fun relatedSoundCloud(sourceId: String): List<Track> = error("Unverified anchor")
            override suspend fun artistRadio(artist: String) = listOf(radio)
        }
        assertEquals(listOf(radio), collectHomeCandidates(gateway, listOf(seed)).map { it.track })
    }

    @Test fun newListenerGetsTheSecondChartIfTheFirstIsDown() = runBlocking {
        val song = appleCatalogTrack("12345", "After Hours", "North", "")!!
        val gateway = object : Gateway() {
            override suspend fun popular(): List<Track> = throw SourceFailure("chart unavailable")
            override suspend fun appleChart() = listOf(song)
        }
        val state = DiscoveryEngine(loadCandidates = { emptyList() }, isOffline = { false }, gateway = gateway)
            .recommendations()
        assertEquals(RecommendationBasis.CHART, state.basis)
        assertTrue(state.description.contains("iTunes"))
        assertEquals(listOf(song), state.tracks)
    }

    @Test fun successfulChartSurvivesProcessRestartTimeoutAndOfflineMode() = runBlocking {
        val path = File(folder.root, "home.json")
        var catalog = (1..46).map { Track("deezer:$it", "Song $it", "Artist $it", source = "deezer", sourceId = "$it") }
        var reads = 0
        var requests = 0
        var offline = false
        val gateway = object : Gateway() {
            override suspend fun popular(): List<Track> { requests++; return catalog }
        }
        fun engine() = DiscoveryEngine(loadCandidates = { reads++; emptyList() }, isOffline = { offline },
            gateway = gateway, shelfCache = HomeShelfCache(path), todayKey = { "day" })
        val first = engine().recommendations()
        assertEquals(RecommendationBasis.CHART, first.basis)
        assertEquals(20, first.tracks.size)
        assertEquals(first, engine().recommendations())
        assertEquals(1, reads)
        assertEquals(1, requests)
        val next = engine().recommendations(forceRefresh = true)
        assertEquals(0, first.tracks.intersect(next.tracks.toSet()).size)
        catalog = emptyList()
        val failed = engine().recommendations(forceRefresh = true)
        assertNotNull(failed.error)
        assertEquals(next.tracks, failed.tracks)
        offline = true
        val callsBefore = requests
        assertEquals(next.tracks, engine().recommendations().tracks)
        assertEquals(callsBefore, requests)
        assertEquals(next, HomeShelfCache(path).read()?.state)
    }
}
