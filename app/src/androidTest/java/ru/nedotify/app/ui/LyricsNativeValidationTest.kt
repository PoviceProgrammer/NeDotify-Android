package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.LrcLine
import ru.nedotify.app.data.LyricWord
import java.io.File
import java.util.UUID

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

    @Test fun activeLineCentersInViewportAndMidWordTicksTriggerZeroOuterRecompositions() {
        val posState = mutableLongStateOf(10_800L)
        var outerCompositions = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalGlass provides false) {
                NeDotifyTheme(true, accent = "neutral") {
                    Box(Modifier.requiredSize(360.dp, 640.dp).testTag("lyrics-box")) {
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

        compose.onNodeWithText("Мы снова ждём рассвета").assertIsSelected()
        val boxBounds = compose.onNodeWithTag("lyrics-box").fetchSemanticsNode().boundsInRoot
        val lineBounds = compose.onNodeWithText("Мы снова ждём рассвета").fetchSemanticsNode().boundsInRoot
        val centerRatio = ((lineBounds.top + lineBounds.bottom) / 2f - boxBounds.top) / boxBounds.height
        assertTrue("Expected active line near the focal point (~0.38), got $centerRatio", centerRatio in 0.30f..0.49f)

        // Advance through multiple word-sweep timestamps inside the same line.
        posState.longValue = 11_150L
        compose.waitForIdle()
        posState.longValue = 11_650L
        compose.waitForIdle()
        assertEquals("Mid-word ticks must not recompose outer lyrics shell", baselineCompositions, outerCompositions)
    }

    @Test fun lineTapSeeksAndPlaybackControlsStayAvailableInCompactMode() {
        val now = LiquidNativeFixtures.now(playing = false)
        val position = mutableLongStateOf(10_800L)
        var requested = -1L
        var playTaps = 0
        var queueTaps = 0
        var previousTaps = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                NeDotifyTheme(false) {
                    Box(Modifier.requiredSize(300.dp, 640.dp)) {
                        LyricsPanel(now, LyricsState(now.id, lines = sampleWordLines), position, true,
                            LiquidNativeFixtures.artworkColor, onBack = {}, onQueue = { queueTaps++ },
                            onClose = {}, onRetry = {}, onSeek = { requested = it; position.longValue = it },
                            onPrevious = { previousTaps++ }, onToggle = { playTaps++ }, onNext = {},
                            onShuffle = {}, onRepeat = {})
                    }
                }
            }
        }
        compose.onNodeWithText("И город дышит тише").performClick().assertIsSelected()
        compose.onNodeWithContentDescription(toggleLabel(false, false, false)).performClick()
        compose.onNodeWithContentDescription("Открыть очередь").performClick()
        compose.onNodeWithContentDescription("Позиция воспроизведения").assertExists()
        compose.onNodeWithContentDescription("Действия с текстом песни").performClick()
        compose.onNodeWithText("Предыдущий трек").performClick()
        compose.runOnIdle {
            assertEquals(12_200L, requested)
            assertEquals(1, playTaps)
            assertEquals(1, queueTaps)
            assertEquals(1, previousTaps)
        }
    }

    @Test fun lineChangeAnimatesTheNewFocusWithoutMovingTheSeekTarget() {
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
        val before = text.fetchSemanticsNode().boundsInRoot.center.y
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { position.longValue = 14_600L }
        compose.mainClock.advanceTimeBy(96)
        seek.assertIsSelected()
        val midway = text.fetchSemanticsNode().boundsInRoot.center.y
        compose.mainClock.advanceTimeBy(320)
        val after = text.fetchSemanticsNode().boundsInRoot.center.y
        assertTrue("Expected gradual lift, got $before → $midway → $after", before > midway && midway > after)
        assertEquals(target, seek.fetchSemanticsNode().boundsInRoot)
    }

    @Test fun captureLyricsVisualStatesOnRealComposeCanvas() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val dir = File(context.cacheDir, "lyrics-validation-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val artworkDir = File(context.filesDir, "artwork").apply { check(isDirectory || mkdirs()) }
        val cover = File(artworkDir, "${"a".repeat(64)}.img")
        instrumentation.context.assets.open("liquid-reference/dream.jpg").use { input ->
            cover.outputStream().use { input.copyTo(it) }
        }
        val now = LiquidNativeFixtures.now(playing = false).copy(
            title = "До рассвета", artist = "Лиора Вейл", artwork = cover.toUri().toString(),
        )
        val scenes = listOf(
            LyricsScene("lyrics_intro", 2_000L, 360, 800),
            LyricsScene("lyrics_word_active", 10_850L, 360, 800),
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
    val atmosphere = remember { LiquidNativeFixtures.atmosphere("dream") }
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
                LyricsPanel(now, lyrics, posState, true, atmosphere.accent,
                    onBack = {}, onQueue = {}, onClose = {}, onRetry = {}, onSeek = {},
                    onPrevious = {}, onToggle = {}, onNext = {}, onShuffle = {}, onRepeat = {})
            }
        }
    }
}
