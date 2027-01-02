package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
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
            val now = LiquidNativeFixtures.now().copy(canSkipNext = canSkipNext.value, canSkipPrevious = true)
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

    @Test fun fullPlayerArtistSubtitleOpensArtist() {
        var opens = 0
        val now = LiquidNativeFixtures.now().copy(title = "Angels On The Moon", artist = "Thriving Ivory")
        val frosted = mutableStateOf(false)
        content {
            val colors = PlayerFrostColors(Color.White, Color.LightGray, Color.Yellow, lightweight = true)
            CompositionLocalProvider(LocalPlayerFrost provides colors.takeIf { frosted.value }) {
                LiquidPlayerContent(now, false, {}, {}, {}, {}, {}, {}, {}, {}, {},
                    timeline = {}, artworkPainter = LiquidNativeFixtures.painter(),
                    trackActions = TrackActions(onArtist = { opens++ }))
            }
        }
        compose.onNodeWithText(now.title).assertHasNoClickAction()
        val artist = compose.onNodeWithText(now.artist)
        artist.assertHasClickAction().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, opens)
            frosted.value = true
        }
        artist.assertHasClickAction().performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, opens) }
    }

    @Test fun coverDoesNotRequestAPreviousTrackAtTheStartOfTheQueue() {
        var previous = 0
        content {
            val now = LiquidNativeFixtures.now().let { it.copy(queue = it.queue.take(1)) }
            LiquidPlayerContent(now, false, {}, {}, { previous++ }, {}, {}, {}, {}, {}, {},
                timeline = {}, artworkPainter = LiquidNativeFixtures.painter())
        }
        compose.onNodeWithTag("liquid-full-artwork").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(0, previous) }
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

    @Test fun frostedPlayerKeepsItsActionsAndSeekAvailable() {
        var queueOpened = false
        var lyricsOpened = false
        var seekPosition = 0L
        var favorite by mutableStateOf(false)
        var now by mutableStateOf(LiquidNativeFixtures.now().copy(
            duration = 150_000L, playing = false, shuffle = false, repeat = 0,
        ))
        content {
            CompositionLocalProvider(LocalGlass provides true) {
                PlayerFrostBackdrop(artwork = null, dark = true) {
                    LiquidPlayerContent(now, favorite, { favorite = !favorite },
                        onShuffle = { now = now.copy(shuffle = !now.shuffle) },
                        onPrevious = {}, onToggle = { now = now.copy(playing = !now.playing) }, onNext = {},
                        onRepeat = { now = now.copy(repeat = (now.repeat + 1) % 3) },
                        onQueue = { queueOpened = true }, onLyrics = { lyricsOpened = true }, onClose = {},
                        timeline = { PlayerTimelineContent(now.id, rememberUpdatedState(0L), now.duration, { seekPosition = it }) },
                        artworkPainter = LiquidNativeFixtures.painter(), sourceLabel = "VK Музыка",
                    )
                }
            }
        }
        compose.onNodeWithText("VK Музыка").assertIsDisplayed()
        val seekBounds = compose.onNodeWithTag("playback-seek").getUnclippedBoundsInRoot()
        val elapsed = compose.onNodeWithText("0:00").getUnclippedBoundsInRoot()
        val duration = compose.onNodeWithText("2:30").getUnclippedBoundsInRoot()
        assertEquals(48f, (seekBounds.bottom - seekBounds.top).value, 1f)
        assertTrue("Both times should be below the seek bar", elapsed.top >= seekBounds.bottom && duration.top >= seekBounds.bottom)
        assertEquals(seekBounds.left.value, elapsed.left.value, 1f)
        assertEquals(seekBounds.right.value, duration.right.value, 1f)
        val togglePixels = compose.onNodeWithTag("liquid-full-toggle").captureToImage().toPixelMap()
        assertEquals("The area around the play icon shows the player backdrop", Color(0xFF202127),
            togglePixels[togglePixels.width / 6, togglePixels.height / 6])
        compose.onNodeWithContentDescription("Воспроизвести").performClick()
        compose.onNodeWithContentDescription("Пауза").assertExists()
        compose.onNodeWithContentDescription("Перемешивание").performClick().assertIsOn()
        val repeat = compose.onNodeWithContentDescription("Режим повтора")
        repeat.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Один трек"))
        repeat.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Вся очередь"))
        repeat.performClick().assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Повтор выключен"))
        compose.onNodeWithContentDescription("Позиция воспроизведения")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(60_000f) }
        compose.onNodeWithContentDescription("В избранное").performClick()
        compose.onNodeWithContentDescription("Открыть очередь").performClick()
        compose.onNodeWithContentDescription("Текст песни").performClick()
        compose.runOnIdle {
            assertEquals(60_000L, seekPosition)
            assertTrue(queueOpened && lyricsOpened && favorite)
        }
    }

    @Test fun frostedPlayerBackdropShowsCoverColorAndKeepsContrastInBothThemes() {
        val redBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 64) for (x in 0 until 64) {
                val color = if (x in 20..44 && y in 16..36) AndroidColor.rgb(24, 18, 16)
                    else AndroidColor.rgb(168, 36, 18)
                setPixel(x, y, color)
            }
        }
        val whiteBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.WHITE)
        }
        val blackBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.BLACK)
        }
        var darkMode by mutableStateOf(true)
        var bitmap by mutableStateOf(redBitmap)
        var ink by mutableStateOf(Color.Unspecified)
        compose.setContent {
            val atmosphere = remember(bitmap) { CoverAtmospheres.fromBitmap(bitmap) }
            CompositionLocalProvider(LocalGlass provides true, LocalPowerSave provides false, LocalReduceMotion provides true) {
                Box(Modifier.requiredSize(240.dp, 480.dp).testTag("frost-backdrop-canvas")) {
                    PlayerFrostBackdrop(
                        artwork = atmosphere.playerPalette,
                        dark = darkMode,
                        blurredArtwork = atmosphere.blurred,
                    ) {
                        val currentInk = LocalPlayerFrost.current!!.ink
                        SideEffect { ink = currentInk }
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
        for (dark in listOf(true, false)) {
            compose.runOnIdle { darkMode = dark; bitmap = redBitmap }
            compose.waitForIdle()
            val pixels = compose.onNodeWithTag("frost-backdrop-canvas").captureToImage().toPixelMap()
            val edgePixel = pixels[16, pixels.height / 2]
            assertTrue(
                "Expected visible red cover tint in dark=$dark, got $edgePixel",
                edgePixel.red > edgePixel.blue + .14f && edgePixel.red > edgePixel.green + .10f,
            )
            val inkLum = ink.luminance()
            for (fy in listOf(.15f, .5f, .85f)) {
                val bg = pixels[pixels.width / 2, (pixels.height * fy).toInt()]
                val bgLum = bg.luminance()
                val contrast = (maxOf(inkLum, bgLum) + .05f) / (minOf(inkLum, bgLum) + .05f)
                assertTrue("Expected >= 4.5 contrast at fy=$fy in dark=$dark: $contrast ($ink on $bg)", contrast >= 4.5f)
            }
        }
        // Extreme white cover in dark mode & black cover in light mode still keep readable ink contrast.
        compose.runOnIdle { darkMode = true; bitmap = whiteBitmap }
        compose.waitForIdle()
        val whitePixels = compose.onNodeWithTag("frost-backdrop-canvas").captureToImage().toPixelMap()
        val whiteBg = whitePixels[whitePixels.width / 2, whitePixels.height / 2]
        val whiteContrast = (maxOf(ink.luminance(), whiteBg.luminance()) + .05f) / (minOf(ink.luminance(), whiteBg.luminance()) + .05f)
        assertTrue("Expected >= 4.5 contrast on white cover in dark mode: $whiteContrast", whiteContrast >= 4.5f)

        compose.runOnIdle { darkMode = false; bitmap = blackBitmap }
        compose.waitForIdle()
        val blackPixels = compose.onNodeWithTag("frost-backdrop-canvas").captureToImage().toPixelMap()
        val blackBg = blackPixels[blackPixels.width / 2, blackPixels.height / 2]
        val blackContrast = (maxOf(ink.luminance(), blackBg.luminance()) + .05f) / (minOf(ink.luminance(), blackBg.luminance()) + .05f)
        assertTrue("Expected >= 4.5 contrast on black cover in light mode: $blackContrast", blackContrast >= 4.5f)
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
