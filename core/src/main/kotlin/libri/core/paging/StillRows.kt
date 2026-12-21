package libri.core.paging

import kotlin.math.max
import kotlin.math.min

/**
 * What a list that turns a page at a time (E-ink) takes for its rows, and which part of the screen a page draws. Tops
 * and bottoms in px from the list's top, in order, the first `count` of each.
 */
object StillRows {
    /**
     * Whether things standing at `tops[i]` to `bottoms[i]` stand one under the next, none beside another: they may
     * overlap a little (a shared border, the room of a shadow), not by half of either. Only what is seen is asked about:
     * an empty gap, thinner than the shadows that reach into it, would count as standing beside its neighbor.
     */
    fun stacked(tops: IntArray, bottoms: IntArray, count: Int): Boolean {
        for (i in 1 until count) {
            val least = min(bottoms[i] - tops[i], bottoms[i - 1] - tops[i - 1])
            if (tops[i] < bottoms[i - 1] - least / 2) return false
        }
        return count > 0
    }

    /**
     * Where the page at `top`, `room` px high, starts and stops drawing, into `out` (from, to; px from the list's top):
     * its whole rows and no part of another. Where parts share their shadows' room with a row not shown, halfway between
     * the two. A page partway down a row taller than a page is drawn from its very top.
     */
    fun drawn(tops: IntArray, bottoms: IntArray, count: Int, top: Int, room: Int, out: IntArray) {
        var end = top
        var cut = Int.MAX_VALUE
        var above = top
        var begins = false
        for (i in 0 until count) {
            if (tops[i] < top) {
                above = max(above, bottoms[i])
                continue
            }
            if (tops[i] == top) begins = true
            if (bottoms[i] <= top + room) end = max(end, bottoms[i]) else cut = min(cut, tops[i])
        }
        if (end == top) end = top + room
        if (cut in (top + 1) until end) end = (cut + end) / 2
        out[0] = if (begins) top + (above - top).coerceAtMost(room) / 2 else top
        out[1] = end
    }
}
