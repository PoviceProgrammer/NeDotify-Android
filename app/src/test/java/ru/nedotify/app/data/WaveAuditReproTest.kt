package ru.nedotify.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WaveAuditReproTest {
    private val now = 1_800_000_000_000L
    private val local = WavePlaybackRoute("local", Long.MAX_VALUE, ready = true)
    private val config = WaveRankingConfig(tieJitter = 0.0)

    @After
    fun tearDown() {
        WaveMetadataCache.clearForTests()
    }

    @Test
    fun familiarModeBatchDoesNotStarveWhenFamiliarTracksAreInWaveListenCooldown() = runTest {
        val familiarTracks = (1L..6L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "fav-$id",
                track = Track("local:$id", "Favorite $id", "Fav $id", source = "local", favorite = true),
                taste = 0.9,
                affinity = 0.5,
                route = local,
                familiar = true,
                favoriteArtist = true,
                returnReason = "В избранном",
            )
        }
        val memory = WaveMemory(
            familiarTracks.associate {
                it.recordingId to WaveRecall(heard = now - 3_600_000L, waveUntil = now + 48 * 3_600_000L)
            },
        )
        val selection = WaveSelection(
            memory = memory,
            settings = WaveSettings(WaveMode.FAMILIAR),
        )
        val batch = WaveBatch(WaveRanking(config, Random(7)), config, { now }) { local }

        val started = batch.refill(
            cachedAndLocal = familiarTracks,
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = selection,
            limit = 2,
            startWhenReady = true,
        )
        assertEquals("FAMILIAR start must relax wave listen cooldown instead of starving", 2, started.size)

        val refilled = batch.refill(
            cachedAndLocal = familiarTracks,
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = selection.copy(queued = started.map(WaveCandidate::exposure)),
            limit = 4,
            startWhenReady = false,
        )
        assertEquals("FAMILIAR refill must continue picking familiar tracks instead of returning empty", 4, refilled.size)
    }

    @Test
    fun startupOnlineSourcesStillGetProbeBudgetWhenUnresolvedLibraryFailsFast() = runTest {
        val failingLibrary = (1L..16L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "lib-$id",
                track = Track("lib:$id", "Library Track $id", "Lib $id", source = "soundcloud"),
                taste = 0.4,
                affinity = 0.4,
                route = null,
            )
        }
        val matchingOnline = (101L..104L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "energy-$id",
                track = Track("online:$id", "Workout Energy $id", "Energy $id", source = "soundcloud"),
                taste = 0.5,
                affinity = 0.8,
                route = null,
                relatedArtists = setOf("seed"),
            )
        }
        matchingOnline.forEach {
            WaveMetadataCache.putTrack(it.track.id, WaveTrackMetadata(bpm = 132.0, tags = setOf("energy", "workout")))
        }

        val batch = WaveBatch(WaveRanking(config, Random(11)), config, { now }) { track ->
            delay(10)
            if (track.id.startsWith("online:")) local else null
        }

        val result = batch.refill(
            cachedAndLocal = failingLibrary,
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = WaveSelection(settings = WaveSettings(WaveMode.ENERGY)),
            limit = 2,
            startWhenReady = true,
            startupSources = listOf(
                {
                    delay(80)
                    matchingOnline
                },
            ),
        )
        assertEquals(
            "Online startup source must not be starved of audio probe budget by failing library candidates",
            2,
            result.size,
        )
        assertTrue(result.all { it.track.id.startsWith("online:") })
    }

    @Test
    fun smallTwoArtistLibraryAndKnownTracksWithoutReturnReasonNeverStallAcrossAllModesAndMoods() = runTest {
        // 4 playable tracks across only 2 artists, where tracks are in knownRecordings (familiar=true)
        // from brief plays or imported playlists so returnReason is null.
        val sparseTracks = listOf(
            WaveCandidate(1L, "artist-a", Track("local:1", "Song 1", "Artist A", source = "local"), 0.2, 0.2, local, familiar = true, returnReason = null),
            WaveCandidate(2L, "artist-b", Track("local:2", "Song 2", "Artist B", source = "local"), 0.2, 0.2, local, familiar = true, returnReason = null),
            WaveCandidate(3L, "artist-a", Track("local:3", "Song 3", "Artist A", source = "local"), 0.2, 0.2, local, familiar = true, returnReason = null),
            WaveCandidate(4L, "artist-b", Track("local:4", "Song 4", "Artist B", source = "local"), 0.2, 0.2, local, familiar = true, returnReason = null),
        )
        val blockedTrack = WaveCandidate(
            99L, "artist-blocked", Track("local:99", "Blocked", "Blocked", source = "local"),
            0.9, 0.9, local, familiar = false,
        )
        val neverTrack = WaveCandidate(
            100L, "artist-never", Track("local:100", "Never", "Never", source = "local"),
            0.9, 0.9, local, familiar = false,
        )
        val skippedTrack = WaveCandidate(
            101L, "artist-skip", Track("local:101", "Skipped", "Skip", source = "local"),
            0.9, 0.9, local, familiar = false,
        )
        val pool = sparseTracks + listOf(blockedTrack, neverTrack, skippedTrack)

        val combinations = WaveMode.entries.flatMap { mode ->
            if (mode == WaveMode.MOOD) WaveMood.entries.map { WaveSettings(mode, it) }
            else listOf(WaveSettings(mode))
        }

        val batch = WaveBatch(WaveRanking(config, Random(42)), config, { now }) { local }
        for (settings in combinations) {
            val baseSelection = WaveSelection(
                blocked = setOf(blockedTrack.recordingId),
                artistFrequencies = mapOf(neverTrack.artistKey to ArtistTasteFrequency.NEVER),
                feedback = listOf(WaveFeedback(skippedTrack.recordingId, skippedTrack.artistKey, WaveEventKind.EARLY_SKIP, now - 1_000L, 2_500L)),
                settings = settings,
            )
            // Step 1: initial 2 tracks through WaveBatch startup path
            val start = batch.refill(pool, { emptyList() }, { emptyList() }, { emptyList() }, baseSelection, 2, startWhenReady = true)
            assertEquals("Mode $settings must start with 2 tracks", 2, start.size)
            assertTrue(start.none { it.recordingId in setOf(99L, 100L, 101L) })

            // Step 2: refill after initial 2 tracks (only 2 artists exist, so artistGap=3 must relax via controlled fallback)
            val afterStart = baseSelection.copy(queued = start.map(WaveCandidate::exposure))
            val nextBatch = batch.refill(pool, { emptyList() }, { emptyList() }, { emptyList() }, afterStart, 2, startWhenReady = false)
            assertTrue("Mode $settings must pick next tracks instead of stalling at 2/1 tracks", nextBatch.isNotEmpty())
            assertTrue(nextBatch.none { it.recordingId in setOf(99L, 100L, 101L) })

            val admitted = eligibleWaveChoice(nextBatch, afterStart, now, 2, config)
            assertEquals("eligibleWaveChoice must admit controlled fallback tracks for $settings", nextBatch.size, admitted.size)
        }
    }

    @Test fun moodCatalogRotatesPlaylistsWithinTwoRequestsAndDoesNotInventTags() = runBlocking {
        val requests = java.util.Collections.synchronizedList(mutableListOf<okhttp3.HttpUrl>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requests += url
            val body = when (url.encodedPath) {
                "/search/playlist" -> """{"data":[{"id":"../bad","title":"Bad"},
                    {"id":101,"title":"Mix A"},{"id":102,"title":"Mix B"}]}"""
                "/playlist/101/tracks", "/playlist/102/tracks" -> {
                    val tracks = (1..15).joinToString(",") { id ->
                        """{"id":$id,"title":"Song $id","artist":{"name":"Artist"},"duration":180}"""
                    }
                    """{"data":[$tracks]}"""
                }
                else -> """{"data":[]}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val catalog = WaveCatalog(MusicNetwork(http = client, mediaHttp = client), config)
        val tags = WaveTrackSignals.searchTagsFor(WaveMode.ENERGY, WaveMood.BRIGHT)
        assertTrue(catalog.deezerMoodTracks(emptyList()).isEmpty())
        assertTrue(requests.isEmpty())
        for ((index, tag) in (tags + tags.first()).withIndex()) {
            requests.clear()
            val rows = catalog.deezerMoodTracks(tags)
            assertEquals(2, requests.size)
            assertEquals("/search/playlist", requests.first().encodedPath)
            assertEquals(tag, requests.first().queryParameter("q"))
            assertEquals(if (index < tags.size) "/playlist/101/tracks" else "/playlist/102/tracks",
                requests.last().encodedPath)
            assertTrue(requests.all { it.queryParameter("limit") == "10" })
            assertEquals(10, rows.size)
            assertTrue(rows.all { WaveTrackSignals.analyze(it.track).tags.isEmpty() })
        }
    }

    @Test
    fun waveCatalogResolvesPopularArtistEvenWhenMultipleEntriesShareSameName() = runBlocking {
        val mbidPrimary = "11111111-1111-1111-1111-111111111111"
        val mbidSecondary = "22222222-2222-2222-2222-222222222222"
        val mbidSim = "33333333-3333-3333-3333-333333333333"
        val recMbid = "44444444-4444-4444-4444-444444444444"

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val body = when {
                "musicbrainz.org/ws/2/artist/" in url -> """
                    {
                      "count": 45,
                      "artists": [
                        {"id": "$mbidPrimary", "name": "Lumen", "score": 100},
                        {"id": "$mbidSecondary", "name": "Lumen", "score": 80}
                      ]
                    }
                """.trimIndent()
                "lb-radio/artist/$mbidPrimary" in url -> """
                    {
                      "$mbidSim": [
                        {"recording_mbid": "$recMbid", "similar_artist_mbid": "$mbidSim"}
                      ]
                    }
                """.trimIndent()
                "metadata/recording/" in url -> """
                    {
                      "$recMbid": {
                        "recording": {"name": "New Discovery", "length": 195000},
                        "artist": {"name": "Similar Band"}
                      }
                    }
                """.trimIndent()
                "api.deezer.com/search/artist" in url -> """
                    {
                      "data": [
                        {"id": 1001, "name": "Lumen", "nb_fan": 250000},
                        {"id": 2002, "name": "Lumen", "nb_fan": 12}
                      ]
                    }
                """.trimIndent()
                "api.deezer.com/artist/1001/related" in url -> """
                    {"data": [{"id": 3003, "name": "Related Band"}]}
                """.trimIndent()
                "api.deezer.com/artist/3003/top" in url -> """
                    {
                      "data": [
                        {
                          "id": 9001,
                          "title": "Related Hit",
                          "duration": 210,
                          "artist": {"name": "Related Band"},
                          "album": {"title": "Album", "cover_medium": "https://e-cdns-images.dzcdn.net/images/cover/a/250x250.jpg"}
                        }
                      ]
                    }
                """.trimIndent()
                else -> "{}"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody())
                .build()
        }.build()

        val catalog = WaveCatalog(MusicNetwork(http = client, mediaHttp = client), config)
        val lbTracks = catalog.listenBrainz("Lumen")
        assertTrue("ListenBrainz must resolve highest-scoring artist instead of rejecting duplicates/count>30", lbTracks.isNotEmpty())

        val dzTracks = catalog.deezerRelated("Lumen")
        assertTrue("Deezer must resolve highest-fan artist instead of rejecting duplicate names", dzTracks.isNotEmpty())
    }

    @Test
    fun waveAnchorsNeverSelectExplicitlyMutedArtistsAsSeeds() {
        val anchors = WaveAnchors(config)
        val muted = setOf(
            HomeRecordingIdentity.artistKey("Muted One"),
            HomeRecordingIdentity.artistKey("Muted Two"),
        )
        val seeds = anchors.next(
            stable = listOf("Muted One", "Muted Two"),
            current = "Muted One",
            fallback = listOf("Fallback Band"),
            signals = WaveSignals(emptyMap()),
            avoid = emptySet(),
            muted = muted,
        )
        assertEquals(listOf("Fallback Band"), seeds)

        val allMutedSeeds = anchors.next(
            stable = listOf("Muted One"),
            current = null,
            fallback = listOf("Muted Two"),
            signals = WaveSignals(emptyMap()),
            avoid = emptySet(),
            muted = muted,
        )
        assertTrue(
            "Muted artists (ArtistTasteFrequency.NEVER) must never be selected as seeds",
            allMutedSeeds.none { HomeRecordingIdentity.artistKey(it) in muted },
        )
    }

    @Test
    fun modeAwareStartupQueriesOnlineCatalogsWhenLocalReadyTracksDoNotMatchModeAndFallsBackIfOffline() = runTest {
        val familiarLocal = (1L..4L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "local-$id",
                track = Track("local:$id", "Neutral Song $id", "Local $id", source = "local", favorite = true),
                taste = 0.8,
                affinity = 0.4,
                route = local,
                familiar = true,
                returnReason = "В избранном",
            )
        }
        val onlineNew = (201L..203L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "fresh-$id",
                track = Track("online:$id", "Brand New Discovery $id", "Fresh $id", source = "soundcloud"),
                taste = 0.5,
                affinity = 0.7,
                route = null,
                familiar = false,
                relatedArtists = setOf("local-1"),
            )
        }
        val batch = WaveBatch(WaveRanking(config, Random(19)), config, { now }) { track ->
            delay(10)
            if (track.id.startsWith("online:")) local else null
        }

        val onlineResult = batch.refill(
            cachedAndLocal = familiarLocal,
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = WaveSelection(settings = WaveSettings(WaveMode.NEW)),
            limit = 2,
            startWhenReady = true,
            startupSources = listOf({ delay(40); onlineNew }),
        )
        assertEquals(2, onlineResult.size)
        assertTrue(
            "NEW mode must query online catalogs instead of short-circuiting on familiar local tracks",
            onlineResult.all { !it.familiar && it.track.id.startsWith("online:") },
        )

        val fallbackResult = batch.refill(
            cachedAndLocal = familiarLocal,
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = WaveSelection(settings = WaveSettings(WaveMode.NEW)),
            limit = 2,
            startWhenReady = true,
            startupSources = listOf({ emptyList() }),
        )
        assertEquals(
            "When online catalogs return empty, NEW mode must still gracefully fall back to local tracks",
            2,
            fallbackResult.size,
        )
    }
}
