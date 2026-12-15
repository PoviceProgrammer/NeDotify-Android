package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.*
import ru.nedotify.app.ui.style.UiStyle

class LyricsStage1ControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun generalTranslationSettingsConfigureAutoDetectSourceAndTargetLanguages() {
        val state = mutableStateOf(LyricsTranslationSettings())
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                Column(Modifier.width(340.dp)) {
                    LyricsTranslationSettingsSection(
                        settings = state.value,
                        onAutoDetect = { state.value = state.value.copy(autoDetectSource = it) },
                        onSourceLanguage = { state.value = state.value.copy(sourceLanguage = it) },
                        onTargetLanguage = { state.value = state.value.copy(targetLanguage = it) },
                    )
                }
            }
        }
        compose.onNodeWithText("ПЕРЕВОД ТЕКСТОВ ПЕСЕН").assertIsDisplayed()
        compose.onNodeWithTag("lyrics-source-language").assertIsNotEnabled()
        compose.onNodeWithText("Автоопределение исходного языка").performClick()
        compose.runOnIdle { assertFalse(state.value.autoDetectSource) }
        compose.onNodeWithTag("lyrics-source-language").assertIsEnabled().performClick()
        compose.onNodeWithText("Немецкий").performClick()
        compose.onNodeWithTag("lyrics-target-language").performClick()
        compose.onNodeWithText("Французский").performClick()
        compose.runOnIdle {
            assertEquals(LyricsLanguage.DE, state.value.sourceLanguage)
            assertEquals(LyricsLanguage.FR, state.value.targetLanguage)
        }
    }

    @Test fun syncedAndPlainLyricsRenderAndHideTranslationsCleanly() {
        val synced = listOf(
            LrcLine(1_000L, "Hello darkness my old friend"),
            LrcLine(4_000L, "I've come to talk with you again"),
        )
        val state = mutableStateOf(
            LyricsState(
                trackId = "t1",
                lines = synced,
                source = "LRCLIB",
                isManual = true,
                translationEnabled = true,
                translatedLines = listOf("Привет, тьма, мой старый друг", "Я пришёл поговорить с тобой снова"),
            ),
        )
        val pos = mutableLongStateOf(1_500L)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                LyricsContent(
                    state = state.value,
                    trackId = "t1",
                    position = 0L,
                    duration = 60_000L,
                    autoScroll = true,
                    modifier = Modifier.fillMaxSize(),
                    onSeek = {},
                    onRetry = {},
                    positionUpdates = pos,
                )
            }
        }
        compose.onNodeWithText("Hello darkness my old friend", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("lyric-translation-0", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Привет, тьма, мой старый друг", useUnmergedTree = true).assertIsDisplayed()

        // Disabling translation keeps only the original text.
        compose.runOnIdle { state.value = state.value.copy(translationEnabled = false) }
        compose.onNodeWithText("Hello darkness my old friend", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("lyric-translation-0", useUnmergedTree = true).assertDoesNotExist()

        // Plain lyrics with translation enabled render translations below each line.
        compose.runOnIdle {
            state.value = LyricsState(
                trackId = "t1",
                plain = "First plain line\nSecond plain line",
                source = "Genius",
                isManual = true,
                translationEnabled = true,
                translatedLines = listOf("Первая строка", "Вторая строка"),
            )
        }
        compose.onNodeWithText("First plain line").assertIsDisplayed()
        compose.onNodeWithText("Первая строка").assertIsDisplayed()
        compose.onNodeWithText("Источник · Genius · выбрано вручную").assertIsDisplayed()
    }

    @Test fun gearMenuProvidesTranslationToggleAndManualSearchWithPreviewAndReset() {
        val candidate = ManualLyricsCandidate(
            id = "lrclib:1",
            source = "LRCLIB",
            title = "Nightcall",
            artist = "Kavinsky",
            durationMs = 258_000L,
            syncStatus = LyricsSyncStatus.SYNCED,
            preview = "I'm giving you a night call",
            payload = ManualCandidatePayload.Lrclib("[00:10.00]I'm giving you a night call", "I'm giving you a night call", false),
            resolved = LyricsResult("I'm giving you a night call", listOf(LrcLine(10_000L, "I'm giving you a night call")), source = "LRCLIB", manual = true),
        )
        val lyricsState = mutableStateOf(
            LyricsState(trackId = "t1", plain = "Original", source = "LRCLIB", isManual = true),
        )
        val manualState = mutableStateOf(
            ManualLyricsSearchState(trackId = "t1", query = "Kavinsky - Nightcall", candidates = listOf(candidate)),
        )
        var translateToggled = false
        var applied = false
        var resetCalled = false

        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                LyricsAudioToolsContent(
                    tools = AudioToolsSettings(),
                    failure = null,
                    autoScroll = true,
                    hasTrack = true,
                    onAutoScroll = {},
                    onChange = {},
                    modifier = Modifier.width(340.dp),
                    lyricsActions = LyricsToolActions(
                        lyricsState = lyricsState.value,
                        translationSettings = LyricsTranslationSettings(),
                        manualSearchState = manualState.value,
                        onToggleTranslation = { translateToggled = it },
                        onOpenManualSearch = {},
                        onUpdateManualQuery = { manualState.value = manualState.value.copy(query = it) },
                        onSearchManual = {},
                        onPreviewCandidate = {
                            manualState.value = manualState.value.copy(previewCandidate = it, previewResult = it.resolved)
                        },
                        onClosePreview = { manualState.value = manualState.value.copy(previewCandidate = null, previewResult = null) },
                        onApplyCandidate = { _, done -> applied = true; done() },
                        onResetToAuto = { resetCalled = true },
                    ),
                )
            }
        }
        compose.onNodeWithTag("lyrics-translate-switch").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(translateToggled) }

        compose.onNodeWithTag("lyrics-manual-search-row").performScrollTo().performClick()
        compose.onNodeWithTag("manual-lyrics-search").assertIsDisplayed()
        compose.onNodeWithText("LRCLIB").assertIsDisplayed()
        compose.onNodeWithText("С таймингом").assertIsDisplayed()
        compose.onNodeWithText("Просмотр").performClick()
        compose.onNodeWithTag("manual-lyrics-preview").assertIsDisplayed()
        compose.onNodeWithTag("manual-lyrics-confirm").performClick()
        compose.runOnIdle { assertTrue(applied) }

        compose.onNodeWithTag("lyrics-reset-auto").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(resetCalled) }
    }

    @Test fun lightThemeLongLanguagesCompactPreviewAndBannerDismissAllWorkCleanly() {
        val settingsState = mutableStateOf(
            LyricsTranslationSettings(
                sourceLanguage = LyricsLanguage.PT,
                targetLanguage = LyricsLanguage.PT,
                autoDetectSource = false,
            ),
        )
        val bannerState = mutableStateOf(
            LyricsState(
                trackId = "t1",
                lines = listOf(LrcLine(1_000L, "Ligne originale très longue pour tester")),
                translationError = "Сервис перевода временно недоступен",
            ),
        )
        var dismissed = false
        val previewCandidate = ManualLyricsCandidate(
            id = "genius:9",
            source = "Genius",
            title = "Very Long Song Title Edition (Acoustic Live Version)",
            artist = "Portuguesa Ensemble",
            syncStatus = LyricsSyncStatus.PLAIN,
            payload = ManualCandidatePayload.Genius("https://genius.com/Artist-song-lyrics"),
            resolved = LyricsResult(plain = "Line 1\nLine 2\nLine 3", source = "Genius", manual = true),
        )

        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.3f)) {
                NeDotifyTheme(dark = false, uiStyle = UiStyle.Branded) {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        LyricsTranslationSettingsSection(
                            settings = settingsState.value,
                            onAutoDetect = {},
                            onSourceLanguage = {},
                            onTargetLanguage = {},
                        )
                        LyricsAudioToolsContent(
                            tools = AudioToolsSettings(),
                            failure = null,
                            autoScroll = true,
                            hasTrack = true,
                            onAutoScroll = {},
                            onChange = {},
                            modifier = Modifier.width(300.dp).heightIn(max = 260.dp),
                            lyricsActions = LyricsToolActions(
                                lyricsState = bannerState.value,
                                translationSettings = settingsState.value,
                                manualSearchState = ManualLyricsSearchState(
                                    trackId = "t1",
                                    query = "test",
                                    candidates = listOf(previewCandidate),
                                    previewCandidate = previewCandidate,
                                    previewResult = previewCandidate.resolved,
                                ),
                                onToggleTranslation = {},
                                onOpenManualSearch = {},
                                onUpdateManualQuery = {},
                                onSearchManual = {},
                                onPreviewCandidate = {},
                                onClosePreview = {},
                                onApplyCandidate = { _, _ -> },
                                onResetToAuto = {},
                            ),
                        )
                        LyricsContent(
                            state = bannerState.value,
                            trackId = "t1",
                            position = 1_500L,
                            duration = 60_000L,
                            autoScroll = true,
                            modifier = Modifier.heightIn(max = 200.dp),
                            onSeek = {},
                            onRetry = {},
                            onDismissTranslationStatus = {
                                dismissed = true
                                bannerState.value = bannerState.value.copy(translationError = null)
                            },
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("lyrics-source-language").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("lyrics-target-language").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("lyrics-translation-banner").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }
}
