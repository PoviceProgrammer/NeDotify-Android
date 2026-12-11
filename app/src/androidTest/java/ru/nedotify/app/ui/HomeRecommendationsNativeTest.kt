package ru.nedotify.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.Track
import ru.nedotify.app.ui.style.UiStyle

class HomeRecommendationsNativeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun classicChartPlaysTheDisplayedQueue() = verifyChart(UiStyle.Classic)
    @Test fun brandedChartPlaysTheDisplayedQueue() = verifyChart(UiStyle.Branded)

    private fun verifyChart(style: UiStyle) {
        val chart = (1..20).map { Track("deezer:$it", "Song $it", "Artist $it", source = "deezer", sourceId = "$it") }
        val state = LiquidHomeState(null, emptyList(), emptyList(), emptyList(), emptyLibrary = true,
            recommendations = chart, recommendationTitle = "Популярное", recommendationDescription = "Треки из чарта Deezer")
        var played = emptyList<Track>()
        val actions = LiquidHomeActions({ track, queue -> assertEquals(chart.first(), track); played = queue }, {}, {}, {}, {}, {})
        compose.setContent {
            NeDotifyTheme(true, accent = "cyan", dynamicColors = false, uiStyle = style) {
                if (style == UiStyle.Branded) {
                    BrandedHomeContent(state, actions, libraryLoaded = true, playlistOwner = "", onShuffleFavorites = {}, trackRow = {})
                } else LiquidHomeContent(state, actions)
            }
        }
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("Найти музыку")))
            .performScrollToKey("discovery-mixes")
        compose.onNode(hasText("Популярное") and hasClickAction()).performClick()
        compose.onNodeWithText("На основе вашего вкуса").assertDoesNotExist()
        compose.runOnIdle { assertEquals(chart, played) }
    }
}
