package ru.nedotify.app.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.LrcLine
import ru.nedotify.app.data.LyricWord
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow

/** Exercises the native lyrics surface with deterministic playback positions. */
class LyricsNativeValidationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val sampleWordLines = listOf(
        LrcLine(
            timeMs = 7_000L,
            text = "Ночь гасит окна",
            endTimeMs = 9_200L,
            words = listOf(
                LyricWord(7_000L, 7_700L, "Ночь "),
                LyricWord(7_700L, 8_400L, "гасит "),
                LyricWord(8_400L, 9_200L, "окна"),
            ),
        ),
        LrcLine(
            timeMs = 9_400L,
            text = "Мы снова ждём рассвета",
            endTimeMs = 12_000L,
            words = listOf(
                LyricWord(9_400L, 9_800L, "Мы "),
                LyricWord(9_800L, 10_400L, "снова "),
                LyricWord(10_400L, 11_000L, "ждём "),
                LyricWord(11_000L, 12_000L, "рассвета"),
            ),
        ),
        LrcLine(12_200L, "И город дышит тише"),
        LrcLine(14_600L, "Под утренним дождём"),
        LrcLine(16_800L, "В стекле дрожит небо"),
        LrcLine(19_000L, "Там, где смыкаются крыши"),
        LrcLine(21_400L, "Останемся вдвоём"),
    )

    @Test fun activeLineStaysInUpperThirdAndWordTimestampsDoNotChangeItsPixels() {
        val posState = mutableLongStateOf(10_800L)
        var outerCompositions = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalGlass provides false) {
                NeDotifyTheme(true, accent = "neutral") {
                    Box(Modifier.requiredSize(360.dp, 640.dp).background(Color.Black).testTag("lyrics-box")) {
                        SideEffect { outerCompositions++ }
                        LyricsContent(
                            state = LyricsState("sync-track", lines = sampleWordLines, source = "LRCLIB"),
                            trackId = "sync-track",
                            position = 0L,
                            duration = 60_000L,
                            autoScroll = true,
                            modifier = Modifier.fillMaxSize(),
                            onSeek = {},
                            onRetry = {},
                            positionUpdates = posState,
                            playing = false,
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val baselineCompositions = outerCompositions

        val activeLine = compose.onNodeWithText("Мы снова ждём рассвета").assertIsSelected()
        val boxBounds = compose.onNodeWithTag("lyrics-box").fetchSemanticsNode().boundsInRoot
        val lineBounds = activeLine.fetchSemanticsNode().boundsInRoot
        val centerRatio = ((lineBounds.top + lineBounds.bottom) / 2f - boxBounds.top) / boxBounds.height
        assertTrue("Expected active line near the upper third, got $centerRatio", centerRatio in 0.31f..0.38f)

        val initialPixels = activeLine.captureToImage().toPixelMap()
        // The fixture includes word timestamps. The entire line should retain its highlight.
        posState.longValue = 11_150L
        compose.waitForIdle()
        posState.longValue = 11_650L
        compose.waitForIdle()
        val laterPixels = activeLine.captureToImage().toPixelMap()
        assertTrue(initialPixels.buffer.contentEquals(laterPixels.buffer))
        assertEquals("Position ticks within a line must not recompose the lyrics shell", baselineCompositions, outerCompositions)
    }

    @Test fun lineTapSeeksAndPlaybackControlsStayAvailableInCompactMode() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        val now = LiquidNativeFixtures.now(playing = false).copy(canSkipPrevious = true, canSkipNext = true)
        val current = mutableStateOf(now)
        val position = mutableLongStateOf(10_800L)
        var requested = -1L
        var playTaps = 0
        var queueTaps = 0
        var previousTaps = 0
        var nextTaps = 0
        var backTaps = 0
        val follow = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NeDotifyTheme(false) {
                    Box(Modifier.requiredSize(300.dp, 640.dp)) {
                        LyricsPanel(current.value, LyricsState(now.id, lines = sampleWordLines), position, follow.value,
                            LiquidNativeFixtures.artworkColor, onBack = { backTaps++ }, onQueue = { queueTaps++ },
                            onClose = {}, onRetry = {}, onSeek = { requested = it; position.longValue = it },
                            onPrevious = { previousTaps++ }, onToggle = {
                                playTaps++
                                current.value = current.value.copy(playing = !current.value.playing)
                            }, onNext = { nextTaps++ }, onShuffle = {}, onRepeat = {},
                            onAutoScroll = { follow.value = it })
                    }
                }
            }
        }
        compose.onNodeWithText("И город дышит тише").performClick().assertIsSelected()
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(toggleLabel(false, false, false)).performClick()
            compose.mainClock.advanceTimeBy(80)
            compose.onNodeWithContentDescription("Пауза").performClick()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithContentDescription("Открыть очередь").performClick()
        compose.onNodeWithContentDescription("Позиция воспроизведения").assertExists()
        compose.onNodeWithContentDescription("Предыдущий трек").performClick()
        compose.onNodeWithContentDescription("Следующий трек").performClick()
        compose.onNodeWithContentDescription("К плееру").performClick()
        val timelineBounds = compose.onNodeWithTag("playback-seek").fetchSemanticsNode().boundsInRoot
        val audioButton = compose.onNodeWithContentDescription("Настройки звука")
        audioButton.performClick().assertIsSelected()
        compose.onNodeWithTag("lyrics-audio-tools").assertIsDisplayed()
        compose.onNodeWithContentDescription("Скорость без изменения тона").assertIsDisplayed()
        val speedTop = compose.onNodeWithText("Скорость").fetchSemanticsNode().boundsInRoot.top
        val enhancerTop = compose.onNodeWithText("Усилитель").fetchSemanticsNode().boundsInRoot.top
        assertEquals("Three audio tabs should fit across the narrow panel", speedTop, enhancerTop, 2f)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val preview = File(instrumentation.targetContext.cacheDir, "lyrics-audio-tools-${UUID.randomUUID()}.png")
        preview.outputStream().use { output ->
            check(compose.onNodeWithTag("lyrics-panel").captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        instrumentation.sendStatus(0, Bundle().apply { putString("audioToolsPreview", preview.absolutePath) })
        compose.onNodeWithContentDescription("Следовать за текстом").performScrollTo().performClick()
        assertEquals(timelineBounds, compose.onNodeWithTag("playback-seek").fetchSemanticsNode().boundsInRoot)
        audioButton.performClick()
        compose.onNodeWithTag("lyrics-audio-tools").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(12_200L, requested)
            assertEquals(2, playTaps)
            assertEquals(1, queueTaps)
            assertEquals(1, previousTaps)
            assertEquals(1, nextTaps)
            assertEquals(1, backTaps)
            assertEquals(false, follow.value)
        }
    }

    @Test fun scrubThickensInPlacePreviewsTimeAndKeepsTheLatestSeekUntilAcknowledged() {
        val current = mutableLongStateOf(10_800L)
        val seeks = mutableListOf<Long>()
        val now = LiquidNativeFixtures.now(playing = false).copy(duration = 24_000L)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f), LocalReduceMotion provides false) {
                NeDotifyTheme(true) {
                    LyricsPanel(now, LyricsState(now.id, lines = sampleWordLines), current, true, LiquidNativeFixtures.artworkColor,
                        onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = { seeks += it },
                        onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {})
                }
            }
        }
        val slider = compose.onNodeWithTag("playback-seek")
        val initialBounds = slider.fetchSemanticsNode().boundsInRoot
        assertEquals(48f, initialBounds.height, .1f)
        fun paintedRows(): List<Int> {
            val pixels = slider.captureToImage().toPixelMap()
            return (0 until pixels.height).filter { pixels[pixels.width / 8, it].luminance() > .35f }
        }
        val resting = paintedRows()
        compose.mainClock.autoAdvance = false
        slider.performTouchInput { down(center.copy(x = width * .75f)) }
        compose.mainClock.advanceTimeBy(80)
        val intermediate = paintedRows()
        compose.mainClock.advanceTimeBy(150)
        val expanded = paintedRows()
        assertTrue("Track thickness was $resting → $intermediate → $expanded", resting.size in 4..6 &&
            intermediate.size in (resting.size + 1) until expanded.size && expanded.size in 9..11)
        assertEquals(resting.average(), expanded.average(), 1.0)
        assertEquals(initialBounds, slider.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("0:18").assertIsDisplayed()
        compose.runOnIdle { current.longValue = 15_000L }
        compose.mainClock.advanceTimeBy(16)
        compose.onNodeWithText("0:18").assertIsDisplayed()
        slider.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(250)
        assertEquals(resting, paintedRows())
        slider.performTouchInput {
            down(center.copy(x = width * .45f))
            moveTo(center.copy(x = width * .84f))
            up()
        }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnIdle {
            assertEquals(2, seeks.size)
            assertTrue("Seek commands: $seeks", seeks.first() in 17_950L..18_050L && seeks.last() in 20_000L..20_350L)
            current.longValue = seeks.first()
        }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("0:20").assertIsDisplayed()
        compose.runOnIdle { current.longValue = seeks.last() }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Там, где смыкаются крыши").assertIsSelected()
    }

    @Test fun manualBrowseAndLifecycleResumeReturnToTheCurrentLine() {
        val positions = MutableStateFlow(10_800L)
        val lines = sampleWordLines + (1..18).map { LrcLine(22_000L + it * 2_000, "Дополнительная строка $it") }
        compose.setContent {
            val position = positions.collectAsStateWithLifecycle()
            NeDotifyTheme(true) {
                LyricsContent(LyricsState("test", lines = lines), "test", 0, 60_000, autoScroll = true,
                    modifier = Modifier.fillMaxSize(), onSeek = {}, onRetry = {}, positionUpdates = position)
            }
        }
        compose.onNodeWithText("Мы снова ждём рассвета").assertIsSelected()
        compose.onNodeWithTag("lyrics-lines").performTouchInput { swipeUp(durationMillis = 450) }
        compose.onNodeWithText("К текущей строке").performClick()
        compose.onNodeWithText("Мы снова ждём рассвета").assertIsSelected()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        positions.value = 34_100L
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Дополнительная строка 6").assertIsSelected()
    }

    @Test fun trackChangeUpdatesMetadataAndPaletteAndKeepsLoadingPlainAndMissingStates() {
        val original = LiquidNativeFixtures.now(playing = false)
        val now = mutableStateOf(original)
        val lyrics = mutableStateOf(LyricsState(original.id, lines = sampleWordLines))
        val artwork = mutableStateOf<Color?>(Color(0xFFE76836))
        val position = mutableLongStateOf(10_800L)
        val longTitle = "Длинное название трека, которому нужно аккуратно поместиться между кнопками"
        val longLine = "Длинная строка текста без синхронизации, которая переносится на несколько строк"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f)) {
                NeDotifyTheme(true) {
                    LyricsPanel(now.value, lyrics.value, position, true, artwork.value,
                        onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = {},
                        onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {})
                }
            }
        }
        fun samplePalette() = compose.onNodeWithTag("lyrics-panel").captureToImage().toPixelMap()[2, 2]
        val warm = samplePalette()
        compose.runOnIdle {
            now.value = original.copy(id = "other", title = longTitle, artist = "Новый исполнитель")
            lyrics.value = LyricsState("other", loading = true)
            artwork.value = Color(0xFF3C72E7)
        }
        compose.onNodeWithText(longTitle).assertIsDisplayed()
        compose.onNodeWithText("Новый исполнитель").assertIsDisplayed()
        compose.onNodeWithText("Ищем текст…").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(420)
        val cool = samplePalette()
        assertTrue("Expected artwork hue to change from $warm to $cool", warm.red > warm.blue && cool.blue > cool.red)
        compose.runOnIdle { lyrics.value = LyricsState("other", plain = longLine) }
        compose.onNodeWithText("Текст без синхронизации").assertIsDisplayed()
        compose.onNodeWithText(longLine).assertIsDisplayed()
        compose.onNodeWithContentDescription("Настройки звука").assertIsDisplayed()
        compose.runOnIdle {
            lyrics.value = LyricsState("other")
            artwork.value = null
        }
        compose.onNodeWithText("Текст не найден").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(420)
        assertTrue("Fallback should be a distinct dark palette", samplePalette().let { it != cool && it.luminance() < .15f })
    }

    @Test fun lineChangeKeepsTheTextAndSeekTargetStable() {
        val position = mutableLongStateOf(12_200L)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides false) {
                NeDotifyTheme(true) {
                    Box(Modifier.requiredSize(360.dp, 640.dp)) {
                        LyricsContent(LyricsState("test", lines = sampleWordLines.drop(2)), "test", 0, 60_000,
                            autoScroll = false, modifier = Modifier.fillMaxSize(), onSeek = {}, onRetry = {},
                            positionUpdates = position)
                    }
                }
            }
        }
        val line = "Под утренним дождём"
        val seek = compose.onNodeWithText(line)
        val text = compose.onNodeWithText(line, useUnmergedTree = true)
        val target = seek.fetchSemanticsNode().boundsInRoot
        val before = text.fetchSemanticsNode().boundsInRoot.height
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { position.longValue = 14_600L }
        compose.mainClock.advanceTimeBy(96)
        seek.assertIsSelected()
        val midway = text.fetchSemanticsNode().boundsInRoot.height
        compose.mainClock.advanceTimeBy(550)
        val after = text.fetchSemanticsNode().boundsInRoot.height
        assertEquals(before, midway)
        assertEquals(before, after)
        assertEquals(target, seek.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun focusedLineLeadsItsNeighborAndTheySettleWithTheOriginalSpacing() {
        val position = mutableLongStateOf(12_200L)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides false) {
                NeDotifyTheme(true) {
                    Box(Modifier.requiredSize(360.dp, 640.dp)) {
                        LyricsContent(
                            LyricsState("test", lines = sampleWordLines), "test", 0, 60_000,
                            autoScroll = true, modifier = Modifier.fillMaxSize(), onSeek = {}, onRetry = {},
                            positionUpdates = position,
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("И город дышит тише").assertIsSelected()
        val focus = compose.onNodeWithText("Под утренним дождём", useUnmergedTree = true)
        val neighbor = compose.onNodeWithText("В стекле дрожит небо", useUnmergedTree = true)
        fun textGap(): Float = neighbor.fetchSemanticsNode().boundsInRoot.top - focus.fetchSemanticsNode().boundsInRoot.top
        val originalGap = textGap()

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { position.longValue = 14_600L }
        compose.mainClock.advanceTimeBy(240)
        assertTrue("The focused text should lead the neighboring text", textGap() > originalGap + 2f)
        compose.mainClock.advanceTimeBy(700)
        assertEquals(originalGap, textGap(), 1f)
    }

    @Test fun idleChromeKeepsFollowingLyricsAndFirstTapOnlyWakesControls() {
        val now = LiquidNativeFixtures.now(playing = false)
        val position = mutableLongStateOf(12_200L)
        val seeks = mutableListOf<Long>()
        compose.setContent {
            NeDotifyTheme(true) {
                LyricsPanel(now, LyricsState(now.id, lines = sampleWordLines), position, true, null,
                    onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = { seeks.add(it) },
                    onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {})
            }
        }

        val capsule = compose.onNodeWithTag("lyrics-track-capsule")
        val viewport = compose.onNodeWithTag("lyrics-lines")
        capsule.assertIsDisplayed()
        val viewportBounds = viewport.fetchSemanticsNode().boundsInRoot
        compose.mainClock.advanceTimeBy(4_600)
        capsule.assertDoesNotExist()
        assertEquals(viewportBounds, viewport.fetchSemanticsNode().boundsInRoot)

        compose.runOnIdle { position.longValue = 14_600L }
        val line = compose.onNodeWithText("Под утренним дождём")
        line.assertIsSelected()
        line.performTouchInput { click() }
        capsule.assertIsDisplayed()
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }
        assertEquals(viewportBounds, viewport.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun lyricsMenuSharesTheCurrentTrackThroughTheAndroidChooser() {
        val now = LiquidNativeFixtures.now(playing = false).copy(id = "youtube:dQw4w9WgXcQ")
        val position = mutableLongStateOf(12_200L)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var sent: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                sent = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            compose.setContent {
                NeDotifyTheme(true) {
                    LyricsPanel(now, LyricsState(now.id, lines = sampleWordLines), position, true, null,
                        onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = {},
                        onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {},
                        trackActions = TrackActions(onShare = rememberTrackSharer(now, null)))
                }
            }
            compose.onNodeWithContentDescription("Действия с текстом песни").performClick()
            compose.onNodeWithTag("track-action-sheet").assertIsDisplayed()
            compose.onNodeWithContentDescription("Поделиться треком").performClick()
            compose.onNodeWithTag("track-action-sheet").assertDoesNotExist()
            compose.runOnIdle {
                val intent = checkNotNull(sent)
                assertEquals(Intent.ACTION_SEND, intent.action)
                assertEquals("text/plain", intent.type)
                assertEquals("${now.title} — ${now.artist}\nhttps://www.youtube.com/watch?v=dQw4w9WgXcQ",
                    intent.getStringExtra(Intent.EXTRA_TEXT))
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test fun captureLyricsVisualStatesOnRealComposeCanvas() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.cacheDir, "lyrics-validation-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val now = LiquidNativeFixtures.now(playing = false).copy(
            title = "До рассвета", artist = "Лиора Вейл", canSkipPrevious = true, canSkipNext = true,
        )
        val scenes = listOf(
            LyricsScene("lyrics_intro", 2_000L, 360, 800),
            LyricsScene("lyrics_line_active", 10_850L, 360, 800),
            LyricsScene("lyrics_narrow", 13_000L, 300, 640),
            LyricsScene("lyrics_tablet", 13_000L, 720, 900),
            LyricsScene("lyrics_plain", 13_000L, 360, 800, plain = true),
        )
        val shown = mutableStateOf(scenes.first())
        compose.setContent {
            val scene = shown.value
            CompositionLocalProvider(LocalContext provides context) {
                key(scene.name) { LyricsSceneFixture(scene, now, sampleWordLines) }
            }
        }
        for (scene in scenes) {
            compose.runOnIdle { shown.value = scene }
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            val image = compose.onNodeWithTag("lyrics-validation-canvas", useUnmergedTree = true).captureToImage()
            assertEquals(scene.width, image.width)
            assertEquals(scene.height, image.height)
            File(dir, "${scene.name}.png").outputStream().use {
                check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        }

        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("lyricsValidationDirectory", dir.absolutePath)
        })
    }

}

private data class LyricsScene(val name: String, val position: Long, val width: Int, val height: Int, val plain: Boolean = false)

@Composable
private fun LyricsSceneFixture(scene: LyricsScene, now: NowPlaying, lines: List<LrcLine>) {
    val atmosphere = remember { LiquidNativeFixtures.atmosphere(if (scene.plain) "ocean" else "dusk") }
    val posState = remember { mutableLongStateOf(scene.position) }
    val lyrics = if (scene.plain) LyricsState(now.id, source = "LRCLIB",
        plain = lines.chunked(3).joinToString("\n\n") { verse -> verse.joinToString("\n") { it.text } })
        else LyricsState(now.id, lines = lines, source = "LRCLIB")
    CompositionLocalProvider(
        LocalDensity provides Density(1f, 1f),
        LocalGlass provides true,
        LocalPowerSave provides false,
        LocalOffline provides true,
    ) {
        NeDotifyTheme(!scene.plain, "neutral", artworkColor = atmosphere.accent) {
            Box(
                Modifier
                    .requiredSize(scene.width.dp, scene.height.dp)
                    .testTag("lyrics-validation-canvas"),
            ) {
                LyricsPanel(now.copy(playing = scene.name == "lyrics_line_active"), lyrics, posState, true, atmosphere.accent,
                    onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = {},
                    onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {}, onAutoScroll = {})
            }
        }
    }
}
