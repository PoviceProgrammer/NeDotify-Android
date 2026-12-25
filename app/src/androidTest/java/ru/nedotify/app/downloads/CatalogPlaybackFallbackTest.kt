package ru.nedotify.app.downloads

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import ru.nedotify.app.data.*
import ru.nedotify.app.testing.FixtureStorageContext
import ru.nedotify.app.ui.state.PlaybackConnection

@RunWith(AndroidJUnit4::class)
class CatalogPlaybackFallbackTest {
    private val itunesSkyHigh = Track(
        id = "spotify:itunes_52",
        title = "Sky High",
        artist = "Elektronomia",
        album = "Single",
        durationMs = 236_000,
        source = "spotify",
        sourceId = "itunes_52",
        sourceUrl = "https://music.apple.com/song/52",
    )

    @Test fun spotifyAndItunesCardFallsBackToSoundCloudWhenYouTubeFailsOrHangs() = runBlocking {
        val youtubeCalls = AtomicInteger()
        val scRequests = AtomicInteger()
        val failingNetwork = fallbackNetwork(youtubeCalls = youtubeCalls, scRequests = scRequests, youTubeAvailable = false, soundCloudAvailable = true)
        withRepository(failingNetwork) { repository ->
            val items = repository.prepareVerifiedPlayback(listOf(itunesSkyHigh), itunesSkyHigh.id)
            assertEquals(listOf(itunesSkyHigh), items)
            val stream = repository.resolve(itunesSkyHigh)
            assertEquals("https://cf-media.sndcdn.com/fixture.mp3", stream.url)
            assertEquals(1, youtubeCalls.get())
            assertEquals("42", repository.dao.providerMappings(itunesSkyHigh.id).single().sourceId)
        }

        val hangingCalls = AtomicInteger()
        val releaseYouTube = CountDownLatch(1)
        val hangingNetwork = fallbackNetwork(youtubeCalls = hangingCalls, scRequests = AtomicInteger(),
            releaseYouTube = releaseYouTube, youTubeAvailable = false, soundCloudAvailable = true,
            soundCloudBootstrapDelayMs = 6_200)
        try {
            withRepository(hangingNetwork) { repository ->
                repository.preparePlayback(listOf(itunesSkyHigh), itunesSkyHigh.id)
                val stream = repository.resolve(itunesSkyHigh)
                assertEquals("https://cf-media.sndcdn.com/fixture.mp3", stream.url)
                assertTrue(hangingCalls.get() in 1..2)
            }
        } finally {
            releaseYouTube.countDown()
        }
    }

    @Test fun searchEverywhereVerifiesItunesCardViaSoundCloudFallbackWithoutSavingToTracks() = runBlocking {
        val network = fallbackNetwork(
            youtubeCalls = AtomicInteger(),
            scRequests = AtomicInteger(),
            youTubeAvailable = false,
            soundCloudAvailable = true,
            includeSearchCatalogs = true,
        )
        withRepository(network) { repository ->
            val batches = repository.searchEverywhere("Sky High", offline = false) { 0L }.toList()
            val hits = batches.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                .filterIsInstance<MusicSearchHit.Recording>()
            val itunesHit = hits.lastOrNull { it.track.id == itunesSkyHigh.id }
            assertNotNull("Expected iTunes track hit in searchEverywhere", itunesHit)
            assertFalse("iTunes track should be verified via SoundCloud fallback", itunesHit!!.temporaryUnverified)
            assertTrue("Search probing must not persist tracks in Room", repository.dao.allTracks().isEmpty())
        }
    }

    @Test fun slowYouTubeProbePreservesTheUnverifiedYouTubeResult() = runBlocking {
        for (soundCloudAvailable in listOf(true, false)) {
            val releaseYouTube = CountDownLatch(1)
            val youtubeCalls = AtomicInteger()
            val network = fallbackNetwork(youtubeCalls, AtomicInteger(), youTubeAvailable = false,
                soundCloudAvailable = soundCloudAvailable, releaseYouTube = releaseYouTube,
                includeYouTubeTrackInSearch = true)
            try {
                withRepository(network) { repository ->
                    val batches = repository.searchEverywhere("Sky High Elektronomia", offline = false) { 0L }.toList()
                    val hit = batches.filterIsInstance<SearchBatch.Results>().flatMap { it.hits }
                        .filterIsInstance<MusicSearchHit.Recording>().last()
                    assertEquals("youtube:TW9d8vYrVFQ", hit.track.id)
                    assertEquals(!soundCloudAvailable, hit.temporaryUnverified)
                    assertFalse(SearchBatch.Unavailable in batches)
                    assertTrue(youtubeCalls.get() in 1..2)
                }
            } finally {
                releaseYouTube.countDown()
            }
        }
    }

    @Test fun prepareVerifiedPlaybackDoesNotPolluteTracksTableWhenAudioIsUnavailable() = runBlocking {
        val unplayable = Track(
            id = "spotify:itunes_999",
            title = "Nonexistent Track",
            artist = "Unknown Nobody",
            durationMs = 190_000,
            source = "spotify",
            sourceId = "itunes_999",
            sourceUrl = "https://music.apple.com/song/999",
        )
        val verifiedQueueSibling = Track(
            id = "soundcloud:777",
            title = "Verified Sibling",
            artist = "Artist",
            durationMs = 180_000,
            source = "soundcloud",
            sourceId = "777",
        )
        val network = fallbackNetwork(youtubeCalls = AtomicInteger(), scRequests = AtomicInteger(),
            youTubeAvailable = false, soundCloudAvailable = false)
        withRepository(network) { repository ->
            val error = runCatching {
                repository.prepareVerifiedPlayback(listOf(unplayable, verifiedQueueSibling), unplayable.id)
            }.exceptionOrNull()
            assertTrue("Expected SourceFailure, got $error", error is SourceFailure)
            assertTrue("Unverified track failure must not leave dead rows in tracks", repository.dao.allTracks().isEmpty())
            assertNull(repository.dao.track(unplayable.id))
            assertTrue(repository.dao.providerMappings(unplayable.id).isEmpty())
        }
    }

    @Test fun prepareVerifiedPlaybackWarmsStreamCacheAndSavesTrackAndMappingOnSuccess() = runBlocking {
        val scRequests = AtomicInteger()
        val network = fallbackNetwork(youtubeCalls = AtomicInteger(), scRequests = scRequests,
            youTubeAvailable = false, soundCloudAvailable = true)
        withRepository(network) { repository ->
            val items = repository.prepareVerifiedPlayback(listOf(itunesSkyHigh), itunesSkyHigh.id)
            assertEquals(listOf(itunesSkyHigh), items)
            assertNotNull(repository.dao.track(itunesSkyHigh.id))
            assertEquals("42", repository.dao.providerMappings(itunesSkyHigh.id).single().sourceId)

            val callsAfterPrepare = scRequests.get()
            val cached = repository.resolve(itunesSkyHigh)
            assertEquals("https://cf-media.sndcdn.com/fixture.mp3", cached.url)
            assertEquals("Playback after prepareVerifiedPlayback must hit warmed StreamCache",
                callsAfterPrepare, scRequests.get())
        }
    }

    @Test fun prepareVerifiedPlaybackRespectsDeletedTrackTombstone() = runBlocking {
        val network = fallbackNetwork(youtubeCalls = AtomicInteger(), scRequests = AtomicInteger(),
            youTubeAvailable = false, soundCloudAvailable = true)
        withRepository(network) { repository ->
            DeletedTracks.mark(itunesSkyHigh.id)
            try {
                val error = runCatching {
                    repository.prepareVerifiedPlayback(listOf(itunesSkyHigh), itunesSkyHigh.id)
                }.exceptionOrNull()
                assertTrue(error is SourceFailure)
                assertNull(repository.dao.track(itunesSkyHigh.id))
            } finally {
                DeletedTracks.restore(itunesSkyHigh.id)
            }
        }
    }

    @Test fun playbackConnectionKeepsBackwardCompatibleAndVerifiedPlaySignatures() {
        val legacy = PlaybackConnection::class.java.getMethod("play", Track::class.java, List::class.java)
        val verified = PlaybackConnection::class.java.getMethod("play", Track::class.java, List::class.java, Boolean::class.javaPrimitiveType)
        assertNotNull(legacy)
        assertNotNull(verified)
    }

    private fun fallbackNetwork(
        youtubeCalls: AtomicInteger,
        scRequests: AtomicInteger,
        youTubeAvailable: Boolean,
        soundCloudAvailable: Boolean,
        releaseYouTube: CountDownLatch? = null,
        includeSearchCatalogs: Boolean = false,
        soundCloudBootstrapDelayMs: Long = 0,
        includeYouTubeTrackInSearch: Boolean = false,
    ): MusicNetwork = MusicNetwork(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val bodyText = request.body?.let { body -> Buffer().apply { body.writeTo(this) }.readUtf8() }.orEmpty()
        if (request.url.host == "cf-media.sndcdn.com") {
            return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("Fixture").body(byteArrayOf(73, 68, 51, 0, 0, 0, 0, 0, 0, 0)
                    .toResponseBody("audio/mpeg".toMediaType())).build()
        }
        val responseBody = when (request.url.host to request.url.encodedPath) {
            "itunes.apple.com" to "/search" -> if (includeSearchCatalogs) """
                {"results":[{"trackId":52,"trackName":"Sky High","artistName":"Elektronomia","collectionName":"Single","trackTimeMillis":236000,"artworkUrl100":"https://is1-ssl.mzstatic.com/100x100bb.jpg"}]}
            """.trimIndent() else """{"results":[]}"""
            "api.deezer.com" to "/search/playlist",
            "api.deezer.com" to "/search/track" -> """{"data":[]}"""
            "rus.hitmos.fm" to "/search", "lmusic.kz" to "/search" -> "<html></html>"
            "music.youtube.com" to "/youtubei/v1/search" -> {
                val track = """
                    {"musicResponsiveListItemRenderer":{
                        "playlistItemData":{"videoId":"TW9d8vYrVFQ"},
                        "flexColumns":[
                          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Sky High"}]}}},
                          {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Elektronomia"},{"text":"•"},{"text":"3:56"}]}}}
                        ]
                    }}
                """.trimIndent()
                if (!bodyText.contains("\"params\"")) """{"items":[$track]}"""
                else {
                    val shelf = if (includeYouTubeTrackInSearch && "EgWKAQIIAWoMEA4QChADEAQQCRAF" in bodyText)
                        """{"musicShelfRenderer":{"contents":[$track]}}""" else ""
                    """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{
                        "sectionListRenderer":{"contents":[$shelf]}}}}]}}}"""
                }
            }
            "music.youtube.com" to "/youtubei/v1/visitor_id" -> """{"responseContext":{"visitorData":"fixtureVisitor"}}"""
            "music.youtube.com" to "/youtubei/v1/player",
            "www.youtube.com" to "/youtubei/v1/player" -> {
                youtubeCalls.incrementAndGet()
                releaseYouTube?.await(20, TimeUnit.SECONDS)
                if (youTubeAvailable)
                    """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[{"mimeType":"audio/webm","url":"https://rr1---sn-test.googlevideo.com/videoplayback?expire=2000000000"}]}}"""
                else """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in"}}"""
            }
            "soundcloud.com" to "/" ->
                """<script src="https://a-v2.sndcdn.com/assets/player.js"></script>"""
            "a-v2.sndcdn.com" to "/assets/player.js" -> {
                if (soundCloudBootstrapDelayMs > 0) Thread.sleep(soundCloudBootstrapDelayMs)
                """client_id:"abcdefghijklmnopqrstuvwxyz123456""""
            }
            "api-v2.soundcloud.com" to "/search/tracks" -> {
                scRequests.incrementAndGet()
                val isSearchPage = request.url.queryParameter("linked_partitioning") == "true"
                if (!soundCloudAvailable || isSearchPage) """{"collection":[]}"""
                else """{"collection":[{"id":42,"streamable":true,"title":"Elektronomia - Sky High [NCS Release]","duration":236000,"user":{"username":"Elektronomia"}}]}"""
            }
            "api-v2.soundcloud.com" to "/search/users",
            "api-v2.soundcloud.com" to "/search/albums",
            "api-v2.soundcloud.com" to "/search/sets" -> """{"collection":[]}"""
            "api-v2.soundcloud.com" to "/tracks/42" -> {
                scRequests.incrementAndGet()
                """{"media":{"transcodings":[{"url":"https://api.soundcloud.com/audio","format":{"protocol":"progressive"}}]}}"""
            }
            "api.soundcloud.com" to "/audio" -> {
                scRequests.incrementAndGet()
                """{"url":"https://cf-media.sndcdn.com/fixture.mp3"}"""
            }
            else -> error("Unexpected request: ${request.url}")
        }
        val contentType = if (request.url.host in setOf("rus.hitmos.fm", "lmusic.kz", "soundcloud.com")) "text/html"
            else "application/json"
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(responseBody.toResponseBody(contentType.toMediaType())).build()
    }.build())

    private suspend fun <T> withRepository(network: MusicNetwork, block: suspend (LibraryRepository) -> T): T {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "cm01-fallback-").toFile()
        val context = FixtureStorageContext(base, root)
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        return try {
            block(LibraryRepository(context, database.library(), Preferences(context), network))
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }
}
