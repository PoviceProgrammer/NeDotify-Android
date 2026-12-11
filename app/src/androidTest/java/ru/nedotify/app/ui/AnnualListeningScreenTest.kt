package ru.nedotify.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import java.time.Instant
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.ReportCalendar
import ru.nedotify.app.data.ReportDaySum
import ru.nedotify.app.data.ReportTotals
import ru.nedotify.app.data.annualListeningReport

class AnnualListeningScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun yearSelectionClearsOldTotalsAndShowsEmptyHistoryForSelectedYear() {
        val state = mutableStateOf(AnnualReportState(report = report(2026)))
        compose.setContent {
            CompositionLocalProvider(LocalGlass provides false) {
                MaterialTheme {
                    AnnualListeningContent(state.value, { state.value = AnnualReportState(requestedYear = it) }, {})
                }
            }
        }
        compose.onNodeWithText("Год · 2026").performClick()
        compose.onNodeWithText("2025").performClick()
        compose.onNodeWithText("Год · 2025").assertExists()
        compose.onNodeWithText("Считаем итоги…").assertExists()
        compose.onNodeWithText("Время прослушивания").assertDoesNotExist()
        compose.runOnIdle { state.value = AnnualReportState(2025, report(2025)) }
        compose.onNodeWithText("За этот год нет сохранённых прослушиваний").assertExists()
    }

    @Test fun monthDetailUsesCalendarStatusAndLargeTextShowsEquivalentList() {
        val largeText = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalGlass provides false,
                LocalDensity provides Density(density.density, if (largeText.value) 1.8f else 1f)) {
                MaterialTheme { AnnualListeningContent(AnnualReportState(report = report(2026)), {}, {}) }
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        compose.onNodeWithContentDescription("Февраль. 2 мин · 1 день").performScrollTo().performClick()
        compose.onNodeWithText("Февраль").assertExists()
        compose.onNodeWithText("2 мин · 1 день").assertExists()
        compose.runOnIdle { largeText.value = true }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        compose.onNodeWithText("Апрель").assertExists()
        compose.onAllNodesWithText("Ещё не наступил").onFirst().assertExists()
    }

    private fun report(year: Int): ru.nedotify.app.data.AnnualListeningReport {
        val now = Instant.parse("2026-03-08T10:00:00Z").toEpochMilli()
        val window = ReportCalendar.yearWindow(year, now, ZoneId.of("UTC"))
        val days = if (year == 2026) listOf(ReportDaySum(window.days[31].date.toEpochDay(), 120_000L)) else emptyList()
        val totals = ReportTotals(days.sumOf { it.listenedMs }, days.size, 0, days.size)
        return annualListeningReport(2025..2026, window, totals, days, emptyList(), emptyList())
    }
}
