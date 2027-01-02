package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle

/** Measures the real native component, including visible shape vs fixed touch target. */
class LiquidMiniPlayerNativeTest {
    @get:Rule val compose=createComposeRule()

    @Test fun artworkMetadataAndButtonsShareTheCenterOfTheCapsule() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false),LiquidNativeFixtures.positionMs,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Воспроизвести").assertHasClickAction()
        dimensions("liquid-mini-toggle",48f,48f)
        dimensions("liquid-mini-toggle-shape",40f,40f)
        dimensions("liquid-mini-artwork",46f,46f)
        val surface = compose.onNodeWithTag("liquid-mini-surface").fetchSemanticsNode().boundsInRoot
        val center = (surface.top + surface.bottom) / 2f
        for (tag in listOf("liquid-mini-artwork", "liquid-mini-metadata", "liquid-mini-favorite", "liquid-mini-toggle")) {
            val bounds = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals(tag, center, (bounds.top + bounds.bottom) / 2f, .5f)
        }
        val fill = compose.onNodeWithTag("liquid-mini-progress-fill", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(surface, fill)
        assertEquals(66f, surface.height, .5f)
    }

    @Test fun pauseKeepsItsCircularShapeAndFavoriteIsAvailable() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(),LiquidNativeFixtures.positionMs,true,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Пауза").assertHasClickAction()
        dimensions("liquid-mini-toggle",48f,48f)
        dimensions("liquid-mini-toggle-shape",40f,40f)
        compose.onNodeWithContentDescription("Убрать из избранного").assertIsOn()
        compose.onNodeWithContentDescription("Следующий трек").assertDoesNotExist()
    }

    @Test fun bufferingWithPlaybackIntentRemainsAPauseAction() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false,true,true),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Пауза")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Буферизация"))
        dimensions("liquid-mini-toggle-shape",40f,40f)
    }

    @Test fun bufferingAfterAUserPauseOffersPlayAndTheCircularShape() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false,true,false),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Воспроизвести").assertIsEnabled()
        dimensions("liquid-mini-toggle-shape",40f,40f)
    }

    @Test fun noTrackCreatesNoMiniAndSendsNoActions() {
        var actions=0
        content {MiniPlayerBar(NowPlaying(),0,false,{actions++},{actions++},{actions++})}
        compose.onNodeWithTag("liquid-mini-player").assertDoesNotExist()
        compose.runOnIdle {assertEquals(0,actions)}
    }

    @Test fun toggleFavoriteMenuAndOpenAreIndependentActions() {
        var opened=0;var toggled=0;var liked=0
        var queued=0
        content {MiniPlayerBar(LiquidNativeFixtures.now(),0,true,{opened++},{toggled++},{liked++},
            artworkPainter=LiquidNativeFixtures.painter(),onQueue={queued++})}
        compose.onNodeWithTag("liquid-mini-toggle").performClick()
        compose.runOnIdle {assertEquals(1,toggled);assertEquals(0,opened);assertEquals(0,liked)}
        compose.onNodeWithContentDescription("Убрать из избранного").performClick()
        compose.onNodeWithTag("liquid-mini-open").performTouchInput { longClick() }
        compose.onNodeWithText("Очередь").performClick()
        compose.runOnIdle {assertEquals(1,liked);assertEquals(1,queued);assertEquals(0,opened)}
        compose.onNodeWithTag("liquid-mini-open").performClick()
        compose.runOnIdle {assertEquals(1,opened);assertEquals(1,toggled);assertEquals(1,liked)}
    }

    @Test fun progressSupportsHorizontalDragAndAccessibilitySeekingWithoutSeekingOnTap() {
        val seeks = mutableListOf<Long>()
        content {MiniPlayerBar(LiquidNativeFixtures.now().copy(duration=100_000),0,false,{},{},{},onSeek={seeks.add(it)})}
        val slider = compose.onNodeWithTag("liquid-mini-progress")
        slider.performTouchInput { click(center) }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
        slider.performTouchInput {
            down(center)
            advanceEventTime(MINI_SCRUB_HOLD_MS + 50L)
            moveTo(center.copy(x = width * .75f))
            up()
        }
        compose.runOnIdle {assertTrue("Slider seek positions: $seeks", seeks.last() in 73_000L..77_000L)}
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(25_000f) }
        compose.runOnIdle {assertEquals(25_000L,seeks.last())}
    }

    @Test fun fullHeightProgressUsesCoverAccentAndAnimatesBetweenTracks() {
        val now = mutableStateOf(LiquidNativeFixtures.now(playing = false))
        val accent = mutableStateOf(Color.Red)
        val position = mutableStateOf(now.value.duration / 2)
        content {
            MiniPlayerBar(now.value, position.value, false, {}, {}, {},
                artworkPainter = LiquidNativeFixtures.painter(), artworkAccent = accent.value,
                config = MiniPlayerConfig(background = MiniPlayerBackground.DEFAULT))
        }
        fun progressInk(bottom: Boolean = false): Pair<Color, Color> {
            val pixels = compose.onNodeWithTag("liquid-mini-progress-fill", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            val y = if (bottom) pixels.height - 9 else 8
            return pixels[pixels.width / 4, y] to pixels[pixels.width * 3 / 4, y]
        }
        val (original, neutral) = progressInk()
        assertTrue(original.red > original.blue && original != neutral)
        assertEquals(original to neutral, progressInk(bottom = true))
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            now.value = now.value.copy(id = "new-mini-cover")
            accent.value = Color.Cyan
        }
        compose.mainClock.advanceTimeBy(100)
        val intermediate = progressInk().first
        compose.mainClock.advanceTimeBy(300)
        val (updated, finalNeutral) = progressInk()
        assertTrue(updated.blue > updated.red && intermediate != original && intermediate != updated)
        assertEquals(neutral, finalNeutral)
        compose.runOnIdle { position.value = now.value.duration }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(updated to updated, progressInk())
        compose.runOnIdle { position.value = 0L }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(neutral to neutral, progressInk())
    }

    @Test fun largeFontAndLongMetadataKeepTheTransportReachable() {
        content(2f) {MiniPlayerBar(LiquidNativeFixtures.now().copy(title="Очень длинное название музыкальной записи на русском языке",artist="Очень длинное имя исполнителя"),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithTag("liquid-mini-toggle").assertIsDisplayed().assertHasClickAction()
        dimensions("liquid-mini-toggle",48f,48f)
        val surface = compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot
        val metadata = compose.onNodeWithTag("liquid-mini-metadata", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected mini-player height >= 66f and metadata inside bounds (surface=$surface, metadata=$metadata)",
            surface.height >= 66f && metadata.top >= surface.top && metadata.bottom <= surface.bottom,
        )
        assertEquals(surface.center.y, metadata.center.y, .5f)
    }

    @Test fun changingSettingsUpdatesTheVisibleMiniPlayerAndItsControls() {
        val config = mutableStateOf(MiniPlayerConfig(progressIndicator = MiniPlayerProgressIndicator.NONE))
        val painter = ColorPainter(Color.Red)
        val now = LiquidNativeFixtures.now(playing = false).copy(canSkipNext = true)
        var previous = 0
        var next = 0
        content {
            MiniPlayerBar(now, now.duration / 2, false, {}, {}, {}, artworkPainter = painter,
                artworkAccent = Color.Red, config = config.value, onPrevious = { previous++ }, onNext = { next++ })
        }
        fun pixel(tag: String, x: Int, y: Int) = compose.onNodeWithTag(tag, useUnmergedTree = true)
            .captureToImage().toPixelMap()[x, y]
        fun opaqueCoverPixels(): Int {
            val pixels = compose.onNodeWithTag("liquid-mini-artwork", useUnmergedTree = true)
                .captureToImage().toPixelMap()
            return (0 until pixels.height).sumOf { y -> (0 until pixels.width).count { x -> pixels[x, y] == Color.Red } }
        }

        val pillCorner = pixel("liquid-mini-surface", 2, 2)
        val circlePixels = opaqueCoverPixels()
        val coverColor = pixel("liquid-mini-surface", 120, 10)
        compose.runOnIdle {
            config.value = config.value.copy(style = MiniPlayerStyle.STANDARD, cornerRadius = MiniPlayerCornerRadius.NONE,
                coverShape = MiniPlayerCoverShape.ROUNDED, progressIndicator = MiniPlayerProgressIndicator.BOTTOM_LINE)
        }
        compose.onNodeWithContentDescription("Предыдущий трек").performClick()
        compose.onNodeWithContentDescription("Следующий трек").performClick()
        compose.runOnIdle { assertEquals(1, previous); assertEquals(1, next) }
        compose.onNodeWithTag("liquid-mini-progress-bottom", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("liquid-mini-progress-fill", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(pillCorner != pixel("liquid-mini-surface", 2, 2))
        val roundedPixels = opaqueCoverPixels()
        assertTrue("The circle should cover less area than the rounded square ($circlePixels vs $roundedPixels)",
            circlePixels > 0 && roundedPixels > circlePixels)

        compose.runOnIdle {
            config.value = config.value.copy(style = MiniPlayerStyle.DECK, background = MiniPlayerBackground.COVER_BLUR,
                progressIndicator = MiniPlayerProgressIndicator.COVER_RING)
        }
        compose.onNodeWithTag("liquid-mini-deck-back", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("liquid-mini-progress-ring", useUnmergedTree = true).assertExists()
        val blurredColor = pixel("liquid-mini-surface", 120, 10)
        compose.runOnIdle {
            config.value = config.value.copy(style = MiniPlayerStyle.MINIMAL, background = MiniPlayerBackground.DEFAULT,
                coverShape = MiniPlayerCoverShape.HIDDEN, progressIndicator = MiniPlayerProgressIndicator.NONE)
        }
        compose.onNodeWithTag("liquid-mini-artwork", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("liquid-mini-progress-ring", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Следующий трек").assertDoesNotExist()
        compose.onNodeWithTag("liquid-mini-toggle").assertHasClickAction()
        val minimal = compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot
        assertTrue(minimal.width < 360f && minimal.height < 66f)
        val defaultColor = pixel("liquid-mini-surface", 120, 10)
        assertEquals(3, setOf(defaultColor, coverColor, blurredColor).size)
    }

    private fun dimensions(tag:String,width:Float,height:Float) {
        val bounds=compose.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        assertEquals("$tag width",width,bounds.width,.5f)
        assertEquals("$tag height",height,bounds.height,.5f)
    }
    private fun content(fontScale:Float=1f,block:@Composable ()->Unit) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,fontScale),LocalGlass provides false,LocalPowerSave provides true) {
                NeDotifyTheme(true,accent="neutral") {Box(Modifier.requiredWidth(360.dp)) {block()}}
            }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
    }
}

