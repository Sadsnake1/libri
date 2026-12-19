package libri.core.reader

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Fit to content (PageFit.CONTENT): the part of a PDF's or a comic's page that holds its print, measured on a small
 * picture of the page as gray values (0 black to 255 white), so the white round it can be left off the screen. A box is
 * four page fractions: left, top, right, bottom.
 */
object ContentBox {
    /** The measuring picture's long side, in px: enough to see a page number, cheap to draw. */
    const val SIDE = 200

    /** A box that is the whole page. */
    fun whole(): FloatArray = floatArrayOf(0f, 0f, 1f, 1f)

    fun isWhole(box: FloatArray): Boolean = box[0] <= 0f && box[1] <= 0f && box[2] >= 1f && box[3] >= 1f

    /**
     * The box round everything darker than the paper, with a little room kept round it. The paper is the light gray most
     * of the page is (white, or a scan's cream); a page with none (blank, or all picture) is shown whole.
     */
    fun measure(gray: IntArray, width: Int, height: Int): FloatArray {
        if (width <= 0 || height <= 0 || gray.size < width * height) return whole()
        val paper = paperOf(gray, width * height) ?: return whole()
        val ink = paper - TOLERANCE
        var x0 = width
        var y0 = height
        var x1 = -1
        var y1 = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (gray[row + x] >= ink) continue
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                y1 = y
            }
        }
        if (x1 < 0) return whole()
        val room = ceil(max(width, height) * ROOM).toInt()
        return floatArrayOf(
            max(0, x0 - room).toFloat() / width,
            max(0, y0 - room).toFloat() / height,
            min(width, x1 + 1 + room).toFloat() / width,
            min(height, y1 + 1 + room).toFloat() / height,
        )
    }

    /**
     * The paper's gray: the light value most pixels have, when those within [BAND] of it are at least [PAPER_SHARE] of
     * the page; null for a page with no such paper.
     */
    private fun paperOf(gray: IntArray, n: Int): Int? {
        val counts = IntArray(256)
        for (i in 0 until n) counts[gray[i].coerceIn(0, 255)]++
        var best = LIGHT
        // On a tie, the lighter.
        for (v in LIGHT..255) if (counts[v] >= counts[best]) best = v
        var near = 0
        for (u in max(0, best - BAND)..min(255, best + BAND)) near += counts[u]
        return if (counts[best] > 0 && near >= n * PAPER_SHARE) best else null
    }

    /**
     * The box a page is shown by: its own, made no narrower than the widest and no shorter than the tallest of the pages
     * beside it, so pages do not change size from one to the next. It widens about its own middle and grows down from
     * its own top, kept on the page. A neighbor shown whole (blank, all picture, not measured) says nothing of the print.
     */
    fun steady(own: FloatArray, before: FloatArray?, after: FloatArray?): FloatArray {
        if (isWhole(own)) return own
        var w = own[2] - own[0]
        var h = own[3] - own[1]
        if (before != null && !isWhole(before)) { w = max(w, before[2] - before[0]); h = max(h, before[3] - before[1]) }
        if (after != null && !isWhole(after)) { w = max(w, after[2] - after[0]); h = max(h, after[3] - after[1]) }
        val left = ((own[0] + own[2]) / 2 - w / 2).coerceIn(0f, 1f - w)
        val top = own[1].coerceAtMost(1f - h)
        return floatArrayOf(left, top, left + w, top + h)
    }

    /**
     * Whether a spread of `pages` (of a book of `count`) is shown at its final size fitted to content: every page of it
     * measured, and each page's neighbors too, since [steady] sizes a page by them. Until then a page may change size
     * after it is shown.
     */
    inline fun settled(pages: IntArray, count: Int, measured: (Int) -> Boolean): Boolean {
        for (i in pages) for (j in i - 1..i + 1) if (j in 0 until count && !measured(j)) return false
        return true
    }

    /** Lighter than this may be paper. */
    private const val LIGHT = 128
    /** A paper's grays: its value give or take this many steps. */
    private const val BAND = 6
    /** Of the page's pixels at least this share are the paper's, or the page has none. */
    private const val PAPER_SHARE = 0.3f
    /** Print is darker than the paper by more than this. */
    private const val TOLERANCE = 24
    /** The room kept round the print, as a share of the page's long side. */
    private const val ROOM = 0.015f
}
