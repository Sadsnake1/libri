package libri.core.audio

import kotlin.math.max
import kotlin.math.min

/**
 * The player's box laid out in px from its inner top-left: the cover's square in its margin, then the chapter line, the
 * times' row and the transport stacked, [rowsWide] across. Wide, the cover stands left and the rows right.
 */
class DeckSizes(
    val wide: Boolean,
    val coverSide: Int,
    val coverLeft: Int,
    val coverTop: Int,
    val rowsLeft: Int,
    val rowsTop: Int,
    val rowsWide: Int,
    val lineTall: Int,
    val seekTall: Int,
    val transportTall: Int,
    /** The whole box's height, never more than the room given. */
    val tall: Int,
) {
    // All in dp, except the share.
    companion object {
        const val PAD = 10f
        /** Upright, the most of the box's inner width the cover takes. */
        const val COVER_SHARE = 0.8f
        /** The chapter line's, the times' and the transport's heights. */
        const val LINE_H = 60f
        const val SEEK_H = 82f
        const val TRANSPORT_H = 128f
        /** The cover's least before the transport gives up height on a short screen, and the transport's least. */
        const val COVER_LEAST = 120f
        const val TRANSPORT_LEAST = 64f
        /** A cover smaller than this is dropped, and the rows have its room. */
        const val COVER_SMALLEST = 64f
        /** Each row's least once the cover is gone: the chapter keys, the slider's knob, the play mark, with air. */
        const val LINE_LEAST = 44f
        const val SEEK_LEAST = 40f
        const val TRANSPORT_SMALLEST = 48f
        /**
         * The rows' least width beside the cover: the chapter keys take 112, leaving the chapter cell room for
         * "Ch. 123 of 168" and "12.5% · 13h 29 left". Narrower, the box stays upright.
         */
        const val ROWS_LEAST = 260f
    }
}

/**
 * Wide: wider than tall, the rows beside the cover at least [DeckSizes.ROWS_LEAST] across, and the cover beside them no
 * smaller than over them (a near-square screen keeps the larger upright cover).
 */
fun deckWide(across: Int, given: Int, density: Float): Boolean {
    if (given !in 1 until across) return false
    val wide = deckSizes(across, given, density, wide = true)
    return wide.rowsWide >= (DeckSizes.ROWS_LEAST * density + 0.5f).toInt() &&
        wide.coverSide >= deckSizes(across, given, density, wide = false).coverSide
}

/**
 * The box in `across` × `given` px (`given` very large when the height is free), never taller than `given`.
 *
 * Upright, the cover takes the height the rows leave, up to [DeckSizes.COVER_SHARE] of the width, or given `coverEdge`
 * (px) as wide as the chapter line's box set that far in from the sides, its foot `lineInset` px into the line's row (on
 * the box's top line); below [DeckSizes.COVER_LEAST] the transport gives up height too, and below
 * [DeckSizes.COVER_SMALLEST] the cover is dropped.
 * Wide, the cover is as tall as the box (half its width at most) and the transport takes what the other rows leave, up
 * to twice its upright height. Shorter still, the rows share what is left ([rowHeights]).
 */
fun deckSizes(across: Int, given: Int, density: Float, wide: Boolean = deckWide(across, given, density), coverEdge: Int = -1, lineInset: Int = 0): DeckSizes {
    fun px(dp: Float): Int = (dp * density + 0.5f).toInt()
    val room = max(0, given)
    val pad = px(DeckSizes.PAD)
    val lineH = px(DeckSizes.LINE_H)
    val seekH = px(DeckSizes.SEEK_H)
    val most = px(DeckSizes.TRANSPORT_H)
    val least = px(DeckSizes.TRANSPORT_LEAST)
    val leasts = intArrayOf(px(DeckSizes.LINE_LEAST), px(DeckSizes.SEEK_LEAST), px(DeckSizes.TRANSPORT_SMALLEST))
    if (!wide) {
        val onLine = coverEdge >= 0
        val widest = if (onLine) max(0, across - 2 * coverEdge) else ((across - 2 * pad) * DeckSizes.COVER_SHARE).toInt()
        // Between the cover's foot and the rows' top: its margin, or on the line's box (into the line's row); standing on
        // the box, the cover has no margin over it either, so it can take the box's whole width.
        val gap = if (onLine) -lineInset else pad
        val above = if (onLine) 0 else pad
        val floor = min(px(DeckSizes.COVER_LEAST), widest)
        var t = most
        var s = min(widest, room - above - gap - lineH - seekH - t)
        if (s < floor) {
            val give = min(floor - s, t - least)
            t -= give
            s += give
        }
        if (s < px(DeckSizes.COVER_SMALLEST)) {
            s = 0
            t = most
        }
        // The cover in its margin, or with no cover what is left of the margin.
        val rowsWant = lineH + seekH + t
        val top = if (s > 0) above + s + gap else min(2 * pad, max(0, room - rowsWant))
        val rows = rowHeights(min(rowsWant, room - top), intArrayOf(lineH, seekH, t), leasts)
        return DeckSizes(false, s, (across - s) / 2, if (s > 0) above else top / 2, 0, top, across, rows[0], rows[1], rows[2], top + rows.sum())
    }
    val tallest = min(room, lineH + seekH + 2 * most)
    val s = max(0, min(tallest - 2 * pad, across / 2 - 2 * pad))
    val h = min(room, max(s + 2 * pad, lineH + seekH + least))
    val rows = rowHeights(h, intArrayOf(lineH, seekH, max(least, h - lineH - seekH)), leasts)
    val rowsLeft = min(across, s + 2 * pad)
    return DeckSizes(true, s, min(pad, across - s), (h - s) / 2, rowsLeft, 0, across - rowsLeft, rows[0], rows[1], rows[2], h)
}

/**
 * The three rows' heights in `room` px, summing to at most `room`: `want` while they fit; else each gives up the lack in
 * proportion to its air above `least`; below all the leasts, each takes `room` in proportion to its least.
 */
private fun rowHeights(room: Int, want: IntArray, least: IntArray): IntArray {
    val wanted = want.sum()
    if (room >= wanted) return want
    val floor = least.sum()
    val out = IntArray(want.size)
    if (room >= floor) {
        val lack = wanted - room
        val air = wanted - floor
        var taken = 0
        for (i in 0 until want.size - 1) {
            val off = (lack.toLong() * (want[i] - least[i]) / air).toInt()
            out[i] = want[i] - off
            taken += off
        }
        out[want.size - 1] = want[want.size - 1] - (lack - taken)
        return out
    }
    val r = max(0, room)
    var given = 0
    for (i in 0 until least.size - 1) {
        out[i] = (r.toLong() * least[i] / floor).toInt()
        given += out[i]
    }
    out[least.size - 1] = r - given
    return out
}
