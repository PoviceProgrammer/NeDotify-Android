package ru.nedotify.app.data

import java.time.YearMonth

data class MonthlyListeningReport(
    val month: YearMonth,
    val firstAvailableMonth: YearMonth,
    val currentMonth: YearMonth,
    val totals: ReportTotals,
    val daily: List<DailyListening>,
    val topTracks: List<RankedTrack>,
    val topArtists: List<RankedArtist>,
) {
    val activeDays: Int get() = daily.count { it.listenedMs > 0 }
}
