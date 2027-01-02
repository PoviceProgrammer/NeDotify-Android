package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.player.AudioRuntimeStatus

/** Real production composables with synthetic inputs; no device library access. */
class AuditUiRegressionTest {
    @get:Rule val compose=createComposeRule()

    @Test fun plainTextInheritsReadableColorOnTheDarkAppBackground() {
        var contrast = 0f
        content {
            val foreground = LocalContentColor.current.luminance()
            val background = MaterialTheme.colorScheme.background.luminance()
            SideEffect { contrast = (maxOf(foreground, background) + .05f) / (minOf(foreground, background) + .05f) }
            Text("Библиотека")
        }
        compose.runOnIdle { assertTrue("Default text contrast: $contrast", contrast >= 4.5f) }
    }

    @Test fun playbackErrorHasOneVisibleAnnouncement() {
        content {
            LiquidPlayerContent(NowPlaying(error="Источник недоступен"),null,null,
                {},{},{},{},{},{},{},{},timeline={})
        }
        compose.onAllNodesWithText("Источник недоступен").assertCountEquals(1)
    }

    @Test fun fullPlayerFavoriteReflectsTheResultAndCanBeRemoved() {
        var favorite by mutableStateOf(false)
        var toggles=0
        content {
            LiquidPlayerContent(NowPlaying(id="fixture",title="Тестовый трек"),favorite,
                {favorite=!favorite;toggles++}, {},{},{},{},{},{},{},{},timeline={})
        }
        compose.onNodeWithContentDescription("В избранное").assertIsOff().performClick()
        compose.onNodeWithContentDescription("Убрать из избранного").assertIsOn().performClick()
        compose.onNodeWithContentDescription("В избранное").assertIsOff()
        compose.runOnIdle {assertEquals(2,toggles)}
    }

    @Test fun profileOffersSettingsInBottomNavigationWithoutAnotherProfileButton() {
        var settings=0
        content {
            LiquidAppChrome(RootTab.HOME,title="Профиль",showProfile=false,onTab={},onSettings={settings++}) {}
        }
        compose.onNodeWithText("Профиль").assertExists()
        compose.onNodeWithContentDescription("Профиль").assertDoesNotExist()
        compose.onNodeWithContentDescription("Настройки").performClick()
        compose.runOnIdle {assertEquals(1,settings)}
    }

    @Test fun artworkFallbackAnnouncesDescriptionOnce() {
        content {Cover("",Modifier,"Обложка тестового трека")}
        compose.onAllNodesWithContentDescription("Обложка тестового трека",useUnmergedTree=true).assertCountEquals(1)
    }

    @Test fun equalizerPresetComparesTheClampedDeviceValues() {
        content {
            AudioSettingsControls(AudioSettings(eqEnabled=true,bandGainsDb=listOf(3f,3f,0f,-1f,1f)),{},
                AudioRuntimeStatus(eqSupported=true,bandMaxDb=3f))
        }
        compose.onNodeWithText("Бас").assertIsSelected()
    }

    @Test fun wideViewportKeepsBottomNavigationPillAndLiftsMiniPlayerAboveIt() {
        var tab = RootTab.LIBRARY
        content {
            Box(Modifier.requiredSize(720.dp, 800.dp)) {
                LiquidAppChrome(tab, onTab = { tab = it },
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) }) {}
            }
        }
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("MiniPlayer (${mini.bottom}) should sit above bottom navigation (${nav.top})", mini.bottom <= nav.top)
        compose.onNodeWithContentDescription("Главная").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(RootTab.HOME, tab) }
        compose.onNodeWithContentDescription("Поиск").assertIsDisplayed()
        compose.onNodeWithContentDescription("Библиотека").assertIsDisplayed()
    }

    @Test fun rightCornerDockCombinesMiniPlayerAboveNavigationInRightHalf() {
        var tab = RootTab.LIBRARY
        content {
            Box(Modifier.requiredSize(720.dp, 800.dp).testTag("dock-root")) {
                LiquidAppChrome(tab, onTab = { tab = it }, dockPlacement = DockPlacement.RIGHT,
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) }) {}
            }
        }
        val root = compose.onNodeWithTag("dock-root", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dock = compose.onNodeWithTag("liquid-corner-dock", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Right rail (${dock.height}) should span most of root height (${root.height})", dock.height > root.height * 0.7f)
        assertTrue("Right rail (${dock.width}) should stay slim (< 25% of ${root.width})", dock.width < root.width * 0.25f)
        assertTrue("Right rail (${dock.left}) should sit on right edge (${root.width * 0.75f})", dock.left > root.width * 0.75f)
        assertTrue("MiniPlayer (${mini.bottom}) should sit above navigation (${nav.top}) inside side rail", mini.bottom <= nav.top)
        val open = compose.onNodeWithTag("liquid-mini-open", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val toggle = compose.onNodeWithTag("liquid-mini-toggle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Artwork (${open.bottom}) should sit above Play/Pause (${toggle.top}) in default rail", open.bottom <= toggle.top)
        compose.onNodeWithContentDescription("Главная").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(RootTab.HOME, tab) }
    }

    @Test fun leftCornerDockCombinesMiniPlayerAboveNavigationInLeftHalf() {
        content {
            Box(Modifier.requiredSize(720.dp, 800.dp).testTag("dock-root")) {
                LiquidAppChrome(RootTab.HOME, onTab = {}, dockPlacement = DockPlacement.LEFT,
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) }) {}
            }
        }
        val root = compose.onNodeWithTag("dock-root", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dock = compose.onNodeWithTag("liquid-corner-dock", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Left rail (${dock.height}) should span most of root height (${root.height})", dock.height > root.height * 0.7f)
        assertTrue("Left rail (${dock.width}) should stay slim (< 25% of ${root.width})", dock.width < root.width * 0.25f)
        assertTrue("Left rail (${dock.right}) should sit on left edge (${root.width * 0.25f})", dock.right < root.width * 0.25f)
        assertTrue("MiniPlayer (${mini.bottom}) should sit above navigation (${nav.top}) inside side rail", mini.bottom <= nav.top)
    }

    @Test fun dockPlacementControlsShowNarrowNoticeAndInvokeSelection() {
        val selected = mutableListOf<String>()
        content {
            DockPlacementControls(
                selectedPlacement = "bottom",
                dockOnInnerScreen = true,
                showInnerScreenToggle = false,
                screenRole = DisplayScreenRole.SINGLE,
                wideScreenNow = false,
                onSelectPlacement = { selected += it },
                onToggleInnerScreen = {},
            )
        }
        compose.onNodeWithText("Классическое расположение", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Слева").performClick()
        compose.onNodeWithText("Справа").performClick()
        compose.onNodeWithText("Снизу").performClick()
        compose.runOnIdle { assertEquals(listOf("left", "right", "bottom"), selected) }
    }

    @Test fun dockPlacementControlsExposeAndToggleInnerScreenSetting() {
        var innerEnabled = true
        content {
            DockPlacementControls(
                selectedPlacement = "right",
                dockOnInnerScreen = innerEnabled,
                showInnerScreenToggle = true,
                screenRole = DisplayScreenRole.INNER,
                wideScreenNow = true,
                onSelectPlacement = {},
                onToggleInnerScreen = { innerEnabled = it },
            )
        }
        compose.onNodeWithText("Включать на внутреннем экране").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(false, innerEnabled) }
    }

    @Test fun wideFoldOuterViewportRendersRightCornerDockWithoutClipping() {
        content {
            Box(Modifier.requiredSize(460.dp, 780.dp).testTag("outer-fold-root")) {
                LiquidAppChrome(RootTab.HOME, onTab = {}, dockPlacement = DockPlacement.RIGHT,
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) }) {}
            }
        }
        val root = compose.onNodeWithTag("outer-fold-root", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val dock = compose.onNodeWithTag("liquid-corner-dock", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Dock (${dock.left}..${dock.right}) must fit within outer root (0..${root.width})", dock.left >= 0f && dock.right <= root.width)
        assertTrue("Outer rail (${dock.height}) should span most of root height (${root.height})", dock.height > root.height * 0.7f)
        assertTrue("Outer rail (${dock.width}) should stay slim (< 25% of ${root.width})", dock.width < root.width * 0.25f)
        assertTrue("MiniPlayer (${mini.bottom}) should sit above navigation (${nav.top})", mini.bottom <= nav.top)
    }

    @Test fun verticalMiniPlayerScrubRequiresHoldAndRespectsDisabledSetting() {
        val seeks = mutableListOf<Long>()
        val duration = 200_000L
        content {
            Box(Modifier.requiredSize(74.dp, 320.dp)) {
                CompositionLocalProvider(LocalVerticalMiniPlayer provides true) {
                    MiniPlayerBar(
                        now = LiquidNativeFixtures.now().copy(duration = duration),
                        position = 20_000L,
                        favorite = false,
                        onOpen = {},
                        onToggle = {},
                        onLike = {},
                        artworkPainter = LiquidNativeFixtures.painter(),
                        scrubEnabled = true,
                        onSeek = { seeks += it },
                    )
                }
            }
        }
        val zone = compose.onNodeWithTag("liquid-mini-scrub-zone", useUnmergedTree = true).assertIsDisplayed()
        // Immediate swipe without 500ms hold must NOT seek
        zone.performTouchInput {
            down(center)
            moveTo(bottomCenter)
            up()
        }
        compose.runOnIdle { assertTrue("Immediate swipe should not seek: $seeks", seeks.isEmpty()) }

        // Holding >= 500ms and dragging MUST seek once on release
        zone.performTouchInput {
            down(center)
            advanceEventTime(550L)
            moveTo(androidx.compose.ui.geometry.Offset(centerX, height * 0.75f))
            up()
        }
        compose.runOnIdle {
            assertEquals(1, seeks.size)
            assertTrue("Expected seek near 75% of $duration, got ${seeks.first()}", seeks.first() in 120_000L..180_000L)
        }
    }

    @Test fun verticalMiniPlayerScrubDoesNothingWhenDisabled() {
        val seeks = mutableListOf<Long>()
        content {
            Box(Modifier.requiredSize(74.dp, 320.dp)) {
                CompositionLocalProvider(LocalVerticalMiniPlayer provides true) {
                    MiniPlayerBar(
                        now = LiquidNativeFixtures.now().copy(duration = 200_000L),
                        position = 20_000L,
                        favorite = false,
                        onOpen = {},
                        onToggle = {},
                        onLike = {},
                        artworkPainter = LiquidNativeFixtures.painter(),
                        scrubEnabled = false,
                        onSeek = { seeks += it },
                    )
                }
            }
        }
        compose.onNodeWithTag("liquid-mini-scrub-zone", useUnmergedTree = true).performTouchInput {
            down(center)
            advanceEventTime(600L)
            moveTo(bottomCenter)
            up()
        }
        compose.runOnIdle { assertTrue("Disabled scrub must not seek: $seeks", seeks.isEmpty()) }
    }

    @Test fun swapDockBarsPlacesNavigationAboveMiniPlayerInBottomMode() {
        content {
            Box(Modifier.requiredSize(400.dp, 800.dp)) {
                LiquidAppChrome(
                    RootTab.HOME,
                    onTab = {},
                    dockPlacement = DockPlacement.BOTTOM,
                    swapDockBars = true,
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) },
                ) {}
            }
        }
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Navigation (${nav.bottom}) should sit above mini-player (${mini.top}) when swapped", nav.bottom <= mini.top)
    }

    @Test fun swapDockBarsPlacesNavigationAboveMiniPlayerInSideRailMode() {
        content {
            Box(Modifier.requiredSize(720.dp, 800.dp)) {
                LiquidAppChrome(
                    RootTab.HOME,
                    onTab = {},
                    dockPlacement = DockPlacement.RIGHT,
                    swapDockBars = true,
                    miniPlayer = { MiniPlayerBar(LiquidNativeFixtures.now(), LiquidNativeFixtures.positionMs, false, {}, {}, {}, artworkPainter = LiquidNativeFixtures.painter()) },
                ) {}
            }
        }
        val mini = compose.onNodeWithTag("liquid-mini-player", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val nav = compose.onNodeWithTag("liquid-navigation", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Vertical navigation (${nav.bottom}) should sit above mini-player (${mini.top}) when swapped", nav.bottom <= mini.top)
        val open = compose.onNodeWithTag("liquid-mini-open", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val toggle = compose.onNodeWithTag("liquid-mini-toggle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Play/Pause (${toggle.bottom}) should sit above artwork (${open.top}) when swapped", toggle.bottom <= open.top)
    }

    @Test fun horizontalQuickSwipeSwitchesTracksWithoutOpeningOrSeeking() {
        var next = 0
        var prev = 0
        var opened = 0
        val seeks = mutableListOf<Long>()
        content {
            Box(Modifier.requiredSize(360.dp, 80.dp)) {
                MiniPlayerBar(
                    now = LiquidNativeFixtures.now().copy(duration = 200_000L),
                    position = 20_000L,
                    favorite = false,
                    onOpen = { opened++ },
                    onToggle = {},
                    onLike = {},
                    artworkPainter = LiquidNativeFixtures.painter(),
                    scrubEnabled = true,
                    onSeek = { seeks += it },
                    onNext = { next++ },
                    onPrevious = { prev++ },
                )
            }
        }
        val area = compose.onNodeWithTag("liquid-mini-open", useUnmergedTree = true).assertIsDisplayed()
        area.performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(0, prev)
            assertEquals(0, opened)
            assertTrue(seeks.isEmpty())
        }
        area.performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(1, prev)
            assertEquals(0, opened)
            assertTrue(seeks.isEmpty())
        }
    }

    @Test fun verticalQuickSwipeOnScrubZoneSwitchesTracksWithoutSeeking() {
        var next = 0
        var prev = 0
        val seeks = mutableListOf<Long>()
        content {
            Box(Modifier.requiredSize(74.dp, 320.dp)) {
                CompositionLocalProvider(LocalVerticalMiniPlayer provides true) {
                    MiniPlayerBar(
                        now = LiquidNativeFixtures.now().copy(duration = 200_000L),
                        position = 20_000L,
                        favorite = false,
                        onOpen = {},
                        onToggle = {},
                        onLike = {},
                        artworkPainter = LiquidNativeFixtures.painter(),
                        scrubEnabled = true,
                        onSeek = { seeks += it },
                        onNext = { next++ },
                        onPrevious = { prev++ },
                    )
                }
            }
        }
        val zone = compose.onNodeWithTag("liquid-mini-scrub-zone", useUnmergedTree = true).assertIsDisplayed()
        zone.performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(0, prev)
            assertTrue("Quick swipe up must not seek: $seeks", seeks.isEmpty())
        }
        zone.performTouchInput { swipeDown() }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(1, prev)
            assertTrue("Quick swipe down must not seek: $seeks", seeks.isEmpty())
        }
    }

    private fun content(body:@androidx.compose.runtime.Composable ()->Unit) {
        compose.setContent {NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false,content=body)}}
    }
}
