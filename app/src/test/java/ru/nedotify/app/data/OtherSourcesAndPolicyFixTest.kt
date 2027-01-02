package ru.nedotify.app.data

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nedotify.app.ui.state.SearchRequestController

@OptIn(ExperimentalCoroutinesApi::class)
class OtherSourcesAndPolicyFixTest {
    @Test fun aud061CommonSourceUtilsLabelsDurationsSanitizerAndBoundedJson() {
        assertEquals("Apple Music / iTunes", CommonSourceUtils.sourceLabel("itunes"))
        assertEquals("Apple Music / iTunes", CommonSourceUtils.sourceLabel("spotify", "itunes_42"))
        assertEquals("Spotify", CommonSourceUtils.sourceLabel("spotify", "4uLU6hMCjMI75M1A2tKUQC"))
        assertEquals("VK Музыка", CommonSourceUtils.sourceLabel("vk"))
        assertEquals("Яндекс Музыка", CommonSourceUtils.sourceLabel("yandex"))
        assertEquals("Яндекс Музыка", CommonSourceUtils.sourceLabel("yandex-public"))
        assertEquals("YouTube Music", CommonSourceUtils.sourceLabel("youtube"))
        assertEquals("SoundCloud", CommonSourceUtils.sourceLabel("soundcloud"))
        assertEquals("Deezer", CommonSourceUtils.sourceLabel("deezer"))
        assertEquals("LMusic", CommonSourceUtils.sourceLabel("lmusic"))
        assertEquals("Hitmos", CommonSourceUtils.sourceLabel("hitmos"))
        assertEquals("Локальные", CommonSourceUtils.sourceLabel("local"))

        assertEquals(197_000L, CommonSourceUtils.parseClockDurationMs("3:17", entire = true))
        assertEquals(3_723_000L, CommonSourceUtils.parseClockDurationMs("1:02:03", entire = true))
        assertEquals(0L, CommonSourceUtils.parseClockDurationMs("3:99", entire = true))
        assertEquals(245_000L, CommonSourceUtils.parseClockDurationMs("Track 04:05 live", entire = false))

        assertEquals("AB", CommonSourceUtils.sanitizeText("A\u0000\uD83DB", 10))
        assertEquals("🎵", CommonSourceUtils.sanitizeText("🎵", 2))
        assertEquals("елка ежик", CommonSourceUtils.foldCyrillicYo("Ёлка Ёжик"))

        assertNull(CommonSourceUtils.parseBoundedJsonOrNull("[[[[1]]]]", maxDepth = 3))
        val parsed = CommonSourceUtils.parseBoundedJsonOrNull("""{"a":[{"b":1},{"b":2}]}""", maxDepth = 4) as JSONObject
        var visited = 0
        CommonSourceUtils.walkBoundedJson(parsed, maxDepth = 4, maxNodes = 3) { _, _ ->
            visited++
            true
        }
        assertEquals(3, visited)
    }

    @Test fun aud060DownloadAndPlaybackPolicyUnifiesProviderRouting() = runTest {
        assertEquals(
            listOf("youtube", "soundcloud", "lmusic"),
            DownloadAndPlaybackPolicy.orderedSources("spotify", DownloadAndPlaybackPolicy.Scenario.PLAYBACK),
        )
        assertEquals(
            listOf("soundcloud", "youtube", "lmusic"),
            DownloadAndPlaybackPolicy.orderedSources("spotify", DownloadAndPlaybackPolicy.Scenario.DOWNLOAD),
        )
        assertEquals(
            listOf("soundcloud", "youtube", "lmusic"),
            DownloadAndPlaybackPolicy.orderedSources(
                "spotify",
                DownloadAndPlaybackPolicy.Scenario.DOWNLOAD,
                sourceId = "itunes_99",
            ),
        )
        assertEquals(
            listOf("yandex", "soundcloud", "youtube", "lmusic"),
            DownloadAndPlaybackPolicy.orderedSources("yandex", DownloadAndPlaybackPolicy.Scenario.PLAYBACK),
        )
        assertEquals(
            listOf("vk", "soundcloud", "youtube", "lmusic"),
            DownloadAndPlaybackPolicy.orderedSources("vk", DownloadAndPlaybackPolicy.Scenario.DOWNLOAD),
        )
        assertEquals(
            listOf("lmusic", "soundcloud", "youtube"),
            DownloadAndPlaybackPolicy.orderedSources("lmusic", DownloadAndPlaybackPolicy.Scenario.PLAYBACK),
        )

        val order = mutableListOf<String>()
        val searchers = DownloadAndPlaybackPolicy.searchers(
            DownloadAndPlaybackPolicy.fallbackSources("vk", DownloadAndPlaybackPolicy.Scenario.CATALOG_IMPORT),
            youtube = { q -> order += "yt:$q"; emptyList() },
            soundCloud = { q -> order += "sc:$q"; emptyList() },
            lmusic = { q -> order += "lm:$q"; emptyList() },
        )
        searchers.forEach { it("test") }
        assertEquals(listOf("sc:test", "yt:test", "lm:test"), order)
    }

    @Test fun aud033AndAud048SmartRulesSeparatesItunesFromSpotifyAndFoldsYo() {
        val spotify = DiscoveryCandidate(
            Track("spotify:1", "Ёжик в тумане", "Ёлка", source = "spotify", sourceId = "abc1234567890123456789"),
        )
        val itunes = DiscoveryCandidate(
            Track("spotify:itunes_42", "Ежик в тумане", "Елка", source = "spotify", sourceId = "itunes_42"),
        )
        val all = listOf(spotify, itunes)

        val itunesOnly = SmartPlaylistEngine.select(all, SmartRules(source = "itunes"), now = 1_000L)
        assertEquals(listOf("spotify:itunes_42"), itunesOnly.map { it.id })

        val spotifyOnly = SmartPlaylistEngine.select(all, SmartRules(source = "spotify"), now = 1_000L)
        assertEquals(listOf("spotify:1"), spotifyOnly.map { it.id })

        val decoded = SmartRules.decode(SmartRules(source = "itunes", artist = "Ёлка").encode())
        assertEquals("itunes", decoded.source)

        val yoMatched = SmartPlaylistEngine.select(all, SmartRules(artist = "елка", query = "ёжик"), now = 1_000L)
        assertEquals(setOf("spotify:1", "spotify:itunes_42"), yoMatched.map { it.id }.toSet())
    }

    @Test fun aud046DeviceCatalogNormalizesTagsGroupsCollaboratorsAndSortsWithNullsLast() {
        assertEquals("елка", MusicCatalogRepository.normalizeTagKey("  ЁЛКА  "))
        assertEquals("Alice", MusicCatalogRepository.primaryArtistName("Alice & Bruno"))
        assertEquals("Alice", MusicCatalogRepository.primaryArtistName("Alice feat. Bruno"))
        assertEquals(listOf("Alice", "Bruno", "Charlie"), MusicCatalogRepository.collaboratorNames("Alice; Bruno, Charlie"))
        assertEquals(MusicCatalogRepository.deviceKey("алена"), MusicCatalogRepository.deviceKey(MusicCatalogRepository.normalizeTagKey("  АЛЁНА  ")))
        assertNotEquals(MusicCatalogRepository.deviceKey("a", "bc"), MusicCatalogRepository.deviceKey("ab", "c"))

        val untagged = "untagged" to null
        val track1 = "track1" to DeviceTrackOrder(track = 1, disc = 1, year = 2020)
        val track2 = "track2" to DeviceTrackOrder(track = 2, disc = 1, year = 2020)
        val disc2 = "disc2" to DeviceTrackOrder(track = 1, disc = 2, year = 2020)
        assertEquals(
            listOf("track1", "track2", "disc2", "untagged"),
            sortDeviceAlbumTracks(listOf(untagged, disc2, track2, track1)),
        )
    }

    @Test fun aud047SmartPlaylistObserverRetainsCachedTracksAcrossResubscription() = runTest {
        val playlist = SmartPlaylist("smart-1", "Mix", SmartRules(artist = "Artist").encode())
        val cachedTrack = Track("local:cached", "Cached Song", "Artist", source = "local")
        val gate = CompletableDeferred<Unit>()
        val freshTrack = Track("local:fresh", "Fresh Song", "Artist", source = "local")

        val emitted = mutableListOf<SmartTrackState>()
        val job = launch {
            observeSmartPlaylistState(
                id = playlist.id,
                playlists = flowOf(playlist),
                clock = MutableStateFlow(1_000L),
                offline = MutableStateFlow(false),
                refreshNonce = MutableStateFlow(0),
                changes = { flowOf(1) },
                evaluate = { _, _, _ ->
                    gate.await()
                    listOf(freshTrack)
                },
                onError = { fail(it) },
                cachedState = { id -> if (id == playlist.id) SmartTrackState(id, listOf(cachedTrack), loading = true) else null },
            ).take(2).toList(emitted)
        }
        runCurrent()
        assertEquals(SmartTrackState(playlist.id, listOf(cachedTrack), loading = false), emitted.first())
        gate.complete(Unit)
        job.join()
        assertEquals(listOf(freshTrack), emitted[1].tracks)
    }

    @Test fun aud055SearchControllerSkipsRankingResetOnEmptyRemoteSuggestionBatch() = runTest {
        val savedState = SavedStateHandle()
        val firstTrack = MusicSearchHit.Recording(Track("youtube:yt123456789", "Aurora", "Artist",
            source = "youtube", sourceId = "yt123456789"))
        val controller = SearchRequestController(
            scope = backgroundScope,
            savedState = savedState,
            fetch = { _, _, _ ->
                flowOf(
                    SearchBatch.Results(listOf(firstTrack)),
                    SearchBatch.Results(emptyList(), suggestedQuery = "Aurora Lights"),
                )
            },
            offline = flowOf(false),
            debounceMs = 50,
            libraryChanges = emptyFlow(),
            rankingDispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.onActive(true)
        controller.submit("aurora")
        runCurrent()

        assertEquals(listOf(firstTrack), controller.state.value.hits)
        assertEquals("Aurora Lights", controller.state.value.suggestedQuery)
        assertFalse(controller.state.value.busy)
    }
}
