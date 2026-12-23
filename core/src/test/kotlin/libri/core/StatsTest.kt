package libri.core

import libri.core.library.importLibrary
import libri.core.platform.MemoryStorage
import libri.core.platform.Storage
import libri.core.stats.ACTIVE_MS
import libri.core.stats.DayStats
import libri.core.stats.Heard
import libri.core.stats.ItemTime
import libri.core.stats.MAX_PAGE_MS
import libri.core.stats.Stats
import libri.core.stats.StatsData
import libri.core.stats.StatsKind
import libri.core.stats.chartTime
import libri.core.stats.dayKey
import libri.core.stats.formatDuration
import libri.core.stats.hasAny
import libri.core.stats.isActive
import libri.core.stats.monthRecord
import libri.core.stats.parseStats
import libri.core.stats.statsJson
import libri.core.stats.weekStats
import libri.core.util.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Calendar
import java.util.TimeZone

/** A fixed time zone, so the days are exact. */
private val ZONE: TimeZone = TimeZone.getTimeZone("Europe/Bucharest")

private fun moment(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0, s: Int = 0): Long = Calendar.getInstance(ZONE).run {
    clear()
    set(y, m, d, h, min, s)
    timeInMillis
}

/** 17 November 2026 at a time (the month as JavaScript counts it, from 0). */
private fun at(h: Int, m: Int = 0, s: Int = 0) = moment(2026, 10, 17, h, m, s)

private class Clock(var t: Long) {
    val now: () -> Long = { t }
    fun add(ms: Long) { t += ms }
}

private fun stats(storage: Storage, c: Clock) = Stats(storage, c.now, { ZONE })

/** The history as saved: every month's record, and the one record of before if it is still there. */
private fun savedHistory(storage: Storage): StatsData {
    val days = LinkedHashMap<String, DayStats>()
    for (month in storage.all(Storage.SETTINGS, "stats:")) days.putAll(parseStats(month).days)
    days.putAll(parseStats(storage.get(Storage.SETTINGS, "stats")).days)
    return StatsData(days)
}

private const val MIN = 60_000L

/** A day of `read` and `listen` minutes. */
private fun day(read: Long, listen: Long = 0, pages: Int = 0) = DayStats(read = read * MIN, listen = listen * MIN, pages = pages)
private fun data(vararg days: Pair<String, DayStats>) = StatsData(linkedMapOf(*days))

/** Tuesday 17 November 2026, midday. */
private val TUESDAY = moment(2026, 10, 17, 12)

/**
 * test/stats.test.ts: its cases of core (the Stats page's are the app's), but for counting time heard from the player's
 * updates: this app takes the time the player counted itself (addHeard).
 */
class StatsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun keysDaysByLocalDateAndReadsStoredDataDefensively() {
        assertEquals("2026-01-05", dayKey(moment(2026, 0, 5, 23, 59), ZONE))
        val stored = mapOf("days" to mapOf("2026-11-17" to mapOf("read" to 60_000.0, "listen" to -5.0, "pages" to 2.4), "junk" to mapOf("read" to 1.0)))
        assertEquals(StatsData(mapOf("2026-11-17" to DayStats(read = 60_000, listen = 0, pages = 2))), parseStats(stored))
        assertEquals(StatsData(emptyMap()), parseStats("nope"))
    }

    // A later version's fields in a stats month are kept at the next save.
    @Test fun keepsWhatALaterVersionWroteInAMonthWhenItSaves() {
        val stored = mapOf(
            "kind" to "later",
            "days" to mapOf(
                "2026-11-17" to mapOf("read" to 1000.0, "listen" to 0.0, "pages" to 1.0, "words" to 300.0,
                    "items" to mapOf("book:a" to mapOf("ms" to 1000.0, "pages" to 1.0), "pdf:b" to mapOf("ms" to 5.0, "pages" to 0.0))),
                "2026-W47" to mapOf("read" to 9.0),
                "2026-11-16" to mapOf("read" to 7.0),
            ),
        )
        val days = mapOf("2026-11-17" to DayStats(read = 2000, listen = 0, pages = 2, items = mapOf("book:a" to ItemTime(2000, 2))))
        val written = monthRecord(days, stored)
        assertEquals("later", written["kind"])
        val writtenDays = written["days"] as Map<*, *>
        val day = writtenDays["2026-11-17"] as Map<*, *>
        assertEquals(2000L, day["read"])
        assertEquals(300.0, day["words"])
        assertEquals(setOf("book:a", "pdf:b"), (day["items"] as Map<*, *>).keys)
        assertEquals("a day this version cannot read stays", mapOf("read" to 9.0), writtenDays["2026-W47"])
        assertFalse("a day this version reads and no longer has stays gone", "2026-11-16" in writtenDays)
    }

    @Test fun countsReadingBetweenPageTurnsAtMostTwoMinutesAPageAndPagesReadForAFewSeconds() {
        val c = Clock(at(10))
        val stats = stats(MemoryStorage(), c)
        stats.readingResumed()
        c.add(40_000)
        stats.pageTurned()
        c.add(1_000) // skimmed: time counts, the page does not
        stats.pageTurned()
        c.add(30 * MIN) // left open: two minutes at most
        stats.pageTurned()
        c.add(20_000)
        stats.readingPaused()
        c.add(10 * MIN) // away: nothing
        stats.pageTurned()
        val day = stats.snapshot().days["2026-11-17"]
        assertEquals(40_000 + 1_000 + MAX_PAGE_MS + 20_000, day?.read)
        assertEquals(2, day?.pages)
    }

    /** Ten minutes read with the voice playing are ten minutes heard, not twenty; the pages it turned count. */
    @Test fun readingAlongWithAnAudiobookCountsOnce() {
        val c = Clock(at(10))
        val stats = stats(MemoryStorage(), c)
        stats.readingResumed("kim")
        c.add(30_000)
        stats.readAlong(true)
        repeat(5) { c.add(2 * MIN); stats.pageTurned() }
        stats.addHeard(listOf(Heard("2026-11-17", 10, "kim-read", 10 * MIN)))
        // Paused, it is reading again.
        stats.readAlong(false)
        c.add(60_000)
        stats.readingPaused()
        val day = stats.snapshot().days["2026-11-17"]!!
        assertEquals(10 * MIN, day.listen)
        assertEquals(90_000L, day.read)
        assertEquals(5, day.pages)
    }

    @Test fun keepsEachBooksAndAudiobooksShareOfTheDayItsHoursAndTheLongestSitting() {
        val c = Clock(at(20))
        val stats = stats(MemoryStorage(), c)
        stats.readingResumed("kim")
        c.add(60_000)
        stats.pageTurned()
        c.add(90_000)
        stats.pageTurned()
        stats.readingPaused()
        // Back after a short pause: the same sitting.
        c.add(3 * MIN)
        stats.readingResumed("walden")
        c.add(60_000)
        stats.pageTurned()
        stats.readingPaused()
        // A long pause: a new, shorter sitting.
        c.add(30 * MIN)
        stats.readingResumed("walden")
        c.add(40_000)
        stats.pageTurned()
        // An audiobook heard in the same hour, as the player counted it.
        stats.addHeard(listOf(Heard("2026-11-17", 20, "odyssey", 100_000)))
        val day = stats.snapshot().days["2026-11-17"]!!
        assertEquals(
            mapOf("book:kim" to libri.core.stats.ItemTime(150_000, 2), "book:walden" to libri.core.stats.ItemTime(100_000, 2), "audio:odyssey" to libri.core.stats.ItemTime(100_000, 0)),
            day.items,
        )
        assertEquals(350_000L, day.hours?.get(20))
        assertEquals(350_000L, day.hours?.sum())
        // 150 s, then 60 s three minutes later: one sitting of 210 s; the later one is 40 s.
        assertEquals(210_000L, day.longest)
        // Read back as kept.
        assertEquals(day, parseStats(Json.parse(Json.write(statsJson(stats.snapshot())))).days["2026-11-17"])
    }

    @Test fun movesARenamedBooksReadingTimeToItsNewIdAndSavesNothingWhileALibraryFileComesIn() {
        val storage = MemoryStorage()
        val c = Clock(at(9))
        val stats = stats(storage, c)
        stats.readingResumed("old")
        c.add(60_000)
        stats.pageTurned()
        stats.renameItem("book:old", "book:new")
        val day = stats.snapshot().days["2026-11-17"]
        assertEquals(60_000L, day?.items?.get("book:new")?.ms)
        assertNull(day?.items?.get("book:old"))
        // An import writes its own history; this session's copy is not written over it before the restart.
        stats.hold(true)
        storage.put(Storage.SETTINGS, "stats", mapOf("days" to emptyMap<String, Any?>()))
        stats.pageTurned()
        stats.flush()
        assertEquals(mapOf("days" to emptyMap<String, Any?>()), storage.get(Storage.SETTINGS, "stats"))
    }

    @Test fun savesAndKeepsWhatWasCountedBeforeTheSavedNumbersLoaded() {
        val storage = MemoryStorage()
        storage.put(Storage.SETTINGS, "stats", mapOf("days" to mapOf("2026-11-16" to mapOf("read" to 600_000, "listen" to 0, "pages" to 9))))
        val c = Clock(at(8))
        val stats = stats(storage, c)
        stats.readingResumed()
        c.add(50_000)
        stats.pageTurned()
        stats.flush()
        val saved = savedHistory(storage)
        assertEquals(9, saved.days["2026-11-16"]?.pages)
        assertEquals(50_000L, saved.days["2026-11-17"]?.read)
        // Kept a month to a record now; the one record of before is gone.
        assertNull(storage.get(Storage.SETTINGS, "stats"))
        assertNotNull(storage.get(Storage.SETTINGS, "stats:2026-11"))
    }

    @Test fun takesTheTimeHeardAsThePlayerCountedItEachOnItsDayAndHourForItsAudiobook() {
        val storage = MemoryStorage()
        val stats = stats(storage, Clock(at(9)))
        stats.addHeard(listOf(
            Heard("2026-11-16", 23, "a1", 30 * MIN),
            Heard("2026-11-17", 0, "a1", 20 * MIN),
            Heard("not a day", 1, "a1", 5),
            Heard("2026-11-17", 1, "a2", 0),
        ))
        val days = stats.snapshot().days
        assertEquals(30 * MIN, days["2026-11-16"]?.listen)
        assertEquals(30 * MIN, days["2026-11-16"]?.hours?.get(23))
        assertEquals(20 * MIN, days["2026-11-17"]?.listen)
        assertEquals(20 * MIN, days["2026-11-17"]?.items?.get("audio:a1")?.ms)
        stats.flush()
        assertNotNull(storage.get(Storage.SETTINGS, "stats:2026-11"))
    }

    @Test fun rewritesOnlyTheMonthThatChanged() {
        val writes = ArrayList<String>()
        val inner = MemoryStorage()
        val storage = object : Storage by inner {
            override fun put(store: String, key: String, value: Any?) {
                writes += key
                inner.put(store, key, value)
            }
        }
        inner.put(Storage.SETTINGS, "stats:2026-10", mapOf("days" to mapOf("2026-10-03" to mapOf("read" to 60_000, "listen" to 0, "pages" to 1))))
        val c = Clock(at(9))
        val stats = stats(storage, c)
        stats.readingResumed()
        c.add(50_000)
        stats.pageTurned()
        stats.flush()
        assertEquals(listOf("stats:2026-11"), writes)
        assertEquals(60_000L, savedHistory(storage).days["2026-10-03"]?.read)
        // Nothing new: nothing written.
        stats.flush()
        assertEquals(listOf("stats:2026-11"), writes)
    }

    @Test fun neverWritesOverAHistoryItCouldNotReadAndReadsItAgainNextTime() {
        val inner = MemoryStorage()
        inner.put(Storage.SETTINGS, "stats", mapOf("days" to mapOf("2026-11-16" to mapOf("read" to 600_000, "listen" to 0, "pages" to 9))))
        var failNext = true
        val storage = object : Storage by inner {
            override fun get(store: String, key: String): Any? {
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("busy")
                }
                return inner.get(store, key)
            }
        }
        val c = Clock(at(8))
        val stats = stats(storage, c)
        stats.snapshot()
        stats.readingResumed()
        c.add(50_000)
        stats.pageTurned()
        // The first read failed; the save reads again before writing, and both days survive.
        stats.flush()
        val saved = savedHistory(inner)
        assertEquals(9, saved.days["2026-11-16"]?.pages)
        assertEquals(50_000L, saved.days["2026-11-17"]?.read)
    }

    @Test fun writesDurationsInMinutesThenHoursAndMinutes() {
        assertEquals("1h 05", formatDuration(65 * MIN))
        assertEquals("0 min", formatDuration(59_999))
    }

    /** Not in the old tests: the old library's history comes in with a library file (the debug "Bring the old library"). */
    @Test fun readsTheHistoryALibraryFileBroughtIn() {
        val storage = MemoryStorage()
        val files = FakeLibraryFiles(tmp.newFolder())
        val stores = mapOf(
            "settings" to listOf(
                listOf("stats:2026-10", mapOf("days" to mapOf("2026-10-03" to mapOf("read" to 60_000, "listen" to 120_000, "pages" to 1)))),
                listOf("stats", mapOf("days" to mapOf("2026-11-16" to mapOf("read" to 600_000, "listen" to 0, "pages" to 9)))),
            ),
        )
        importLibrary(storage, files, Json.write(mapOf("kind" to "libri-library", "version" to 1, "stores" to stores)).toByteArray())
        val days = stats(storage, Clock(at(9))).snapshot().days
        assertEquals(120_000L, days["2026-10-03"]?.listen)
        assertEquals(9, days["2026-11-16"]?.pages)
    }

    // describe('days')

    @Test fun countsADayFromAMinuteOfReadingOrListening() {
        assertFalse(isActive(null))
        assertFalse(isActive(DayStats(read = ACTIVE_MS - 1, listen = 0, pages = 3)))
        assertTrue(isActive(DayStats(read = 30_000, listen = 30_000, pages = 0)))
        assertTrue(isActive(day(0, 1)))
    }

    // describe('a day of one kind')

    @Test fun isReadOrListened() {
        assertFalse(isActive(day(0, 2), StatsKind.READ))
        assertTrue(isActive(day(0, 2), StatsKind.LISTEN))
    }

    // describe('windows')

    private val d = data(
        "2026-11-17" to day(30, 10, 12), // today
        "2026-11-16" to day(20, 0, 8), // yesterday
        "2026-11-11" to day(0, 50), // six days back: the last of the seven days
        "2026-11-10" to day(99), // seven days back: the seven before
        "2026-11-04" to day(10, 10), // the seven days before
        "2026-11-01" to day(40, 0, 20),
        "2026-10-05" to day(60, 30, 25), // last month
        "2026-01-02" to day(15), // this year
        "2025-12-31" to day(45, 45), // last year
    )

    @Test fun givesThisWeekMondayToSundayTheDaysToComeMarked() {
        val s = weekStats(d, TUESDAY, ZONE)
        assertEquals(listOf("2026-11-16", "2026-11-17", "2026-11-18", "2026-11-19", "2026-11-20", "2026-11-21", "2026-11-22"), s.points.map { dayKey(it.date, ZONE) })
        assertEquals(listOf(false, false, 20 * MIN), s.points[0].let { listOf(it.current, it.future, it.read) })
        assertEquals(listOf(true, false, 30 * MIN, 10 * MIN), s.points[1].let { listOf(it.current, it.future, it.read, it.listen) })
        assertTrue("the rest to come", s.points.drop(2).all { it.future })
        assertEquals(50 * MIN, s.read)
        assertEquals(10 * MIN, s.listen)
    }

    @Test fun givesAWeekThatBeganLastMonthItsDaysFromThatMonth() {
        // Sunday 6 December 2026: its week began on Monday 30 November.
        val sunday = weekStats(data("2026-11-30" to day(5)), moment(2026, 11, 6, 12), ZONE)
        assertEquals("2026-11-30", dayKey(sunday.points[0].date, ZONE))
        assertEquals(5 * MIN, sunday.read)
        assertTrue(sunday.points[6].current)
    }

    @Test fun knowsWhetherAnythingIsCountedForEitherKind() {
        assertFalse(hasAny(data()))
        assertFalse(hasAny(data("2026-11-17" to day(0, 3)), StatsKind.READ))
        assertTrue(hasAny(data("2026-11-17" to day(0, 3)), StatsKind.LISTEN))
    }

    // From 'the Stats page': the times written short (the chart's own words are the app's).

    @Test fun writesTheTimeLeftShortAndAChartsTimes() {
        assertEquals("27h 59", formatDuration((27 * 60 + 59) * MIN + 30_000))
        assertEquals("42 min", formatDuration(42 * MIN))
        assertEquals("58m", chartTime(58 * MIN))
        assertEquals("1h 22", chartTime(82 * MIN))
    }
}
