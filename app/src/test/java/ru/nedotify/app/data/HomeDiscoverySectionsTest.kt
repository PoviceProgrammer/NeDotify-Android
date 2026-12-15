package ru.nedotify.app.data

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class HomeDiscoverySectionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private open class FakeGateway : RiffDiscoveryGateway {
        override suspend fun search(source: String, query: String) = emptyList<Track>()
        override suspend fun relatedSoundCloud(sourceId: String) = emptyList<Track>()
        override suspend fun relatedYouTube(videoId: String) = emptyList<Track>()
        override suspend fun lastFmSimilar(artist: String, title: String) = emptyList<DiscoveryHint>()
        override suspend fun deezerRelatedAndRadio(artist: String) = emptyList<DiscoveryHint>()
    }

    @Test
    fun personalizedHomePopulatesForYouDiscoveriesAndDeduplicatedSortedNewReleases() = runBlocking {
        val seedTrack = Track(
            id = "deezer:1",
            title = "Anchor",
            artist = "Known Artist",
            source = "deezer",
            sourceId = "1",
            favorite = true,
            coverUrl = "https://cdn.example/seed.jpg",
        )
        val candidates = listOf(
            DiscoveryCandidate(seedTrack, listenedMs = 180_000L, playCount = 3, meaningfulPlays = 2),
        )
        val gateway = object : FakeGateway() {
            override suspend fun artistRadio(artist: String): List<Track> = (10..26).map { i ->
                Track(
                    id = "deezer:$i",
                    title = "Track $i",
                    artist = if (i % 2 == 0) "Known Artist" else "Fresh Artist $i",
                    source = "deezer",
                    sourceId = "$i",
                    coverUrl = "https://cdn.example/cover-$i.jpg",
                )
            }

            override suspend fun releaseAndCredits(trackId: String): List<Track> = listOf(
                Track("deezer:99", "Collab", "Brand New Guest", source = "deezer", sourceId = "99",
                    coverUrl = "https://cdn.example/collab.jpg"),
            )

            override suspend fun artistReleases(artist: String): List<HomeReleaseItem> = when (artist) {
                "Known Artist" -> listOf(
                    HomeReleaseItem(
                        id = "dz:1",
                        title = "Winter EP",
                        artist = artist,
                        coverUrl = "https://cdn.example/rel1.jpg",
                        releaseDate = "2026",
                        releaseTimestampMs = 1_767_225_600_000L,
                        releaseType = ReleaseType.EP,
                    ),
                    HomeReleaseItem(
                        id = "it:1",
                        title = "Winter EP",
                        artist = artist,
                        coverUrl = "https://cdn.example/rel1-hd.jpg",
                        releaseDate = "12 дек 2026",
                        releaseTimestampMs = 1_797_033_600_000L,
                        releaseType = ReleaseType.EP,
                    ),
                    HomeReleaseItem(
                        id = "dz:2",
                        title = "Older LP",
                        artist = artist,
                        coverUrl = "https://cdn.example/rel2.jpg",
                        releaseDate = "15 янв 2024",
                        releaseTimestampMs = 1_705_276_800_000L,
                        releaseType = ReleaseType.ALBUM,
                    ),
                    HomeReleaseItem(
                        id = "fake:no-date",
                        title = "Undated Release",
                        artist = artist,
                        coverUrl = "",
                        releaseDate = "",
                        releaseTimestampMs = 0L,
                    ),
                )
                else -> listOf(
                    // Joint album with the same provider ID returned for another artist must deduplicate.
                    HomeReleaseItem(
                        id = "dz:2",
                        title = "Older LP",
                        artist = artist,
                        coverUrl = "https://cdn.example/rel2.jpg",
                        releaseDate = "15 янв 2024",
                        releaseTimestampMs = 1_705_276_800_000L,
                        releaseType = ReleaseType.ALBUM,
                    ),
                )
            }
        }
        val state = DiscoveryEngine(
            loadCandidates = { candidates },
            isOffline = { false },
            gateway = gateway,
            todayKey = { "2026-12-14" },
        ).recommendations()

        assertFalse(state.isColdStart)
        assertTrue(state.hasPersonalizationData)
        assertTrue("forYouCollections should be populated", state.forYouCollections.isNotEmpty())
        assertTrue(state.forYouCollections.all { it.coverUrl.isNotBlank() })

        val forYouIds = state.forYouCollections.flatMap { col -> col.tracks.map { it.id } }.toSet()
        val discoveryIds = state.discoveries.mapNotNull { it.track?.id }.toSet()
        assertTrue("Discoveries must not repeat For You tracks", forYouIds.intersect(discoveryIds).isEmpty())
        assertTrue("Discoveries should surface new artists", state.discoveries.any { it.isNewArtist })

        assertEquals(listOf("Winter EP", "Older LP"), state.newReleases.map { it.title })
        assertEquals("12 дек 2026", state.newReleases.first().releaseDate)
        assertTrue(state.newReleases.first().releaseTimestampMs > state.newReleases.last().releaseTimestampMs)
        assertTrue(state.newReleases.all { it.sampleTrack != null })
    }

    @Test
    fun discoveriesExcludeTracksWithLastPlayedAndOfflineUnplayableRows() = runBlocking {
        val seedTrack = Track("deezer:1", "Anchor", "Known Artist", source = "deezer", sourceId = "1", favorite = true)
        val recentlyPlayedUnmeaningful = Track(
            "deezer:10", "Brief Listen", "Recent Artist",
            source = "deezer", sourceId = "10", localUri = "content://local/10",
        )
        val offlineUnheardLocal = Track(
            "local:20", "Unheard Local", "Local Artist",
            source = "local", localUri = "content://local/20",
        )
        val offlineUnplayableRemote = Track(
            "youtube:30", "Remote Uncached", "Remote Artist",
            source = "youtube", sourceId = "30",
        )
        val rows = listOf(
            DiscoveryCandidate(seedTrack, listenedMs = 180_000L, playCount = 2, meaningfulPlays = 1),
            DiscoveryCandidate(recentlyPlayedUnmeaningful, listenedMs = 0L, playCount = 0, lastPlayed = 1_700_000_000_000L, meaningfulPlays = 0),
            DiscoveryCandidate(offlineUnheardLocal, listenedMs = 0L, playCount = 0, lastPlayed = 0L, meaningfulPlays = 0),
            DiscoveryCandidate(offlineUnplayableRemote, listenedMs = 0L, playCount = 0, lastPlayed = 0L, meaningfulPlays = 0),
        )
        val gateway = object : FakeGateway() {
            override suspend fun artistRadio(artist: String): List<Track> = listOf(
                recentlyPlayedUnmeaningful.copy(localUri = ""),
                Track("deezer:11", "Truly Fresh", "Fresh Artist", source = "deezer", sourceId = "11", coverUrl = "https://cdn.example/11.jpg"),
                Track("deezer:12", "Truly Fresh 2", "Fresh Artist 2", source = "deezer", sourceId = "12", coverUrl = "https://cdn.example/12.jpg"),
                Track("deezer:13", "Truly Fresh 3", "Fresh Artist 3", source = "deezer", sourceId = "13", coverUrl = "https://cdn.example/13.jpg"),
                Track("deezer:14", "Truly Fresh 4", "Fresh Artist 4", source = "deezer", sourceId = "14", coverUrl = "https://cdn.example/14.jpg"),
            )
        }
        val onlineState = DiscoveryEngine(
            loadCandidates = { rows },
            isOffline = { false },
            gateway = gateway,
        ).recommendations()
        assertFalse(
            "Online discoveries must exclude tracks with lastPlayed > 0",
            onlineState.discoveries.any { it.track?.id == recentlyPlayedUnmeaningful.id },
        )

        val offlineState = DiscoveryEngine(
            loadCandidates = { rows },
            isOffline = { true },
            gateway = gateway,
        ).recommendations()
        val offlineDiscoveryIds = offlineState.discoveries.mapNotNull { it.track?.id }.toSet()
        assertFalse("Offline discoveries must exclude tracks with lastPlayed > 0", recentlyPlayedUnmeaningful.id in offlineDiscoveryIds)
        assertFalse("Offline discoveries must exclude unplayable remote tracks", offlineUnplayableRemote.id in offlineDiscoveryIds)
    }

    @Test
    fun coldStartAndChosenFavoriteArtistsReportHonestPersonalizationState() = runBlocking {
        val chartTracks = (1..12).map { i ->
            Track("deezer:$i", "Chart Song $i", "Chart Artist $i", source = "deezer", sourceId = "$i",
                coverUrl = "https://cdn.example/chart-$i.jpg")
        }
        val gateway = object : FakeGateway() {
            override suspend fun popular(): List<Track> = chartTracks
            override suspend fun search(source: String, query: String): List<Track> = listOf(
                Track("soundcloud:50", "Preset Hit", query, source = "soundcloud", sourceId = "50",
                    coverUrl = "https://cdn.example/preset.jpg"),
                Track("soundcloud:51", "Preset Two", query, source = "soundcloud", sourceId = "51",
                    coverUrl = "https://cdn.example/preset2.jpg"),
                Track("soundcloud:52", "Preset Three", query, source = "soundcloud", sourceId = "52",
                    coverUrl = "https://cdn.example/preset3.jpg"),
            )
        }
        val cold = DiscoveryEngine(
            loadCandidates = { emptyList() },
            isOffline = { false },
            gateway = gateway,
            favoriteArtists = { emptyList() },
        ).recommendations()
        assertTrue(cold.isColdStart)
        assertFalse(cold.hasPersonalizationData)
        assertEquals(RecommendationBasis.CHART, cold.basis)
        assertTrue(cold.forYouCollections.isNotEmpty())

        val preset = DiscoveryEngine(
            loadCandidates = { emptyList() },
            isOffline = { false },
            gateway = gateway,
            favoriteArtists = { listOf("Preset Artist") },
        ).recommendations()
        assertFalse(preset.isColdStart)
        assertTrue(preset.hasPersonalizationData)
        assertEquals(RecommendationBasis.CHOSEN_ARTISTS, preset.basis)
        assertTrue(preset.tracks.isNotEmpty())
    }

    @Test
    fun backgroundRefreshPreservesLoadedSectionsAndCacheRoundTripsAndReadsLegacyV1() = runTest {
        val cacheFile = File(folder.root, "home-cache.json")
        val initial = DiscoveryState(
            tracks = listOf(Track("deezer:1", "Loaded", "Artist", source = "deezer", sourceId = "1", coverUrl = "https://a/1.jpg")),
            description = "Персональная",
            basis = RecommendationBasis.LISTENING,
            forYouCollections = listOf(
                HomeCollection("c1", "Микс дня 1", "Artist", "https://a/1.jpg", tracks = listOf(Track("deezer:1", "Loaded", "Artist", source = "deezer", sourceId = "1"))),
            ),
            discoveries = listOf(
                HomeDiscoveryItem("d1", "Fresh", "New Artist", "https://a/2.jpg", isNewArtist = true),
            ),
            newReleases = listOf(
                HomeReleaseItem("r1", "Single", "Artist", "https://a/3.jpg", "10 дек 2026", 1_796_860_800_000L, ReleaseType.SINGLE, reason = "Новый релиз"),
            ),
            isColdStart = false,
            hasPersonalizationData = true,
        )
        val cache = HomeShelfCache(cacheFile)
        cache.write(HomeShelf("2026-12-14", listOf("Artist"), initial))
        assertEquals(initial, cache.read()?.state)

        // Legacy v1 cache without new section fields must still decode cleanly.
        cacheFile.writeText(
            """{"day":"2026-12-14","settings":[],"basis":"CHART","description":"Чарт","tracks":[{"id":"deezer:1","title":"Song","artist":"Art","album":"","ms":1000,"source":"deezer","sid":"1","url":"","cover":"","mime":"","added":0}],"mixes":[]}""",
        )
        val legacy = cache.read()?.state
        assertNotNull(legacy)
        assertEquals(1, legacy!!.tracks.size)
        assertTrue(legacy.forYouCollections.isEmpty())

        // Background refresh keeps loaded items visible.
        val output = MutableStateFlow(initial)
        val gate = CompletableDeferred<Unit>()
        val loader = RecommendationLoader(backgroundScope, MutableStateFlow(false), {
            gate.await()
            initial.copy(description = "Обновлено")
        }, output)
        loader.request(force = true)
        runCurrent()
        assertTrue(output.value.backgroundRefreshing)
        assertEquals(initial.forYouCollections, output.value.forYouCollections)
        gate.complete(Unit)
        runCurrent()
        assertFalse(output.value.backgroundRefreshing)
        assertEquals("Обновлено", output.value.description)
    }
}
