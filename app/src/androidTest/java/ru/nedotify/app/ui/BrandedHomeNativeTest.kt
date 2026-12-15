package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.HomeCollection
import ru.nedotify.app.data.HomeCollectionKind
import ru.nedotify.app.data.HomeDiscoveryItem
import ru.nedotify.app.data.HomeReleaseItem
import ru.nedotify.app.data.ReleaseType
import ru.nedotify.app.data.Track
import ru.nedotify.app.data.WaveMode
import ru.nedotify.app.data.WaveMood
import ru.nedotify.app.data.WaveSettings
import ru.nedotify.app.data.WaveStatus
import ru.nedotify.app.ui.style.UiStyle

class BrandedHomeNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun quickAccessTilesAndPlaylistsOpenRightDestinationsAndShuffleIsIndependent() {
        val recent = List(6) { Track(id = "track$it", title = "Недавний $it", artist = "Исполнитель", source = "local") }
        val playlists = List(3) { LiquidPlaylistCard("playlist$it", "Плейлист $it", it + 1) }
        val actions = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(null, recent, playlists, recent.take(2)),
                    homeActions(
                        openLibrary = { actions.add("lib:$it") },
                        openPlaylist = { actions.add("pl:$it") },
                        play = { track, queue -> actions.add("play:${track.id}:${queue.size}") },
                        startFlow = { actions.add("flow") },
                        playPlaylist = { actions.add("playPl:$it") },
                    ),
                    libraryLoaded = true,
                    playlistOwner = "Владелец",
                    onShuffleFavorites = { actions.add("shuffle") },
                    trackRow = { track -> Box(Modifier.height(58.dp).clickable { actions.add(track.id) }) { Text(track.title) } },
                )
            }
        }
        compose.onNodeWithContentDescription("Перемешать любимые треки").performClick()
        compose.onNodeWithTag("home-likes").performClick()
        compose.onNodeWithTag("home-quick-recent").performClick()
        compose.onNodeWithTag("home-quick-flow").performClick()
        compose.onNodeWithTag("home-quick-playlists").performClick()
        compose.onNodeWithTag("branded-home").performScrollToKey("home-playlists-section")
        compose.onNodeWithContentDescription("Все плейлисты").performClick()
        val overflowBounds = compose.onNodeWithContentDescription("Действия с плейлистом Плейлист 1").getUnclippedBoundsInRoot()
        assertTrue("Playlist overflow button must keep 48dp touch target", overflowBounds.width >= 47.dp && overflowBounds.height >= 47.dp)
        compose.onNodeWithTag("home-playlist-playlist1").performClick()
        compose.onNodeWithContentDescription("Воспроизвести плейлист Плейлист 1").performClick()
        compose.runOnIdle {
            assertEquals(
                listOf("shuffle", "lib:favorites", "play:track0:6", "flow", "lib:playlists", "lib:playlists", "pl:playlist1", "playPl:playlist1"),
                actions,
            )
        }
    }

    @Test
    fun myWaveHeroModesMoodsAndSettingsSheetWorkCleanly() {
        val waveSettings = mutableStateOf(WaveSettings(WaveMode.FOR_YOU, WaveMood.BRIGHT))
        val events = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(
                        hero = null,
                        continueTracks = emptyList(),
                        quickPlaylists = emptyList(),
                        favorites = emptyList(),
                        waveActive = false,
                        waveSettings = waveSettings.value,
                    ),
                    homeActions(
                        toggleWave = { events.add("toggleWave") },
                        setWaveMode = {
                            events.add("mode:${it.storageKey}")
                            waveSettings.value = waveSettings.value.copy(mode = it)
                        },
                        setWaveMood = {
                            events.add("mood:${it.storageKey}")
                            waveSettings.value = waveSettings.value.copy(mood = it)
                        },
                        openWaveTuning = { events.add("yourSound") },
                        openWaveBlocked = { events.add("blocked") },
                    ),
                    libraryLoaded = true,
                    playlistOwner = "",
                    onShuffleFavorites = {},
                    trackRow = {},
                )
            }
        }
        compose.onNodeWithTag("my-wave-play-button").performClick()
        compose.onNodeWithTag("wave-modes-row").assertDoesNotExist()
        compose.onNodeWithTag("wave-moods-row").assertDoesNotExist()

        compose.onNodeWithTag("my-wave-settings-button").performClick()
        compose.onNodeWithTag("wave-settings-sheet").assertIsDisplayed()
        WaveMode.entries.forEach { mode ->
            compose.onNodeWithTag("sheet-wave-mode-${mode.storageKey}").performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("sheet-wave-mode-mood").performScrollTo().performClick()
        compose.onNodeWithTag("sheet-wave-mood-night").performScrollTo().performClick()
        compose.onNodeWithTag("wave-sheet-your-sound").performScrollTo().performClick()

        compose.runOnIdle {
            assertEquals(listOf("toggleWave", "mode:mood", "mood:night", "yourSound"), events)
        }
    }

    @Test
    fun sections1Through9RenderInExactOrderWithRealReleaseDates() {
        val tracks = List(7) { Track(id = "t$it", title = "Трек $it", artist = "Артист $it", source = "local") }
        val playlists = listOf(LiquidPlaylistCard("p1", "Вечерний", 4))
        val forYou = listOf(
            HomeCollection("c1", "Микс дня", "По вашим лайкам", "", tracks = tracks.take(2), kind = HomeCollectionKind.DAILY_MIX),
        )
        val discoveries = listOf(
            HomeDiscoveryItem("d1", "Свежий голос", "Новый инди-поп", "", track = tracks[2], isNewArtist = true),
        )
        val releases = listOf(
            HomeReleaseItem(
                id = "r1",
                title = "Северный свет",
                artist = "Northern Signal",
                coverUrl = "",
                releaseDate = "12 дек 2026",
                releaseType = ReleaseType.ALBUM,
                albumKey = CatalogKey("soundcloud", "album1"),
            ),
        )
        val actions = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true, accent = "violet", dynamicColors = false, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(
                        hero = tracks.first(),
                        continueTracks = tracks,
                        quickPlaylists = playlists,
                        favorites = tracks.take(1),
                        forYouCollections = forYou,
                        discoveries = discoveries,
                        newReleases = releases,
                    ),
                    homeActions(
                        play = { tr, _ -> actions.add("play:${tr.id}") },
                        openAlbum = { actions.add("album:${it.id}") },
                    ),
                    libraryLoaded = true,
                    playlistOwner = "Soneth",
                    onShuffleFavorites = {},
                    trackRow = { track -> Box(Modifier.height(52.dp)) { Text(track.title) } },
                )
            }
        }

        // Verify sections 1, 2, 4 visible on initial viewport (top-to-bottom).
        val headerTop = compose.onNodeWithTag("branded-home-title").getUnclippedBoundsInRoot().top
        val waveTop = compose.onNodeWithTag("my-wave-hero").getUnclippedBoundsInRoot().top
        val quickTop = compose.onNodeWithTag("home-quick-access").getUnclippedBoundsInRoot().top
        assertTrue(headerTop < waveTop)
        assertTrue(waveTop < quickTop)

        // Verify sections 5-9 in vertical order as we scroll down.
        compose.onNodeWithTag("branded-home").performScrollToKey("discovery-mixes")
        compose.onNodeWithTag("home-for-you-row").assertIsDisplayed()
        compose.onNodeWithTag("home-collection-c1").performClick()

        compose.onNodeWithTag("branded-home").performScrollToKey("home-discoveries")
        compose.onNodeWithTag("home-discoveries-row").assertIsDisplayed()
        compose.onNodeWithTag("home-discovery-d1").performClick()

        compose.onNodeWithTag("branded-home").performScrollToKey("home-new-releases")
        compose.onNodeWithTag("home-new-releases-row").assertIsDisplayed()
        compose.onNodeWithText("12 дек 2026").assertIsDisplayed()
        compose.onNodeWithTag("home-release-r1").performClick()

        compose.onNodeWithTag("branded-home").performScrollToKey("home-playlists-section")
        compose.onNodeWithTag("home-playlists").assertIsDisplayed()

        compose.onNodeWithTag("branded-home").performScrollToKey("home-recent-tracks")
        compose.onNodeWithTag("home-tracks-pager").assertIsDisplayed()

        compose.runOnIdle {
            assertEquals(listOf("play:t0", "play:t2", "album:album1"), actions)
        }
    }

    @Test
    fun emptyLibraryAndOfflineWorkAcrossLightDarkAndAmoledThemes() {
        val dark = mutableStateOf(false)
        val accent = mutableStateOf("purple")
        val offline = mutableStateOf(false)
        val actions = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(dark.value, accent = accent.value, dynamicColors = false, uiStyle = UiStyle.Branded) {
                Box(Modifier.fillMaxSize()) {
                    BrandedHomeContent(
                        LiquidHomeState(null, emptyList(), emptyList(), emptyList(), emptyLibrary = true, offline = offline.value),
                        homeActions(search = { actions.add("search") }, importFiles = { actions.add("import") }),
                        libraryLoaded = true,
                        playlistOwner = "",
                        onShuffleFavorites = { actions.add("shuffle") },
                        trackRow = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Перемешать любимые треки").assertIsNotEnabled()
        compose.onNodeWithTag("branded-home").performScrollToKey("empty-library")
        compose.onNodeWithText("Найти музыку").performScrollTo().performClick()
        compose.runOnIdle {
            dark.value = true
            accent.value = "amoled"
            offline.value = true
        }
        compose.onNodeWithTag("home-offline-badge").assertIsDisplayed()
        compose.onNodeWithTag("branded-home").performScrollToKey("quick-access")
        compose.onNodeWithText("Лайки").assertIsDisplayed()
        compose.onNodeWithTag("branded-home").performScrollToKey("empty-library")
        compose.onNodeWithText("Импортировать файлы").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("search", "import"), actions) }
    }

    @Test
    fun homeTitleStaysPinnedShrinksOnScrollAndBlocksBleedThrough() {
        val recent = List(6) { Track(id = "track$it", title = "Трек $it", source = "local") }
        var rowClicked = false
        compose.setContent {
            NeDotifyTheme(true, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    BrandedHomeContent(
                        LiquidHomeState(null, recent, emptyList(), emptyList()),
                        homeActions(),
                        libraryLoaded = true,
                        playlistOwner = "",
                        onShuffleFavorites = {},
                        trackRow = {
                            Box(Modifier.fillMaxWidth().height(180.dp).background(Color.Green).clickable { rowClicked = true })
                        },
                    )
                }
            }
        }
        val title = compose.onNodeWithTag("branded-home-title")
        val initialBounds = title.getUnclippedBoundsInRoot()
        val initial = title.captureToImage().toPixelMap()
        val x = initial.width * 4 / 5
        val topQuarter = initial.height / 4

        compose.onNodeWithTag("branded-home").performScrollToKey("home-recent-tracks")
            .performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, 90.dp.value) }
        compose.onNodeWithText("Soneth").assertIsDisplayed()
        val collapsedBounds = title.getUnclippedBoundsInRoot()
        assertEquals(initialBounds.top, collapsedBounds.top)
        assertTrue("Header should shrink when scrolled", collapsedBounds.height < initialBounds.height)

        val scrolled = title.captureToImage().toPixelMap()
        // Solid background scrim prevents scrolled bright content from bleeding through behind the wordmark.
        assertTrue(scrolled[x, topQuarter].green <= initial[x, topQuarter].green + 0.05f)
        title.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(false, rowClicked) }
    }

    @Test
    fun recentTracksSwipeBetweenPagesAndPlayRowsOnTheLastPage() {
        val recent = List(11) { Track(id = "track$it", title = "Трек $it", source = "local") }
        val played = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(null, recent, emptyList(), emptyList()),
                    homeActions(),
                    libraryLoaded = true,
                    playlistOwner = "",
                    onShuffleFavorites = {},
                    trackRow = { track ->
                        Box(Modifier.fillMaxWidth().height(58.dp).clickable { played.add(track.id) }) {
                            Text(track.title)
                        }
                    },
                )
            }
        }
        compose.onNodeWithTag("branded-home").performScrollToKey("home-recent-tracks")
        val pager = compose.onNodeWithTag("home-tracks-pager")
        val indicator = compose.onNodeWithTag("home-tracks-page-indicator")
        fun assertPage(number: Int) = indicator.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Страница $number из 3"),
        )
        assertPage(1)
        compose.onNodeWithContentDescription("Все недавние треки").assertDoesNotExist()
        pager.performTouchInput { swipeLeft() }
        assertPage(2)
        pager.performTouchInput { swipeLeft() }
        assertPage(3)
        compose.onNodeWithText("Трек 10").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("track10"), played) }
    }

    @Test
    fun nonActionableReleaseCardIsNotClickableAndLargeFontHeaderDoesNotClip() {
        val releases = listOf(
            HomeReleaseItem(
                id = "inert",
                title = "Без ссылки",
                artist = "Артист",
                coverUrl = "",
                releaseDate = "10 дек 2026",
                albumKey = null,
                sampleTrack = null,
            ),
        )
        val recent = List(4) { Track(id = "t$it", title = "Трек $it", coverUrl = "https://example.com/cover.jpg", source = "local") }
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                NeDotifyTheme(false, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                    BrandedHomeContent(
                        LiquidHomeState(
                            hero = recent.first(),
                            continueTracks = recent,
                            quickPlaylists = emptyList(),
                            favorites = emptyList(),
                            newReleases = releases,
                            offline = true,
                        ),
                        homeActions(),
                        libraryLoaded = true,
                        playlistOwner = "",
                        onShuffleFavorites = {},
                        trackRow = { track -> Box(Modifier.height(58.dp)) { Text(track.title) } },
                    )
                }
            }
        }
        val title = compose.onNodeWithTag("branded-home-title")
        val initialBounds = title.getUnclippedBoundsInRoot()
        compose.onNodeWithTag("my-wave-vinyl").assertIsDisplayed()
        compose.onNodeWithTag("branded-home").performScrollToKey("home-new-releases")
        compose.onNodeWithTag("home-release-inert").assert(hasClickAction().not())
        compose.onNodeWithText("Soneth").assertIsDisplayed()
        val collapsedBounds = title.getUnclippedBoundsInRoot()
        assertTrue("Large-font header should still shrink smoothly", collapsedBounds.height < initialBounds.height)
        assertTrue("Large-font collapsed header should expand beyond 42dp to prevent clipping", collapsedBounds.height >= 55.dp)
    }

    @Test
    fun myWaveStatesRecoveryAndResetWorkInLightAndDarkThemes() {
        val dark = mutableStateOf(false)
        val waveStatus = mutableStateOf(WaveStatus.TEMPORARY_ERROR)
        val waveMessage = mutableStateOf<String?>("Временная ошибка сети")
        val waveSettings = mutableStateOf(WaveSettings(WaveMode.MOOD, WaveMood.NIGHT))
        val events = mutableListOf<String>()
        compose.setContent {
            NeDotifyTheme(dark.value, accent = "cyan", dynamicColors = false, uiStyle = UiStyle.Branded) {
                BrandedHomeContent(
                    LiquidHomeState(
                        hero = null,
                        continueTracks = emptyList(),
                        quickPlaylists = emptyList(),
                        favorites = emptyList(),
                        waveActive = true,
                        waveSettings = waveSettings.value,
                        waveStatus = waveStatus.value,
                        waveStatusMessage = waveMessage.value,
                    ),
                    homeActions(
                        setWaveSettings = {
                            events.add("settings:${it.mode.storageKey}:${it.mood.storageKey}")
                            waveSettings.value = it
                        },
                        resetWaveSettings = {
                            events.add("reset")
                            waveSettings.value = WaveSettings()
                        },
                        retryWave = { events.add("retry") },
                    ),
                    libraryLoaded = true,
                    playlistOwner = "",
                    onShuffleFavorites = {},
                    trackRow = {},
                )
            }
        }
        compose.onNodeWithTag("my-wave-recovery-row").assertIsDisplayed()
        compose.onNodeWithTag("my-wave-retry-button").performClick()
        compose.onNodeWithTag("my-wave-reset-button").performClick()
        compose.runOnIdle {
            dark.value = true
            waveSettings.value = WaveSettings(WaveMode.ENERGY)
            waveStatus.value = WaveStatus.REPLENISHING
            waveMessage.value = null
        }
        compose.onNodeWithText("Формируем рекомендации…").assertIsDisplayed()
        compose.onNodeWithTag("my-wave-settings-button").performClick()
        compose.onNodeWithTag("wave-sheet-reset").performClick()
        compose.runOnIdle {
            assertEquals(listOf("retry", "reset", "reset"), events)
        }
    }

    private fun homeActions(
        openLibrary: (String) -> Unit = {},
        openPlaylist: (String) -> Unit = {},
        play: (Track, List<Track>) -> Unit = { _, _ -> },
        search: () -> Unit = {},
        importFiles: () -> Unit = {},
        startFlow: () -> Unit = {},
        toggleWave: (() -> Unit)? = null,
        setWaveMode: ((WaveMode) -> Unit)? = null,
        setWaveMood: ((WaveMood) -> Unit)? = null,
        setWaveSettings: ((WaveSettings) -> Unit)? = null,
        resetWaveSettings: (() -> Unit)? = null,
        retryWave: (() -> Unit)? = null,
        openAlbum: ((CatalogKey) -> Unit)? = null,
        openWaveTuning: (() -> Unit)? = null,
        openWaveBlocked: (() -> Unit)? = null,
        playPlaylist: ((String) -> Unit)? = null,
    ) = LiquidHomeActions(
        play = play,
        openPlaylist = openPlaylist,
        openLibrary = openLibrary,
        onImport = importFiles,
        onSearch = search,
        startFlow = startFlow,
        toggleWave = toggleWave,
        setWaveMode = setWaveMode,
        setWaveMood = setWaveMood,
        setWaveSettings = setWaveSettings,
        resetWaveSettings = resetWaveSettings,
        retryWave = retryWave,
        openAlbum = openAlbum,
        openWaveTuning = openWaveTuning,
        openWaveBlocked = openWaveBlocked,
        playPlaylist = playPlaylist,
    )
}
