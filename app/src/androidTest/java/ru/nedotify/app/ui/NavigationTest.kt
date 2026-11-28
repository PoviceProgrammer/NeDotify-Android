package ru.nedotify.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.SearchSection
/** Production navigation controls use fixture state; MainActivity and user stores are never opened. */
class NavigationTest {
    @get:Rule val compose=createComposeRule()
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
}
