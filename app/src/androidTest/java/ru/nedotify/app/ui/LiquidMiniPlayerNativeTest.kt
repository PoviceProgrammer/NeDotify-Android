package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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

    @Test fun pausedMiniHasACircular48dpShapeInsideA64By48dpTouchTarget() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false),LiquidNativeFixtures.positionMs,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Воспроизвести").assertHasClickAction()
        dimensions("liquid-mini-toggle",64f,48f)
        dimensions("liquid-mini-toggle-shape",48f,48f)
        assertEquals(4f,compose.onNodeWithTag("liquid-mini-progress",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot.height,.5f)
        assertEquals(68f,compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot.height,.5f)
    }

    @Test fun playingMiniHasA64By44dpRoundedPauseShapeAndNoAdditionalTransport() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(),LiquidNativeFixtures.positionMs,true,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Пауза").assertHasClickAction()
        dimensions("liquid-mini-toggle",64f,48f)
        dimensions("liquid-mini-toggle-shape",64f,44f)
        compose.onNodeWithContentDescription("В избранное").assertDoesNotExist()
        compose.onNodeWithContentDescription("Убрать из избранного").assertDoesNotExist()
        compose.onNodeWithContentDescription("Следующий трек").assertDoesNotExist()
    }

    @Test fun bufferingWithPlaybackIntentRemainsAPauseActionAndRectangularShape() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false,true,true),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Пауза")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Буферизация"))
        dimensions("liquid-mini-toggle-shape",64f,44f)
    }

    @Test fun bufferingAfterAUserPauseOffersPlayAndTheCircularShape() {
        content {MiniPlayerBar(LiquidNativeFixtures.now(false,true,false),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithContentDescription("Воспроизвести").assertIsEnabled()
        dimensions("liquid-mini-toggle-shape",48f,48f)
    }

    @Test fun noTrackCreatesNoMiniAndSendsNoActions() {
        var actions=0
        content {MiniPlayerBar(NowPlaying(),0,false,{actions++},{actions++},{actions++})}
        compose.onNodeWithTag("liquid-mini-player").assertDoesNotExist()
        compose.runOnIdle {assertEquals(0,actions)}
    }

    @Test fun toggleAndOpenAreSeparateTouchTargetsAndLegacyFavoriteCallbackIsNeverInvoked() {
        var opened=0;var toggled=0;var liked=0
        content {MiniPlayerBar(LiquidNativeFixtures.now(),0,true,{opened++},{toggled++},{liked++},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithTag("liquid-mini-toggle").performClick()
        compose.runOnIdle {assertEquals(1,toggled);assertEquals(0,opened);assertEquals(0,liked)}
        compose.onNodeWithTag("liquid-mini-open").performClick()
        compose.runOnIdle {assertEquals(1,opened);assertEquals(1,toggled);assertEquals(0,liked)}
    }

    @Test fun largeFontAndLongMetadataKeepThe64By48dpTransportReachable() {
        content(2f) {MiniPlayerBar(LiquidNativeFixtures.now().copy(title="Очень длинное название музыкальной записи на русском языке",artist="Очень длинное имя исполнителя"),0,false,{},{},{},artworkPainter=LiquidNativeFixtures.painter())}
        compose.onNodeWithTag("liquid-mini-toggle").assertIsDisplayed().assertHasClickAction()
        dimensions("liquid-mini-toggle",64f,48f)
        assertTrue(compose.onNodeWithTag("liquid-mini-player").fetchSemanticsNode().boundsInRoot.height>=68f)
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

