package ru.nedotify.app.ui

import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import ru.nedotify.app.data.MonthlyListeningReport
import ru.nedotify.app.ui.state.ProfileViewModel
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.controls.BrandedButton
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

@Composable
internal fun MonthlyListeningScreen(model: ProfileViewModel) {
    val state by model.monthlyReport.collectAsStateWithLifecycle()
    MonthlyListeningContent(state, model::selectRecapMonth, model::retryMonthlyReport)
}

@Composable
internal fun MonthlyListeningContent(state: MonthlyReportState, onMonth: (YearMonth) -> Unit, onRetry: () -> Unit) {
    val report = state.report
    val month = report?.month ?: state.requestedMonth
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(bottom = chromeBottomPadding()),
    ) {
        if (month != null) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandedOutlinedButton({ pickerOpen = true }, enabled = report != null) {
                    Text(month.recapLabel())
                    Spacer(Modifier.width(6.dp))
                    AnimatedIcon(AppIcons.Chevron, null, Modifier.size(16.dp))
                }
                if (report != null && report.month == report.currentMonth) {
                    Text("Месяц ещё идёт", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (report != null && report.totals.sessions > 0 && !state.failed) {
            key(report.month) { MonthlyRecapPages(report, Modifier.weight(1f)) }
        } else {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(20.dp)) {
                when {
                    state.failed -> EmptyState("Итоги недоступны", "Не удалось прочитать историю прослушиваний.", "Повторить", onRetry)
                    report == null -> RecapCard {
                        BrandedLinearProgress(null, Modifier.fillMaxWidth())
                        Text("Считаем итоги…")
                    }
                    else -> EmptyState("За этот месяц нет сохранённых прослушиваний",
                        "Итоги появятся, когда в истории за этот месяц будет измеренное время.")
                }
            }
        }
    }
    if (pickerOpen && report != null) {
        val dismiss = { pickerOpen = false }
        val current = report.currentMonth
        val monthCount = ChronoUnit.MONTHS.between(report.firstAvailableMonth, current).toInt() + 1
        val pickerState = rememberLazyListState(ChronoUnit.MONTHS.between(report.month, current).toInt())
        LiquidAlertDialog(onDismissRequest = dismiss, title = { Text("Выберите месяц") }, text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp).selectableGroup(), state = pickerState) {
                items(monthCount) { index ->
                    val choice = current.minusMonths(index.toLong())
                    Text(choice.recapLabel(), Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = choice == report.month, role = Role.RadioButton, onClick = {
                            onMonth(choice)
                            dismiss()
                        }).padding(horizontal = 12.dp, vertical = 13.dp),
                        color = if (choice == report.month) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }, confirmButton = { WindowAction(dismiss, closeOnClick = true) { Text("Закрыть") } })
    }
}

private enum class RecapSection(val title: String) {
    Overview("Месяц в музыке"),
    Activity("Активность по дням"),
    Tracks("Топ треков"),
    Artists("Топ исполнителей"),
}

@Composable
private fun MonthlyRecapPages(report: MonthlyListeningReport, modifier: Modifier) {
    val sections = remember(report.topTracks.isNotEmpty(), report.topArtists.isNotEmpty()) {
        buildList {
            add(RecapSection.Overview)
            add(RecapSection.Activity)
            if (report.topTracks.isNotEmpty()) add(RecapSection.Tracks)
            if (report.topArtists.isNotEmpty()) add(RecapSection.Artists)
        }
    }
    val pager = rememberPagerState { sections.size }
    val scope = rememberCoroutineScope()
    val reduced = LocalReduceMotion.current
    val colors = MaterialTheme.colorScheme
    fun openPage(index: Int) {
        scope.launch {
            if (reduced) pager.scrollToPage(index)
            else pager.animateScrollToPage(index)
        }
    }

    Column(modifier) {
        val selected = pager.currentPage.coerceIn(sections.indices)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)
                .semantics { stateDescription = "Раздел ${selected + 1} из ${sections.size}" },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            sections.forEachIndexed { index, _ ->
                Box(Modifier.weight(1f).height(4.dp).background(
                    if (index <= selected) colors.primary else colors.outlineVariant, CircleShape,
                ))
            }
        }
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().weight(1f).testTag("monthly-recap-pages"),
            key = { sections[it] },
            userScrollEnabled = true,
            verticalAlignment = Alignment.Top,
            flingBehavior = PagerDefaults.flingBehavior(
                state = pager,
                snapAnimationSpec = if (reduced) snap() else BrandedMotion.runner(),
            ),
        ) { index ->
            val section = sections[index]
            val motion = if (reduced) Modifier else Modifier.graphicsLayer {
                val distance = kotlin.math.abs(pager.currentPage - index + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                alpha = 1f - .35f * distance
                scaleX = 1f - .04f * distance
                scaleY = scaleX
            }
            val shape = RoundedCornerShape(24.dp)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)
                    .then(motion),
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.linearGradient(listOf(colors.primary.copy(alpha = .14f), colors.surfaceContainer)), shape)
                        .border(1.dp, colors.outlineVariant, shape).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(section.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    when (section) {
                        RecapSection.Overview -> {
                            Text(monthlyListeningTime(report.totals.totalMs), style = MaterialTheme.typography.displaySmall,
                                color = colors.primary, fontWeight = FontWeight.Bold)
                            Text("Время прослушивания", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            RecapMetrics(report.totals, report.activeDays)
                        }
                        RecapSection.Activity -> ListeningChart(report.daily, maxDays = 31, showLabel = false)
                        RecapSection.Tracks -> RecapTrackRows(report.topTracks)
                        RecapSection.Artists -> RecapArtistRows(report.topArtists)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BrandedOutlinedButton({ openPage(selected - 1) }, Modifier.weight(1f), enabled = selected > 0) { Text("Назад") }
            BrandedButton({ openPage(selected + 1) }, Modifier.weight(1f), enabled = selected < sections.lastIndex) { Text("Далее") }
        }
    }
}

private val recapLocale = Locale.forLanguageTag("ru")
private val recapMonthFormat = DateTimeFormatter.ofPattern("LLLL yyyy", recapLocale)
private fun YearMonth.recapLabel() = format(recapMonthFormat).replaceFirstChar { it.titlecase(recapLocale) }
