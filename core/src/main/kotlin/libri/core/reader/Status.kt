package libri.core.reader

import java.util.Calendar
import java.util.TimeZone

/* The status bar under the page: what each of its three places shows, and the reading pace behind "time left". */

/** What one place of the status bar shows, as stored. */
object StatusItem {
    const val NONE = "none"
    const val CHAPTER = "chapter"
    const val CHAPTER_PAGE = "chapterPage"
    const val PAGE = "page"
    const val PAGES_LEFT = "pagesLeft"
    const val PERCENT = "percent"
    const val TIME_CHAPTER = "timeChapter"
    const val TIME_BOOK = "timeBook"
    const val CLOCK = "clock"
    const val BATTERY = "battery"
    /** The clock and the battery in one place, "10:28 · 33%". */
    const val CLOCK_BATTERY = "clockBattery"
}

val STATUS_ITEMS: List<String> = listOf(
    StatusItem.NONE,
    StatusItem.CHAPTER,
    StatusItem.CHAPTER_PAGE,
    StatusItem.PAGE,
    StatusItem.PAGES_LEFT,
    StatusItem.PERCENT,
    StatusItem.TIME_CHAPTER,
    StatusItem.TIME_BOOK,
    StatusItem.CLOCK,
    StatusItem.BATTERY,
    StatusItem.CLOCK_BATTERY,
)

val STATUS_LABELS: Map<String, String> = linkedMapOf(
    StatusItem.NONE to "Nothing",
    StatusItem.CHAPTER to "Chapter title",
    StatusItem.CHAPTER_PAGE to "Chapter and page",
    StatusItem.PAGE to "Page in chapter",
    StatusItem.PAGES_LEFT to "Pages left in chapter",
    StatusItem.PERCENT to "Book percent",
    StatusItem.TIME_CHAPTER to "Time left in chapter",
    StatusItem.TIME_BOOK to "Time left in book",
    StatusItem.CLOCK to "Clock",
    StatusItem.BATTERY to "Battery",
    StatusItem.CLOCK_BATTERY to "Clock · battery",
)

data class StatusContext(
    val chapter: String,
    /** Page in the chapter (1-based) and the chapter's pages, when known. */
    val page: Int?,
    val pages: Int?,
    val fraction: Double,
    /** Estimated time left in ms, or null while the pace is being learned. */
    val msChapter: Long?,
    val msBook: Long?,
    /** Epoch ms, for the clock, read in `zone`. */
    val now: Long,
    /** The battery 0..1, or null where the phone does not say. */
    val battery: Double?,
    val zone: TimeZone = TimeZone.getDefault(),
)

/** The share shown: all on the last page, where the place's fraction (the page's start) would say 99.7%. */
fun shownFraction(fraction: Double, bookPage: Int?, bookPages: Int?): Double =
    if (bookPage != null && bookPages != null && bookPages > 0 && bookPage >= bookPages) 1.0 else fraction

/** The page (from 1) a share of a PDF or comic is on, pages weighed evenly: the slider's preview and where it lands. */
fun pageOfShare(share: Double, pages: Int): Int {
    if (pages < 1) return 1
    return Math.round(share.coerceIn(0.0, 1.0) * pages).toInt().coerceIn(1, pages)
}

/** "45 min", "1 h 20 min", "under a minute". */
fun formatDuration(ms: Long): String {
    val minutes = Math.round(ms / 60000.0)
    if (minutes < 1) return "under a minute"
    if (minutes < 60) return "$minutes min"
    val h = minutes / 60
    val m = minutes % 60
    return if (m != 0L) "$h h $m min" else "$h h"
}

private fun batteryNumber(battery: Double): String = "${Math.round(battery * 100)}%"

/** "09:05". */
private fun clockOf(c: StatusContext): String {
    val at = Calendar.getInstance(c.zone).apply { timeInMillis = c.now }
    return "${at.get(Calendar.HOUR_OF_DAY).toString().padStart(2, '0')}:${at.get(Calendar.MINUTE).toString().padStart(2, '0')}"
}

/** What one place of the status bar says (`item` a StatusItem). */
fun statusItemText(item: String, c: StatusContext): String {
    val page = c.page
    val pages = c.pages
    val pageKnown = page != null && pages != null && pages > 0
    return when (item) {
        StatusItem.NONE -> ""
        StatusItem.CHAPTER -> c.chapter
        StatusItem.CHAPTER_PAGE -> if (pageKnown) "${if (c.chapter.isNotEmpty()) "${c.chapter} · " else "Page "}$page/$pages" else c.chapter
        StatusItem.PAGE -> if (pageKnown) "$page / $pages" else ""
        StatusItem.PAGES_LEFT -> {
            if (!pageKnown) return ""
            val left = pages!! - page!!
            if (left <= 0) "Last page in chapter" else "$left page${if (left == 1) "" else "s"} left in chapter"
        }
        StatusItem.PERCENT -> "${jsFixed(Math.floor(c.fraction * 1000) / 10, 1)}%"
        StatusItem.TIME_CHAPTER -> c.msChapter?.let { "${formatDuration(it)} left in chapter" } ?: "Learning your pace"
        StatusItem.TIME_BOOK -> c.msBook?.let { "${formatDuration(it)} left in book" } ?: "Learning your pace"
        StatusItem.CLOCK -> clockOf(c)
        StatusItem.BATTERY -> c.battery?.let { batteryNumber(it) } ?: ""
        StatusItem.CLOCK_BATTERY -> c.battery?.let { "${clockOf(c)} · ${batteryNumber(it)}" } ?: clockOf(c)
        else -> ""
    }
}

/** Turns faster than this are skimming, slower ones a break: neither counts. */
private const val MIN_PAGE_MS = 1500L
private const val MAX_PAGE_MS = 4 * 60 * 1000L
/** A turn that moves further than this share of the book is a jump: it does not count. */
private const val MAX_PAGE_FRACTION = 0.05
/** Turns needed before an estimate is shown. */
private const val SAMPLES_NEEDED = 3
/** Weight of the newest turn in the running average. */
private const val NEWEST_WEIGHT = 0.25

private fun withSample(average: Double, samples: Int, value: Double): Double {
    val weight = if (samples == 0) 1.0 else NEWEST_WEIGHT
    return average * (1 - weight) + value * weight
}

/** Running averages of the time a page takes and of the book's share a page holds, learned as the reader turns. */
class ReadingPace {
    private var msPerPage = 0.0
    private var fractionPerPage = 0.0
    private var samples = 0
    private var lastTime = 0L
    private var lastFraction = 0.0
    private var turnedBefore = false

    /** A new page is showing. Only forward turns at a reading pace count. */
    fun turned(now: Long, fraction: Double) {
        val had = turnedBefore
        val ms = now - lastTime
        val step = fraction - lastFraction
        turnedBefore = true
        lastTime = now
        lastFraction = fraction
        if (!had) return
        if (step <= 0 || step > MAX_PAGE_FRACTION || ms < MIN_PAGE_MS || ms > MAX_PAGE_MS) return
        msPerPage = withSample(msPerPage, samples, ms.toDouble())
        fractionPerPage = withSample(fractionPerPage, samples, step)
        samples++
    }

    /** The page was turned by a voice reading it: it tells nothing of the reader, nor does the time till the next. */
    fun turnedByVoice() { turnedBefore = false }

    val known: Boolean get() = samples >= SAMPLES_NEEDED

    /** In ms, or null while unknown. */
    fun pagesTime(pages: Int): Long? = if (known) Math.round(maxOf(0, pages) * msPerPage) else null

    /** The rest of the book from `fraction` in ms, or null while unknown. */
    fun bookTime(fraction: Double): Long? {
        if (!known || fractionPerPage <= 0) return null
        return Math.round(((1 - fraction) / fractionPerPage) * msPerPage)
    }
}
