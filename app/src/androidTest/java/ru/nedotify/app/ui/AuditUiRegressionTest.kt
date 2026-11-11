package ru.nedotify.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.player.AudioRuntimeStatus

/** Real production composables with synthetic inputs; no device library access. */
class AuditUiRegressionTest {
    @get:Rule val compose=createComposeRule()

    @Test fun playbackErrorHasOneVisibleAnnouncement() {
        content {
            LiquidPlayerContent(NowPlaying(error="Источник недоступен"),null,null,
                {},{},{},{},{},{},{},{},timeline={})
        }
        compose.onAllNodesWithText("Источник недоступен").assertCountEquals(1)
    }

    @Test fun profileHeaderOffersSettingsWithoutAnotherProfileButton() {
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

    private fun content(body:@androidx.compose.runtime.Composable ()->Unit) {
        compose.setContent {NeDotifyTheme(true) {CompositionLocalProvider(LocalGlass provides false,content=body)}}
    }
}
