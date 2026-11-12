package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.player.AudioRuntimeStatus
import kotlin.math.roundToInt

class AudioSettingsControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun allSlidersAndPlaybackControlsUpdateSettingsBeforePlayback() {
        val settings = mutableStateOf(AudioSettings())
        compose.setContent {
            NeDotifyTheme(true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AudioSettingsControls(settings.value, { transform -> settings.value = transform(settings.value).normalized() })
                }
            }
        }

        compose.onNodeWithText("Обычное").performScrollTo().performClick()
        compose.onNodeWithText("Бас").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("standard", settings.value.quality)
            assertTrue(settings.value.eqEnabled)
            assertEquals(listOf(5f, 3f, 0f, -1f, 1f), settings.value.bandGainsDb)
        }
        AudioSettings.frequenciesHz.forEachIndexed { index, frequency ->
            setSlider("Полоса эквалайзера ${frequency.roundToInt()} герц", index + 6f)
        }
        compose.onNodeWithContentDescription("Усиление баса").performScrollTo().performClick()
        setSlider("Интенсивность: Усиление баса", .75f)
        compose.onNodeWithContentDescription("Пространственный звук").performScrollTo().performClick()
        setSlider("Интенсивность: Пространственный звук", .65f)
        setSlider("Длительность плавного перехода", 8f)
        compose.onNodeWithContentDescription("Продолжать музыку").performScrollTo().performClick()
        compose.onNodeWithText("128 МБ").performScrollTo().performClick()

        compose.runOnIdle {
            val saved = settings.value
            assertEquals(listOf(6f, 7f, 8f, 9f, 10f), saved.bandGainsDb)
            assertTrue(saved.bassEnabled)
            assertEquals(.75f, saved.bassStrength, .01f)
            assertTrue(saved.virtualizerEnabled)
            assertEquals(.65f, saved.virtualizerStrength, .01f)
            assertEquals(8, saved.crossfadeSeconds)
            assertNotEquals(AudioSettings().autoplay, saved.autoplay)
            assertEquals(128, saved.cacheLimitMb)
        }
    }

    @Test fun confirmedUnsupportedEffectsAreDisabledWhileCrossfadeRemainsAvailable() {
        compose.setContent {
            NeDotifyTheme(true) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AudioSettingsControls(AudioSettings(), {}, AudioRuntimeStatus(sessionActive = true))
                }
            }
        }
        for (name in listOf("Эквалайзер", "Усиление баса", "Пространственный звук")) {
            compose.onNodeWithContentDescription(name).performScrollTo().assertIsNotEnabled()
        }
        compose.onNodeWithContentDescription("Длительность плавного перехода").performScrollTo().assertIsEnabled()
    }

    private fun setSlider(label: String, value: Float) {
        compose.onNodeWithContentDescription(label).performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> assertTrue(setProgress(value)) }
    }
}
