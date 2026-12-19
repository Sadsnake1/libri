package libri.core

import libri.core.stats.DayAt
import libri.core.stats.DayStats
import libri.core.stats.ItemTime
import libri.core.stats.Longest
import libri.core.stats.PartTime
import libri.core.stats.PeriodBest
import libri.core.stats.Span
import libri.core.stats.StatsData
import libri.core.stats.StatsKind
import libri.core.stats.Streak
import libri.core.stats.addToDay
import libri.core.stats.dayParts
import libri.core.stats.parseStats
import libri.core.stats.periodRecord
import libri.core.stats.previousName
import libri.core.stats.spanBars
import libri.core.stats.spanKeys
import libri.core.stats.spanNumbers
import libri.core.stats.spanRange
import libri.core.stats.spanTitle
import libri.core.stats.spanTotals
import libri.core.stats.splitHours
import libri.core.stats.statsJson
import libri.core.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

private val ZONE: TimeZone = TimeZone.getTimeZone("Europe/Bucharest")

/** A moment, the month counted from 0 as JavaScript counts it. */
private fun date(y: Int, m: Int, d: Int, h: Int = 0): Long = Calendar.getInstance(ZONE).run {
    clear()
    set(y, m, d, h, 0, 0)
    timeInMillis
}

private const val MIN = 60_000L
private const val H = 3_600_000L

/** 24 hours, `ms` in hour `h`. */
private fun hoursAt(h: Int, ms: Long) = List(24) { if (it == h) ms else 0L }

/** 24 hours of minutes, by hour. */
private fun hours(vararg at: Pair<Int, Long>): List<Long> = List(24) { h -> (at.firstOrNull { it.first == h }?.second ?: 0L) * MIN }

/** test/stats-span.test.ts. */
class StatsSpanTest {
    private val today = date(2026, 10, 18, 15) // Wed 18 Nov 2026
    private val data = StatsData(linkedMapOf(
        "2026-10-30" to DayStats(read = 3_600_000, listen = 0, pages = 40),
        "2026-11-15" to DayStats(read = 600_000, listen = 1_200_000, pages = 10, items = mapOf("book:kim" to ItemTime(600_000, 10), "audio:ody" to ItemTime(1_200_000, 0)), hours = hoursAt(21, 1_800_000), longest = 1_200_000),
        "2026-11-16" to DayStats(read = 1_800_000, listen = 0, pages = 30, items = mapOf("book:kim" to ItemTime(1_800_000, 30)), hours = hoursAt(8, 1_800_000), longest = 1_800_000),
        "2026-11-17" to DayStats(read = 120_000, listen = 0, pages = 2),
        "2026-11-18" to DayStats(read = 30_000, listen = 0, pages = 0),
    ))

    @Test fun cutsWeeksMonthsAndYearsAtAnyStepBackAndAllTimeFromTheFirstDayKept() {
        assertEquals(date(2026, 10, 16), spanRange(Span.WEEK, 0, today, data, ZONE).start)
        assertEquals(date(2026, 9, 1), spanRange(Span.MONTH, -1, today, data, ZONE).start)
        assertEquals(date(2026, 9, 30), spanRange(Span.ALL, 0, today, data, ZONE).start)
        assertEquals("Week of 9 Nov 2026", spanTitle(spanRange(Span.WEEK, -1, today, data, ZONE), ZONE))
        assertEquals("November 2026", spanTitle(spanRange(Span.MONTH, 0, today, data, ZONE), ZONE))
        assertEquals("October", previousName(spanRange(Span.MONTH, 0, today, data, ZONE), ZONE))
        // Days to come are not counted.
        assertEquals(listOf("2026-11-16", "2026-11-17", "2026-11-18"), spanKeys(spanRange(Span.WEEK, 0, today, data, ZONE), today, ZONE))
    }

    @Test fun addsUpARangeTimePagesActiveDaysTheLongestSittingAndHours() {
        val t = spanTotals(data, spanRange(Span.MONTH, 0, today, data, ZONE), today, zone = ZONE)
        assertEquals(listOf(2_550_000L, 1_200_000L, 42L, 18L, 3L), listOf(t.read, t.listen, t.pages.toLong(), t.days.toLong(), t.activeDays.toLong()))
        assertEquals(Longest(1_800_000, "2026-11-16"), t.longest)
        assertEquals(1_800_000L, t.hours[21])
        // Sunday evening and Monday morning.
        assertEquals(1_800_000L, t.week[6][2])
        assertEquals(1_800_000L, t.week[0][0])
        // Books only: the audiobook's time drops out.
        val books = spanTotals(data, spanRange(Span.MONTH, 0, today, data, ZONE), today, StatsKind.READ, ZONE)
        assertEquals(0L, books.listen)
    }

    @Test fun countsTheStreakNowAndTheBest() {
        assertEquals(Streak(3, 3), libri.core.stats.streaks(data, today, zone = ZONE))
        assertEquals(Streak(0, 0), libri.core.stats.streaks(StatsData(emptyMap()), today, zone = ZONE))
    }

    @Test fun drawsABarADayAMonthOrAYear() {
        val week = spanBars(data, spanRange(Span.WEEK, 0, today, data, ZONE), today, zone = ZONE)
        assertEquals("MTWTFSS", week.joinToString("") { it.label })
        assertEquals(1_800_000L, week[0].ms)
        assertEquals(true, week[2].current)
        assertEquals(true, week[3].future)
        val year = spanBars(data, spanRange(Span.YEAR, 0, today, data, ZONE), today, zone = ZONE)
        assertEquals(3_600_000L, year[9].ms)
        assertEquals(3_750_000L, year[10].ms)
        assertEquals(listOf("2026"), spanBars(data, spanRange(Span.ALL, 0, today, data, ZONE), today, zone = ZONE).map { it.label })
    }

    @Test fun allTimeHasThisYearsBarWhenTheHistoryIsDatedAhead() {
        // A wrong clock or an imported file: days kept a year or two after today. All time still has a bar for this year,
        // the one now, and none for years to come (two years ahead must not throw, one year ahead must still give a
        // bar).
        for (ahead in listOf("2027-03-01", "2028-03-01")) {
            val future = StatsData(linkedMapOf(ahead to dayOf(H)))
            val bars = spanBars(future, spanRange(Span.ALL, 0, today, future, ZONE), today, zone = ZONE)
            assertEquals(ahead, listOf("2026"), bars.map { it.label })
            assertEquals(ahead, listOf(true), bars.map { it.current })
        }
    }

    // describe('a week, a month or a year on average, and the best of them')

    private fun dayOf(read: Long, listen: Long = 0) = DayStats(read = read, listen = listen, pages = 0)

    // Two weeks and a day: Monday 2 November to Monday 16 November 2026.
    private val record = StatsData(linkedMapOf("2026-11-02" to dayOf(2 * H, H), "2026-11-05" to dayOf(H), "2026-11-10" to dayOf(4 * H), "2026-11-16" to dayOf(0, H)))
    private val recordToday = date(2026, 10, 16, 12)

    @Test fun sharesTheTimeOutOverTheWeeksGoneByAndFindsTheBestWeek() {
        val r = periodRecord(record, Span.WEEK, recordToday, zone = ZONE)
        assertEquals(date(2026, 10, 2), r.since)
        assertEquals((7 * H) / (15.0 / 7), r.read, 0.01)
        assertEquals((2 * H) / (15.0 / 7), r.listen, 0.01)
        assertEquals(PeriodBest(date(2026, 10, 2), 4 * H), r.best)
    }

    @Test fun countsAPartOfAMonthAsOneMonthAndOnlyTheKindAskedFor() {
        val r = periodRecord(record, Span.MONTH, recordToday, StatsKind.LISTEN, ZONE)
        assertEquals(0.0, r.read, 0.0)
        assertEquals(2.0 * H, r.listen, 0.0)
        assertEquals(PeriodBest(date(2026, 10, 1), 2 * H), r.best)
    }

    @Test fun hasNoBestWithNothingKept() {
        assertNull(periodRecord(StatsData(emptyMap()), Span.YEAR, recordToday, zone = ZONE).best)
    }
}

/** test/insights.test.ts. */
class InsightsTest {
    private val today = date(2026, 10, 25, 15) // Wed 25 Nov 2026

    // describe('the hours of listening told apart')

    @Test fun areKeptBesideTheHoursOfBothFromNowOn() {
        var data = StatsData(emptyMap())
        data = addToDay(data, "2026-11-25", DayStats(read = 10 * MIN), DayAt(hour = 9))
        data = addToDay(data, "2026-11-25", DayStats(listen = 4 * MIN), DayAt(hour = 9))
        data = addToDay(data, "2026-11-25", DayStats(listen = 6 * MIN), DayAt(hour = 20))
        val day = data.days["2026-11-25"]!!
        assertEquals(listOf(14 * MIN, 4 * MIN, 6 * MIN), listOf(day.hours?.get(9), day.listenHours?.get(9), day.listenHours?.get(20)))
        // Stored and read back, and merged with a saved day.
        assertEquals(6 * MIN, parseStats(Json.parse(Json.write(statsJson(data)))).days["2026-11-25"]?.listenHours?.get(20))
        val merged = addToDay(data, "2026-11-25", day)
        assertEquals(8 * MIN, merged.days["2026-11-25"]?.listenHours?.get(9))
    }

    @Test fun ofADayFromBeforeExactWithOneKindItsOwnShareOfListeningWithBoth() {
        assertEquals(0.0, splitHours(DayStats(read = 30 * MIN, listen = 0, pages = 1, hours = hours(8 to 30)))[8], 0.0)
        assertEquals(30.0 * MIN, splitHours(DayStats(read = 0, listen = 30 * MIN, pages = 0, hours = hours(8 to 30)))[8], 0.0)
        // Two thirds of it reading: a third of each hour is taken as listening.
        val mixed = splitHours(DayStats(read = 40 * MIN, listen = 20 * MIN, pages = 1, hours = hours(8 to 30, 20 to 30)))
        assertEquals(listOf(10.0 * MIN, 10.0 * MIN), listOf(mixed[8], mixed[20]))
        // Part of the day known: only the rest is shared out.
        val part = splitHours(DayStats(read = 30 * MIN, listen = 30 * MIN, pages = 1, hours = hours(8 to 40, 20 to 20), listenHours = hours(20 to 20)))
        assertEquals(20.0 * MIN, part[20], 0.0)
        assertEquals(10.0 * MIN, part[8], 0.01)
    }

    // describe('when you read or listen: two bars for each')

    @Test fun hasBothAmountsForEachTimeOfDayAndNamesTheOneWithTheMostOfBoth() {
        val (parts, best) = dayParts(hours(8 to 17, 14 to 63, 19 to 32, 23 to 14), hours(8 to 4, 14 to 20, 19 to 18).map { it.toDouble() })
        assertEquals(listOf(PartTime(13.0 * MIN, 4.0 * MIN), PartTime(43.0 * MIN, 20.0 * MIN), PartTime(14.0 * MIN, 18.0 * MIN), PartTime(14.0 * MIN, 0.0)), parts)
        assertEquals(1, best)
        // The longest single kind is the morning's reading, but the evening has more of both together.
        val other = dayParts(hours(8 to 30, 19 to 44), hours(19 to 22).map { it.toDouble() })
        assertEquals(2, other.best)
    }

    // describe('the six numbers')

    private fun day(read: Long, listen: Long, pages: Int, longest: Long = 0) =
        DayStats(read = read * MIN, listen = listen * MIN, pages = pages, hours = hours(8 to read + listen), longest = longest * MIN)

    private val data = StatsData(linkedMapOf(
        "2026-11-03" to day(20, 0, 10, 20),
        "2026-11-23" to day(60, 20, 30, 13),
        "2026-11-24" to day(10, 24, 8, 12),
        "2026-11-25" to day(15, 0, 3, 9),
    ))
    private val finished = listOf(date(2026, 10, 24), date(2026, 10, 3), date(2026, 9, 30))

    @Test fun forAWeekTheStreakTheAverageDayTheLongestSittingThePagesTheBooksFinished() {
        val n = spanNumbers(data, spanRange(Span.WEEK, 0, today, data, ZONE), today, finished, zone = ZONE)
        assertEquals(Streak(3, 3), n.streak)
        assertEquals(43.0 * MIN, n.averageDay, 0.0)
        assertEquals(Longest(13 * MIN, "2026-11-23"), n.longest)
        assertEquals(listOf(41, 1), listOf(n.pages, n.finished))
    }

    @Test fun forAMonthTheNumberOfDaysWithAnyOfTheDaysSoFar() {
        val n = spanNumbers(data, spanRange(Span.MONTH, 0, today, data, ZONE), today, finished, zone = ZONE)
        assertEquals(listOf(4, 25), listOf(n.activeDays, n.days))
        assertEquals(Longest(20 * MIN, "2026-11-03"), n.longest)
        assertEquals(listOf(51, 2), listOf(n.pages, n.finished))
    }

    @Test fun withNothingNoAverageAndNoSitting() {
        val empty = StatsData(emptyMap())
        val n = spanNumbers(empty, spanRange(Span.WEEK, 0, today, empty, ZONE), today, emptyList(), zone = ZONE)
        assertEquals(listOf(0.0, 0.0, 0.0), listOf(n.averageDay, n.longest.ms.toDouble(), n.finished.toDouble()))
    }

    @Test fun takeTheListeningOfThePeriodsHoursWithThem() {
        val t = spanTotals(data, spanRange(Span.WEEK, 0, today, data, ZONE), today, zone = ZONE)
        assertEquals(44.0 * MIN, t.listenHours.sum(), 0.01)
    }
}
