package libri.core

import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.RANGES
import libri.core.reader.RangeKey
import libri.core.reader.ReadingPace
import libri.core.reader.STATUS_ITEMS
import libri.core.reader.StatusContext
import libri.core.reader.StatusItem
import libri.core.reader.formatDuration
import libri.core.reader.pageOfShare
import libri.core.reader.parseSettings
import libri.core.reader.shownFraction
import libri.core.reader.snap
import libri.core.reader.statusItemText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

private val STATUS_ZONE: TimeZone = TimeZone.getTimeZone("Europe/Bucharest")

private fun at(y: Int, m: Int, d: Int, hour: Int, minute: Int): Long = Calendar.getInstance(STATUS_ZONE).run {
    clear()
    set(y, m, d, hour, minute)
    timeInMillis
}

/**
 * test/status-bar.test.ts, but for the battery's pill (this app writes the battery in plain words) and a pace kept between
 * books (this app learns it again each time); the choice pills are the app's.
 */
class StatusBarTest {
    private val base = StatusContext(
        chapter = "The Start of a Bad Joke", page = 15, pages = 20, fraction = 0.097, msChapter = null, msBook = null,
        now = at(2026, 10, 25, 21, 40), battery = 0.88, zone = STATUS_ZONE,
    )

    @Test fun aPdfsPlaceSliderLandsOnThePageItShowsPageOverPages() {
        // Page 19 of 85 shows as 19/85; let go there, it stays on 19.
        assertEquals(19, pageOfShare(19.0 / 85, 85))
        assertEquals(51, pageOfShare(0.6, 85))
        assertEquals(listOf(1, 85, 85, 1), listOf(pageOfShare(0.0, 85), pageOfShare(1.0, 85), pageOfShare(1.4, 85), pageOfShare(-1.0, 85)))
        assertEquals(1, pageOfShare(0.5, 0))
    }

    @Test fun theBooksLastPageSays100PercentNotWhereThePageStarts() {
        assertEquals("100.0%", statusItemText(StatusItem.PERCENT, base.copy(fraction = shownFraction(0.9973, 412, 412))))
        // Any other page: the place's own share.
        assertEquals(0.9973, shownFraction(0.9973, 411, 412), 0.0)
        assertEquals(0.5, shownFraction(0.5, null, null), 0.0)
        assertEquals(0.5, shownFraction(0.5, 1, 0), 0.0)
    }

    @Test fun joinTheChapterAndThePageWithAMiddleDotNoParentheses() {
        assertEquals("The Start of a Bad Joke · 15/20", statusItemText(StatusItem.CHAPTER_PAGE, base))
    }

    @Test fun offerTheClockAndTheBatteryOnEverySide() {
        assertTrue(StatusItem.CLOCK in STATUS_ITEMS)
        assertTrue(StatusItem.BATTERY in STATUS_ITEMS)
    }

    @Test fun takesTheSizeInWholeNumbersOverTheRangeItHad() {
        val r = RANGES.getValue(RangeKey.STATUS_SIZE)
        assertEquals(listOf(9.0, 16.0), listOf(r.min, r.max))
        assertEquals(12.0, snap(RangeKey.STATUS_SIZE, 12.1), 0.0)
        assertEquals(11.0, snap(RangeKey.STATUS_SIZE, 10.5), 0.0)
        assertEquals(16.0, snap(RangeKey.STATUS_SIZE, 99.0), 0.0)
        // A size stored in tenths by an earlier version reads as the nearest whole one.
        assertEquals(12.0, parseSettings(mapOf("statusSize" to 12.3, "settingsVersion" to 6)).statusSize, 0.0)
    }

    @Test fun hasAWeightOfItsOwnRegularAtFirst() {
        assertEquals(400.0, DEFAULT_SETTINGS.statusWeight, 0.0)
        assertEquals(400.0, parseSettings(emptyMap<String, Any?>()).statusWeight, 0.0)
        assertEquals(650.0, parseSettings(mapOf("statusWeight" to 648)).statusWeight, 0.0)
        assertEquals(800.0, parseSettings(mapOf("statusWeight" to 2000)).statusWeight, 0.0)
        assertEquals(650.0, parseSettings(DEFAULT_SETTINGS.copy(statusWeight = 650.0).toJson()).statusWeight, 0.0)
    }

    @Test fun hasNoProgressLineAStoredOneIsLetGo() {
        assertFalse("statusProgress" in DEFAULT_SETTINGS.toJson())
        assertFalse("statusProgress" in parseSettings(mapOf("statusProgress" to "line")).toJson())
        // The old app's line under a name of its own stays gone; the bar under the status line is another setting, off
        // unless chosen, and an old "line" does not turn it on.
        assertFalse(parseSettings(mapOf("statusProgress" to "line")).progressBar)
        assertTrue(parseSettings(mapOf("progressBar" to true)).progressBar)
    }
}

/** test/reader-core.test.ts ("status bar"). */
class StatusBarWordsTest {
    private val base = StatusContext(
        chapter = "Chapter 3", page = 4, pages = 12, fraction = 0.4567, msChapter = null, msBook = null,
        now = at(2026, 10, 16, 9, 5), battery = 0.83, zone = STATUS_ZONE,
    )

    @Test fun saysWhatEachPlaceShows() {
        // A middle dot between the two, not parentheses.
        assertEquals("Chapter 3 · 4/12", statusItemText(StatusItem.CHAPTER_PAGE, base))
        assertEquals("Page 4/12", statusItemText(StatusItem.CHAPTER_PAGE, base.copy(chapter = "")))
        assertEquals("4 / 12", statusItemText(StatusItem.PAGE, base))
        assertEquals("8 pages left in chapter", statusItemText(StatusItem.PAGES_LEFT, base))
        assertEquals("Last page in chapter", statusItemText(StatusItem.PAGES_LEFT, base.copy(page = 12)))
        assertEquals("45.6%", statusItemText(StatusItem.PERCENT, base))
        assertEquals("Learning your pace", statusItemText(StatusItem.TIME_BOOK, base))
        assertEquals("25 min left in chapter", statusItemText(StatusItem.TIME_CHAPTER, base.copy(msChapter = 25 * 60000L)))
        assertEquals("Chapter 3", statusItemText(StatusItem.CHAPTER_PAGE, base.copy(page = null, pages = null)))
        // The clock and the battery.
        assertEquals("09:05", statusItemText(StatusItem.CLOCK, base))
        // Both in one place, with a dot between; the clock alone with no battery.
        assertEquals("09:05 · 83%", statusItemText(StatusItem.CLOCK_BATTERY, base))
        assertEquals("09:05", statusItemText(StatusItem.CLOCK_BATTERY, base.copy(battery = null)))
        assertTrue(StatusItem.CLOCK_BATTERY in STATUS_ITEMS)
        // The number alone: the line draws it in a pill.
        assertEquals("83%", statusItemText(StatusItem.BATTERY, base))
        assertEquals("", statusItemText(StatusItem.BATTERY, base.copy(battery = null)))
    }

    /** Pages the voice turned teach nothing, nor does the first turn after it. */
    @Test fun aVoicesTurnsAreNotTheReadersPace() {
        val read = ReadingPace()
        val along = ReadingPace()
        var now = 1_000_000L
        for (i in 0 until 12) { now += 40_000; read.turned(now, i * 0.01); along.turned(now, i * 0.01) }
        for (i in 12 until 20) { now += 90_000; along.turnedByVoice() }
        along.turned(now + 5_000, 0.20)
        assertEquals(read.pagesTime(10), along.pagesTime(10))
        assertTrue(read.known)
    }

    @Test fun formatsDurations() {
        assertEquals("under a minute", formatDuration(20_000))
        assertEquals("45 min", formatDuration(45 * 60000L))
        assertEquals("1 h 20 min", formatDuration(80 * 60000L))
        assertEquals("2 h", formatDuration(120 * 60000L))
    }

    @Test fun learnsThePaceFromForwardTurnsIgnoringSkimsBreaksAndJumps() {
        val pace = ReadingPace()
        var t = 0L
        var f = 0.1
        pace.turned(t, f)
        for (i in 0 until 3) {
            t += 60_000
            f += 0.001
            pace.turned(t, f)
        }
        assertTrue(pace.known)
        assertEquals(300_000.0, pace.pagesTime(5)!!.toDouble(), 0.005)
        pace.turned(t + 500, f + 0.001) // skimming
        pace.turned(t + 60 * 60_000, f + 0.002) // a break
        pace.turned(t + 61 * 60_000, f + 0.3) // a jump
        assertEquals(60_000.0, pace.pagesTime(1)!!.toDouble(), 0.005)
        assertEquals((0.1 / 0.001) * 60_000, pace.bookTime(0.9)!!.toDouble(), 50.0)
    }
}
