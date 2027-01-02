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

    @Test
    fun moodAndEnergyStartupSoftDeadlineReturnsConfirmedPlayableTracksWhenCatalogHangs() = runTest {
        val localReady = WaveCandidate(
            recordingId = 1L,
            artistKey = "local-1",
            track = Track("local:1", "Plain Song 1", "Local 1", source = "local"),
            taste = 0.6,
            affinity = 0.5,
            route = local,
        )
        val onlineUnmatched = WaveCandidate(
            recordingId = 2L,
            artistKey = "online-2",
            track = Track("online:2", "Plain Song 2", "Online 2", source = "soundcloud"),
            taste = 0.6,
            affinity = 0.7,
            route = null,
            relatedArtists = setOf("seed"),
        )
        var reserveCalled = false
        val batch = WaveBatch(WaveRanking(config, Random(23)), config, { now }) { track ->
            if (track.id == "online:2") local else null
        }

        val startedAt = testScheduler.currentTime
        val energyResult = batch.refill(
            cachedAndLocal = listOf(localReady),
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = {
                reserveCalled = true
                delay(60_000L)
                emptyList()
            },
            selection = WaveSelection(settings = WaveSettings(WaveMode.ENERGY)),
            limit = 2,
            startWhenReady = true,
            startupSources = listOf(
                {
                    delay(50)
                    listOf(onlineUnmatched)
                },
                {
                    delay(60_000L)
                    emptyList()
                },
            ),
        )
        val elapsedMs = testScheduler.currentTime - startedAt
        assertEquals("Soft deadline must return already-confirmed playable tracks instead of losing them", 2, energyResult.size)
        assertEquals(setOf(1L, 2L), energyResult.map { it.recordingId }.toSet())
        assertTrue("ENERGY startup should finish at mode grace instead of hanging for full timeout (elapsed=${elapsedMs}ms)", elapsedMs < config.onlineStartTimeoutMs)
        assertFalse("Reserve must not launch while primary sources are still within head-start delay", reserveCalled)

        val moodStartAt = testScheduler.currentTime
        val moodResult = batch.refill(
            cachedAndLocal = listOf(localReady),
            listenBrainz = { emptyList() },
            deezer = { emptyList() },
            reserve = { delay(60_000L); emptyList() },
            selection = WaveSelection(settings = WaveSettings(WaveMode.MOOD, WaveMood.BRIGHT)),
            limit = 2,
            startWhenReady = true,
            startupSources = listOf(
                {
                    delay(50)
                    listOf(onlineUnmatched)
                },
                {
                    delay(60_000L)
                    emptyList()
                },
            ),
        )
        val moodElapsedMs = testScheduler.currentTime - moodStartAt
        assertEquals(2, moodResult.size)
        assertTrue("MOOD startup should finish before full onlineStartTimeoutMs (elapsed=${moodElapsedMs}ms)", moodElapsedMs < config.onlineStartTimeoutMs)
    }

    @Test
    fun newModeRefillProbesOnlineUnheardCandidatesEvenWhenLocalHasManyFamiliarTracks() = runTest {
        val familiarLocal = (1L..10L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "fam-$id",
                track = Track("local:$id", "Familiar $id", "Fam $id", source = "local", favorite = true),
                taste = 0.9,
                affinity = 0.6,
                route = local,
                familiar = true,
                returnReason = "В избранном",
            )
        }
        val onlineUnheard = (101L..106L).map { id ->
            WaveCandidate(
                recordingId = id,
                artistKey = "new-$id",
                track = Track("online:$id", "Discovery $id", "New $id", source = "soundcloud"),
                taste = 0.5,
                affinity = 0.8,
                route = null,
                familiar = false,
                relatedArtists = setOf("seed"),
            )
        }
        val probed = mutableListOf<String>()
        val batch = WaveBatch(WaveRanking(config, Random(31)), config, { now }) { track ->
            probed += track.id
            // First 3 probes fail; chunk 2 must still be probed instead of stopping early due to familiar local tracks.
            if (probed.size <= 3) null else local
        }

        val result = batch.refill(
            cachedAndLocal = familiarLocal,
            listenBrainz = { onlineUnheard },
            deezer = { emptyList() },
            reserve = { emptyList() },
            selection = WaveSelection(settings = WaveSettings(WaveMode.NEW)),
            limit = 3,
            startWhenReady = false,
        )
        assertEquals("Must continue probing past chunk 1 when existing tracks are familiar in NEW mode", 6, probed.size)
        assertEquals(3, result.size)
        assertTrue("NEW mode refill must return the newly confirmed unheard tracks", result.all { !it.familiar && it.track.id.startsWith("online:") })
    }

    @Test
    fun waveReplacementPreservesValidTailSlotsWhenPoolCannotReplaceFullTail() {
        fun item(id: Long, group: String) = WaveCandidate(
            recordingId = id,
            artistKey = "artist-$id",
            track = Track("id:$id", "Track $id", "Artist $id", source = "local"),
            taste = 0.7,
            affinity = 0.8,
            route = local,
            relatedArtists = setOf(group),
        )
        val playing = item(1L, "red")
        val tail = (2L..6L).map { item(it, "red") }
        val likedCandidate = item(20L, "blue")
        val cooldownMemory = WaveMemory(
            tail.associate { it.recordingId to WaveRecall(heard = now - 3_600_000L, waveUntil = now + 48 * 3_600_000L) },
        )
        val likeEvent = WaveFeedback(99L, "artist-99", WaveEventKind.LIKE, now - 500L, 4_000L, "like", "s", setOf("blue"))
        val state = WaveSelection(
            history = listOf(item(98L, "red").exposure()),
            queued = listOf(playing.exposure()),
            feedback = listOf(likeEvent),
            memory = cooldownMemory,
        )
        val slots = tail.map { WaveTailSlot(it.exposure(), fixed = false) }
        val replaced = waveReplacement(
            WaveRanking(config, Random(5)),
            config,
            state,
            slots,
            tail + likedCandidate,
            now,
        )
        assertNotNull("LIKE replacement must keep slot 0 change instead of aborting when later slots cannot be replaced", replaced)
        assertEquals(20L, replaced!![0]?.recordingId)
        assertTrue("Unreplaced tail slots must be preserved as null placeholders", replaced.drop(1).all { it == null })
        val committed = listOf(playing.recordingId) + tail.mapIndexed { i, old -> replaced[i]?.recordingId ?: old.recordingId }
        assertEquals("Committed queue must stay duplicate-free", committed.size, committed.distinct().size)

        // When the replacement for slot 0 already lived later in the tail, that later slot must fall back without duplicating.
        val tailWithExistingBlue = listOf(item(2L, "red"), item(3L, "red"), likedCandidate, item(5L, "red"), item(6L, "red"))
        val dupFreeSlots = tailWithExistingBlue.map { WaveTailSlot(it.exposure(), fixed = false) }
        val dupFreeReplaced = waveReplacement(
            WaveRanking(config, Random(5)),
            config,
            state,
            dupFreeSlots,
            tailWithExistingBlue,
            now,
        )
        assertNotNull(dupFreeReplaced)
        assertEquals(20L, dupFreeReplaced!![0]?.recordingId)
        val dupFreeCommitted = listOf(playing.recordingId) + tailWithExistingBlue.mapIndexed { i, old ->
            dupFreeReplaced[i]?.recordingId ?: old.recordingId
        }
        assertEquals("Queue must not duplicate recording moved into slot 0", dupFreeCommitted.size, dupFreeCommitted.distinct().size)
    }

    @Test
    fun waveCatalogResolvesTopicFeaturedAndDiacriticArtistNames() = runBlocking {
        val mbidPrimary = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        val mbidSim = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
        val recMbid = "cccccccc-cccc-cccc-cccc-cccccccccccc"
        val mbQueries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val dzQueries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val nfdManeskin = "Ma\u030aneskin"

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val urlString = url.toString()
            val body = when {
                "musicbrainz.org/ws/2/artist/" in urlString -> {
                    mbQueries += url.queryParameter("query").orEmpty()
                    """
                    {
                      "artists": [
                        {"id": "$mbidPrimary", "name": "$nfdManeskin", "score": 100}
                      ]
                    }
                    """.trimIndent()
                }
                "lb-radio/artist/$mbidPrimary" in urlString -> """
                    {
                      "$mbidSim": [
                        {"recording_mbid": "$recMbid", "similar_artist_mbid": "$mbidSim"}
                      ]
                    }
                """.trimIndent()
                "metadata/recording/" in urlString -> """
                    {
                      "$recMbid": {
                        "recording": {"name": "Diacritic Discovery", "length": 180000},
                        "artist": {"name": "Similar Artist"}
                      }
                    }
                """.trimIndent()
                "api.deezer.com/search/artist" in urlString -> {
                    dzQueries += url.queryParameter("q").orEmpty()
                    """
                    {
                      "data": [
                        {"id": 5005, "name": "$nfdManeskin", "nb_fan": 500000}
                      ]
                    }
                    """.trimIndent()
                }
                "api.deezer.com/artist/5005/related" in urlString -> """
                    {"data": [{"id": 6006, "name": "Related Artist"}]}
                """.trimIndent()
                "api.deezer.com/artist/6006/top" in urlString -> """
                    {
                      "data": [
                        {
                          "id": 7007,
                          "title": "Related Song",
                          "duration": 200,
                          "artist": {"name": "Related Artist"},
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
        val rawSeed = "Måneskin feat. Iggy Pop - Topic"
        val lbTracks = catalog.listenBrainz(rawSeed)
        assertTrue("ListenBrainz must clean - Topic/feat. and match NFD diacritics", lbTracks.isNotEmpty())
        assertEquals(listOf("artist:\"Måneskin\" OR alias:\"Måneskin\""), mbQueries)

        val dzTracks = catalog.deezerRelated(rawSeed)
        assertTrue("Deezer must clean - Topic/feat. and match NFD diacritics", dzTracks.isNotEmpty())
        assertEquals(listOf("Måneskin"), dzQueries)
    }
}
