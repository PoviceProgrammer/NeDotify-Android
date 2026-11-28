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
        compose.onNodeWithContentDescription("В избранное").performScrollTo().assertIsOff().performClick()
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

    private fun content(body:@androidx.compose.runtime.Composable ()->Unit) {
        compose.setContent {NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false,content=body)}}
    }
}
