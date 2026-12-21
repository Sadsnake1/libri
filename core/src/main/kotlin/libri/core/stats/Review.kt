package libri.core.stats

import libri.core.model.Review
import libri.core.util.jsTrim
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/*
 * A review (libri.core.model.Review), kept on the book's or audiobook's record so a backup carries it:
 *   stars       0.5 to 5 in halves; 0 when only a line or a day was given.
 *   finishedOn  local midnight, ms.
 *   line        at most REVIEW_LINE_MAX characters; still stored and kept as it is, but shown nowhere.
 */

const val REVIEW_LINE_MAX = 200

fun halfStars(v: Double): Double {
    if (!v.isFinite()) return 0.0
    return minOf(5.0, maxOf(0.0, Math.round(v * 2) / 2.0))
}

/** Local midnight of the day `at` falls on. */
fun dayOf(at: Long, zone: TimeZone = TimeZone.getDefault()): Long {
    val d = Calendar.getInstance(zone)
    d.timeInMillis = at
    d.set(Calendar.HOUR_OF_DAY, 0)
    d.set(Calendar.MINUTE, 0)
    d.set(Calendar.SECOND, 0)
    d.set(Calendar.MILLISECOND, 0)
    return d.timeInMillis
}

/** A tap on star `n` (1 to 5): that many stars; tapped again, half of it; a third time, the one below. */
fun tapStar(current: Double, n: Int): Double {
    if (current == n.toDouble()) return n - 0.5
    if (current == n - 0.5) return n - 1.0
    return n.toDouble()
}

/** Null when there is nothing worth keeping. */
fun parseReview(v: Any?): Review? {
    val r = v as? Map<*, *> ?: return null
    val stars = (r["stars"] as? Number)?.let { halfStars(it.toDouble()) } ?: 0.0
    val line = (r["line"] as? String)?.let(::jsTrim)?.take(REVIEW_LINE_MAX) ?: ""
    val finishedOn = (r["finishedOn"] as? Number)?.toDouble()?.takeIf { it.isFinite() }?.toLong() ?: 0L
    if (stars == 0.0 && line.isEmpty() && finishedOn <= 0) return null
    return Review(stars, finishedOn, line)
}

fun reviewFields(review: Review): Map<String, Any?> =
    linkedMapOf("stars" to review.stars, "finishedOn" to review.finishedOn, "line" to review.line)

/** What a Rate page saves: `review`, or, null, that the review goes. */
class RateSave(val review: Review?)

/**
 * What a Rate page saves as it closes, or as Libri is left with it open; null for nothing. `now` is the page's stars and
 * day, saved when it has stars and they or the day differ from `last`, the review saved before (the record's, or the
 * page's own last save). With no stars the review goes only when Remove review took them off (`removed`): stars tapped
 * away are no removal.
 */
fun rateSave(last: Review?, now: Review, removed: Boolean): RateSave? = when {
    now.stars > 0 -> if (last != null && last.stars == now.stars && last.finishedOn == now.finishedOn) null else RateSave(now)
    removed && last != null && last.stars > 0 -> RateSave(null)
    else -> null
}

/** "4.5", "4", or "" for no stars. */
fun starsLabel(stars: Double): String {
    if (stars <= 0) return ""
    return if (stars == Math.floor(stars) && stars.isFinite()) stars.toLong().toString() else String.format(Locale.ROOT, "%.1f", stars)
}

/**
 * What a sheet of Rate pages has saved, by page: the save last sent, which the page's next save is weighed against
 * ([rateSave]), and the last one stored. A save that fails puts its page back to its last stored save, so a page
 * whose earlier save worked still counts as rated; a later save of that page on its way keeps its place. Saves are
 * answered in the order they were sent.
 */
class RateSaves {
    private val sent = HashMap<Int, RateSave>()
    private val stored = HashMap<Int, RateSave>()

    /** What page `i` has to save, kept as sent; null when there is nothing to save. */
    fun toSave(i: Int, now: Review, removed: Boolean): RateSave? = rateSave(sent[i]?.review, now, removed)?.also { sent[i] = it }

    /** Page `i`'s `save` answered: `worked`, or failed. */
    fun answered(i: Int, save: RateSave, worked: Boolean) {
        if (worked) { stored[i] = save; return }
        if (sent[i] !== save) return
        val before = stored[i]
        if (before != null) sent[i] = before else sent.remove(i)
    }

    /** Page `i` has a review saved, or one on its way. */
    fun rated(i: Int): Boolean = sent[i]?.review != null
}
