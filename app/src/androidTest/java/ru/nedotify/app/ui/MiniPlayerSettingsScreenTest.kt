package ru.nedotify.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.MiniPlayerBackground
import ru.nedotify.app.data.MiniPlayerConfig
import ru.nedotify.app.data.MiniPlayerCornerRadius
import ru.nedotify.app.data.MiniPlayerCoverShape
import ru.nedotify.app.data.MiniPlayerProgressIndicator
import ru.nedotify.app.data.MiniPlayerStyle
import ru.nedotify.app.ui.style.UiStyle

class MiniPlayerSettingsScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun styleGridIsEqualHeightTwoByTwoAndAllFourSheetsUpdateConfig() {
        var config by mutableStateOf(MiniPlayerConfig())
        var activeSheet by mutableStateOf<MiniPlayerSettingsSheet?>(null)
        var backClicks = 0
        val haptics = mutableListOf<HapticFeedbackType>()
        val spyHaptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                haptics += hapticFeedbackType
            }
        }

        compose.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides spyHaptic) {
                NeDotifyTheme(dark = false, accent = "blue", uiStyle = UiStyle.Branded) {
                    MiniPlayerSettingsContent(
                        config = config,
                        previewState = MiniPlayerPreviewState.Fallback,
                        activeSheet = activeSheet,
                        onBack = { backClicks++ },
                        onSelectStyle = { config = config.copy(style = it) },
                        onSelectBackground = { config = config.copy(background = it) },
                        onSelectCoverShape = { shape ->
                            config = applyCoverShapeSelection(config, shape)
                        },
                        onSelectCornerRadius = { config = config.copy(cornerRadius = it) },
                        onSelectProgressIndicator = { indicator ->
                            config = applyProgressIndicatorSelection(config, indicator)
                        },
                        onOpenSheet = { activeSheet = it },
                        onDismissSheet = { activeSheet = null },
                    )
                }
            }
        }

        // 1. Top Bar
        compose.onNodeWithTag("mini-player-settings-title").assertIsDisplayed()
        compose.onNodeWithText("Мини-плеер").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-settings-back").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, backClicks) }

        // 2. Блок «Стиль» — сетка 2×2 равной высоты и без перехвата нажатий на превью
        compose.onNodeWithText("Стиль").assertIsDisplayed()
        compose.onNodeWithText("Предпросмотр текущего трека в разных стилях").assertIsDisplayed()

        val capsuleBounds = compose.onNodeWithTag("mini-player-style-card-capsule").getUnclippedBoundsInRoot()
        val standardBounds = compose.onNodeWithTag("mini-player-style-card-standard").getUnclippedBoundsInRoot()
        val minimalBounds = compose.onNodeWithTag("mini-player-style-card-minimal").getUnclippedBoundsInRoot()
        val deckBounds = compose.onNodeWithTag("mini-player-style-card-deck").getUnclippedBoundsInRoot()

        assertEquals(capsuleBounds.height.value, standardBounds.height.value, 1f)
        assertEquals(capsuleBounds.height.value, minimalBounds.height.value, 1f)
        assertEquals(capsuleBounds.height.value, deckBounds.height.value, 1f)
        assertEquals(capsuleBounds.width.value, standardBounds.width.value, 1f)
        assertTrue("Row 1 cards must sit side by side", capsuleBounds.right < standardBounds.left)
        assertTrue("Row 2 cards must sit below Row 1", minimalBounds.top > capsuleBounds.bottom)

        compose.onNodeWithTag("mini-player-style-card-capsule").assertIsSelected()
        compose.onNodeWithTag("mini-player-preview-controls-standard", useUnmergedTree = true).performClick()
        compose.runOnIdle { assertEquals(MiniPlayerStyle.STANDARD, config.style) }
        compose.onNodeWithTag("mini-player-style-card-standard").assertIsSelected()

        compose.onNodeWithTag("mini-player-style-card-deck").performClick()
        compose.runOnIdle { assertEquals(MiniPlayerStyle.DECK, config.style) }
        val hapticsAfterStyleChange = haptics.size
        // Повторное нажатие на уже выбранный стиль не должно вызывать лишний haptic
        compose.onNodeWithTag("mini-player-style-card-deck").performClick()
        compose.runOnIdle { assertEquals(hapticsAfterStyleChange, haptics.size) }

        // 3. Блок «Параметры» и все 4 модальные шторки
        compose.onNodeWithTag("mini-player-settings-list")
            .performScrollToNode(hasTestTag("mini-player-parameters-card"))

        // Шторка 1: Фон мини-плеера (выбор обновляет состояние мгновенно и закрывает шторку после 150ms)
        compose.onNodeWithTag("mini-player-param-background").performClick()
        compose.onNodeWithTag("mini-player-sheet-background").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-background-title").assertIsDisplayed().assertTextEquals("Фон мини-плеера")
        compose.onNodeWithText("Выберите фоновое оформление плеера").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-background-option-cover_blur").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 10_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerBackground.COVER_BLUR, config.background)
            assertNull(activeSheet)
        }
        compose.onNodeWithText("Сама обложка").assertIsDisplayed()

        // Шторка 2: Форма обложки -> Скрыть
        compose.onNodeWithTag("mini-player-param-cover-shape").performClick()
        compose.onNodeWithTag("mini-player-sheet-cover-shape").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-cover-shape-title").assertIsDisplayed().assertTextEquals("Форма обложки")
        compose.onNodeWithTag("mini-player-sheet-cover-shape-option-hidden").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 3_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerCoverShape.HIDDEN, config.coverShape)
            assertNull(activeSheet)
        }

        // Шторка 3: Скругление границ (проверка кнопки закрытия × и выбора Мягкое)
        compose.onNodeWithTag("mini-player-param-corner-radius").performClick()
        compose.onNodeWithTag("mini-player-sheet-corner-radius").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-corner-radius-close").performClick()
        compose.waitUntil(timeoutMillis = 3_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerCornerRadius.PILL, config.cornerRadius)
            assertNull(activeSheet)
        }
        compose.onNodeWithTag("mini-player-param-corner-radius").performClick()
        compose.onNodeWithTag("mini-player-sheet-corner-radius-option-soft").performClick()
        compose.waitUntil(timeoutMillis = 3_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerCornerRadius.SOFT, config.cornerRadius)
            assertNull(activeSheet)
        }

        // Шторка 4: Индикаторы прогресса при скрытой обложке -> выбор «Кольцо на обложке»
        compose.onNodeWithTag("mini-player-param-progress-indicator").performClick()
        compose.onNodeWithTag("mini-player-sheet-progress-indicator").assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-option-note-cover_ring", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-progress-indicator-option-cover_ring").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 3_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerProgressIndicator.COVER_RING, config.progressIndicator)
            assertEquals(MiniPlayerCoverShape.CIRCLE, config.coverShape)
            assertNull(activeSheet)
        }

        // Обратный конфликт: скрытие обложки при активном «Кольцо на обложке» сбрасывает прогресс в «Нет»
        compose.onNodeWithTag("mini-player-param-cover-shape").performClick()
        compose.onNodeWithTag("mini-player-sheet-option-note-hidden", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("mini-player-sheet-cover-shape-option-hidden").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 3_000) { activeSheet == null }
        compose.runOnIdle {
            assertEquals(MiniPlayerCoverShape.HIDDEN, config.coverShape)
            assertEquals(MiniPlayerProgressIndicator.NONE, config.progressIndicator)
            assertNull(activeSheet)
        }
    }

    @Test
    fun longTrackTitleAndArtistKeepControlsIntactInAllFourStyles() {
        val longTrack = NowPlaying(
            id = "long-track",
            title = "Очень длинное название композиции с подзаголовком и номером издания (Deluxe Remaster 2026)",
            artist = "Очень длинное имя исполнителя feat. Другой Исполнитель & Симфонический Оркестр",
            playing = true,
            duration = 180_000L,
        )
        val previewState = MiniPlayerPreviewState.fromNowPlaying(longTrack, positionMs = 90_000L)

        compose.setContent {
            NeDotifyTheme(dark = true, accent = "violet", uiStyle = UiStyle.Branded) {
                MiniPlayerSettingsContent(
                    config = MiniPlayerConfig(
                        background = MiniPlayerBackground.COVER_BLUR,
                        progressIndicator = MiniPlayerProgressIndicator.BOTTOM_LINE,
                    ),
                    previewState = previewState,
                    activeSheet = null,
                    onBack = {},
                    onSelectStyle = {},
                    onSelectBackground = {},
                    onSelectCoverShape = {},
                    onSelectCornerRadius = {},
                    onSelectProgressIndicator = {},
                    onOpenSheet = {},
                    onDismissSheet = {},
                )
            }
        }

        for (style in MiniPlayerStyle.entries) {
            val card = compose.onNodeWithTag("mini-player-preview-card-${style.storageKey}", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            val controls = compose.onNodeWithTag("mini-player-preview-controls-${style.storageKey}", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
            assertTrue("Controls must fit inside $style card width", controls.right.value <= card.right.value + 1f)
            assertTrue("Controls must have positive width in $style", controls.width.value > 0f)
        }
    }
}
