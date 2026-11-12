package ru.nedotify.app.ui

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.LrcLine
import ru.nedotify.app.data.LyricWord
import java.io.File
import java.util.UUID

/** Validates Spotify-style lyrics layout, focal positioning, recomposition isolation, and native renders. */
class LyricsNativeValidationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val sampleWordLines = listOf(
        LrcLine(
            timeMs = 7_000L,
            text = "Bingo bingo, baby",
            endTimeMs = 9_200L,
            words = listOf(
                LyricWord(7_000L, 7_700L, "Bingo "),
                LyricWord(7_700L, 8_400L, "bingo, "),
                LyricWord(8_400L, 9_200L, "baby"),
            ),
        ),
        LrcLine(
            timeMs = 9_400L,
            text = "I love you, ain't that crazy?",
            endTimeMs = 12_000L,
            words = listOf(
                LyricWord(9_400L, 9_800L, "I "),
                LyricWord(9_800L, 10_200L, "love "),
                LyricWord(10_200L, 10_600L, "you, "),
                LyricWord(10_600L, 11_000L, "ain't "),
                LyricWord(11_000L, 11_400L, "that "),
                LyricWord(11_400L, 12_000L, "crazy?"),
            ),
        ),
        LrcLine(12_200L, "I want you, I want you"),
        LrcLine(14_600L, "Over again"),
        LrcLine(16_800L, "Bingo bingo, baby"),
        LrcLine(19_000L, "I love you, ain't that crazy?"),
        LrcLine(21_400L, "I want you, I want you"),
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

        compose.onNodeWithText("I love you, ain't that crazy?").assertIsSelected()
        val boxBounds = compose.onNodeWithTag("lyrics-box").fetchSemanticsNode().boundsInRoot
        val lineBounds = compose.onNodeWithText("I love you, ain't that crazy?").fetchSemanticsNode().boundsInRoot
        val centerRatio = ((lineBounds.top + lineBounds.bottom) / 2f - boxBounds.top) / boxBounds.height
        assertTrue("Expected active line near focal center (~0.42), got $centerRatio", centerRatio in 0.30f..0.55f)

        // Advance through multiple word-sweep timestamps inside the same line.
        posState.longValue = 11_150L
        compose.waitForIdle()
        posState.longValue = 11_650L
        compose.waitForIdle()
        assertEquals("Mid-word ticks must not recompose outer lyrics shell", baselineCompositions, outerCompositions)
    }

    @Test fun captureLyricsVisualStatesOnRealComposeCanvas() {
        compose.activityRule.scenario.onActivity {
            WindowCompat.setDecorFitsSystemWindows(it.window, false)
            WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        }
        val dir = File(
            InstrumentationRegistry.getInstrumentation().targetContext.let { it.externalCacheDir ?: it.cacheDir },
            "lyrics-validation-${UUID.randomUUID()}",
        ).apply { check(mkdirs()) }

        // 1. Intro instrumental dots
        captureScene(dir, "lyrics_intro", positionMs = 2_000L, widthDp = 360, heightDp = 800)
        // 2. Word-synced active line scrolled into center
        captureScene(dir, "lyrics_word_active", positionMs = 10_850L, widthDp = 360, heightDp = 800)
        // 3. Narrow pane layout
        captureScene(dir, "lyrics_narrow", positionMs = 13_000L, widthDp = 300, heightDp = 640)
        // 4. Tablet wide layout
        captureScene(dir, "lyrics_tablet", positionMs = 13_000L, widthDp = 720, heightDp = 900)

        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("lyricsValidationDirectory", dir.absolutePath)
        })
    }

    private fun captureScene(dir: File, name: String, positionMs: Long, widthDp: Int, heightDp: Int) {
        compose.setContent {
            LyricsSceneFixture(positionMs, sampleWordLines, widthDp, heightDp)
        }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        val image = compose.onNodeWithTag("lyrics-validation-canvas", useUnmergedTree = true).captureToImage()
        File(dir, "$name.png").outputStream().use {
            check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}

@Composable
private fun LyricsSceneFixture(positionMs: Long, lines: List<LrcLine>, widthDp: Int, heightDp: Int) {
    val atmosphere = remember { LiquidNativeFixtures.atmosphere("dream") }
    val haze = remember { HazeState() }
    val posState = remember(positionMs) { mutableLongStateOf(positionMs) }
    val now = LiquidNativeFixtures.now()
    CompositionLocalProvider(
        LocalDensity provides Density(1f, 1f),
        LocalGlass provides true,
        LocalPowerSave provides false,
        LocalOffline provides true,
        LocalBackdrop provides haze,
    ) {
        NeDotifyTheme(true, "neutral", artworkColor = atmosphere.accent) {
            Box(
                Modifier
                    .requiredSize(widthDp.dp, heightDp.dp)
                    .testTag("lyrics-validation-canvas")
                    .background(MaterialTheme.colorScheme.background),
            ) {
                LiquidBackdrop(atmosphere, Modifier.fillMaxSize().hazeSource(haze), prominentArtwork = true, lyricsScrim = true)
                Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 24.dp)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 62.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerIconButton({}) { Icon(LiquidIcons.Back, "К плееру") }
                        Column(Modifier.weight(1f)) {
                            Text("Текст песни", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Текст: LRCLIB", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        PlayerIconButton({}) { Icon(LiquidIcons.Queue, "Открыть очередь") }
                        PlayerIconButton({}) { Icon(LiquidIcons.More, "Действия с текстом песни") }
                    }
                    CompositionLocalProvider(LocalLyricsBackdropProvided provides true) {
                        LyricsContent(
                            state = LyricsState(now.id, lines = lines, source = "LRCLIB"),
                            trackId = now.id,
                            position = positionMs,
                            duration = now.duration,
                            autoScroll = true,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            onSeek = {},
                            onRetry = {},
                            positionUpdates = posState,
                            playing = false,
                        )
                    }
                    Box(Modifier.padding(bottom = 10.dp)) {
                        PlayerTransport(now, {}, {}, {}, {}, {}, panel = true)
                    }
                }
            }
        }
    }
}
