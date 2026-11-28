package ru.nedotify.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ChromeBackdropNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun bothPanelsBlurTheScrollingPage() {
        compose.setContent {
            NeDotifyTheme(true) {
                LiquidAppChrome(RootTab.HOME, showHeader = false, onTab = {}, miniPlayer = {
                    MiniPlayerBar(LiquidNativeFixtures.now(false), 0, false, {}, {}, {},
                        artworkPainter = LiquidNativeFixtures.painter())
                }) {
                    LazyColumn(Modifier.fillMaxSize().testTag("backdrop-list"),
                        contentPadding = PaddingValues(bottom = chromeBottomPadding())) {
                        items(32) { index ->
                            Canvas(Modifier.fillMaxWidth().height(112.dp)) {
                                drawRect(if (index < 16) Color(0xffe83d29) else Color(0xff3268e8))
                                // Fine stripes distinguish blur from a transparent tint over sharp content.
                                for (x in 0 until size.width.toInt() step 4) {
                                    drawRect(Color.Black.copy(alpha = .7f), Offset(x.toFloat(), 0f), Size(2f, size.height))
                                }
                            }
                        }
                        item { Text("Последний элемент", Modifier.testTag("last-backdrop-item")) }
                    }
                }
            }
        }

        val navigation = compose.onNodeWithTag("liquid-navigation")
        val player = compose.onNodeWithTag("liquid-mini-player")
        val list = compose.onNodeWithTag("backdrop-list")
        val red = listOf(sample(navigation.captureToImage().toPixelMap(), .30f, .5f),
            sample(player.captureToImage().toPixelMap(), .27f, .73f))
        list.performScrollToIndex(16)
        val blue = listOf(sample(navigation.captureToImage().toPixelMap(), .30f, .5f),
            sample(player.captureToImage().toPixelMap(), .27f, .73f))

        red.zip(blue).forEach { (before, after) ->
            assertTrue("Expected red and blue to follow the scrolling list: $before → $after",
                before.red > before.blue + .10f && after.blue > after.red + .10f)
        }

        list.performScrollToIndex(32)
        val last = compose.onNodeWithTag("last-backdrop-item").fetchSemanticsNode().boundsInRoot
        val mini = player.fetchSemanticsNode().boundsInRoot
        assertTrue("Last item should scroll clear of the player", last.bottom <= mini.top + 1f)
    }

    private fun sample(image: PixelMap, fx: Float, fy: Float): Color {
        val x = (image.width * fx).toInt()
        val y = (image.height * fy).toInt()
        val colors = (x until x + 8).map { image[it, y] }
        assertTrue("Fine backdrop stripes must be blurred at $x,$y: $colors",
            colors.zipWithNext().all { (first, next) ->
                abs(first.red - next.red) < .07f && abs(first.blue - next.blue) < .07f
            })
        return colors.first()
    }
}
