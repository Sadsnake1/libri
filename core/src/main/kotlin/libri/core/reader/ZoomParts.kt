package libri.core.reader

import kotlin.math.ceil

/**
 * E-ink: a zoomed PDF or comic page shown by parts, read across then down (across from the right in a right-to-left
 * book), each a view's worth and overlapping the next by a tenth or more, so no line is cut at a part's edge alone.
 * Sizes are at zoom 1 in the view's px; a part is where the view's top-left corner stands on the page.
 */
object ZoomParts {
    /** The parts' (left, top) pairs in reading order; one, centered, where the view holds the page whole. */
    fun of(pageW: Float, pageH: Float, viewW: Float, viewH: Float, zoom: Float, rightToLeft: Boolean): FloatArray {
        val xs = stops(pageW, viewW / zoom)
        val ys = stops(pageH, viewH / zoom)
        val out = FloatArray(xs.size * ys.size * 2)
        var k = 0
        for (y in ys) for (i in xs.indices) {
            out[k++] = xs[if (rightToLeft) xs.size - 1 - i else i]
            out[k++] = y
        }
        return out
    }

    /** One way: a stop for each view's worth, from the page's start to its end, evenly apart. */
    private fun stops(page: Float, seen: Float): FloatArray {
        if (page <= seen + EDGE) return floatArrayOf((page - seen) / 2)
        val n = 1 + ceil((page - seen) / (seen * (1 - OVERLAP)) - 1e-4f).toInt()
        return FloatArray(n) { i -> (page - seen) * i / (n - 1) }
    }

    /** The part whose corner is nearest the view's at (left, top). */
    fun nearest(parts: FloatArray, left: Float, top: Float): Int {
        var best = 0
        var bestD = Float.MAX_VALUE
        for (i in 0 until parts.size / 2) {
            val dx = parts[i * 2] - left
            val dy = parts[i * 2 + 1] - top
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** The part a step from `at` goes to: the next, or the one before; null past either end, where the page turns. */
    fun next(at: Int, count: Int, forward: Boolean): Int? {
        val to = if (forward) at + 1 else at - 1
        return if (to in 0 until count) to else null
    }

    /** The part a page turned to shows: its first going on, its last going back. */
    fun landing(count: Int, forward: Boolean): Int = if (forward) 0 else count - 1

    /** Each part overlaps the next by at least this share of the view. */
    private const val OVERLAP = 0.1f
    /** A page no more than this many px wider (or taller) than the view is shown in one. */
    private const val EDGE = 0.5f
}
