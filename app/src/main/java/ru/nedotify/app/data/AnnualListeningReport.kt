package ru.nedotify.app.data

import java.time.LocalDate
import java.time.Month
import java.time.temporal.ChronoUnit

data class ListeningMonth(val month: Month, val listenedMs: Long, val activeDays: Int, val status: MonthStatus)

enum class MonthStatus { COMPLETE, IN_PROGRESS, FUTURE }

data class ListeningStreak(val firstDay: LocalDate, val lastDay: LocalDate) {
    val days: Int get() = ChronoUnit.DAYS.between(firstDay, lastDay).toInt() + 1
}

data class AnnualListeningReport(
    val availableYears: IntRange,
    val firstDay: LocalDate,
    val lastDay: LocalDate,
    val totals: ReportTotals,
    val months: List<ListeningMonth>,
    val longestStreak: ListeningStreak?,
    val topTracks: List<RankedTrack>,
    val topArtists: List<RankedArtist>,
) {
    val year: Int get() = firstDay.year
    val activeDays: Int get() = months.sumOf(ListeningMonth::activeDays)
    val peakMonth: ListeningMonth? get() = months.maxByOrNull { it.listenedMs }?.takeIf { it.listenedMs > 0 }
}

internal fun annualListeningReport(
    availableYears: IntRange,
    window: ReportWindow,
    totals: ReportTotals,
    daySums: List<ReportDaySum>,
    tracks: List<RankedTrack>,
    artists: List<RankedArtist>,
): AnnualListeningReport {
    val firstDay = window.days.first().date
    val lastDay = window.days.last().date
    val activeDates = ReportCalendar.dailyListening(window, daySums).filter { it.listenedMs > 0 }
    val datesByMonth = activeDates.groupBy { it.date.month }
    val months = Month.values().map { month ->
        val days = datesByMonth[month].orEmpty()
        val status = when {
            month > lastDay.month -> MonthStatus.FUTURE
            month == lastDay.month && firstDay.year == availableYears.last -> MonthStatus.IN_PROGRESS
            else -> MonthStatus.COMPLETE
        }
        ListeningMonth(month, days.sumOf { it.listenedMs }, days.size, status)
    }
    var longest: ListeningStreak? = null
    var runStart = firstDay
    var previous: LocalDate? = null
    for (day in activeDates) {
        if (previous?.plusDays(1) != day.date) runStart = day.date
        val streak = ListeningStreak(runStart, day.date)
        if (streak.days > (longest?.days ?: 0)) longest = streak
        previous = day.date
    }
    return AnnualListeningReport(availableYears, firstDay, lastDay, totals, months, longest, tracks.take(5), artists.take(5))
}
