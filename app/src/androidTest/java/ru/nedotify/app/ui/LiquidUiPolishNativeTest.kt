package ru.nedotify.app.ui

import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.MusicSearchHit
import ru.nedotify.app.data.LyricSearchEvidence
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.UiStyle

class LiquidUiPolishNativeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun backClosesThePlayerBeforeTheUnderlyingMix() {
        val mixOpen = mutableStateOf(true)
        val playerOpen = mutableStateOf(false)
        screen {
            rememberLiquidBackTransition(playerOpen.value, false, true, "player") { playerOpen.value = false }
            if (mixOpen.value) {
                rememberLiquidBackTransition(mixOpen.value, false, !playerOpen.value, "mix") { mixOpen.value = false }
                TextButton({ playerOpen.value = true }) { Text("Открыть плеер") }
            }
        }
        compose.onNodeWithText("Открыть плеер").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(false to true, playerOpen.value to mixOpen.value) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(false to false, playerOpen.value to mixOpen.value) }
    }

    @Test fun predictiveBackPreviewsThePreviousPageAndOnlyCommitsOnRelease() {
        val page = mutableStateOf("Аудио")
        val showing = "Профиль"
        val dispatcher = compose.activity.onBackPressedDispatcher
        screen(reducedMotion = false) {
            val transition = rememberLiquidBackTransition(page.value, showing, true, "pages") { page.value = showing }
            transition.LiquidSwap(page.value, motion = { _, _ -> LiquidTransition.Page }) {
                Text(it, Modifier.testTag(it))
            }
        }
        compose.runOnIdle {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(85f, 0f, .55f, BackEventCompat.EDGE_LEFT))
        }
        compose.onNodeWithTag(showing, useUnmergedTree = true).assertExists()
        compose.runOnIdle {
            assertEquals("Аудио", page.value)
            dispatcher.dispatchOnBackCancelled()
        }
        compose.onNodeWithTag(showing, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("Аудио").assertIsDisplayed()

        compose.runOnIdle {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(85f, 0f, .55f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
        }
        compose.onNodeWithTag(showing).assertIsDisplayed()
        compose.onNodeWithTag("Аудио", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun unavailableExternalBrowserOffersACopyableTrackPage() {
        val page = "https://lmusic.kz/track/123"
        var copied: String? = null
        val clipboard = object : Clipboard {
            override suspend fun getClipEntry(): ClipEntry? = null
            override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                copied = clipEntry?.clipData?.getItemAt(0)?.text?.toString()
            }
        }
        val browser = object : UriHandler {
            override fun openUri(uri: String) = throw IllegalArgumentException("No browser")
        }
        screen {
            CompositionLocalProvider(LocalClipboard provides clipboard, LocalUriHandler provides browser) {
                val open = rememberExternalTrackPageOpener()
                TextButton({ open(page) }) { Text("Открыть сайт") }
            }
        }
        compose.onNodeWithText("Открыть сайт").performClick()
        compose.onNodeWithText("Не удалось открыть браузер").assertIsDisplayed()
        compose.onNodeWithText(page).assertIsDisplayed()
        compose.onNodeWithText("Скопировать ссылку").performClick()
        compose.runOnIdle { assertEquals(page, copied) }
    }

    @Test fun recentTrackAppearsOnceAndKeepsItsOriginalQueue() {
        val home = LiquidNativeFixtures.home
        val hero = checkNotNull(home.hero)
        var selected = ""
        var queued = emptyList<String>()
        screen {
            LiquidHomeContent(home, homeActions(play = { track, queue ->
                selected = track.id
                queued = queue.map { it.id }
            }), cover = LiquidNativeFixtures::Cover)
        }
        compose.onAllNodesWithText(hero.title).assertCountEquals(1)
        compose.onNodeWithText(hero.title).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(hero.id, selected)
            assertEquals(home.continueTracks.map { it.id }, queued)
        }
    }

    @Test fun currentTrackOpensPlayerOrResumesWithoutReplacingQueue() {
        var now by mutableStateOf(LiquidNativeFixtures.now())
        var opened = 0
        var resumed = 0
        var replaced = 0
        screen {
            LiquidHomeContent(LiquidNativeFixtures.home.copy(currentTrack = now),
                homeActions(play = { _, _ -> replaced++ }, openCurrent = { opened++ }, resumeCurrent = { resumed++ }),
                cover = LiquidNativeFixtures::Cover)
        }
        compose.onNodeWithText(now.title).performClick()
        compose.runOnIdle { now = now.copy(playing = false, playWhenReady = false) }
        compose.onNodeWithText(now.title).performClick()
        compose.runOnIdle { assertEquals(listOf(1, 1, 0), listOf(opened, resumed, replaced)) }
    }

    @Test fun emptyLibraryOffersSearchAndImportImmediately() {
        var search = 0
        var imports = 0
        screen {
            LiquidHomeContent(LiquidHomeState(null, emptyList(), emptyList(), emptyList(), emptyLibrary = true),
                homeActions(search = { search++ }, importFiles = { imports++ }))
        }
        compose.onNodeWithText("Найти музыку").assertIsDisplayed().performClick()
        compose.onNodeWithText("Импортировать файлы").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(1, 1), listOf(search, imports)) }
    }

    @Test fun libraryOverviewLinksItsSectionsAndRealPlaylistRows() {
        var section = ""
        var opened = ""
        var created = false
        val playlist = LiquidNativeFixtures.playlists.first()
        screen {
            LibraryOverview({ section = it }, LiquidNativeFixtures.playlists, { opened = it }, { created = true }, LiquidNativeFixtures::Cover)
        }
        compose.onNodeWithText("Загрузки").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Создать плейлист").assertIsDisplayed().performClick()
        compose.onNodeWithText(playlist.title).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("downloads", section)
            assertEquals(playlist.id, opened)
            assertEquals(true, created)
        }
    }

    @Test fun partialSearchResultsKeepRetryAndDoNotRepeatBestMatch() {
        val hits = LiquidNativeFixtures.tracks.take(2).mapIndexed { index, track ->
            MusicSearchHit.Recording(track, temporaryUnverified = index == 1)
        }
        var retries = 0
        var played: Track? = null
        var queue = emptyList<Track>()
        screen {
            LiquidSearchContent(
                LiquidSearchState(query = "Музыка", result = SearchState(hits = hits, warning = "Один источник недоступен")),
                LiquidSearchActions({}, {}, {}, {}, { track, confirmed -> played = track; queue = confirmed }, retry = { retries++ }),
                cover = LiquidNativeFixtures::Cover,
            )
        }
        compose.onNodeWithText("Один источник недоступен").assertIsDisplayed()
        compose.onNodeWithText("Повторить поиск").performClick()
        compose.onAllNodesWithText(hits.first().track.title).assertCountEquals(1)
        compose.onNodeWithText("Аудио проверим при воспроизведении").assertIsDisplayed()
        compose.onNodeWithText(hits.last().track.title).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            assertEquals(hits.last().track, played)
            assertEquals(listOf(hits.first().track), queue)
        }
    }

    @Test fun smartSearchHintsLeaveTheEnteredTextAndProvideTheOriginalSearchAction() {
        val raw = "медкид"
        val track = LiquidNativeFixtures.tracks.first()
        var original by mutableStateOf(false)
        screen {
            LiquidSearchContent(
                LiquidSearchState(query = raw, result = SearchState(
                    hits = if (original) emptyList() else listOf(MusicSearchHit.Recording(track, lyricsMatch = true)),
                    suggestedQuery = "madk1d".takeUnless { original },
                )),
                LiquidSearchActions({}, {}, {}, {}, { _, _ -> }, searchOriginal = { original = true }),
                cover = LiquidNativeFixtures::Cover,
            )
        }
        compose.onNodeWithContentDescription("Поиск музыки").assertTextEquals(raw)
        compose.onNodeWithText("Возможно, вы имели в виду: madk1d").assertIsDisplayed()
        compose.onNodeWithText("Найдено по тексту песни").assertIsDisplayed()
        compose.onNodeWithText("Искать исходный запрос").performClick()
        compose.onNodeWithContentDescription("Поиск музыки").assertTextEquals(raw)
        compose.onNodeWithText("Искать исходный запрос").assertDoesNotExist()
    }

    @Test fun lyricCategoryShowsHighlightedExcerptAndSourceInBothStyles() {
        var style by mutableStateOf(UiStyle.Classic)
        var lyricsOnly by mutableStateOf(false)
        val fragment = "Fireflies beneath the winter sky"
        val track = LiquidNativeFixtures.tracks.first()
        val evidence = LyricSearchEvidence(fragment, listOf(0..8), "lrc.red", "https://lrc.red/s/USABC2600001")
        val opened = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true, LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { opened += uri }
            }) {
                NeDotifyTheme(dark = true, uiStyle = style) {
                    LiquidSearchContent(
                        LiquidSearchState(query = fragment, lyricsOnly = lyricsOnly,
                            result = SearchState(hits = if (lyricsOnly)
                                listOf(MusicSearchHit.Recording(track, lyricsMatch = true, lyricEvidence = evidence)) else emptyList())),
                        LiquidSearchActions({}, {}, {}, {}, { _, _ -> }, selectLyrics = { lyricsOnly = it }),
                        cover = LiquidNativeFixtures::Cover,
                    )
                }
            }
        }
        compose.onNodeWithText("По тексту").performClick().assertIsSelected()
        for (uiStyle in UiStyle.entries) {
            compose.runOnIdle { style = uiStyle }
            val excerpt = compose.onAllNodesWithText(fragment, useUnmergedTree = true)
                .filter(SemanticsMatcher("highlighted lyric excerpt") { node ->
                    SemanticsProperties.Text in node.config && node.config[SemanticsProperties.Text].any { it.spanStyles.isNotEmpty() }
                }).onFirst()
            excerpt.assertIsDisplayed()
            compose.onNodeWithText("Текст · lrc.red").performClick()
        }
        compose.runOnIdle { assertEquals(listOf(evidence.sourceUrl, evidence.sourceUrl), opened) }
    }

    @Test fun keyboardLeavesSearchAvailableAndDockReturnsWhenDismissed() {
        compose.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        compose.setContent {
            var query by remember { mutableStateOf("") }
            NeDotifyTheme(dark = true) {
                LiquidAppChrome(RootTab.SEARCH, title = "Поиск", onTab = {}) {
                    LiquidSearchContent(LiquidSearchState(query = query, offline = true),
                        LiquidSearchActions({ query = it }, {}, {}, {}, { _, _ -> }))
                }
            }
        }
        compose.onNodeWithTag("liquid-navigation").assertIsDisplayed()
        compose.onNodeWithContentDescription("Поиск музыки").performClick().performTextInput("Альбом")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("liquid-navigation").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Офлайн · музыка на устройстве").assertIsDisplayed()
        compose.activityRule.scenario.onActivity {
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("liquid-navigation").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("liquid-navigation").assertIsDisplayed()
    }

    @Test fun compactPlayerFitsTransportAndActionCapsulesAtDoubleFontScale() {
        var queue = 0
        var lyrics = 0
        var added = 0
        var shared = 0
        screen(fontScale = 2f) {
            val now = LiquidNativeFixtures.now(playing = false).copy(
                title = "Длинное название музыкальной записи для маленького экрана",
                artist = "Имя исполнителя",
            )
            LiquidPlayerContent(now, true, {}, {}, {}, {}, {}, {}, { queue++ }, { lyrics++ }, {},
                timeline = { PlayerTimelineContent(now.id, rememberUpdatedState(1000L), now.duration, {}) },
                artworkPainter = LiquidNativeFixtures.painter(),
                trackActions = TrackActions(onAddToPlaylist = { added++ }, onShare = { shared++ }))
        }
        compose.onNodeWithTag("liquid-full-artwork").assertIsDisplayed()
        compose.onNodeWithContentDescription("Позиция воспроизведения").assertIsDisplayed()
        compose.onNodeWithContentDescription("Воспроизвести").assertIsDisplayed()
        compose.onNodeWithContentDescription("Добавить в плейлист").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Текст песни").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Действия с текущим треком").performClick()
        val sheet = compose.onNodeWithTag("track-action-sheet")
        sheet.assertIsDisplayed().assertHeightIsEqualTo(280.dp)
        compose.onNodeWithText("Вкус по треку").assertDoesNotExist()
        compose.onNodeWithContentDescription("Поделиться треком").performClick()
        compose.onNodeWithTag("track-action-sheet").assertDoesNotExist()
        compose.onNodeWithContentDescription("Действия с текущим треком").performClick()
        sheet.performScrollToNode(hasText("Таймер сна"))
        compose.onNodeWithContentDescription("Поделиться треком").assertIsDisplayed()
        compose.onNodeWithText("Таймер сна").performClick()
        compose.onNodeWithText("Таймер не установлен").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithContentDescription("Открыть очередь").performClick()
        compose.runOnIdle { assertEquals(listOf(1, 1, 1, 1), listOf(queue, lyrics, added, shared)) }
    }

    private fun homeActions(
        play: (Track, List<Track>) -> Unit = { _, _ -> },
        openCurrent: () -> Unit = {},
        resumeCurrent: () -> Unit = {},
        search: () -> Unit = {},
        importFiles: () -> Unit = {},
    ) = LiquidHomeActions(play, {}, {}, importFiles, search, {}, openCurrent = openCurrent, resumeCurrent = resumeCurrent)

    private fun screen(fontScale: Float = 1f, reducedMotion: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale), LocalReduceMotion provides reducedMotion) {
                NeDotifyTheme(dark = true) {
                    Box(Modifier.size(320.dp, 560.dp)) { content() }
                }
            }
        }
    }
}
