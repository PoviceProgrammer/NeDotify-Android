package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.DailyListening
import ru.nedotify.app.data.LrcLine
import ru.nedotify.app.data.LyricWord
import java.time.LocalDate

/** Components run without creating a MediaController, repository or network client. */
class ProfilePlayerComponentsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun lyricsFromPreviousTrackAreNeverDisplayed() {
        content {LyricsContent(LyricsState(trackId="old",plain="Чужой текст"),"new",0,100_000,true,Modifier.fillMaxSize(),{},{})}
        compose.onNodeWithText("Чужой текст").assertDoesNotExist()
        compose.onNodeWithText("Ищем текст…").assertExists()
    }

    @Test fun failedLyricsOfferRealRetry() {
        var retries=0
        content {LyricsContent(LyricsState(trackId="same",error="Источник недоступен"),"same",0,100_000,true,Modifier.fillMaxSize(),{},{retries++})}
        compose.onNodeWithText("Источник недоступен").assertExists()
        compose.onNodeWithText("Повторить поиск").performClick()
        compose.runOnIdle {assertEquals(1,retries)}
    }

    @Test fun instrumentalStateIsDifferentFromMissingLyrics() {
        content {LyricsContent(LyricsState(trackId="same",instrumental=true),"same",0,100_000,true,Modifier.fillMaxSize(),{},{})}
        compose.onNodeWithText("Инструментальный трек").assertExists()
        compose.onNodeWithText("Текст не найден").assertDoesNotExist()
    }

    @Test fun syncedLineSeeksToItsTimestamp() {
        var seek=-1L
        val lines=listOf(LrcLine(0,"Начало"),LrcLine(12_000,"Вторая строка"))
        content {LyricsContent(LyricsState(trackId="same",lines=lines),"same",0,100_000,false,Modifier.fillMaxSize(),{seek=it},{})}
        compose.onNodeWithText("Вторая строка").performClick()
        compose.runOnIdle {assertEquals(12_000L,seek)}
    }

    @Test fun lineSeekingIsDisabledWhenDurationIsUnknown() {
        content {LyricsContent(LyricsState(trackId="same",lines=listOf(LrcLine(0,"Начало"))),"same",0,0,false,Modifier.fillMaxSize(),{},{})}
        compose.onNodeWithText("Начало").assertIsNotEnabled()
    }

    @Test fun miniControlsDoNotAlsoOpenPlayer() {
        var opened=0
        var toggled=0
        var liked=0
        content {MiniPlayerBar(NowPlaying(id="track",title="Трек",artist="Артист",playing=true,duration=100_000),40_000,false,{opened++},{toggled++},{liked++})}
        compose.onNodeWithContentDescription("Пауза").performClick()
        compose.onNodeWithContentDescription("В избранное").performClick()
        compose.onNodeWithContentDescription("Следующий трек").assertDoesNotExist()
        compose.runOnIdle {assertEquals(1,toggled);assertEquals(1,liked);assertEquals(0,opened)}
        compose.onNodeWithText("Трек").performClick()
        compose.runOnIdle {assertEquals(1,opened)}
    }

    @Test fun emptyTransportCannotSendPlaybackActions() {
        content {PlayerTransport(NowPlaying(),{},{},{},{},{})}
        compose.onNodeWithContentDescription("Воспроизвести").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Следующий трек").assertIsNotEnabled()
    }

    @Test fun bufferingTransportExposesPauseActionToTalkBack() {
        var toggled=0
        content {PlayerTransport(NowPlaying(id="track",buffering=true,playWhenReady=true),{},{},{toggled++},{},{})}
        compose.onNodeWithContentDescription("Пауза").assertIsEnabled().performClick()
        compose.runOnIdle {assertEquals(1,toggled)}
    }

    @Test fun coverSwipesSkipTracksInBothDirectionsAndRespectTheEndOfTheQueue() {
        var previous = 0
        var next = 0
        val canSkipNext = mutableStateOf(true)
        content {
            val now = LiquidNativeFixtures.now().copy(canSkipNext = canSkipNext.value)
            LiquidPlayerContent(now, false, {}, {}, { previous++ }, {}, { next++ }, {}, {}, {}, {},
                timeline = {}, artworkPainter = LiquidNativeFixtures.painter())
        }
        val cover = compose.onNodeWithTag("liquid-full-artwork")
        cover.performTouchInput { swipeLeft() }
        cover.performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(1, previous)
            canSkipNext.value = false
        }
        cover.performTouchInput { swipeLeft() }
        cover.performTouchInput { swipe(center, center.copy(x = center.x + 16)) }
        compose.runOnIdle {
            assertEquals(1, next)
            assertEquals(1, previous)
        }
    }

    @Test fun fullPlayerKeepsTheSamePlayAndPauseTarget() {
        val playing = mutableStateOf(false)
        content { FullPlayerTransport(NowPlaying(id = "track", playing = playing.value), {}, {}, { playing.value = !playing.value }, {}, {}) }
        val control = compose.onNodeWithTag("liquid-full-toggle")
        val play = control.fetchSemanticsNode().boundsInRoot
        assertEquals(play.width, play.height, .5f)
        compose.onNodeWithContentDescription("Воспроизвести").performClick()
        compose.onNodeWithContentDescription("Пауза").assertExists()
        assertEquals(play, control.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun pausedBufferingMiniPlayerExposesPlayWithoutOpeningTheSheet() {
        var toggled=0;var opened=0
        content {MiniPlayerBar(NowPlaying(id="track",buffering=true,playWhenReady=false),0,false,{opened++},{toggled++},{})}
        compose.onNodeWithContentDescription("Воспроизвести").performClick()
        compose.runOnIdle {assertEquals(1,toggled);assertEquals(0,opened)}
    }

    @Test fun repeatedAndShuffledTransportModesAreExposedToAccessibility() {
        content {FullPlayerTransport(NowPlaying(id="track",shuffle=true,repeat=1),{},{},{},{},{})}
        compose.onNodeWithContentDescription("Перемешивание").assertIsOn()
        compose.onNodeWithContentDescription("Режим повтора")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,"Один трек"))
    }

    @Test fun mediaPositionBeyondDurationCannotExposeAnOutOfRangeProgressBar() {
        content {MiniPlayerBar(NowPlaying(id="track",duration=10_000),50_000,false,{},{},{})}
        compose.onNodeWithContentDescription("Прогресс воспроизведения")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,ProgressBarRangeInfo(10_000f,0f..10_000f)))
    }

    @Test fun zeroBaselineDoesNotInventPercentageGrowth() {
        content {ReportComparison(0,null)}
        compose.onNodeWithText("В прошлом периоде прослушиваний не было").assertExists()
        compose.onNode(hasText("%",substring=true)).assertDoesNotExist()
    }

    @Test fun chartExposesDayAndTimeToScreenReader() {
        content {ListeningChart(listOf(DailyListening(LocalDate.of(2026,10,18),120_000)))}
        compose.onNode(hasContentDescription("2 мин",substring=true)).assertExists()
    }

    @Test fun syncedLineSelectionUpdatesOnSeekAndKeepsWordBoundsStable() {
        val posState=mutableLongStateOf(1_000L)
        var playing by mutableStateOf(false)
        val lines=listOf(
            LrcLine(1_000L,"Первая строка",2_500L,listOf(LyricWord(1_000L,1_600L,"Первая "),LyricWord(1_600L,2_500L,"строка"))),
            LrcLine(3_000L,"Вторая строка",5_000L,listOf(LyricWord(3_000L,3_800L,"Вторая "),LyricWord(3_800L,5_000L,"строка"))),
            LrcLine(6_000L,"Третья длинная строка для проверки переноса"),
        )
        content {
            LyricsContent(LyricsState(trackId="sync",lines=lines,source="LRCLIB"),"sync",0L,20_000L,true,
                Modifier.fillMaxSize(),{},{},positionUpdates=posState,playing=playing)
        }
        compose.onNodeWithText("Первая строка").assertIsSelected()
        val initialBounds=compose.onNodeWithText("Первая строка").fetchSemanticsNode().boundsInRoot
        // Mid-word sweep must not shift text bounds.
        posState.longValue=1_900L
        compose.waitForIdle()
        val sweptBounds=compose.onNodeWithText("Первая строка").fetchSemanticsNode().boundsInRoot
        assertEquals(initialBounds,sweptBounds)

        // Seek forward to line 2.
        posState.longValue=3_500L
        compose.waitForIdle()
        compose.onNodeWithText("Вторая строка").assertIsSelected()
        compose.onNodeWithText("Первая строка").assertIsNotSelected()

        // Seek backward to line 1.
        posState.longValue=1_200L
        compose.waitForIdle()
        compose.onNodeWithText("Первая строка").assertIsSelected()
    }

    @Test fun pausedClockFreezesAndPlayingClockScalesWithPlaybackSpeed() {
        val posState=mutableLongStateOf(1_000L)
        var playing by mutableStateOf(false)
        var speed by mutableFloatStateOf(2f)
        val lines=listOf(
            LrcLine(1_000L,"Начало"),
            LrcLine(1_600L,"Середина"),
            LrcLine(4_000L,"Финал"),
        )
        content {
            LyricsContent(LyricsState(trackId="speed",lines=lines),"speed",0L,10_000L,true,
                Modifier.fillMaxSize(),{},{},positionUpdates=posState,playing=playing,playbackSpeed=speed)
        }
        compose.onNodeWithText("Начало").assertIsSelected()
        // While paused, advancing UI clock must NOT advance line selection.
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        compose.onNodeWithText("Начало").assertIsSelected()

        // A playing clock continually requests frames, so drive it with virtual time.
        compose.mainClock.autoAdvance=false
        try {
            compose.runOnIdle {playing=true}
            compose.mainClock.advanceTimeBy(450L)
            compose.onNodeWithText("Середина").assertIsSelected()
        } finally {
            compose.runOnIdle {playing=false;posState.longValue=1_400L}
            compose.mainClock.autoAdvance=true
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        compose.onNodeWithText("Начало").assertIsSelected()
    }

    @Test fun lyricsRenderCleanlyOnNarrowAndWideViewports() {
        val lines=listOf(LrcLine(0L,"Короткая"),LrcLine(2_000L,"Очень длинная строка текста песни для проверки адаптации"))
        val sizes=listOf(290 to 520,720 to 900)
        val size=mutableStateOf(sizes.first())
        compose.setContent {
            val (w,h)=size.value
            CompositionLocalProvider(LocalGlass provides false,LocalDensity provides Density(1f)) {
                MaterialTheme {
                    key(w) {
                        Box(Modifier.requiredSize(w.dp,h.dp)) {
                            LyricsContent(LyricsState(trackId="size-$w",lines=lines),"size-$w",2_100L,10_000L,true,Modifier.fillMaxSize(),{},{})
                        }
                    }
                }
            }
        }
        for((w,h) in sizes) {
            compose.runOnIdle {size.value=w to h}
            compose.waitForIdle()
            val bounds=compose.onNodeWithText("Очень длинная строка текста песни для проверки адаптации").fetchSemanticsNode().boundsInRoot
            assertTrue("Line should fit inside ${w}dp width: $bounds",bounds.width>0f)
        }
    }

    private fun content(block:@Composable ()->Unit) {
        compose.setContent {CompositionLocalProvider(LocalGlass provides false) {MaterialTheme {Box(Modifier.fillMaxSize()){block()}}}}
    }
}
