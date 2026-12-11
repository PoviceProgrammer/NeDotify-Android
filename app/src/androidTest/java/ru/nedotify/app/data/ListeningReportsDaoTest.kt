package ru.nedotify.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListeningReportsDaoTest {
    private lateinit var database: LibraryDatabase
    private val now = Instant.parse("2026-10-18T12:00:00Z").toEpochMilli()
    private val zone = ZoneId.of("UTC")
    @Before fun create() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, LibraryDatabase::class.java).build()
    }
    @After fun close() { database.close() }

    @Test fun annualTotalsUseMeasuredSessionsAndUpdateAfterRestoreOrDeletion() = runBlocking {
        val dao = database.library()
        val track = Track("soundcloud:1", "Трек", artist = "Артист", source = "soundcloud", sourceId = "1",
            importedPlayCount = 500)
        val other = track.copy(id = "soundcloud:2", sourceId = "2", artist = " артист ")
        val yearStart = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
        val session = ListeningSession("same", track.id, yearStart, 60_000, false)
        val backup = LibraryBackup("annual-local", now, listOf(track, other), emptyList(), listOf(session, session.copy(
            id = "other", trackId = other.id, listenedMs = 30_000)))
        dao.restoreBackup(backup, "annual-local")
        dao.restoreBackup(backup, "annual-local")
        dao.putSession(session.copy(listenedMs = 90_000, completed = true))
        dao.putSession(ListeningSession("orphan", "missing", yearStart + 1, 10_000, false))
        dao.putSession(ListeningSession("prev", track.id, yearStart - 1, 40_000, false))
        dao.putSession(ListeningSession("zero", track.id, yearStart, 0, true))
        dao.putSession(ListeningSession("future", track.id, now + 1, 900_000, true))

        val reports = ListeningReports(dao)
        val report = reports.observeYear(2025, zone) { now }.first()
        assertEquals(2024..2026, report.availableYears)
        assertEquals(ReportTotals(130_000, 3, 1, 3), report.totals)
        assertEquals(130_000L, report.months.first().listenedMs)
        assertEquals(130_000L, report.months.sumOf { it.listenedMs })
        assertEquals(1, report.activeDays)
        assertEquals(1, report.longestStreak?.days)
        assertEquals(listOf(RankedArtist("Артист", 120_000L, 2)), report.topArtists)
        assertEquals(listOf(track.id, other.id), report.topTracks.map { it.track.id })
        assertEquals(0L, dao.annualReport(null, now, zone).totals.totalMs)
        dao.deleteTrack(track.id)
        assertEquals(40_000L, dao.annualReport(2025, now, zone).totals.totalMs)
        assertEquals(2025..2026, dao.annualReport(2025, now, zone).availableYears)
    }

    @Test fun annualLeapYearKeepsMonthBucketsConsistentOnLargeHistory() = runBlocking {
        val dao = database.library()
        val track = Track("large", "Трек", source = "local")
        dao.put(track)
        val first = Instant.parse("2024-01-01T00:00:00Z").toEpochMilli()
        dao.putSessions(List(20_000) { index ->
            ListeningSession("large-$index", track.id, first + (index % 366) * 86_400_000L, 1_000, false)
        })
        val report = dao.annualReport(2024, now, zone)
        assertEquals(366, report.activeDays)
        assertEquals(366, report.longestStreak?.days)
        assertEquals(report.totals.totalMs, report.months.sumOf { it.listenedMs })
        assertEquals(20_000, report.totals.sessions)
        assertTrue(report.months.all { it.status == MonthStatus.COMPLETE })
    }

    @Test fun monthlyRecapUsesLocalCalendarBoundariesAndKeepsEmptyMonthsEmpty() = runBlocking {
        val dao = database.library()
        val first = Track("month-first", "Первый", artist = "Один", source = "local", importedPlayCount = 100)
        val second = Track("month-second", "Второй", artist = "Другой", source = "local")
        dao.putAll(listOf(first, second))
        val localZone = ZoneId.of("Europe/Moscow")
        val february = YearMonth.of(2024, 2)
        val start = february.atDay(1).atStartOfDay(localZone).toInstant().toEpochMilli()
        val end = february.plusMonths(1).atDay(1).atStartOfDay(localZone).toInstant().toEpochMilli()
        val evaluationTime = end + 86_400_000
        dao.putSessions(listOf(
            ListeningSession("previous-month", first.id, start - 1, 200_000, true),
            ListeningSession("first-day", first.id, start, 21_000, false),
            ListeningSession("leap-day", second.id, end - 1, 45_000, true),
            ListeningSession("next-month", first.id, end, 100_000, true),
            ListeningSession("silent", second.id, start, 0, true),
            ListeningSession("future", second.id, evaluationTime + 1, 900_000, true),
        ))

        val reports = ListeningReports(dao)
        val report = reports.observeMonth(null, localZone) { evaluationTime }.first()
        assertEquals(february, report.month)
        assertEquals(february.minusMonths(1), report.firstAvailableMonth)
        assertEquals(ReportTotals(66_000, 2, 1, 2), report.totals)
        assertEquals(29, report.daily.size)
        assertEquals(45_000L, report.daily.last().listenedMs)
        assertEquals(2, report.activeDays)
        assertEquals(listOf(second.id, first.id), report.topTracks.map { it.track.id })
        assertEquals(listOf("Другой", "Один"), report.topArtists.map { it.name })

        val current = dao.monthlyReport(february.plusMonths(1), evaluationTime, localZone)
        assertEquals(100_000L, current.totals.totalMs)
        assertEquals(2, current.daily.size)
        val emptyApril = february.plusMonths(2)
        val may = emptyApril.plusMonths(1).atDay(1).atStartOfDay(localZone).toInstant().toEpochMilli()
        val empty = dao.monthlyReport(null, may, localZone)
        assertEquals(emptyApril, empty.month)
        assertEquals(0L, empty.totals.totalMs)
        assertTrue(empty.topTracks.isEmpty())
    }

    @Test fun compactSummaryCountsActualListeningAndNormalizesKnownArtists() = runBlocking {
        val dao = database.library()
        val a = Track("artist-a", "Один", artist = "Артист", source = "local")
        val same = a.copy(id = "same-artist", artist = " артист ")
        val other = a.copy(id = "other", artist = "Другой")
        val unknown = a.copy(id = "unknown", artist = "Неизвестный исполнитель")
        dao.putAll(listOf(a, same, other, unknown))
        listOf(
            ListeningSession("first", a.id, now - 1, 1000, true),
            ListeningSession("repeat", a.id, now - 1, 2000, false),
            ListeningSession("same", same.id, now, 3000, false),
            ListeningSession("other", other.id, now, 4000, false),
            ListeningSession("unknown", unknown.id, now, 5000, false),
            ListeningSession("future", a.id, now + 1, 6000, true),
            ListeningSession("zero", "silent", now, 0, true),
        ).forEach { dao.putSession(it) }

        assertEquals(ListeningSummary(15_000, 4, 2), dao.listeningSummary(now))
    }

    @Test fun liveReportIncludesNewSessionsWithoutMinuteResubscriptionButStillExcludesFutureRows()=runBlocking<Unit> {
        val dao=database.library();val track=Track("live-report","Live",source="local")
        dao.put(track)
        val clock=java.util.concurrent.atomic.AtomicLong(now)
        val channel=Channel<ListeningReport>(Channel.UNLIMITED)
        val job=launch {ListeningReports(dao).observe(ReportPeriod.WEEK,now,zone,evaluationNow=clock::get).collect {channel.send(it)}}
        try {
            withTimeout(5000){channel.receive()}
            clock.set(now+60_000)
            dao.putSession(ListeningSession("live-new",track.id,now+30_000,2000,false))
            dao.putSession(ListeningSession("live-future",track.id,now+120_000,9000,false))
            val report=withTimeout(5000) {
                var next=channel.receive()
                while(next.totalMs!=2000L)next=channel.receive()
                next
            }
            assertEquals(listOf("live-new"),report.history.map {it.session.id})
        } finally {job.cancelAndJoin();channel.close()}
    }

    @Test fun measuredAggregationExcludesFutureAndZeroKeepsOrphansAndPeriodBoundaries() = runBlocking {
        val dao = database.library()
        val a = Track("a", "Одинаковое название", artist = "Артист", durationMs = 900_000, source = "local")
        val b = a.copy(id = "b")
        dao.putAll(listOf(a, b))
        val window = ReportCalendar.window(ReportPeriod.WEEK, now, zone)
        listOf(
            ListeningSession("first", a.id, window.startInclusive, 2_000, true),
            ListeningSession("second", b.id, now - 1, 1_000, false),
            ListeningSession("orphan", "gone", now, 500, false),
            ListeningSession("previous", a.id, window.startInclusive - 1, 1_000, true),
            ListeningSession("future", a.id, now + 1, 99_000, true),
            ListeningSession("zero", b.id, now - 2, 0, true),
            ListeningSession("negative", b.id, now - 3, -100, false),
        ).forEach { dao.insertSession(it) }
        val report = ListeningReports(dao).observe(ReportPeriod.WEEK, now, zone).first()
        assertEquals(3_500L, report.totalMs)
        assertEquals(3, report.sessions)
        assertEquals(1, report.completedSessions)
        assertEquals(3, report.uniqueTracks)
        assertEquals(1_000L, report.previousMs)
        assertEquals(250.0, report.changePercent!!, 0.0)
        assertEquals(2_000L, report.daily.first().listenedMs)
        assertEquals(1_500L, report.daily.last().listenedMs)
        assertEquals(listOf("a", "b"), report.topTracks.map { it.track.id })
        assertEquals(RankedArtist("Артист", 3_000, 2), report.topArtists.first())
        assertEquals(listOf("orphan", "second", "first"), report.history.map { it.session.id })
        assertNull(report.history.first().track)
    }

    @Test fun checkpointsAndTrackMetadataUpdateAnAlreadyCollectedReport() = runBlocking<Unit> {
        val dao = database.library()
        val a = Track("a", "До изменения", source = "local")
        dao.put(a)
        val channel = Channel<ListeningReport>(Channel.UNLIMITED)
        val job = launch { ListeningReports(dao).observe(ReportPeriod.WEEK, now, zone).collect { channel.send(it) } }
        suspend fun nextWhere(predicate: (ListeningReport) -> Boolean): ListeningReport = withTimeout(5_000) {
            var report = channel.receive()
            while (!predicate(report)) report = channel.receive()
            report
        }
        try {
            nextWhere { it.totalMs == 0L }
            dao.putSession(ListeningSession("s", "a", now, 1_000, false))
            nextWhere { it.totalMs == 1_000L }
            dao.putSession(ListeningSession("s", "a", now, 2_500, true))
            val updated = nextWhere { it.totalMs == 2_500L }
            assertEquals(1, updated.sessions)
            assertEquals(1, updated.completedSessions)
            dao.put(a.copy(title = "После изменения"))
            nextWhere { it.topTracks.firstOrNull()?.track?.title == "После изменения" }
        } finally { job.cancel(); channel.close() }
    }

    @Test fun allTimeDailyChartUsesZoneBoundariesWithoutDiscardingOlderTotalsAndBoundsHistory() = runBlocking {
        val dao = database.library()
        val zone = ZoneId.of("Europe/Berlin")
        val instant = Instant.parse("2026-03-30T12:00:00Z").toEpochMilli()
        val track = Track("a", "Трек", source = "local")
        dao.put(track)
        val window = ReportCalendar.window(ReportPeriod.ALL, instant, zone)
        dao.putSession(ListeningSession("older", track.id, window.days.first().startInclusive - 1, 7_000, false))
        val march29 = window.days.single { it.date.toString() == "2026-03-29" }.startInclusive
        // 22:30 UTC is March 30 locally: the spring transition day was only 23 hours.
        dao.putSession(ListeningSession("before", track.id, march29 + 22 * 3_600_000L, 3_000, true))
        dao.putSession(ListeningSession("after", track.id, Instant.parse("2026-03-29T22:30:00Z").toEpochMilli(), 2_000, false))
        repeat(110) { dao.putSession(ListeningSession("recent:$it", track.id, instant - it, 1, false)) }
        val report = ListeningReports(dao).observe(ReportPeriod.ALL, instant, zone).first()
        assertEquals(12_110L, report.totalMs)
        assertEquals(5_110L, report.daily.sumOf { it.listenedMs })
        assertEquals(3_000L, report.daily.single { it.date.toString() == "2026-03-29" }.listenedMs)
        assertEquals(2_110L, report.daily.single { it.date.toString() == "2026-03-30" }.listenedMs)
        assertEquals(100, report.history.size)
        assertNull(report.previousMs)
    }
}
