package ru.nedotify.app.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.ui.style.UiStyle

class ScrollChromeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun brandedPanelsMoveAndCompactPlaybackRemainsUsable() = verifyScrollChrome(UiStyle.Branded)

    @Test fun classicPanelsMoveAndCompactPlaybackRemainsUsable() = verifyScrollChrome(UiStyle.Classic)

    private fun verifyScrollChrome(style: UiStyle) {
        var toggles = 0
        var seekPosition = 0L
        compose.setContent {
            NeDotifyTheme(true, uiStyle = style) {
                LiquidAppChrome(RootTab.HOME, onTab = {}, collapseOnScroll = true, miniPlayer = {
                    MiniPlayerBar(NowPlaying("track", "Название", "Исполнитель", duration = 90_000),
                        20_000, false, {}, { toggles++ }, {}, onSeek = { seekPosition = it })
                }) {
                    LazyColumn(Modifier.fillMaxSize().testTag("feed")) {
                        items(100) { Text("Строка $it", Modifier.height(64.dp)) }
                    }
                }
            }
        }
        val player = compose.onNodeWithTag("liquid-mini-player")
        val nav = compose.onNodeWithTag("liquid-navigation")
        val feed = compose.onNodeWithTag("feed")
        val viewport = feed.getUnclippedBoundsInRoot()
        val expanded = player.getUnclippedBoundsInRoot()
        nav.assertIsDisplayed()

        val shortDrag = with(compose.density) { 28.dp.toPx() }
        feed.performTouchInput {
            val start = height * .60f
            swipeUp(startY = start, endY = start - shortDrag, durationMillis = 220)
        }
        nav.assertIsDisplayed()
        assertEquals(expanded, player.getUnclippedBoundsInRoot())

        feed.performTouchInput { swipeUp() }
        val compact = player.getUnclippedBoundsInRoot()
        nav.assertIsNotDisplayed()
        assertTrue(compact.bottom - compact.top < expanded.bottom - expanded.top)
        assertTrue(compact.bottom > expanded.bottom)
        assertEquals(viewport, feed.getUnclippedBoundsInRoot())
        compose.onNodeWithContentDescription("В избранное").assertIsDisplayed()
        compose.onNodeWithContentDescription("Действия с текущим треком").assertDoesNotExist()
        compose.onNodeWithText("Название").assertIsDisplayed()
        compose.onNodeWithText("Исполнитель").assertIsDisplayed()
        compose.onNodeWithTag("liquid-mini-progress").assertIsDisplayed()
        compose.onNodeWithTag("liquid-mini-toggle").performClick()
        compose.onNodeWithTag("liquid-mini-progress").performTouchInput { swipe(center.copy(x = width * .25f), center) }
        compose.runOnIdle {
            assertEquals(1, toggles)
            assertTrue("Compact slider sought to $seekPosition ms", seekPosition in 43_000..47_000)
        }

        feed.performTouchInput { swipeDown() }
        nav.assertIsDisplayed()
        assertEquals(expanded, player.getUnclippedBoundsInRoot())
        compose.onNodeWithContentDescription("В избранное").assertIsDisplayed()
        compose.onNodeWithTag("liquid-mini-open").assertHasClickAction()
    }
}
