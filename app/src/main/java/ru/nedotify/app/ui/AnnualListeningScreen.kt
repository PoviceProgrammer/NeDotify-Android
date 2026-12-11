package ru.nedotify.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.nedotify.app.data.AnnualListeningReport
import ru.nedotify.app.data.ListeningMonth
import ru.nedotify.app.data.MonthStatus
import ru.nedotify.app.data.RankedArtist
import ru.nedotify.app.data.RankedTrack
import ru.nedotify.app.data.ReportTotals
import ru.nedotify.app.ui.state.ProfileViewModel
import ru.nedotify.app.ui.style.controls.BrandedLinearProgress
import ru.nedotify.app.ui.style.controls.BrandedOutlinedButton
import ru.nedotify.app.ui.style.controls.BrandedTextButton
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

@Composable
internal fun AnnualListeningScreen(model: ProfileViewModel) {
    val state by model.annualReport.collectAsStateWithLifecycle()
    AnnualListeningContent(state, model::selectAnnualYear, model::retryAnnualReport)
}

@Composable
internal fun AnnualListeningContent(state: AnnualReportState, onYear: (Int) -> Unit, onRetry: () -> Unit) {
    val report = state.report
    var knownYears by remember { mutableStateOf<IntRange?>(null) }
    if (report != null) SideEffect { knownYears = report.availableYears }
    val years = report?.availableYears ?: knownYears
    val year = report?.year ?: state.requestedYear ?: years?.last
    var yearPickerOpen by rememberSaveable { mutableStateOf(false) }
    var rulesOpen by rememberSaveable { mutableStateOf(false) }
    val date = annualDateFormat
    LazyColumn(
        Modifier.fillMaxSize().padding(bottom = chromeBottomPadding()),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (year != null) item(key = "period") {
            RecapCard {
                BrandedOutlinedButton({ yearPickerOpen = true }, enabled = years != null) {
                    Text("Год · $year")
                    Spacer(Modifier.width(6.dp))
                    AnimatedIcon(AppIcons.Chevron, null, Modifier.size(16.dp))
                }
                if (report != null) {
                    Text("${date.format(report.firstDay)} — ${date.format(report.lastDay)} ${report.year}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        when {
            state.failed -> item(key = "error") {
                RecapCard { EmptyState("Итоги недоступны", "Не удалось прочитать историю прослушиваний.",
                    "Повторить", onRetry) }
            }
            report == null -> item(key = "loading") {
                RecapCard {
                    BrandedLinearProgress(null, Modifier.fillMaxWidth())
                    Text("Считаем итоги…")
                }
            }
            report.totals.sessions == 0 -> item(key = "empty") {
                RecapCard {
                    EmptyState("За этот год нет сохранённых прослушиваний",
                        "Итоги появятся, когда в истории за этот год будет измеренное время.")
                }
            }
            else -> {
                item(key = "totals") { RecapTotals(report.totals, report.activeDays) }
                item(key = "months") { AnnualMonths(report) }
                item(key = "peaks") {
                    RecapCard {
                        AnnualHeading("Пики активности")
                        report.peakMonth?.let {
                            AnnualMetric("Самый активный месяц", "${it.month.annualName()} · ${listeningTime(it.listenedMs)}")
                        }
                        report.longestStreak?.let {
                            val period = if (it.firstDay == it.lastDay) date.format(it.firstDay)
                                else "${date.format(it.firstDay)} — ${date.format(it.lastDay)}"
                            AnnualMetric("Самая длинная серия", "${dayCount(it.days)} · $period")
                        }
                    }
                }
                recapRankings(report.topTracks, report.topArtists)
            }
        }
        item(key = "rules") {
            BrandedTextButton({ rulesOpen = true }) { Text("Как считаются итоги") }
        }
    }

    if (yearPickerOpen && years != null) {
        val dismiss = { yearPickerOpen = false }
        LiquidAlertDialog(onDismissRequest = dismiss, title = { Text("Выберите год") }, text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp).selectableGroup()) {
                items(years.reversed().toList(), key = { it }) { choice ->
                    Text(choice.toString(), Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = choice == year, role = Role.RadioButton, onClick = {
                            onYear(choice)
                            dismiss()
                        }).padding(horizontal = 12.dp, vertical = 13.dp),
                        color = if (choice == year) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }, confirmButton = { WindowAction(dismiss, closeOnClick = true) { Text("Закрыть") } })
    }
    if (rulesOpen) {
        val dismiss = { rulesOpen = false }
        LiquidAlertDialog(onDismissRequest = dismiss, title = { Text("Как считаются итоги") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Время берётся из сохранённой истории. Паузы, буферизация и перемотка не прибавляют минуты.")
                Text("Каждое прослушивание относится к дате начала по часовому поясу телефона, даже если трек закончился после полуночи.")
                Text("Из резервных копий и импорта учитываются записи с датой и измеренным временем. Общий счётчик запусков трека в итоги не входит.")
                Text("В топе исполнителей совместные подписи учитываются одной строкой. Записи без названия или исполнителя учитываются в общем времени.")
            }
        }, confirmButton = { WindowAction(dismiss, closeOnClick = true) { Text("Закрыть") } })
    }
}

@Composable
internal fun RecapCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().glass(16.dp).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
private fun AnnualHeading(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun RecapTotals(totals: ReportTotals, activeDays: Int, timeLabel: String = listeningTime(totals.totalMs)) {
    RecapCard {
        Text("Время прослушивания", style = MaterialTheme.typography.labelLarge)
        Text(timeLabel.replaceFirstChar { it.titlecase(annualLocale) },
            style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
        RecapMetrics(totals, activeDays)
    }
}

@Composable
internal fun RecapMetrics(totals: ReportTotals, activeDays: Int) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val metrics = listOf("Прослушивания" to totals.sessions, "Уникальные треки" to totals.uniqueTracks,
            "Активные дни" to activeDays, "Завершённые" to totals.completedSessions)
        if (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.5f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                metrics.forEach { (label, value) -> AnnualMetric(label, value.toString()) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                metrics.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { (label, value) -> AnnualMetric(label, value.toString(), Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnnualMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun AnnualMonths(report: AnnualListeningReport) {
    var selected by rememberSaveable(report.year) { mutableIntStateOf(report.lastDay.monthValue) }
    val largeText = LocalDensity.current.fontScale >= 1.5f
    var showList by rememberSaveable(report.year) { mutableStateOf(false) }
    RecapCard {
        AnnualHeading("Активность по месяцам")
        if (!largeText) {
            val peak = report.months.maxOf { it.listenedMs }.coerceAtLeast(1)
            val colors = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                report.months.forEach { month ->
                    val active = selected == month.month.value
                    val tint = when {
                        month.status == MonthStatus.FUTURE -> colors.outline.copy(alpha = .35f)
                        month.listenedMs == 0L -> colors.outline
                        else -> colors.primary
                    }
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(6.dp))
                            .background(if (active) colors.surfaceContainerHigh else Color.Transparent)
                            .selectable(active, role = Role.Tab, onClick = { selected = month.month.value })
                            .semantics { contentDescription = month.description() }.padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val height = (month.listenedMs.toDouble() / peak * 96).coerceAtLeast(3.0).dp
                        Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth(.58f).height(height).clip(RoundedCornerShape(3.dp)).background(tint))
                        }
                        Text(month.month.getDisplayName(TextStyle.SHORT_STANDALONE, annualLocale).trimEnd('.'),
                            Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Clip)
                    }
                }
            }
            val month = report.months[selected - 1]
            AnnualMetric(month.title(), month.detail())
            BrandedTextButton({ showList = !showList }) { Text(if (showList) "Скрыть список" else "Все месяцы") }
        }
        if (showList || largeText) {
            report.months.forEach { month -> AnnualMetric(month.title(), month.detail()) }
        }
    }
}

internal fun LazyListScope.recapRankings(tracks: List<RankedTrack>, artists: List<RankedArtist>) {
    if (tracks.isNotEmpty()) item(key = "tracks") {
        RecapCard {
            AnnualHeading("Топ треков")
            RecapTrackRows(tracks)
        }
    }
    if (artists.isNotEmpty()) item(key = "artists") {
        RecapCard {
            AnnualHeading("Топ исполнителей")
            RecapArtistRows(artists)
        }
    }
}

@Composable
internal fun RecapTrackRows(tracks: List<RankedTrack>) {
    tracks.forEachIndexed { index, ranked ->
        AnnualRank(index + 1, ranked.track.title, ranked.listenedMs, ranked.sessions,
            coverUrl = ranked.track.coverUrl, artist = ranked.track.artist)
    }
}

@Composable
internal fun RecapArtistRows(artists: List<RankedArtist>) {
    artists.forEachIndexed { index, ranked -> AnnualRank(index + 1, ranked.name, ranked.listenedMs, ranked.sessions) }
}

@Composable
private fun AnnualRank(place: Int, name: String, duration: Long, sessions: Int, coverUrl: String? = null,
    artist: String = "") {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(place.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (coverUrl != null) Cover(coverUrl, Modifier.size(40.dp), cachedOnly = true)
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (artist.isNotBlank()) Text(artist, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall)
            Text("${listeningTime(duration)} · $sessions просл.", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val annualLocale = Locale.forLanguageTag("ru")
private val annualDateFormat = DateTimeFormatter.ofPattern("d MMMM", annualLocale)

private fun Month.annualName() =
    getDisplayName(TextStyle.FULL_STANDALONE, annualLocale).replaceFirstChar { it.titlecase(annualLocale) }

private fun ListeningMonth.title() = month.annualName() + if (status == MonthStatus.IN_PROGRESS) " · неполный месяц" else ""
private fun ListeningMonth.detail() = when (status) {
    MonthStatus.FUTURE -> "Ещё не наступил"
    else -> "${monthlyListeningTime(listenedMs)} · ${dayCount(activeDays)}"
}
private fun ListeningMonth.description() = "${title()}. ${detail()}"

internal fun monthlyListeningTime(ms: Long): String {
    val seconds = ms / 1_000
    val remainder = seconds % 60
    return when {
        ms in 1..999 -> "меньше секунды"
        seconds in 1..59 -> "$seconds с"
        remainder > 0 -> "${listeningTime(ms)} $remainder с"
        else -> listeningTime(ms)
    }
}

private fun dayCount(days: Int): String {
    val unit = when {
        days % 100 in 11..14 -> "дней"
        days % 10 == 1 -> "день"
        days % 10 in 2..4 -> "дня"
        else -> "дней"
    }
    return "$days $unit"
}
