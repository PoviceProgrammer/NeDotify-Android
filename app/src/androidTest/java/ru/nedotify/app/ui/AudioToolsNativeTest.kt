package ru.nedotify.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.AudioToolsSettings
import ru.nedotify.app.player.PlaybackSleepTimer
import ru.nedotify.app.player.SleepSelection

class AudioToolsNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tabsExposeTheControlsAndCommitChanges() {
        val tools = mutableStateOf(AudioToolsSettings())
        compose.setContent {
            NeDotifyTheme(true) {
                LyricsAudioToolsContent(tools.value, null, true, true, {}, { tools.value = it(tools.value) },
                    Modifier.fillMaxWidth().heightIn(max = 620.dp))
            }
        }
        fun setSlider(name: String, value: Float) {
            compose.onNodeWithContentDescription(name).performScrollTo()
                .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        }
        setSlider("Скорость без изменения тона", 1.5f)
        compose.runOnIdle { assertEquals(1.5f, tools.value.speed, .01f) }
        compose.onNodeWithText("0.75×").performClick()
        compose.runOnIdle { assertEquals(.75f, tools.value.speed, .01f) }
        setSlider("Высота тона", 12f)
        compose.runOnIdle { assertEquals(2f, tools.value.playbackRate, .01f) }
        compose.onNodeWithText("Эффекты").performClick()
        setSlider("Эхо", .6f)
        compose.runOnIdle { assertEquals(.6f, tools.value.echo, .01f) }
        compose.onNodeWithText("Усилитель").performClick()
        compose.onNodeWithContentDescription("Улучшение звука").performClick()
        compose.onNodeWithText("Dynamic Depth").performScrollTo().performClick()
        compose.onNodeWithText("Эквалайзер").performClick()
        compose.onNodeWithContentDescription("Пресет эквалайзера").performClick()
        compose.onNodeWithText("Бас").performClick()
        compose.runOnIdle { assertEquals(6f, tools.value.equalizer.first(), .01f) }
        setSlider("16000 Гц", 4f)
        compose.runOnIdle { assertEquals(4f, tools.value.equalizer.last(), .01f) }
        compose.onNodeWithContentDescription("500 Гц").performScrollTo().performTouchInput {
            swipeUp(startY = height * .5f, endY = height * .2f)
        }
        compose.runOnIdle { assertTrue(tools.value.equalizer[4] > 0f) }
        compose.onNodeWithText("Сбросить").performClick()
        compose.runOnIdle {
            assertEquals(AudioToolsSettings().equalizer, tools.value.equalizer)
            assertEquals(.6f, tools.value.echo, .01f)
        }
        try {
            compose.onNodeWithContentDescription("Таймер сна").performClick()
            compose.onNodeWithText("00:00").assertIsDisplayed()
            val stopTimer = compose.onNodeWithText("Выключить таймер")
            val panelBottom = compose.onNodeWithTag("lyrics-audio-tools").fetchSemanticsNode().boundsInRoot.bottom
            val buttonBottom = stopTimer.fetchSemanticsNode().boundsInRoot.bottom
            assertTrue("Only bottom padding should follow the last timer button",
                panelBottom - buttonBottom <= with(compose.density) { 16.dp.toPx() })
            compose.onNodeWithText("15 мин").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(15, (PlaybackSleepTimer.state.value as SleepSelection.Deadline).minutes) }
            compose.onNodeWithText("До конца трека").performScrollTo().assertIsEnabled().performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(SleepSelection.TrackEnd, PlaybackSleepTimer.state.value) }
            stopTimer.performScrollTo().performClick()
            compose.onNodeWithText("Таймер не установлен").performScrollTo().assertIsDisplayed()
        } finally { PlaybackSleepTimer.cancel() }
    }
}
