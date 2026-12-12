package ru.nedotify.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SearchHistoryClearDialogTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun clearingHistoryOnTheLandingAsksForConfirmation() {
        var cleared = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides true) {
                NeDotifyTheme(dark = true) {
                    Box(Modifier.size(320.dp, 560.dp)) {
                        LiquidSearchContent(
                            LiquidSearchState(query = "", history = listOf("ocean", "night drive")),
                            LiquidSearchActions({}, {}, { cleared++ }, {}, { _, _ -> }),
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Очистить").assertIsDisplayed().performClick()
        compose.onNodeWithText("Очистить историю поиска?").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, cleared) }

        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithText("Очистить историю поиска?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, cleared) }

        compose.onNodeWithText("Очистить").performClick()
        compose.onNodeWithText("Очистить историю поиска?").assertIsDisplayed()
        // The dialog's confirm button is the last "Очистить" node (after the heading action).
        compose.onAllNodesWithText("Очистить").onLast().performClick()
        compose.onNodeWithText("Очистить историю поиска?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, cleared) }
    }
}
