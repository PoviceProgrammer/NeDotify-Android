package ru.nedotify.app.data

import androidx.room.Embedded
import androidx.room.Relation
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

enum class ReportPeriod { WEEK, MONTH, ALL }

data class DailyListening(val date: LocalDate, val listenedMs: Long)
data class RankedTrack(@Embedded val track: Track, val listenedMs: Long, val sessions: Int)
data class RankedArtist(val name: String, val listenedMs: Long, val sessions: Int)
data class HistoryItem(
    @Embedded val session: ListeningSession,
    @Relation(parentColumn = "trackId", entityColumn = "id") val track: Track?,
)
data class ListeningReport(
    val totalMs: Long,
    val sessions: Int,
    val completedSessions: Int,
    val uniqueTracks: Int,
    val previousMs: Long?,
    val changePercent: Double?,
    val daily: List<DailyListening>,
    val topTracks: List<RankedTrack>,
    val topArtists: List<RankedArtist>,
    val history: List<HistoryItem>,
)

/** SQL projections contain aggregates, rather than every track or every history checkpoint. */
data class ReportTotals(val totalMs: Long, val sessions: Int, val completedSessions: Int, val uniqueTracks: Int)
data class ListeningSummary(val totalMs: Long, val uniqueTracks: Int, val uniqueArtists: Int)
data class ReportDaySum(val epochDay: Long, val listenedMs: Long)
data class ReportSnapshot(
    val totals: ReportTotals,
    val previousMs: Long?,
    val days: List<ReportDaySum>,
    val topTracks: List<RankedTrack>,
    val topArtists: List<RankedArtist>,
    val history: List<HistoryItem>,
)

data class ReportDay(val date: LocalDate, val startInclusive: Long)
data class ReportWindow(
    val startInclusive: Long,
    val endInclusive: Long,
    val previousStartInclusive: Long?,
    val previousEndInclusive: Long?,
    val days: List<ReportDay>,
) {
    fun includes(session: ListeningSession): Boolean =
        session.listenedMs > 0 && session.startedAt in startInclusive..endInclusive

    /**
     * SQLite on API 26 cannot apply an arbitrary IANA time zone. Bind explicit local-midnight
     * boundaries instead; even 365 days require fewer than SQLite's 999 bind parameters.
     * Whole sessions are attributed to their start day. Pauses and midnight crossings cannot
     * be reconstructed from a single measured session total, so no synthetic timeline is made.
     */
    fun dailyQuery(): SupportSQLiteQuery {
        val arguments = mutableListOf<Any>()
        val cases = days.asReversed().dropLast(1).joinToString(" ") { day ->
            arguments.add(day.startInclusive)
            arguments.add(day.date.toEpochDay())
            "WHEN startedAt >= ? THEN ?"
        }
        arguments.add(days.first().date.toEpochDay())
        arguments.add(days.first().startInclusive)
        arguments.add(endInclusive)
        return SimpleSQLiteQuery(
            "SELECT CASE $cases ELSE ? END AS epochDay, SUM(listenedMs) AS listenedMs " +
                "FROM history WHERE startedAt >= ? AND startedAt <= ? AND listenedMs > 0 " +
                "GROUP BY epochDay ORDER BY epochDay",
            arguments.toTypedArray(),
        )
    }
}

object ReportCalendar {
    fun window(period: ReportPeriod, now: Long, zone: ZoneId): ReportWindow {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dayCount = when (period) {
            ReportPeriod.WEEK -> 7
            ReportPeriod.MONTH -> 30
            // The all-time headline covers all history; its chart is intentionally bounded.
            ReportPeriod.ALL -> 365
        }
        val firstDate = today.minusDays((dayCount - 1).toLong())
        val days = List(dayCount) { index ->
            val date = firstDate.plusDays(index.toLong())
            ReportDay(date, midnight(date, zone))
        }
        val start = if (period == ReportPeriod.ALL) Long.MIN_VALUE else days.first().startInclusive
        // Compare equal elapsed exposure. Today is partial, so N complete previous days
        // systematically understated an unchanged habit until the evening.
        val previousEnd=if(period==ReportPeriod.ALL || start==Long.MIN_VALUE)null else start-1
        val previousStart=previousEnd?.let { end->
            val elapsed=(now-start).coerceAtLeast(0)
            if(end<Long.MIN_VALUE+elapsed)Long.MIN_VALUE else end-elapsed
        }
        return ReportWindow(
            startInclusive = start,
            endInclusive = now,
            previousStartInclusive = previousStart,
            previousEndInclusive = previousEnd,
            days = days,
        )
    }

    internal fun yearWindow(year: Int, now: Long, zone: ZoneId): ReportWindow {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        require(year <= today.year)
        val first = LocalDate.of(year, 1, 1)
        val last = minOf(first.plusYears(1).minusDays(1), today)
        return calendarWindow(first, last, today, now, zone)
    }

    internal fun monthWindow(month: YearMonth, now: Long, zone: ZoneId): ReportWindow {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        require(month <= YearMonth.from(today))
        return calendarWindow(month.atDay(1), minOf(month.atEndOfMonth(), today), today, now, zone)
    }

    private fun calendarWindow(first: LocalDate, last: LocalDate, today: LocalDate, now: Long, zone: ZoneId): ReportWindow {
        val days = List(ChronoUnit.DAYS.between(first, last).toInt() + 1) { offset ->
            val date = first.plusDays(offset.toLong())
            ReportDay(date, midnight(date, zone))
        }
        val end = if (last == today) now else midnight(last.plusDays(1), zone) - 1
        return ReportWindow(days.first().startInclusive, end, null, null, days)
    }

    private fun midnight(date: LocalDate, zone: ZoneId): Long {
        val instant = date.atStartOfDay(zone).toInstant()
        return try { instant.toEpochMilli() } catch (_: ArithmeticException) {
            if (instant.isBefore(Instant.EPOCH)) Long.MIN_VALUE else Long.MAX_VALUE
        }
    }

    fun percentage(currentMs: Long, previousMs: Long?): Double? =
        if (previousMs == null || previousMs <= 0) null
        else ((currentMs.toDouble() - previousMs.toDouble()) / previousMs.toDouble()) * 100.0

    fun report(window: ReportWindow, snapshot: ReportSnapshot): ListeningReport {
        return ListeningReport(
            totalMs = snapshot.totals.totalMs,
            sessions = snapshot.totals.sessions,
            completedSessions = snapshot.totals.completedSessions,
            uniqueTracks = snapshot.totals.uniqueTracks,
            previousMs = snapshot.previousMs,
            changePercent = percentage(snapshot.totals.totalMs, snapshot.previousMs),
            daily = dailyListening(window, snapshot.days),
            topTracks = snapshot.topTracks,
            topArtists = snapshot.topArtists,
            history = snapshot.history.filter { window.includes(it.session) },
        )
    }

    internal fun dailyListening(window: ReportWindow, sums: List<ReportDaySum>): List<DailyListening> {
        val measuredDays = sums.associate { it.epochDay to it.listenedMs }
        return window.days.map { DailyListening(it.date, measuredDays[it.date.toEpochDay()] ?: 0) }
    }
}

class ListeningReports(private val dao: LibraryDao) {
    internal fun observeYear(year: Int?, zone: ZoneId, evaluationNow: () -> Long): Flow<AnnualListeningReport> =
        observeRecap { dao.annualReport(year, evaluationNow(), zone) }

    internal fun observeMonth(month: YearMonth?, zone: ZoneId, evaluationNow: () -> Long): Flow<MonthlyListeningReport> =
        observeRecap { dao.monthlyReport(month, evaluationNow(), zone) }

    private fun <T> observeRecap(snapshot: suspend () -> T): Flow<T> =
        dao.observeReportChanges(SimpleSQLiteQuery("SELECT 1"))
            .conflate()
            .map { snapshot() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeSummary(): Flow<ListeningSummary> =
        dao.observeReportChanges(SimpleSQLiteQuery("SELECT 1"))
            .mapLatest { dao.listeningSummary(System.currentTimeMillis()) }
            .flowOn(Dispatchers.IO)

    /**
     * Fixed historical snapshots retain [now] by default. A live report supplies [evaluationNow]
     * so every Room invalidation includes listening since the subscription began. The UI only
     * needs to restart for a different local date or zone. Each snapshot remains transactional.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observe(period: ReportPeriod, now: Long, zone: ZoneId = ZoneId.systemDefault(),evaluationNow:()->Long={now}): Flow<ListeningReport> {
        return dao.observeReportChanges(SimpleSQLiteQuery("SELECT 1"))
            .mapLatest {
                val window=ReportCalendar.window(period,evaluationNow(),zone)
                ReportCalendar.report(window,dao.reportSnapshot(window))
            }
            .flowOn(Dispatchers.IO)
    }
}
