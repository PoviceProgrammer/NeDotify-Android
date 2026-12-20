package ru.nedotify.app.ui

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.*
import org.junit.Assert.*
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.data.LrcLine
import kotlin.math.abs

/**
 * Opt-in measurements on NeDotify36, 320 × 640 mdpi, using the Compose test clock.
 * The assertions exercise the continuity criteria from the original audit.
 * The pre-fix measurements are preserved in results.txt. No MediaController or user library.
 */
class MotionAudit {
    @get:Rule val ui = createComposeRule()
    private val clock get() = ui.mainClock
    private fun note(msg:String) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(2,
            android.os.Bundle().apply { putString("stream", "\nMOTION $msg\n") })
    }
    @Test fun miniSwipe() = swipe(true)
    @Test fun miniControl() = swipe(false)
    private fun swipe(changeId: Boolean) {
        val track = mutableStateOf("A")
        ui.setContent {
            NeDotifyTheme(true, uiStyle=UiStyle.Branded) {
                MiniPlayerBar(NowPlaying(track.value,track.value,"Singer",duration=90000,canSkipNext=true),
                    0L,false,{},{},{},artworkPainter=ColorPainter(Color.Red),onNext={if(changeId) track.value="B"})
            }
        }
        val card=ui.onNodeWithTag("liquid-mini-player")
        fun x()=ui.onNodeWithTag("liquid-mini-toggle",true).fetchSemanticsNode().positionInRoot.x
        val home=x()
        clock.autoAdvance=false
        card.performTouchInput { down(Offset(width*.68f,center.y)); moveBy(Offset(-96f,0f)) }
        clock.advanceTimeBy(32)
        val drag=x()
        card.performTouchInput { up() }
        val after=List(6){ clock.advanceTimeByFrame(); x() }
        note("mini home=$home drag=$drag after=$after id=${track.value}")
        assertEquals(if(changeId) "B" else "A",track.value)
        assertTrue(abs(drag-home)>40f)
        assertTrue("Swipe jumps on changing id",abs(after.first()-drag)<abs(home-drag)*.5f)
    }
    @Test fun grabReturningRow() = row(true)
    @Test fun rowControl() = row(false)
    private fun row(regrab: Boolean) {
        var actions = 0
        ui.setContent {
            NeDotifyTheme(true) {
                SwipeToPlayNext({ actions++ },Modifier.testTag("row")){
                    Box(Modifier.fillMaxWidth().height(64.dp).testTag("inner"))
                }
            }
        }
        val row=ui.onNodeWithTag("row")
        fun x()=ui.onNodeWithTag("inner",true).fetchSemanticsNode().positionInRoot.x
        clock.autoAdvance=false
        row.performTouchInput { down(Offset(40f,center.y)); moveBy(Offset(110f,0f)); up() }
        clock.advanceTimeBy(48)
        val returning=x()
        if (regrab) row.performTouchInput { down(Offset(40f,center.y)); moveBy(Offset(16f,0f)) }
        clock.advanceTimeByFrame()
        val grab=x()
        if (regrab) row.performTouchInput { up() }
        note("row returning=$returning regrab=$regrab next=$grab")
        assertTrue(returning>40f)
        assertTrue("Row jumps on re-grab",grab>=returning-20f)
        assertEquals("The second short drag must not repeat the action",1,actions)
    }
    @Test fun sheetExit() {
        val visible=androidx.compose.animation.core.MutableTransitionState(true)
        var calls=0
        ui.setContent { NeDotifyTheme(true,uiStyle=UiStyle.Branded) {
            TrackActionSheet(visible,NowPlaying("A","Test"),TrackActions(onArtist={calls++}),{},{},{})
        } }
        val sheet=ui.onNodeWithTag("track-action-sheet")
        val y=sheet.fetchSemanticsNode().positionInRoot.y
        clock.autoAdvance=false
        ui.onNodeWithText("Перейти к артисту").performClick()
        clock.advanceTimeByFrame()
        val first=calls
        val firstY=sheet.fetchSemanticsNode().positionInRoot.y
        clock.advanceTimeBy(80)
        val during=sheet.fetchSemanticsNode().positionInRoot.y
        clock.advanceTimeBy(300)
        sheet.assertDoesNotExist()
        note("sheet Y=$y after1=$firstY during=$during calls1=$first final=$calls")
        assertEquals(1,calls)
        assertEquals("Navigation before sheet exited",0,first)
    }
    @Test fun glass() = timeline(true)
    @Test fun noGlass() = timeline(false)
    private fun timeline(glass:Boolean) {
        val source=mutableLongStateOf(10000L)
        lateinit var progress:()->Float
        val renderer=PlayerSeekBarRenderer { spec, modifier ->
            SideEffect { progress=spec.progress }
            DefaultPlayerSeekBarRenderer.Render(spec,modifier)
        }
        clock.autoAdvance=false
        ui.setContent { NeDotifyTheme(true) {
            CompositionLocalProvider(LocalGlass provides glass,LocalPlayerSeekBarRenderer provides renderer) {
                PlayerAtmosphere(null,true,true,true) {
                    PlayerTimelineContent("A",source,60000L,{},playing=true)
                }
            }
        } }
        clock.advanceTimeBy(48)
        fun frame():Int {clock.advanceTimeByFrame();return ui.runOnIdle{Math.round(progress()*60000f)}}
        val samples=List(16){frame()}
        ui.runOnIdle{source.longValue=10256L}
        val after=List(3){frame()}
        note("glass=$glass samples=$samples after=$after")
        assertTrue("No intermediate progress",samples.distinct().size>1)
    }
    @Test fun playbackClock() {
        val source=mutableLongStateOf(10000L)
        lateinit var pos:State<Long>
        clock.autoAdvance=false
        ui.setContent { pos=rememberPlaybackDisplayPosition("A",{source.longValue},true,1f,60000L,remember {PlaybackSeekState()}) }
        clock.advanceTimeByFrame()
        fun frame():Long {clock.advanceTimeByFrame();return ui.runOnIdle{pos.value}}
        // 13 frames before each sample and 3 around the update, 256 ms total at 16 ms/frame.
        val normal=List(3){i->
            val before=List(13){frame()}.last()
            ui.runOnIdle{source.longValue=10000L+(i+1)*256L}
            listOf(before,frame(),frame(),frame())
        }
        // The last 3 frames above plus 49 here simulate an 832 ms gap.
        val late=List(49){frame()}
        ui.runOnIdle{source.longValue+=832L}
        val resume=List(3){frame()}
        note("position normal=$normal lateTail=${late.takeLast(15)} resume=$resume")
        assertTrue("Clock stalls and jumps after delayed sample", resume.first()-late.last()<64L)
    }
    @Test fun fastLines() = lyrics(192L)
    @Test fun mediumLines() = lyrics(400L)
    @Test fun slowLines() = lyrics(960L)
    private fun lyrics(interval:Long) {
        val source=mutableLongStateOf(20L*interval)
        val lines=List(60){LrcLine(it*interval,"line $it")}
        ui.setContent { NeDotifyTheme(true) {
            LyricsContent(LyricsState("A",lines=lines),"A",0,60*interval,true,Modifier.fillMaxSize(),{},{},displayPosition=source)
        } }
        fun y(i:Int)=ui.onNodeWithText("line $i",true).fetchSemanticsNode().boundsInRoot.center.y
        val start=y(20)
        clock.autoAdvance=false
        val values=(21..27).map{i->
            ui.runOnIdle{source.longValue=i*interval}
            clock.advanceTimeBy(interval)
            y(i)
        }
        clock.advanceTimeBy(900)
        val rested=y(27)
        note("lyrics initial=$start interval=$interval values=$values final=$rested")
        assertTrue("Active line drifts by at least 48 px",abs(values.last()-rested)<48f)
    }
    @Test fun tabDrag() {
        val state=SeekableTransitionState(AppNavigationState())
        var nav by mutableStateOf(AppNavigationState())
        ui.setContent { NeDotifyTheme(true,uiStyle=UiStyle.Branded) {
            val motion=rememberLiquidBackTransition(nav,nav.back(),false,"audit",state=state,onBack={})
            LiquidAppChrome(nav.selectedTab,showHeader=false,onTab={},navigationMotion=motion) {
                motion.LiquidSwap(nav, Modifier.fillMaxSize().testTag("page").swipeAppTabs(nav,state,true){nav=it},
                    direction=::chromeNavigationDirection,contentKey={it.current},motion=::chromeNavigationMotion){
                    Box(Modifier.fillMaxSize().testTag(it.current.page.name))
                }
            }
        } }
        val page=ui.onNodeWithTag("page")
        val indicator=ui.onNodeWithTag("chrome-selection-indicator",true)
        fun indicatorX()=indicator.fetchSemanticsNode().positionInRoot.x
        val initialX=indicatorX()
        page.performTouchInput{down(Offset(width*.86f,center.y));moveBy(Offset(-40f,0f))}
        note("tab partial fraction=${state.fraction} dockX=${indicatorX()} initial=$initialX")
        assertTrue("Dock should follow a partial drag",indicatorX()>initialX)
        val atRelease = indicatorX()
        clock.autoAdvance = false
        page.performTouchInput{up()}
        val returning = List(12) {
            clock.advanceTimeByFrame()
            indicatorX()
        }
        assertTrue("Cancelled drag should never move farther toward the next tab",
            returning.all { it in (initialX-1f)..(atRelease+1f) })
        ui.onNodeWithContentDescription("Главная").assertIsSelected()
        clock.advanceTimeBy(300)
        note("tab cancel current=${state.currentState.selectedTab} target=${state.targetState.selectedTab} fraction=${state.fraction} dockX=${indicatorX()} samples=$returning")
        assertEquals(initialX,indicatorX(),1f)
        clock.autoAdvance = true
        page.performTouchInput{down(Offset(width*.86f,center.y));moveBy(Offset(-150f,0f))}
        val position=ui.onNodeWithTag("SEARCH",true).getUnclippedBoundsInRoot().left
        val fraction=state.fraction
        ui.onNodeWithContentDescription("Главная").assertIsSelected()
        val beforeReleaseX=indicatorX()
        note("tab beforeRelease fraction=$fraction incomingX=$position active=${nav.selectedTab} dockX=$beforeReleaseX")
        assertTrue(beforeReleaseX>initialX)
        page.performTouchInput{up()}
        ui.onNodeWithContentDescription("Поиск").assertIsSelected()
        val searchX=indicatorX()
        assertTrue(searchX>=beforeReleaseX-1f)
        page.performTouchInput{down(Offset(width*.14f,center.y));moveBy(Offset(150f,0f))}
        assertTrue("Dock should follow the reverse drag",indicatorX()<searchX)
        page.performTouchInput{up()}
        ui.onNodeWithContentDescription("Главная").assertIsSelected()
        assertEquals(initialX,indicatorX(),1f)
    }

    @Test fun wavePauseSettlesGradually() {
        val playing = mutableStateOf(true)
        clock.autoAdvance = false
        ui.setContent { NeDotifyTheme(true) {
            MyWaveHero(
                LiquidHomeState(null, emptyList(), emptyList(), emptyList(),
                    currentTrack = NowPlaying("A", "A", playing = playing.value), waveActive = true, offline = true),
                LiquidHomeActions({ _, _ -> }, {}, {}, {}, {}, {}),
                16.dp, isVisible = true,
            )
        } }
        val wave = ui.onNodeWithTag("my-wave-soundwaves", true)
        fun signature(): List<Color> {
            val pixels = wave.captureToImage().toPixelMap()
            return (0 until pixels.height).flatMap { y -> (0 until pixels.width / 4).map { x -> pixels[x,y] } }
        }
        clock.advanceTimeBy(960)
        ui.runOnIdle { playing.value = false }
        clock.advanceTimeByFrame()
        val first = signature()
        clock.advanceTimeBy(96)
        val during = signature()
        clock.advanceTimeBy(900)
        val rested = signature()
        clock.advanceTimeBy(160)
        note("wave pause changed pixels first-to-during=${first.zip(during).count { it.first != it.second }} during-to-rest=${during.zip(rested).count { it.first != it.second }}")
        assertTrue("Wave must continue settling after pause",first != during && during != rested)
        assertEquals("Wave must stop moving",rested,signature())
    }

    @Test fun coverScrimFollowsArtworkFade() {
        val bitmap = android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.LTGRAY) }
        val bright = mutableStateOf(false)
        clock.autoAdvance = false
        ui.setContent { NeDotifyTheme(true) {
            val tone = if (bright.value) Color.White else Color.Black
            PlayerAtmosphere(CoverAtmosphere(tone,bitmap,PlayerArtworkPalette(tone,tone,tone)),
                enabled = true, frosted = true, dark = true) {}
        } }
        val backdrop = ui.onNodeWithTag("player-background-cover")
        fun luminance(): Float {
            val pixels = backdrop.captureToImage().toPixelMap()
            return pixels[pixels.width/2,pixels.height/4].luminance()
        }
        clock.advanceTimeBy(800)
        val start = luminance()
        ui.runOnIdle { bright.value = true }
        clock.advanceTimeByFrame()
        val first = luminance()
        clock.advanceTimeBy(96)
        val during = luminance()
        clock.advanceTimeBy(550)
        val end = luminance()
        note("scrim luminance start=$start first=$first during=$during end=$end")
        assertTrue("Scrim should darken progressively",start > during && during > end)
        assertTrue("Scrim must not jump to its final opacity",abs(first-start) < abs(end-start)*.5f)
    }
}
