package libri.core.stats

import libri.core.util.shortDate
import java.util.Calendar
import java.util.TimeZone

/*
 * Insights' numbers over any week, month or year (stepping back from now) or all time, for books, audiobooks or both.
 * Dates are ms; `today` is any moment in today; days are local to `zone`.
 */

object Span {
    const val WEEK = "week"
    const val MONTH = "month"
    const val YEAR = "year"
    const val ALL = "all"
}

data class SpanRange(
    val span: String,
    /** 0 the one now, -1 the one before, and so on. */
    val offset: Int,
    /** The first day and the day after the last (local midnight). */
    val start: Long,
    val end: Long,
)

private const val DAY_MS = 86_400_000L

private fun calendarOf(at: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone).apply { timeInMillis = at }

/** Local midnight of the day `days` after `d`'s. */
private fun addDays(d: Long, days: Int, zone: TimeZone): Long {
    val c = calendarOf(d, zone)
    return localDate(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH) + days, zone)
}

private fun startOfDay(d: Long, zone: TimeZone): Long = addDays(d, 0, zone)

/** A date's weekday, 0 for Monday. */
private fun weekdayOf(d: Long, zone: TimeZone): Int = (jsWeekday(calendarOf(d, zone)) + 6) % 7

private fun yearOf(d: Long, zone: TimeZone): Int = calendarOf(d, zone).get(Calendar.YEAR)

/** The first day anything was kept, never after today (a wrong clock or an imported file can keep days ahead). */
private fun firstDay(data: StatsData, today: Long, zone: TimeZone): Long {
    val first = data.days.keys.minOrNull()
    val start = startOfDay(today, zone)
    return if (first != null) minOf(keyDate(first, zone), start) else start
}

/** A week (from Monday), a month or a year: the one now, or `offset` before it; or all time. */
fun spanRange(span: String, offset: Int, today: Long, data: StatsData, zone: TimeZone = TimeZone.getDefault()): SpanRange {
    val c = calendarOf(today, zone)
    val y = c.get(Calendar.YEAR)
    val m = c.get(Calendar.MONTH)
    if (span == Span.ALL) return SpanRange(span, 0, firstDay(data, today, zone), addDays(today, 1, zone))
    if (span == Span.YEAR) return SpanRange(span, offset, localDate(y + offset, 0, 1, zone), localDate(y + offset + 1, 0, 1, zone))
    if (span == Span.MONTH) return SpanRange(span, offset, localDate(y, m + offset, 1, zone), localDate(y, m + offset + 1, 1, zone))
    val monday = addDays(today, offset * 7 - weekdayOf(today, zone), zone)
    return SpanRange(span, offset, monday, addDays(monday, 7, zone))
}

fun spanKeys(r: SpanRange, today: Long, zone: TimeZone = TimeZone.getDefault()): List<String> {
    val end = minOf(r.end, addDays(today, 1, zone))
    val keys = ArrayList<String>()
    var d = r.start
    while (d < end) {
        keys += dayKey(d, zone)
        d = addDays(d, 1, zone)
    }
    return keys
}

internal val MONTHS_LONG = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/** "This week", "Week of 9 Nov 2026", "November 2026", "2026", "All time". */
fun spanTitle(r: SpanRange, zone: TimeZone = TimeZone.getDefault()): String {
    if (r.span == Span.ALL) return "All time"
    if (r.span == Span.YEAR) return yearOf(r.start, zone).toString()
    if (r.span == Span.MONTH) {
        val c = calendarOf(r.start, zone)
        return "${MONTHS_LONG[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
    }
    return if (r.offset == 0) "This week" else "Week of ${shortDate(r.start, withYear = true, zone = zone)}"
}

/** What the one before is called: "last week", "October", "2025". */
fun previousName(r: SpanRange, zone: TimeZone = TimeZone.getDefault()): String {
    if (r.span == Span.WEEK) return if (r.offset == 0) "last week" else "the week before"
    if (r.span == Span.MONTH) return MONTHS_LONG[(calendarOf(r.start, zone).get(Calendar.MONTH) + 11) % 12]
    return (yearOf(r.start, zone) - 1).toString()
}


/** The longest sitting and its day (ms 0 and no day when none was kept). */
data class Longest(val ms: Long, val key: String?)

data class SpanTotals(
    val ms: Long,
    val read: Long,
    val listen: Long,
    val pages: Int,
    /** Days so far in the range, and those with a minute or more. */
    val days: Int,
    val activeDays: Int,
    val longest: Longest,
    /** Per hour of the day (24). */
    val hours: List<Long>,
    /** Of those, the listening (splitHours). */
    val listenHours: List<Double>,
    /** By weekday (Monday first) and part of the day (partOfDay). */
    val week: List<List<Long>>,
)

/** 0 morning (5–12), 1 afternoon (12–17), 2 evening (17–22), 3 night. */
private fun partOfDay(hour: Int) = if (hour in 5 until 12) 0 else if (hour in 12 until 17) 1 else if (hour in 17 until 22) 2 else 3

/**
 * A day's listening per hour: as kept, or for days kept without it, the day's listening spread over the hours in
 * proportion. A day with only one kind is exact.
 */
fun splitHours(day: DayStats): List<Double> {
    val all = day.hours ?: emptyList()
    val known = day.listenHours ?: emptyList()
    val left = all.mapIndexed { h, ms -> maxOf(0L, ms - (known.getOrNull(h) ?: 0)) }
    val leftTotal = left.sum()
    val unknown = maxOf(0L, day.listen - known.sum())
    val share = if (leftTotal > 0) minOf(1.0, unknown.toDouble() / leftTotal) else 0.0
    return all.indices.map { h -> (known.getOrNull(h) ?: 0) + (left.getOrNull(h) ?: 0) * share }
}

fun spanTotals(data: StatsData, r: SpanRange, today: Long, kind: String? = null, zone: TimeZone = TimeZone.getDefault()): SpanTotals {
    val keys = spanKeys(r, today, zone)
    var read = 0L
    var listen = 0L
    var pages = 0
    var activeDays = 0
    var longest = Longest(0, null)
    val hours = LongArray(24)
    val listenHours = DoubleArray(24)
    val week = Array(7) { LongArray(4) }
    for (key in keys) {
        val day = data.days[key]
        if (timeOf(day, kind) >= ACTIVE_MS) activeDays++
        if (day == null) continue
        if (kind != StatsKind.LISTEN) {
            read += day.read
            pages += day.pages
        }
        if (kind != StatsKind.READ) listen += day.listen
        // Sittings and hours hold both kinds together: counted only when both are.
        if (kind == null && (day.longest ?: 0) > longest.ms) longest = Longest(day.longest ?: 0, key)
        if (kind == null && day.hours != null) {
            val weekRow = week[weekdayOf(keyDate(key, zone), zone)]
            splitHours(day).forEachIndexed { h, ms -> if (h < 24) listenHours[h] += ms }
            day.hours.forEachIndexed { h, ms ->
                if (h < 24) {
                    hours[h] += ms
                    weekRow[partOfDay(h)] += ms
                }
            }
        }
    }
    return SpanTotals(
        ms = read + listen,
        read = read,
        listen = listen,
        pages = pages,
        days = keys.size,
        activeDays = activeDays,
        longest = longest,
        hours = hours.toList(),
        listenHours = listenHours.toList(),
        week = week.map { it.toList() },
    )
}

data class PartTime(val read: Double, val listen: Double)

data class DayParts(val parts: List<PartTime>, val best: Int)

fun dayParts(hours: List<Long>, listenHours: List<Double>): DayParts {
    val read = DoubleArray(4)
    val listen = DoubleArray(4)
    hours.forEachIndexed { h, ms ->
        val part = partOfDay(h)
        val heard = minOf(ms.toDouble(), listenHours.getOrNull(h) ?: 0.0)
        listen[part] += heard
        read[part] += ms - heard
    }
    val parts = List(4) { PartTime(read[it], listen[it]) }
    val both = parts.map { it.read + it.listen }
    return DayParts(parts, both.indexOf(both.max()))
}

data class Streak(val now: Int, val best: Int)

data class SpanNumbers(
    val activeDays: Int,
    val days: Int,
    val streak: Streak,
    /** Per active day, 0 without one. */
    val averageDay: Double,
    val longest: Longest,
    val pages: Int,
    val finished: Int,
)

/** `finishedOn`: the local midnight each book and audiobook was finished. */
fun spanNumbers(data: StatsData, r: SpanRange, today: Long, finishedOn: List<Long>, kind: String? = null, zone: TimeZone = TimeZone.getDefault()): SpanNumbers {
    val totals = spanTotals(data, r, today, kind, zone)
    return SpanNumbers(
        activeDays = totals.activeDays,
        days = totals.days,
        streak = streaks(data, today, kind, zone),
        averageDay = if (totals.activeDays != 0) totals.ms.toDouble() / totals.activeDays else 0.0,
        longest = totals.longest,
        pages = totals.pages,
        finished = finishedOn.count { it >= r.start && it < r.end },
    )
}

/** The days in a row up to today (or yesterday, while today is empty so far), and the best run ever. */
fun streaks(data: StatsData, today: Long, kind: String? = null, zone: TimeZone = TimeZone.getDefault()): Streak {
    var best = 0
    var run = 0
    var nextKey: String? = null
    for (key in data.days.keys.sorted()) {
        run = if (timeOf(data.days[key], kind) < ACTIVE_MS) 0 else if (key == nextKey) run + 1 else 1
        best = maxOf(best, run)
        nextKey = dayKey(addDays(keyDate(key, zone), 1, zone), zone)
    }
    fun isActiveOn(d: Long) = timeOf(data.days[dayKey(d, zone)], kind) >= ACTIVE_MS
    var now = 0
    var d = startOfDay(today, zone)
    if (!isActiveOn(d)) d = addDays(d, -1, zone)
    while (isActiveOn(d)) {
        now++
        d = addDays(d, -1, zone)
    }
    return Streak(now, maxOf(best, now))
}

data class SpanBar(
    val label: String,
    val ms: Long,
    /** The day (week, month), the month (year) or the year (all) it stands for. */
    val key: String,
    val current: Boolean,
    val future: Boolean,
)

/** The bars: a day each over a week or a month, a month each over a year, a year each over all time. */
fun spanBars(data: StatsData, r: SpanRange, today: Long, kind: String? = null, zone: TimeZone = TimeZone.getDefault()): List<SpanBar> {
    val todayKey = dayKey(today, zone)
    fun sum(keyPrefix: String) = data.days.entries.fold(0L) { ms, (key, day) -> if (key.startsWith(keyPrefix)) ms + timeOf(day, kind) else ms }
    if (r.span == Span.YEAR) {
        val year = yearOf(r.start, zone)
        return List(12) { i ->
            val first = localDate(year, i, 1, zone)
            val key = dayKey(first, zone).take(7)
            SpanBar("JFMAMJJASOND"[i].toString(), sum(key), key, current = todayKey.startsWith(key), future = first > today)
        }
    }
    if (r.span == Span.ALL) {
        val from = yearOf(r.start, zone)
        val to = yearOf(today, zone)
        return List(to - from + 1) { i ->
            val key = (from + i).toString()
            SpanBar(key, sum(key), key, current = i == to - from, future = false)
        }
    }
    val days = ArrayList<SpanBar>()
    var d = r.start
    while (d < r.end) {
        val key = dayKey(d, zone)
        val label = if (r.span == Span.WEEK) "MTWTFSS"[weekdayOf(d, zone)].toString() else calendarOf(d, zone).get(Calendar.DAY_OF_MONTH).toString()
        days += SpanBar(label, timeOf(data.days[key], kind), key, current = key == todayKey, future = d > today)
        d = addDays(d, 1, zone)
    }
    return days
}

data class PeriodBest(val start: Long, val ms: Long)

data class PeriodRecord(
    /** On average in one such period. */
    val read: Double,
    val listen: Double,
    /** The first day kept, the average's start. */
    val since: Long,
    /** The one with the most time; null when nothing was kept. */
    val best: PeriodBest?,
)

private fun periodDays(unit: String): Double = when (unit) {
    Span.WEEK -> 7.0
    Span.MONTH -> 30.44
    else -> 365.25
}

/** The first day of the week (from Monday), month or year a day is in. */
private fun periodStart(d: Long, unit: String, zone: TimeZone): Long {
    val c = calendarOf(d, zone)
    if (unit == Span.YEAR) return localDate(c.get(Calendar.YEAR), 0, 1, zone)
    if (unit == Span.MONTH) return localDate(c.get(Calendar.YEAR), c.get(Calendar.MONTH), 1, zone)
    return addDays(d, -weekdayOf(d, zone), zone)
}

/**
 * The average week, month or year (`unit`) since the first day kept (time over the periods gone by, a part counted as a
 * part, never fewer than one), and the one with the most time.
 */
fun periodRecord(data: StatsData, unit: String, today: Long, kind: String? = null, zone: TimeZone = TimeZone.getDefault()): PeriodRecord {
    val since = firstDay(data, today, zone)
    var read = 0L
    var listen = 0L
    val periods = LinkedHashMap<String, Pair<Long, Long>>()
    for ((key, day) in data.days) {
        val date = keyDate(key, zone)
        if (date > today) continue
        if (kind != StatsKind.LISTEN) read += day.read
        if (kind != StatsKind.READ) listen += day.listen
        val start = periodStart(date, unit, zone)
        val id = dayKey(start, zone)
        val had = periods[id]
        periods[id] = start to (had?.second ?: 0) + timeOf(day, kind)
    }
    val days = Math.round((startOfDay(today, zone) - since).toDouble() / DAY_MS) + 1
    val periodsGone = maxOf(1.0, days / periodDays(unit))
    var best: PeriodBest? = null
    for ((start, ms) in periods.values) if (ms >= ACTIVE_MS && (best == null || ms > best.ms)) best = PeriodBest(start, ms)
    return PeriodRecord(read / periodsGone, listen / periodsGone, since, best)
}
