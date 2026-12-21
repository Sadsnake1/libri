package libri.core.stats

import libri.core.library.isFinished
import libri.core.library.sortable
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.model.Review
import libri.core.util.shortDate
import java.text.Collator
import java.util.Calendar
import java.util.TimeZone

/* Finished books and audiobooks by period: counted, sorted and put in words for Reviews, Stats and the share boards. */

object FinishedKind {
    const val BOOK = "book"
    const val AUDIO = "audio"
}

object FinishedPeriod {
    const val WEEK = "week"
    const val MONTH = "month"
    const val YEAR = "year"
    const val ALL = "all"
}

/** Which kinds a list or an image takes: the filter's All is `both`. */
object FinishedInclude {
    const val BOOKS = "books"
    const val AUDIO = "audio"
    const val BOTH = "both"
}

object Arrange {
    const val DATE = "date"
    const val STARS = "stars"
    const val TITLE = "title"
}

data class FinishedItem(
    /** "book:<id>" or "audio:<id>". */
    val key: String,
    /** A FinishedKind. */
    val kind: String,
    val id: String,
    val title: String,
    val author: String,
    /** "" for a book. */
    val narrator: String,
    /** Local midnight. */
    val finishedOn: Long,
    /** 0.5 to 5, or 0 when not rated. */
    val stars: Double,
    val line: String,
    val hasCover: Boolean,
    /** Removed or missing: in Reviews with its review, but not on the shelf. */
    val gone: Boolean = false,
)

private fun finishedDayOf(review: Review?, finishedAt: Long?, opened: Long?, added: Long, now: Long, zone: TimeZone): Long {
    val reviewed = review?.finishedOn ?: 0L
    if (reviewed > 0) return keptDay(reviewed, zone)
    val marked = finishedAt ?: opened ?: added
    return dayOf(if (marked > 0) marked else now, zone)
}

/**
 * A review's day, kept as the local midnight where it was set, as the same date's midnight in `zone` (1 January set in
 * Bucharest is not 31 December in London). A midnight is a whole quarter hour, and its date is the nearest UTC
 * midnight's for any zone within twelve hours of UTC. Any other instant (an older backup's) is the day it falls on.
 */
private fun keptDay(at: Long, zone: TimeZone): Long {
    if (at % QUARTER_HOUR != 0L) return dayOf(at, zone)
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = Math.floorDiv(at + DAY / 2, DAY) * DAY }
    return localDate(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), zone)
}

private const val DAY = 86_400_000L
private const val QUARTER_HOUR = 900_000L

fun finishedDay(book: BookRecord, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Long =
    finishedDayOf(book.review, book.finishedAt, book.opened, book.added, now, zone)

fun finishedDay(audiobook: AudiobookRecord, now: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Long =
    finishedDayOf(audiobook.review, audiobook.finishedAt, audiobook.opened, audiobook.added, now, zone)

private fun toItem(book: BookRecord, now: Long, zone: TimeZone) = FinishedItem(
    key = "${FinishedKind.BOOK}:${book.id}", kind = FinishedKind.BOOK, id = book.id, title = book.title, author = book.author,
    narrator = "", finishedOn = finishedDay(book, now, zone), stars = book.review?.stars ?: 0.0, line = book.review?.line ?: "",
    hasCover = book.hasCover, gone = book.removed || book.missing,
)

private fun toItem(audiobook: AudiobookRecord, now: Long, zone: TimeZone) = FinishedItem(
    key = "${FinishedKind.AUDIO}:${audiobook.id}", kind = FinishedKind.AUDIO, id = audiobook.id, title = audiobook.title,
    author = audiobook.author, narrator = audiobook.narrator, finishedOn = finishedDay(audiobook, now, zone),
    stars = audiobook.review?.stars ?: 0.0, line = audiobook.review?.line ?: "", hasCover = audiobook.hasCover,
    gone = audiobook.removed || audiobook.missing,
)

/** Every finished one of these books and audiobooks, newest first. */
fun finishedItems(
    books: List<BookRecord>,
    audiobooks: List<AudiobookRecord>,
    now: Long = System.currentTimeMillis(),
    zone: TimeZone = TimeZone.getDefault(),
): List<FinishedItem> = arrange(
    books.filter { isFinished(sortable(it)) }.map { toItem(it, now, zone) } +
        audiobooks.filter { isFinished(sortable(it)) }.map { toItem(it, now, zone) },
    Arrange.DATE,
)

/** The items for these keys, finished or not: books just marked finished, to be rated; those a picture was made of. */
fun itemsForKeys(
    books: List<BookRecord>,
    audiobooks: List<AudiobookRecord>,
    keys: List<String>,
    now: Long = System.currentTimeMillis(),
    zone: TimeZone = TimeZone.getDefault(),
): List<FinishedItem> {
    val wanted = keys.toHashSet()
    return (books.map { toItem(it, now, zone) } + audiobooks.map { toItem(it, now, zone) }).filter { it.key in wanted }
}

class SharedRecords(
    val all: Map<String, FinishedItem>,
    val finished: Set<String>,
)

/**
 * The items still shared once a review or a book changed, each as it is now: one whose review was removed, that is no
 * longer finished, or that is gone, leaves. A book picked on the shelf before its end stays.
 */
fun stillShared(given: List<FinishedItem>, wasFinished: Set<String>, records: SharedRecords): List<FinishedItem> {
    fun reviewed(i: FinishedItem) = i.stars > 0 || i.line != ""
    return given.mapNotNull { i ->
        val current = records.all[i.key]
        when {
            current == null -> null
            reviewed(i) && !reviewed(current) -> null
            i.key in wasFinished && i.key !in records.finished -> null
            else -> current
        }
    }
}

data class PeriodRange(
    /** A FinishedPeriod. */
    val period: String,
    /** 0 the one now, -1 the one before, and so on. */
    val offset: Int,
    /** Local midnight of the first day, and of the day after the last. */
    val start: Long,
    val end: Long,
)

private fun calendarAt(at: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone).apply { timeInMillis = at }

private fun yearOf(at: Long, zone: TimeZone): Int = calendarAt(at, zone).get(Calendar.YEAR)

/** A week (from Monday), a month or a year: the one now, or `offset` before it; or all time. */
fun periodRange(period: String, offset: Int, now: Long, zone: TimeZone = TimeZone.getDefault()): PeriodRange {
    val at = calendarAt(now, zone)
    val y = at.get(Calendar.YEAR)
    if (period == FinishedPeriod.ALL) return PeriodRange(period, 0, 0L, localDate(y + 1, 0, 1, zone))
    val m = at.get(Calendar.MONTH)
    if (period == FinishedPeriod.YEAR) return PeriodRange(period, offset, localDate(y + offset, 0, 1, zone), localDate(y + offset + 1, 0, 1, zone))
    if (period == FinishedPeriod.MONTH) return PeriodRange(period, offset, localDate(y, m + offset, 1, zone), localDate(y, m + offset + 1, 1, zone))
    val monday = at.get(Calendar.DAY_OF_MONTH) - ((jsWeekday(at) + 6) % 7) + offset * 7
    return PeriodRange(period, offset, localDate(y, m, monday, zone), localDate(y, m, monday + 7, zone))
}

/** The period books are of, for a picture of them: the year they were all finished in, or all time when they span more. */
fun periodHolding(items: List<FinishedItem>, now: Long, zone: TimeZone = TimeZone.getDefault()): PeriodRange {
    val years = items.mapTo(HashSet()) { yearOf(it.finishedOn, zone) }
    return if (years.size == 1) periodRange(FinishedPeriod.YEAR, years.first() - yearOf(now, zone), now, zone) else periodRange(FinishedPeriod.ALL, 0, now, zone)
}

fun inRange(items: List<FinishedItem>, r: PeriodRange): List<FinishedItem> = items.filter { it.finishedOn >= r.start && it.finishedOn < r.end }

fun only(items: List<FinishedItem>, include: String): List<FinishedItem> =
    if (include == FinishedInclude.BOTH) items.toList()
    else items.filter { if (include == FinishedInclude.BOOKS) it.kind == FinishedKind.BOOK else it.kind == FinishedKind.AUDIO }

private fun plural(n: Int, one: String) = "$n $one${if (n == 1) "" else "s"}"

/** "3 books and 1 audiobook", leaving out a kind that has none; "" for none at all. */
fun countLine(items: List<FinishedItem>): String {
    val books = items.count { it.kind == FinishedKind.BOOK }
    val audio = items.size - books
    return listOf(if (books != 0) plural(books, "book") else "", if (audio != 0) plural(audio, "audiobook") else "").filter { it.isNotEmpty() }.joinToString(" and ")
}

private fun monthName(at: Long, zone: TimeZone): String = MONTHS_LONG[calendarAt(at, zone).get(Calendar.MONTH)]

/** "November 2026". */
private fun monthYear(at: Long, zone: TimeZone): String {
    val c = calendarAt(at, zone)
    return "${MONTHS_LONG[c.get(Calendar.MONTH)]} ${c.get(Calendar.YEAR)}"
}

/** "This week" or "Week of 10 Nov 2026", "November 2026", "2026". */
fun periodTitle(r: PeriodRange, zone: TimeZone = TimeZone.getDefault()): String = when (r.period) {
    FinishedPeriod.ALL -> "All time"
    FinishedPeriod.YEAR -> yearOf(r.start, zone).toString()
    FinishedPeriod.MONTH -> monthYear(r.start, zone)
    else -> if (r.offset == 0) "This week" else "Week of ${shortDate(r.start, withYear = true, zone = zone)}"
}

/** After a count: "this week", "the week of 10 Nov 2026", "in November", "in November 2025", "in 2026". */
fun periodPhrase(r: PeriodRange, now: Long, zone: TimeZone = TimeZone.getDefault()): String = when (r.period) {
    FinishedPeriod.ALL -> "so far"
    FinishedPeriod.YEAR -> "in ${yearOf(r.start, zone)}"
    FinishedPeriod.MONTH -> {
        val sameYear = yearOf(r.start, zone) == yearOf(now, zone)
        "in ${if (sameYear) monthName(r.start, zone) else monthYear(r.start, zone)}"
    }
    else -> if (r.offset == 0) "this week" else "the week of ${shortDate(r.start, withYear = true, zone = zone)}"
}

private inline fun Int.ifTied(next: () -> Int): Int = if (this != 0) this else next()

/** Newest first; most stars first (then newest); or by title (`mode` an Arrange). */
fun arrange(items: List<FinishedItem>, mode: String): List<FinishedItem> {
    // The phone's language, every difference counted.
    val titles = Collator.getInstance()
    val byDate = Comparator<FinishedItem> { a, b -> b.finishedOn.compareTo(a.finishedOn).ifTied { titles.compare(a.title, b.title) } }
    return when (mode) {
        Arrange.STARS -> items.sortedWith { a, b -> b.stars.compareTo(a.stars).ifTied { byDate.compare(a, b) } }
        Arrange.TITLE -> items.sortedWith { a, b -> titles.compare(a.title, b.title).ifTied { byDate.compare(a, b) } }
        else -> items.sortedWith(byDate)
    }
}

object FinishedSort {
    const val DATE = Arrange.DATE
    const val STARS = Arrange.STARS
    const val TITLE = Arrange.TITLE
    const val AUTHOR = "author"
}

val FINISHED_SORTS: List<String> = listOf(FinishedSort.DATE, FinishedSort.STARS, FinishedSort.TITLE, FinishedSort.AUTHOR)

/**
 * Names compared in the phone's language with case and marks aside and numbers by value. java.text cannot compare
 * numbers by value, so each run of digits is rewritten to sort so: its length's length, its length, its digits without
 * leading zeros ("7" becomes "117", "10" becomes "1210").
 */
private class NameCollator {
    private val collator: Collator = Collator.getInstance().apply {
        strength = Collator.PRIMARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }

    fun compare(a: String, b: String): Int = collator.compare(numbered(a), numbered(b))

    private fun numbered(text: String): String {
        if (text.none { it in '0'..'9' }) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            if (text[i] !in '0'..'9') {
                out.append(text[i++])
                continue
            }
            var from = i
            while (i < text.length && text[i] in '0'..'9') i++
            while (from < i - 1 && text[from] == '0') from++
            val count = (i - from).toString()
            out.append(count.length).append(count).append(text, from, i)
        }
        return out.toString()
    }
}

/** The items in a FinishedSort order: Author by name (those without one last), then by title; the rest as arrange. */
fun sortFinished(items: List<FinishedItem>, sort: String): List<FinishedItem> {
    if (sort != FinishedSort.AUTHOR) return arrange(items, sort)
    val names = NameCollator()
    return items.sortedWith { a, b ->
        if (a.author.isEmpty() != b.author.isEmpty()) {
            if (a.author.isNotEmpty()) -1 else 1
        } else {
            names.compare(a.author, b.author).ifTied { names.compare(a.title, b.title) }
        }
    }
}

val FINISHED_SORT_LABELS: Map<String, String> = linkedMapOf(
    FinishedSort.DATE to "Date finished",
    FinishedSort.STARS to "Stars",
    FinishedSort.TITLE to "Title",
    FinishedSort.AUTHOR to "Author",
)

/** A sort's direction in words: as it comes, and reversed. */
private val DIRECTION_WORDS: Map<String, Pair<String, String>> = mapOf(
    FinishedSort.DATE to ("newest first" to "oldest first"),
    FinishedSort.STARS to ("most first" to "fewest first"),
    FinishedSort.TITLE to ("A to Z" to "Z to A"),
    FinishedSort.AUTHOR to ("A to Z" to "Z to A"),
)

/** "Stars, most first". */
fun finishedSortWords(by: String, reversed: Boolean): String {
    val words = DIRECTION_WORDS[by]
    return "${FINISHED_SORT_LABELS[by]}, ${if (reversed) words?.second else words?.first}"
}

data class FinishedDiffers(val sort: Boolean, val filter: Boolean)

/** What of Reviews differs from its usual (Stars, most first, and All). */
fun finishedDiffers(by: String, reversed: Boolean, include: String): FinishedDiffers =
    FinishedDiffers(sort = by != FinishedSort.STARS || reversed, filter = include != FinishedInclude.BOTH)

