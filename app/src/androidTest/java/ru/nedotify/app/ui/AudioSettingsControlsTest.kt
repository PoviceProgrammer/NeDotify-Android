package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AudioSettings
import ru.nedotify.app.data.AudioSettingsStore
import ru.nedotify.app.data.EqualizerPreset
import ru.nedotify.app.data.PreferenceResets
import ru.nedotify.app.player.AudioRuntimeStatus
import ru.nedotify.app.ui.style.UiStyle
import kotlin.math.roundToInt

class AudioSettingsControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun playbackScreenChangesQualityCrossfadeAndBothSwitches() {
        val settings = mutableStateOf(AudioSettings())
        val follow = mutableStateOf(true)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    LiquidChromeHeader("Воспроизведение", WindowInsets(0, 0, 0, 0), canGoBack = true,
                        onBack = {}, compactHeader = true, centerTitle = true)
                    PlaybackSettingsControls(settings.value, { transform -> settings.value = transform(settings.value) },
                        follow.value, { follow.value = it }, failure = null)
                }
            }
        }
        val titleLayout = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Воспроизведение", substring = false)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(titleLayout)) }
        assertFalse(titleLayout.single().hasVisualOverflow)
        compose.onNodeWithText("Обычное").performClick().assertIsSelected()
        compose.onNodeWithText("Экономия").performClick().assertIsSelected()
        setSlider("Длительность плавного перехода", 5f)
        compose.onNodeWithTag("crossfade-seconds").assertTextEquals("5 сек")
        compose.runOnIdle { assertEquals(5, settings.value.crossfadeSeconds) }
        setSlider("Длительность плавного перехода", 0f)
        compose.onNodeWithText("Продолжать музыку").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithText("Следовать тексту песни").performScrollTo().performClick().assertIsOff()
        compose.runOnIdle {
            assertEquals("dataSaver", settings.value.quality)
            assertEquals(0, settings.value.crossfadeSeconds)
            assertTrue(settings.value.autoplay)
            assertFalse(follow.value)
        }
    }

    @Test fun brandedBandsUseTheDeviceRangeAndSupportTouchAndAccessibility() {
        val settings = mutableStateOf(AudioSettings(eqEnabled = true))
        val previews = mutableListOf<Pair<Int, Float>>()
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    AudioOutputSettingsControls(settings.value, { transform -> settings.value = transform(settings.value).normalized() },
                        AudioRuntimeStatus(sessionActive = true, eqSupported = true, bassSupported = true,
                            bandMinDb = -6f, bandMaxDb = 8f, bandCentersHz = listOf(50, 200, 1_000)),
                        failure = null, onPreviewBand = { index, gain -> previews += index to gain },
                        onSaveBand = { index, gain -> settings.value = settings.value.withEqualizerBand(index, gain) }, onCancelPreview = {})
                }
            }
        }
        val band = compose.onNodeWithContentDescription("Полоса эквалайзера 60 герц").performScrollTo().assertIsDisplayed()
        assertEquals(-6f..8f, band.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].range)
        band.performSemanticsAction(SemanticsActions.SetProgress) { change -> assertTrue(change(5f)) }
        compose.runOnIdle {
            assertEquals(0 to 5f, previews.last())
            assertEquals(5f, settings.value.bandGainsDb[0], .01f)
            assertEquals(EqualizerPreset.CUSTOM, settings.value.equalizerPreset)
        }

        band.performTouchInput { swipe(center, bottomCenter) }
        compose.runOnIdle { assertTrue(settings.value.bandGainsDb[0] < 5f) }
        compose.onNodeWithText("Вокал").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Ползунки задают кривую для полос аудиовыхода 50 Гц, 200 Гц, 1 кГц.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Усиление баса").performScrollTo().performClick().assertIsOn()
        compose.onNodeWithContentDescription("Пространственный звук").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(EqualizerPreset.VOCAL, settings.value.equalizerPreset)
            assertEquals(listOf(-2f, 0f, 4f, 3f, 0f), settings.value.bandGainsDb)
            assertTrue(settings.value.bassEnabled)
            assertFalse(settings.value.virtualizerEnabled)
        }
    }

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
        compose.onNodeWithText("128 МБ").performScrollTo().assertIsDisplayed().performClick().assertIsSelected()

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

    @Test fun touchingTheCacheChoicePersistsItAfterTheStoreReopens() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "audio-control-${UUID.randomUUID()}.preferences_pb")
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val store = store(file, scope)
            compose.setContent {
                val settings by store.settings.collectAsState(AudioSettings())
                val writes = rememberCoroutineScope()
                NeDotifyTheme(true) {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        AudioSettingsControls(settings, { transform -> writes.launch { store.update(transform) } })
                    }
                }
            }
            compose.onNodeWithText("128 МБ").performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(timeoutMillis = 10_000) { store.cacheLimit.value.megabytes == 128 }
            compose.onNodeWithText("128 МБ").assertIsSelected()
            runBlocking {
                assertEquals(128, withTimeout(5_000) { store.settings.first().cacheLimitMb })
                job.cancelAndJoin()
                val reopened = SupervisorJob()
                try {
                    assertEquals(128, withTimeout(5_000) {
                        store(file, CoroutineScope(reopened + Dispatchers.IO)).cacheLimitMb()
                    })
                } finally { reopened.cancelAndJoin() }
            }
        } finally {
            runBlocking { job.cancelAndJoin() }
            file.delete()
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

    @Test fun playbackAndAudioRenderCleanlyInLightThemeAtNarrowWidthAndLargeFont() {
        val settings = mutableStateOf(AudioSettings(eqEnabled = true, crossfadeSeconds = 6, bassEnabled = true))
        val follow = mutableStateOf(true)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.4f)) {
                NeDotifyTheme(false, uiStyle = UiStyle.Branded) {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        PlaybackSettingsControls(settings.value, { transform -> settings.value = transform(settings.value) },
                            follow.value, { follow.value = it }, failure = null)
                        AudioOutputSettingsControls(
                            settings.value,
                            { transform -> settings.value = transform(settings.value).normalized() },
                            AudioRuntimeStatus(sessionActive = true, eqSupported = true, bassSupported = true, virtualizerSupported = false),
                            failure = null,
                            onPreviewBand = { _, _ -> },
                            onSaveBand = { _, _ -> },
                            onCancelPreview = {},
                        )
                    }
                }
            }
        }
        compose.onNodeWithTag("crossfade-seconds").performScrollTo().assertTextEquals("6 сек")
        compose.onNodeWithText("Ровно").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Бас").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Вокал").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Усиление баса").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Пространственный звук").performScrollTo().assertIsDisplayed()
    }

    private fun setSlider(label: String, value: Float) {
        compose.onNodeWithContentDescription(label).performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress -> assertTrue(setProgress(value)) }
    }

    private fun store(file: File, scope: CoroutineScope): AudioSettingsStore = AudioSettingsStore(
        PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }), PreferenceResets(), scope,
    )
}
