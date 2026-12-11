package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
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

/** Measures the real native component, including visible shape vs fixed touch target. */
class LiquidMiniPlayerNativeTest {
    @get:Rule val compose=createComposeRule()

    @Test fun circularTransportHasA48dpTouchTargetAndProgressAlignsWithMetadata() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false),LiquidNativeFixtures.positionMs,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Воспроизвести").assertHasClickAction()
        dimensions("liquid-mini-toggle",48f,48f)
        dimensions("liquid-mini-toggle-shape",40f,40f)
        val touch = compose.onNodeWithTag("liquid-mini-progress",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val track = compose.onNodeWithTag("liquid-mini-progress-track",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText(LiquidNativeFixtures.now().title,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        assertEquals(24f,touch.height,.5f)
        assertEquals(4f,track.height,.5f)
        assertEquals(title.left,track.left,.5f)
        assertEquals(80f,compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot.height,.5f)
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
        compose.onNodeWithContentDescription("Действия с текущим треком").performClick()
        compose.onNodeWithText("Очередь").performClick()
        compose.runOnIdle {assertEquals(1,liked);assertEquals(1,queued);assertEquals(0,opened)}
        compose.onNodeWithTag("liquid-mini-open").performClick()
        compose.runOnIdle {assertEquals(1,opened);assertEquals(1,toggled);assertEquals(1,liked)}
    }

    @Test fun progressSupportsTapDragAndAccessibilitySeeking() {
        val seeks = mutableListOf<Long>()
        content {MiniPlayerBar(LiquidNativeFixtures.now().copy(duration=100_000),0,false,{},{},{},onSeek={seeks.add(it)})}
        val slider = compose.onNodeWithTag("liquid-mini-progress")
        slider.performTouchInput { click(center) }
        compose.runOnIdle {assertTrue(seeks.single() in 48_000L..52_000L)}
        slider.performTouchInput { swipe(center, center.copy(x = width * .75f)) }
        compose.runOnIdle {assertTrue("Slider seek positions: $seeks", seeks.last() in 73_000L..77_000L)}
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(25_000f) }
        compose.runOnIdle {assertEquals(25_000L,seeks.last())}
    }

    @Test fun largeFontAndLongMetadataKeepTheTransportReachable() {
        content(2f) {MiniPlayerBar(LiquidNativeFixtures.now().copy(title="Очень длинное название музыкальной записи на русском языке",artist="Очень длинное имя исполнителя"),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithTag("liquid-mini-toggle").assertIsDisplayed().assertHasClickAction()
        dimensions("liquid-mini-toggle",48f,48f)
        assertTrue(compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot.height>=80f)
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

