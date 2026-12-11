package ru.nedotify.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import java.time.YearMonth
import org.junit.Rule
import org.junit.Test
import ru.nedotify.app.data.DailyListening
import ru.nedotify.app.data.MonthlyListeningReport
import ru.nedotify.app.data.RankedArtist
import ru.nedotify.app.data.RankedTrack
import ru.nedotify.app.data.ReportTotals
import ru.nedotify.app.data.Track

class MonthlyListeningScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recapSectionsCanBeOpenedWithSwipesAndButtons() {
        val month = YearMonth.of(2024, 2)
        val report = MonthlyListeningReport(
            month, month, month.plusMonths(1), ReportTotals(65_000, 1, 0, 1),
            listOf(DailyListening(month.atDay(29), 65_000)),
            listOf(RankedTrack(Track("test", "Трек месяца", artist = "Soneth", source = "local"), 65_000, 1)),
            listOf(RankedArtist("Soneth", 65_000, 1)),
        )
        compose.setContent {
            MaterialTheme { MonthlyListeningContent(MonthlyReportState(report = report), {}, {}) }
        }
        compose.onNodeWithText("Месяц в музыке").assertIsDisplayed()
        compose.onNodeWithText("Далее").performClick()
        compose.onNodeWithText("Активность по дням").assertIsDisplayed()
        compose.onNodeWithTag("monthly-recap-pages").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Топ треков").assertIsDisplayed()
        compose.onNodeWithText("Далее").performClick()
        compose.onNodeWithText("Топ исполнителей").assertIsDisplayed()
        compose.onNodeWithText("Назад").performClick()
        compose.onNodeWithText("Топ треков").assertIsDisplayed()
    }

    @Test fun pickingAnEmptyMonthReplacesThePreviousRecap() {
        val january = YearMonth.of(2024, 1)
        val february = january.plusMonths(1)
        val march = february.plusMonths(1)
        val state = mutableStateOf(MonthlyReportState(report = MonthlyListeningReport(
            february, january, march, ReportTotals(65_000, 1, 0, 1),
            listOf(DailyListening(february.atDay(29), 65_000)), emptyList(), emptyList(),
        )))
        compose.setContent {
            CompositionLocalProvider(LocalGlass provides false) {
                MaterialTheme {
                    MonthlyListeningContent(state.value, { state.value = MonthlyReportState(requestedMonth = it) }, {})
                }
            }
        }
        compose.onNodeWithText("1 мин 5 с").assertExists()
        compose.onNodeWithText("Февраль 2024").performClick()
        compose.onNodeWithText("Январь 2024").performClick()
        compose.onNodeWithText("Считаем итоги…").assertExists()
        compose.onNodeWithText("1 мин 5 с").assertDoesNotExist()
        compose.runOnIdle {
            state.value = MonthlyReportState(
                january,
                MonthlyListeningReport(january, january, march, ReportTotals(0, 0, 0, 0),
                    emptyList(), emptyList(), emptyList()),
            )
        }
        compose.onNodeWithText("За этот месяц нет сохранённых прослушиваний").assertExists()
    }
}
