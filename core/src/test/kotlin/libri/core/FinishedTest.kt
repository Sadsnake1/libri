package libri.core

import libri.core.model.AudioSource
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.model.Review
import libri.core.platform.FileRef
import libri.core.stats.Arrange
import libri.core.stats.FinishedInclude
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.FinishedPeriod
import libri.core.stats.SharedRecords
import libri.core.stats.arrange
import libri.core.stats.countLine
import libri.core.stats.finishedDay
import libri.core.stats.finishedItems
import libri.core.stats.inRange
import libri.core.stats.only
import libri.core.stats.periodHolding
import libri.core.stats.periodPhrase
import libri.core.stats.periodRange
import libri.core.stats.periodTitle
import libri.core.stats.stillShared
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** The finished books and audiobooks: a fixed time zone, so the days are exact. */
private val ZONE: TimeZone = TimeZone.getTimeZone("Europe/Bucharest")

private fun day(y: Int, m: Int, d: Int, hour: Int = 0): Long = Calendar.getInstance(ZONE).run {
    clear()
    set(y, m - 1, d, hour, 0)
    timeInMillis
}

/** A finished item as the tests make them. */
private fun item(key: String, on: Long, stars: Double = 0.0, title: String = key, line: String = ""): FinishedItem {
    val (kind, id) = key.split(':')
    return FinishedItem(key = key, kind = kind, id = id, title = title, author = "A", narrator = "", finishedOn = on, stars = stars, line = line, hasCover = false)
}

/** test/finished.test.ts. */
class FinishedTest {
    private fun book(id: String, title: String, progress: Double, finished: Boolean = false, finishedAt: Long? = null, review: Review? = null, opened: Long? = day(2026, 11, 2)) =
        BookRecord(
            id = id, file = FileRef(id, "c://$id", "$id.epub", 1, "", 0), format = "epub", title = title, author = "A", language = "",
            added = day(2026, 1, 1), opened = opened, progress = progress, chapter = "", folderId = null, hasCover = false,
            finished = finished, finishedAt = finishedAt, review = review,
        )

    @Test fun takesTheFinishedBooksAndAudiobooksEachItsKindDatedByTheReviewElseTheMarkElseOpened() {
        val books = listOf(
            book("a", "Kim", 0.4, finished = true, finishedAt = day(2026, 11, 17) + 5000),
            book("b", "Emma", 0.3),
            book("c", "Walden", 1.0, review = Review(3.5, day(2026, 11, 9), "")),
        )
        val audio = listOf(
            AudiobookRecord(
                id = "x", title = "North", author = "A", narrator = "A. Ionescu", tracks = emptyList(), marks = emptyList(), hasCover = false,
                added = day(2026, 1, 1), opened = day(2026, 11, 2), progress = 1.0, source = AudioSource("folder", null, null, null),
            ),
        )
        val items = finishedItems(books, audio, zone = ZONE)
        assertEquals(listOf("book:a", "book:c", "audio:x"), items.map { it.key })
        assertEquals(day(2026, 11, 17), items[0].finishedOn)
        assertEquals(day(2026, 11, 9), items[1].finishedOn)
        assertEquals(3.5, items[1].stars, 0.0)
        assertEquals(FinishedKind.AUDIO, items[2].kind)
        assertEquals("A. Ionescu", items[2].narrator)
        assertEquals(day(2026, 11, 2), items[2].finishedOn)
        assertEquals(day(2026, 1, 1), finishedDay(book("z", "Z", 1.0, opened = null), zone = ZONE))
    }

    // A review keeps its day as the local midnight where it was set (here Bucharest's
    // 1 January); read in London or New York it is still 1 January there, not 31 December. A plain instant (not a midnight
    // anywhere) is the day it falls on where it is read, as before.
    @Test fun aReviewsDayStaysItsDayInAnotherTimeZone() {
        val reviewed = book("c", "Walden", 1.0, review = Review(4.0, day(2027, 1, 1), ""))
        for (name in listOf("Europe/London", "America/New_York", "Asia/Tokyo", "Europe/Bucharest")) {
            val zone = TimeZone.getTimeZone(name)
            val midnight = Calendar.getInstance(zone).run { clear(); set(2027, 0, 1); timeInMillis }
            assertEquals(name, midnight, finishedDay(reviewed, zone = zone))
        }
        val instant = book("d", "Kim", 1.0, review = Review(4.0, day(2026, 11, 9, hour = 15) + 1234, ""))
        assertEquals(day(2026, 11, 9), finishedDay(instant, zone = ZONE))
    }

    @Test fun cutsWeeksFromMondayMonthsAndYearsNowOrBefore() {
        val now = day(2026, 11, 18, 15) // Wed 18 Nov 2026
        val week = periodRange(FinishedPeriod.WEEK, 0, now, ZONE)
        assertEquals(listOf(day(2026, 11, 16), day(2026, 11, 23)), listOf(week.start, week.end))
        assertEquals(day(2026, 11, 9), periodRange(FinishedPeriod.WEEK, -1, now, ZONE).start)
        assertEquals(day(2025, 12, 1), periodRange(FinishedPeriod.MONTH, -11, now, ZONE).start)
        assertEquals(day(2027, 1, 1), periodRange(FinishedPeriod.YEAR, 0, now, ZONE).end)
        assertEquals("November 2026", periodTitle(periodRange(FinishedPeriod.MONTH, 0, now, ZONE), ZONE))
        assertEquals("This week", periodTitle(week, ZONE))
        assertEquals("Week of 9 Nov 2026", periodTitle(periodRange(FinishedPeriod.WEEK, -1, now, ZONE), ZONE))
        assertEquals("in November", periodPhrase(periodRange(FinishedPeriod.MONTH, 0, now, ZONE), now, ZONE))
        assertEquals("in December 2025", periodPhrase(periodRange(FinishedPeriod.MONTH, -11, now, ZONE), now, ZONE))
        assertEquals("in 2026", periodPhrase(periodRange(FinishedPeriod.YEAR, 0, now, ZONE), now, ZONE))
    }

    @Test fun countsBothKindsLeavingOutOneThatHasNone() {
        val items = listOf(item("book:a", 1), item("book:b", 2), item("book:c", 3), item("audio:x", 4))
        assertEquals("3 books and 1 audiobook", countLine(items))
        assertEquals("1 audiobook", countLine(only(items, FinishedInclude.AUDIO)))
        assertEquals("", countLine(emptyList()))
    }

    @Test fun arrangesByDateByStarsOrByTitle() {
        val items = listOf(item("book:a", day(2026, 11, 1), 4.0), item("book:b", day(2026, 11, 5), 5.0), item("audio:x", day(2026, 11, 3), 0.0))
        assertEquals(listOf("book:b", "audio:x", "book:a"), arrange(items, Arrange.DATE).map { it.key })
        assertEquals(listOf("book:b", "book:a", "audio:x"), arrange(items, Arrange.STARS).map { it.key })
        assertEquals(listOf("Austen", "Zola"), arrange(listOf(item("book:z", 1, 0.0, "Zola"), item("book:a", 2, 0.0, "Austen")), Arrange.TITLE).map { it.title })
        // The week of Wed 4 Nov runs Monday 2 to Sunday 8: Sunday 1 Nov is the week before.
        assertEquals(listOf("book:b", "audio:x"), inRange(items, periodRange(FinishedPeriod.WEEK, 0, day(2026, 11, 4), ZONE)).map { it.key })
    }

    @Test fun takesAllTimeAsOnePeriod() {
        val all = periodRange(FinishedPeriod.ALL, 0, day(2026, 11, 18), ZONE)
        assertEquals(2, inRange(listOf(item("book:old", day(2001, 1, 1)), item("book:new", day(2026, 11, 1))), all).size)
        assertEquals("All time", periodTitle(all, ZONE))
    }

    /** Reviews has no year to pick: a picture shared from it is named by its books, and Year is offered for one year's. */
    @Test fun aPictureIsOfTheYearItsBooksAreAllOfElseOfAllTime() {
        val now = day(2026, 12, 21)
        fun of(vararg days: Long) = periodHolding(days.mapIndexed { i, d -> item("book:$i", d) }, now, ZONE)
        assertEquals("2026", periodTitle(of(day(2026, 1, 1), day(2026, 12, 31)), ZONE))
        val last = of(day(2025, 12, 31), day(2025, 3, 2))
        assertEquals("2025", periodTitle(last, ZONE))
        assertEquals(listOf(FinishedPeriod.YEAR, -1), listOf(last.period, last.offset))
        assertEquals("All time", periodTitle(of(day(2025, 12, 31), day(2026, 1, 1)), ZONE))
        assertEquals("All time", periodTitle(of(), ZONE))
    }
}

/** test/still-shared.test.ts ("what is still shared"); Libri's face by the stars is the app's. */
class StillSharedTest {
    private fun i(key: String, stars: Double = 4.0, line: String = "") = item(key, 1, stars, title = key.substringAfter(':'), line = line)

    private fun now(all: List<FinishedItem>, finished: List<String> = all.map { it.key }) = SharedRecords(all.associateBy { it.key }, finished.toSet())
    private fun keys(items: List<FinishedItem>) = items.map { it.key }

    private val given = listOf(i("book:a"), i("book:b"), i("audio:c"))
    private val was = keys(given).toSet()

    @Test fun keepsTheBooksAsTheyAreInTheirOrderWhenNothingHappenedToThem() {
        assertEquals(listOf("book:a", "book:b", "audio:c"), keys(stillShared(given, was, now(given))))
    }

    @Test fun letsGoOfABookWhoseReviewWasRemoved() {
        val left = stillShared(given, was, now(listOf(i("book:a"), i("book:b", 0.0), i("audio:c"))))
        assertEquals(listOf("book:a", "audio:c"), keys(left))
    }

    @Test fun letsGoOfABookBackOnTheShelfAndOfOneThatIsGone() {
        assertEquals(listOf("book:a", "audio:c"), keys(stillShared(given, was, now(given, listOf("book:a", "audio:c")))))
        assertEquals(listOf("book:a", "book:b"), keys(stillShared(given, was, now(listOf(i("book:a"), i("book:b"))))))
        assertEquals(emptyList<FinishedItem>(), stillShared(given, was, now(emptyList())))
    }

    @Test fun takesTheStarsAndTheWordsAsTheyAreNow() {
        val left = stillShared(given, was, now(listOf(i("book:a", 2.5, "Slow"), i("book:b"), i("audio:c"))))
        assertEquals(2.5, left[0].stars, 0.0)
        assertEquals("Slow", left[0].line)
        // Stars taken off, the words kept: still a review.
        assertEquals(listOf("book:a"), keys(stillShared(listOf(i("book:a", 3.0, "Good")), setOf("book:a"), now(listOf(i("book:a", 0.0, "Good"))))))
    }

    @Test fun keepsABookWithoutAReviewAndOnePickedOnTheShelfBeforeItsEnd() {
        assertEquals(listOf("book:a"), keys(stillShared(listOf(i("book:a", 0.0)), setOf("book:a"), now(listOf(i("book:a", 0.0))))))
        assertEquals(listOf("book:a"), keys(stillShared(listOf(i("book:a", 0.0)), emptySet(), now(listOf(i("book:a", 0.0)), emptyList()))))
    }
}
