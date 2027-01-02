package ru.nedotify.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.ui.style.UiStyle

class WindowMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun dialogActionWaitsForExit() {
        val open = mutableStateOf(true)
        var calls = 0
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                if (open.value) LiquidAlertDialog(
                    onDismissRequest = { open.value = false },
                    title = { Text("Сортировка") },
                    confirmButton = {
                        WindowAction({ calls++; open.value = false }, closeOnClick = true) { Text("Готово") }
                    },
                )
            }
        }
        compose.onNodeWithText("Готово").assertExists()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Готово").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Сортировка").assertExists()
        compose.runOnIdle { assertEquals(0, calls) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Сортировка").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    @Test fun popupStaysComposedWhileClosing() {
        val open = mutableStateOf(true)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                Box {
                    LiquidMenu(open.value, { open.value = false }) {
                        LiquidMenuAction("Выше", { open.value = false })
                    }
                }
            }
        }
        compose.onNodeWithText("Выше").assertExists()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Выше").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Выше").assertExists()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Выше").assertDoesNotExist()
    }

    @Test fun reducedMotionClosesImmediately() {
        val open = mutableStateOf(true)
        compose.setContent {
            NeDotifyTheme(true, uiStyle = UiStyle.Branded) {
                CompositionLocalProvider(LocalReduceMotion provides true) {
                    if (open.value) LiquidAlertDialog(
                        onDismissRequest = { open.value = false },
                        confirmButton = {
                            WindowAction({ open.value = false }, closeOnClick = true) { Text("Закрыть") }
                        },
                    )
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Закрыть").performClick()
        compose.runOnIdle { assertEquals(false, open.value) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Закрыть").assertDoesNotExist()
    }
}
