package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasTestTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.PlayerBackgroundStyle
import ru.nedotify.app.data.PlayerCustomizationState
import ru.nedotify.app.data.PlayerPlayButtonShape
import ru.nedotify.app.data.PlayerQueueStyle
import ru.nedotify.app.data.PlayerSeekBarStyle
import ru.nedotify.app.data.PlayerStyle
import ru.nedotify.app.data.PlayerTitleAlignment
import ru.nedotify.app.ui.style.UiStyle

class PlayerCustomizationScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun playerSettingsScreenUpdatesAllSevenParametersViaCardsSheetsAndSwitch() {
        var state by mutableStateOf(PlayerCustomizationState())
        var backClicks = 0
        val haptics = mutableListOf<HapticFeedbackType>()
        val spyHaptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }

        compose.setContent {
            CompositionLocalProvider(
                LocalHapticFeedback provides spyHaptic,
                LocalReduceMotion provides true,
            ) {
                NeDotifyTheme(dark = false, accent = "mint", uiStyle = UiStyle.Branded) {
                    PlayerSettingsContent(
                        state = state,
                        onBack = { backClicks++ },
                        onStyle = { state = state.copy(style = it) },
                        onBackgroundStyle = { state = state.copy(backgroundStyle = it) },
                        onQueueStyle = { state = state.copy(queueStyle = it) },
                        onTitleAlignment = { state = state.copy(titleAlignment = it) },
                        onSeekBarStyle = { state = state.copy(seekBarStyle = it) },
                        onPlayButtonShape = { state = state.copy(playButtonShape = it) },
                        onCoverInCover = { state = state.copy(coverInCover = it) },
                    )
                }
            }
        }

        // Top bar title and back button
        compose.onNodeWithText("Плеер").assertIsDisplayed()
        compose.onNodeWithTag("player-settings-back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backClicks) }

        // Compact live preview starts visible and uses the real renderers
        compose.onNodeWithTag("player-settings-preview").assertIsDisplayed()

        // Style card: all variants are inline
        compose.onNodeWithTag("player-style-standard").assertIsSelected()
        compose.onNodeWithTag("player-style-vinyl").performClick()
        compose.runOnIdle { assertEquals(PlayerStyle.VINYL, state.style) }
        compose.onNodeWithTag("player-style-row").performScrollToNode(hasTestTag("player-style-large"))
        compose.onNodeWithTag("player-style-large").performClick()
        compose.runOnIdle { assertEquals(PlayerStyle.LARGE, state.style) }

        // Background card: four inline variants, «Цвет» intentionally absent
        val list = compose.onNodeWithTag("player-settings-list")
        list.performScrollToNode(hasTestTag("player-background-card"))
        compose.onNodeWithTag("player-background-option-color").assertDoesNotExist()
        val backgroundRow = compose.onNodeWithTag("player-background-row")
        backgroundRow.performScrollToNode(hasTestTag("player-background-option-blended"))
        compose.onNodeWithTag("player-background-option-blended").performClick()
        compose.runOnIdle { assertEquals(PlayerBackgroundStyle.BLENDED, state.backgroundStyle) }
        backgroundRow.performScrollToNode(hasTestTag("player-background-option-cover"))
        compose.onNodeWithTag("player-background-option-cover").performClick()
        compose.runOnIdle { assertEquals(PlayerBackgroundStyle.COVER, state.backgroundStyle) }

        // Title alignment card
        list.performScrollToNode(hasTestTag("player-title-card"))
        compose.onNodeWithTag("player-title-row").performScrollToNode(hasTestTag("player-title-option-end"))
        compose.onNodeWithTag("player-title-option-end").performClick()
        compose.runOnIdle { assertEquals(PlayerTitleAlignment.END, state.titleAlignment) }

        // Queue card
        list.performScrollToNode(hasTestTag("player-queue-card"))
        compose.onNodeWithText("Обычный").assertIsDisplayed()
        compose.onNodeWithText("Расширенный").assertIsDisplayed()
        compose.onNodeWithTag("player-queue-option-expanded").performClick()
        compose.runOnIdle { assertEquals(PlayerQueueStyle.EXPANDED, state.queueStyle) }

        // SeekBar bottom sheet (7 live options, preserved layout)
        list.performScrollToNode(hasTestTag("player-setting-seekbar-card"))
        compose.onNodeWithTag("player-setting-seekbar").performClick()
        PlayerSeekBarStyle.entries.forEachIndexed { index, _ ->
            compose.onNodeWithTag("sheet-seekbar-option-$index").assertExists()
        }
        compose.onNodeWithText("Живая волна").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(PlayerSeekBarStyle.LIVE_WAVE, state.seekBarStyle) }

        // Play button shape card
        list.performScrollToNode(hasTestTag("player-playbutton-card"))
        compose.onNodeWithTag("player-playbutton-row").performScrollToNode(hasTestTag("player-playbutton-option-square"))
        compose.onNodeWithText("Круг").assertExists()
        compose.onNodeWithText("Квадрат").assertExists()
        compose.onNodeWithText("Чистый").assertExists()
        compose.onNodeWithTag("player-playbutton-option-square").performClick()
        compose.runOnIdle { assertEquals(PlayerPlayButtonShape.SQUARE, state.playButtonShape) }

        // Cover-in-cover switch
        list.performScrollToNode(hasTestTag("player-setting-cover-in-cover"))
        compose.onNodeWithTag("player-setting-cover-in-cover").performClick()
        compose.runOnIdle { assertTrue(state.coverInCover) }
        compose.onNodeWithTag("player-setting-cover-in-cover").performClick()
        compose.runOnIdle {
            assertFalse(state.coverInCover)
            assertTrue("Expected haptic feedback for inline options, sheet and switch", haptics.size >= 10)
        }

        // The live preview reflects the final state after scrolling back to the top
        list.performScrollToIndex(0)
        compose.onNodeWithTag("player-settings-preview").assertIsDisplayed()
        compose.onNodeWithTag("player-preview-artwork-large").assertExists()
        compose.onNodeWithTag("player-preview-title-end").assertExists()
        compose.onNodeWithTag("player-preview-queue-expanded").assertExists()
        compose.onNodeWithTag("player-preview-seekbar-live_wave").assertExists()
        compose.onNodeWithTag("player-preview-play-shape-square", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-background-cover").assertExists()
    }

    @Test
    fun livePreviewReflectsEveryCustomizationChangeAndHidesLegacyColorOption() {
        var state by mutableStateOf(PlayerCustomizationState())

        compose.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true) {
                NeDotifyTheme(dark = true, accent = "mint", uiStyle = UiStyle.Branded) {
                    PlayerSettingsContent(
                        state = state,
                        onBack = {},
                        onStyle = { state = state.copy(style = it) },
                        onBackgroundStyle = { state = state.copy(backgroundStyle = it) },
                        onQueueStyle = { state = state.copy(queueStyle = it) },
                        onTitleAlignment = { state = state.copy(titleAlignment = it) },
                        onSeekBarStyle = { state = state.copy(seekBarStyle = it) },
                        onPlayButtonShape = { state = state.copy(playButtonShape = it) },
                        onCoverInCover = { state = state.copy(coverInCover = it) },
                    )
                }
            }
        }

        compose.onNodeWithTag("player-settings-preview").assertIsDisplayed()
        compose.onNodeWithTag("player-preview-title-center").assertExists()
        compose.onNodeWithTag("player-preview-queue-compact").assertExists()
        compose.onNodeWithTag("player-preview-seekbar-classic").assertExists()
        compose.onNodeWithTag("player-preview-play-shape-clean", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-background-tint").assertExists()
        compose.onNodeWithTag("player-background-option-color").assertDoesNotExist()

        compose.runOnIdle {
            state = PlayerCustomizationState(
                style = PlayerStyle.VINYL,
                backgroundStyle = PlayerBackgroundStyle.COVER,
                queueStyle = PlayerQueueStyle.EXPANDED,
                titleAlignment = PlayerTitleAlignment.START,
                seekBarStyle = PlayerSeekBarStyle.WAVY,
                playButtonShape = PlayerPlayButtonShape.SQUARE,
                coverInCover = true,
            )
        }

        compose.onNodeWithTag("player-preview-artwork-vinyl").assertExists()
        compose.onNodeWithTag("player-preview-title-start").assertExists()
        compose.onNodeWithTag("player-preview-queue-expanded").assertExists()
        compose.onNodeWithTag("player-preview-seekbar-wavy").assertExists()
        compose.onNodeWithTag("player-preview-play-shape-square", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-preview-cover-in-cover").assertExists()
        compose.onNodeWithTag("player-background-cover").assertExists()
        compose.onNodeWithTag("player-background-option-color").assertDoesNotExist()
    }

    @Test
    fun fullPlayerReactsImmediatelyToAllSevenCustomizationParameters() {
        var customization by mutableStateOf(PlayerCustomizationState())
        var selectedQueueIdx = -1
        val now = LiquidNativeFixtures.now(playing = true)

        compose.setContent {
            CompositionLocalProvider(LocalReduceMotion provides true, LocalGlass provides true) {
                NeDotifyTheme(dark = true, accent = "mint", uiStyle = UiStyle.Branded) {
                    val atmosphere = LiquidNativeFixtures.atmosphere()
                    PlayerAtmosphere(
                        atmosphere = atmosphere,
                        enabled = customization.backgroundStyle != PlayerBackgroundStyle.NONE,
                        frosted = true,
                        dark = true,
                        backgroundStyle = customization.backgroundStyle,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            LiquidPlayerContent(
                                now = now,
                                favorite = true,
                                onLike = {},
                                onShuffle = {},
                                onPrevious = {},
                                onToggle = {},
                                onNext = {},
                                onRepeat = {},
                                onQueue = {},
                                onLyrics = {},
                                onClose = {},
                                timeline = {
                                    PlayerTimelineContent(
                                        trackId = now.id,
                                        position = rememberUpdatedState(60_000L),
                                        durationMs = now.duration,
                                        onSeek = {},
                                        playing = true,
                                        seekBarStyle = customization.seekBarStyle,
                                    )
                                },
                                artworkPainter = LiquidNativeFixtures.painter(),
                                customization = customization,
                                onSelectQueueIndex = { selectedQueueIdx = it },
                            )
                        }
                    }
                }
            }
        }

        // Default state checks
        compose.onNodeWithTag("player-background-tint").assertIsDisplayed()
        compose.onNodeWithTag("liquid-full-artwork").assertIsDisplayed()
        compose.onNodeWithTag("player-queue-compact").assertIsDisplayed()
        compose.onNodeWithTag("player-details-center").assertIsDisplayed()
        compose.onNodeWithTag("play-button-shape-clean", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-cover-in-cover").assertDoesNotExist()

        // Switch to Vinyl + Blended + Expanded Queue + Start Align + Waveform + Circle + Cover-in-cover ON
        compose.runOnIdle {
            customization = PlayerCustomizationState(
                style = PlayerStyle.VINYL,
                backgroundStyle = PlayerBackgroundStyle.BLENDED,
                queueStyle = PlayerQueueStyle.EXPANDED,
                titleAlignment = PlayerTitleAlignment.START,
                seekBarStyle = PlayerSeekBarStyle.WAVEFORM,
                playButtonShape = PlayerPlayButtonShape.CIRCLE,
                coverInCover = true,
            )
        }
        compose.onNodeWithTag("player-background-blended").assertIsDisplayed()
        compose.onNodeWithTag("player-style-vinyl-spindle", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-queue-expanded").assertIsDisplayed()
        compose.onNodeWithTag("player-details-start").assertIsDisplayed()
        compose.onNodeWithTag("play-button-shape-circle", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-cover-in-cover").assertIsDisplayed()
        compose.onNodeWithTag("playback-seek").assertIsDisplayed()

        // Click next track inside Expanded queue
        compose.onNodeWithText(now.queue[1].title).performClick()
        compose.runOnIdle { assertEquals(1, selectedQueueIdx) }

        // Switch to Large + Cover + End Align + Square + Live Wave
        compose.runOnIdle {
            customization = customization.copy(
                style = PlayerStyle.LARGE,
                backgroundStyle = PlayerBackgroundStyle.COVER,
                titleAlignment = PlayerTitleAlignment.END,
                seekBarStyle = PlayerSeekBarStyle.LIVE_WAVE,
                playButtonShape = PlayerPlayButtonShape.SQUARE,
            )
        }
        compose.onNodeWithTag("player-background-cover").assertIsDisplayed()
        compose.onNodeWithTag("player-style-large-artwork", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-details-end").assertIsDisplayed()
        compose.onNodeWithTag("play-button-shape-square", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player-cover-in-cover").assertIsDisplayed()
    }

    @Test
    fun largeArtworkFadesIntoTheBackdropAtTheBottom() {
        compose.setContent {
            NeDotifyTheme(dark = true) {
                Box(Modifier.fillMaxSize().background(Color.Green)) {
                    LiquidPlayerContent(
                        now = LiquidNativeFixtures.now(playing = false),
                        favorite = null,
                        onLike = null,
                        onShuffle = {}, onPrevious = {}, onToggle = {}, onNext = {}, onRepeat = {},
                        onQueue = {}, onLyrics = {}, onClose = {}, timeline = {},
                        artworkPainter = ColorPainter(Color.Red),
                        customization = PlayerCustomizationState(style = PlayerStyle.LARGE),
                    )
                }
            }
        }
        val pixels = compose.onNodeWithTag("liquid-full-artwork").captureToImage().toPixelMap()
        val x = pixels.width / 2
        val middle = pixels[x, pixels.height / 2]
        val bottom = pixels[x, pixels.height - 2]
        assertTrue("The middle of the cover should stay opaque", middle.red > .95f && middle.green < .05f)
        assertTrue("The bottom of the cover should reveal the player backdrop", bottom.green > .90f && bottom.red < .10f)
    }

    @Test
    fun seekBarTriggersHapticFeedbackOnScrubAndRendersAllSevenStylesPlayingAndPaused() {
        var style by mutableStateOf(PlayerSeekBarStyle.CLASSIC)
        var playing by mutableStateOf(true)
        var seekTarget = -1L
        val haptics = mutableListOf<HapticFeedbackType>()
        val spyHaptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }

        compose.setContent {
            CompositionLocalProvider(
                LocalHapticFeedback provides spyHaptic,
                LocalReduceMotion provides true,
            ) {
                NeDotifyTheme(dark = true, accent = "mint", uiStyle = UiStyle.Branded) {
                    PlayerTimelineContent(
                        trackId = "track-1",
                        position = rememberUpdatedState(60_000L),
                        durationMs = 200_000L,
                        onSeek = { seekTarget = it },
                        playing = playing,
                        seekBarStyle = style,
                    )
                }
            }
        }

        for (candidate in PlayerSeekBarStyle.entries) {
            compose.runOnIdle {
                style = candidate
                playing = true
            }
            compose.onNodeWithTag("playback-seek").assertIsDisplayed()
            compose.runOnIdle { playing = false }
            compose.onNodeWithTag("playback-seek").assertIsDisplayed()
        }

        compose.onNodeWithTag("playback-seek").performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.75f, centerY))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(HapticFeedbackType.TextHandleMove), haptics)
            assertTrue("Expected scrubbed seek target > 120s, got $seekTarget", seekTarget in 120_000L..180_000L)
        }
    }
}
