package ru.nedotify.app.ui

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.SearchSection
import ru.nedotify.app.ui.style.UiStyle
/** Production navigation controls use fixture state; MainActivity and user stores are never opened. */
class NavigationTest {
    @get:Rule val compose=createComposeRule()

    @Test fun brandedNavigationShowsLabelsUnderIconsWithAccessibleTabNames() {
        compose.setContent {
            var tab by rememberSaveable { mutableStateOf(RootTab.HOME) }
            var profile by rememberSaveable { mutableStateOf(false) }
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                LiquidAppChrome(tab, showHeader = false, settingsSelected = profile,
                    onTab = { tab = it; profile = false }, onSettings = { profile = true }) {}
            }
        }
        for (name in listOf("Главная", "Поиск", "Медиатека", "Профиль")) {
            compose.onNodeWithText(name, useUnmergedTree = true).assertExists()
            compose.onNodeWithContentDescription(name).assertIsDisplayed().performClick().assertIsSelected()
        }
    }
    @Test fun brandedNavigationCanHideLabelsWhileKeepingAccessibleTabNames() {
        val showLabels = mutableStateOf(false)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                CompositionLocalProvider(LocalNavLabels provides showLabels.value) {
                    LiquidAppChrome(RootTab.HOME, showHeader = false, onTab = {}) {}
                }
            }
        }
        for (name in listOf("Главная", "Поиск", "Медиатека", "Профиль")) {
            compose.onNodeWithText(name, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(name).assertIsDisplayed()
        }
        compose.runOnIdle { showLabels.value = true }
        for (name in listOf("Главная", "Поиск", "Медиатека", "Профиль")) {
            compose.onNodeWithText(name, useUnmergedTree = true).assertExists()
            compose.onNodeWithContentDescription(name).assertIsDisplayed()
        }
    }
    @Test fun bottomNavigationChangesTheSelectedRootAndRestoresItAfterRecreation() {
        val restore=StateRestorationTester(compose)
        var selected=RootTab.HOME
        restore.setContent {
            var encoded by rememberSaveable {
                val initial = AppNavigationState().selectTab(RootTab.SEARCH)
                    .open(AppDestination(AppPage.SEARCH_RESULTS, filter = SearchSection.TRACKS.name)).selectTab(RootTab.HOME)
                mutableStateOf(encodeNavigation(initial))
            }
            val navigation=decodeNavigation(encoded)
            NeDotifyTheme(true) {
                LiquidAppChrome(navigation.selectedTab, showHeader = false, onTab = {
                    selected = it
                    encoded = encodeNavigation(navigation.selectTab(it))
                }) { Text(navigation.current.page.name) }
            }
        }
        compose.onNodeWithContentDescription("Библиотека").performClick().assertIsSelected()
        compose.runOnIdle {assertEquals(RootTab.LIBRARY,selected)}
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Библиотека").assertIsSelected()
        compose.onNodeWithContentDescription("Поиск").performClick().assertIsSelected()
        compose.onNodeWithText(AppPage.SEARCH_RESULTS.name).assertIsDisplayed()
        compose.runOnIdle {assertEquals(RootTab.SEARCH,selected)}
    }

    @Test fun wideChromeSelectsSettingsAndReturnsToThePreviousStack() {
        compose.setContent {
            var encoded by rememberSaveable { mutableStateOf(encodeNavigation(AppNavigationState())) }
            val navigation = decodeNavigation(encoded)
            val density = LocalDensity.current
            val width = LocalConfiguration.current.screenWidthDp
            CompositionLocalProvider(LocalDensity provides Density(density.density * width / 720f, density.fontScale)) {
                NeDotifyTheme(true) {
                    LiquidAppChrome(navigation.selectedTab, showHeader = false,
                        settingsSelected = navigation.current.page == AppPage.SETTINGS,
                        onSettings = { encoded = encodeNavigation(navigation.open(AppDestination(AppPage.SETTINGS))) },
                        onTab = { encoded = encodeNavigation(navigation.selectChromeTab(it)) }) {
                        Text(navigation.current.page.name)
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Главная").assertIsSelected()
        compose.onNodeWithContentDescription("Настройки").performClick().assertIsSelected()
        compose.onNodeWithText(AppPage.SETTINGS.name).assertIsDisplayed()
        compose.onNodeWithContentDescription("Главная").performClick().assertIsSelected()
        compose.onNodeWithText(AppPage.HOME.name).assertIsDisplayed()
    }

    @Test fun swipingLeftPreviewsAndAdvancesThroughDockSectionsAndRightReturns() {
        compose.setContent {
            val initial = AppNavigationState().selectTab(RootTab.SEARCH)
                .open(AppDestination(AppPage.SEARCH_RESULTS, filter = SearchSection.TRACKS.name))
                .selectTab(RootTab.HOME)
            SwipeFixture(initial) { Text(it.current.page.name) }
        }
        val page = compose.onNodeWithTag("swipe-page")
        val homeTitle = compose.onNodeWithText("HOME")
        val initialLeft = homeTitle.getUnclippedBoundsInRoot().left
        page.performTouchInput {
            down(Offset(width * .82f, center.y))
            moveTo(Offset(width * .50f, center.y))
        }
        compose.onNodeWithContentDescription("Главная").assertIsSelected()
        check(homeTitle.getUnclippedBoundsInRoot().left < initialLeft)
        compose.onNodeWithText("SEARCH_RESULTS", useUnmergedTree = true).assertExists()
        page.performTouchInput { up() }
        compose.onNodeWithContentDescription("Поиск").assertIsSelected()
        compose.onNodeWithText("SEARCH_RESULTS").assertIsDisplayed()
        page.performTouchInput { swipeLeft(startX = width * .82f, endX = width * .18f) }
        compose.onNodeWithContentDescription("Медиатека").assertIsSelected()
        page.performTouchInput { swipeLeft(startX = width * .82f, endX = width * .18f) }
        compose.onNodeWithContentDescription("Профиль").assertIsSelected()
        page.performTouchInput { swipeLeft(startX = width * .82f, endX = width * .18f) }
        compose.onNodeWithContentDescription("Профиль").assertIsSelected()
        page.performTouchInput { swipeRight(startX = width * .18f, endX = width * .82f) }
        compose.onNodeWithContentDescription("Медиатека").assertIsSelected()
        page.performTouchInput { swipeRight(startX = width * .18f, endX = width * .82f) }
        compose.onNodeWithText("SEARCH_RESULTS").assertIsDisplayed()
    }

    @Test fun horizontalCarouselKeepsTheDragInsteadOfChangingTheTab() {
        var firstItem = 2
        compose.setContent {
            SwipeFixture(AppNavigationState().selectTab(RootTab.SEARCH)) {
                val scroll = rememberLazyListState(initialFirstVisibleItemIndex = 2)
                firstItem = scroll.firstVisibleItemIndex
                LazyRow(Modifier.testTag("tab-carousel"), state = scroll) {
                    items(12) { Box(Modifier.size(104.dp, 80.dp)) }
                }
            }
        }
        compose.onNodeWithTag("tab-carousel").performTouchInput { swipeRight() }
        compose.onNodeWithContentDescription("Поиск").assertIsSelected()
        compose.runOnIdle { check(firstItem < 2) }
    }

    @Test fun tabSwipeKeepsHeaderAndBodyTogetherAndReturnsAfterCancellation() {
        compose.setContent {
            SwipeFixture(AppNavigationState()) {
                Text(it.current.page.name, Modifier.testTag("body-${it.current.page}"))
            }
        }
        val page = compose.onNodeWithTag("swipe-page")
        val header = compose.onNodeWithTag("header-HOME")
        val body = compose.onNodeWithTag("body-HOME")
        val initialHeader = header.getUnclippedBoundsInRoot()
        val initialBody = body.getUnclippedBoundsInRoot()
        page.performTouchInput {
            down(Offset(width * .82f, center.y))
            moveTo(Offset(width * .70f, center.y))
        }
        val slidingHeader = header.getUnclippedBoundsInRoot()
        val slidingBody = body.getUnclippedBoundsInRoot()
        assertTrue(initialBody.left - slidingBody.left in 1.dp..24.dp)
        assertEquals(initialHeader.left - slidingHeader.left, initialBody.left - slidingBody.left)
        assertEquals(initialBody.top, slidingBody.top)
        compose.onNodeWithTag("header-SEARCH", useUnmergedTree = true).assertExists()
        page.performTouchInput { up() }
        compose.onNodeWithContentDescription("Главная").assertIsSelected()
        assertEquals(initialBody, body.getUnclippedBoundsInRoot())
        compose.onNodeWithTag("header-SEARCH", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun rapidTabTapsUseABoundedSlideAndSettleOnTheLastTab() {
        compose.setContent {
            SwipeFixture(AppNavigationState()) {
                Text(it.current.page.name, Modifier.testTag("body-${it.current.page}"))
            }
        }
        val home = compose.onNodeWithTag("body-HOME", useUnmergedTree = true)
        val initial = home.getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription("Поиск").performClick()
            compose.mainClock.advanceTimeBy(80)
            val search = compose.onNodeWithTag("body-SEARCH", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(search.left - initial.left in 0.dp..32.dp)
            compose.onNodeWithContentDescription("Медиатека").performClick()
            compose.mainClock.advanceTimeBy(48)
            compose.onNodeWithContentDescription("Главная").performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithContentDescription("Главная").assertIsSelected()
        assertEquals(initial, home.getUnclippedBoundsInRoot())
        compose.onNodeWithTag("body-SEARCH", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("body-LIBRARY", useUnmergedTree = true).assertDoesNotExist()
    }

    @Composable
    private fun SwipeFixture(initial: AppNavigationState, content: @Composable (AppNavigationState) -> Unit) {
        var navigation by remember { mutableStateOf(initial) }
        NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
            val state = remember { SeekableTransitionState(navigation) }
            val transition = rememberLiquidBackTransition(navigation, navigation.back(), false, "tab-fixture",
                state = state, onBack = {})
            LiquidAppChrome(navigation.selectedTab, showHeader = false,
                settingsSelected = navigation.current.page.isBrandedProfile,
                onTab = { navigation = navigation.selectChromeTab(it) },
                onSettings = { navigation = navigation.openProfile() }) {
                transition.LiquidSwap(navigation, Modifier.fillMaxSize().testTag("swipe-page")
                    .swipeAppTabs(navigation, state, true) { navigation = it },
                    direction = ::chromeNavigationDirection, contentKey = { it.current }, motion = ::chromeNavigationMotion) {
                    LiquidRouteScene(header = {
                        Box(Modifier.fillMaxWidth().height(if (it.current.page == AppPage.HOME) 72.dp else 40.dp)
                            .testTag("header-${it.current.page}"))
                    }) { content(it) }
                }
            }
        }
    }
}
