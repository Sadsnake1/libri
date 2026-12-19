package libri.core.reader

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How a PDF or comic is laid out at zoom 1, in the page view's pixels: turned, screens of one or two pages; scrolled,
 * every page in one row. A page's aspect is height over width; a laid-out page is four numbers of [Laid.boxes] (left,
 * top, right, bottom), in drawing order.
 */
object PictureLayout {
    /** A spread drawn as one picture, much wider than tall: shown alone when pages go two by two. */
    fun isDouble(aspect: Float): Boolean = aspect < 1 / 1.2f

    /** The screens of pages turned: one page each, or two by two with the first, a double page and the last alone. */
    fun spreads(pageCount: Int, twoByTwo: Boolean, aspect: (Int) -> Float): List<IntArray> {
        if (!twoByTwo) return List(pageCount) { intArrayOf(it) }
        val out = ArrayList<IntArray>()
        var i = 0
        while (i < pageCount) {
            if (i == 0 || isDouble(aspect(i)) || i + 1 >= pageCount || isDouble(aspect(i + 1))) {
                out += intArrayOf(i)
                i++
            } else {
                out += intArrayOf(i, i + 1)
                i += 2
            }
        }
        return out
    }

    /** Which page each box is, the boxes, and the content's size. */
    class Laid(@JvmField val pages: IntArray, @JvmField val boxes: FloatArray, @JvmField val contentW: Float, @JvmField val contentH: Float)

    /**
     * A spread's pages side by side at one height, fitted and centered; read right to left, the first is on the right.
     * Fitted to its content, `print` gives each page's print (ContentBox; null, the whole page).
     */
    fun spread(pages: IntArray, aspect: (Int) -> Float, fit: String, areaW: Float, areaH: Float, rightToLeft: Boolean,
        print: (Int) -> FloatArray? = { null }): Laid {
        val widths = FloatArray(pages.size) { 1f / aspect(pages[it]) }
        val naturalW = widths.sum()
        if (fit == PageFit.CONTENT) return printed(pages, widths, print, areaW, areaH, rightToLeft)
        val scale = if (fit == PageFit.WIDTH) areaW / naturalW else areaH
        val spreadW = naturalW * scale
        val spreadH = scale
        val cw = max(areaW, spreadW)
        val ch = max(areaH, spreadH)
        var x = (cw - spreadW) / 2
        val y = (ch - spreadH) / 2
        val order = IntArray(pages.size)
        val boxes = FloatArray(pages.size * 4)
        for (k in pages.indices) {
            val n = if (rightToLeft) pages.size - 1 - k else k
            val w = widths[n] * scale
            order[k] = pages[n]
            boxes[k * 4] = x; boxes[k * 4 + 1] = y; boxes[k * 4 + 2] = x + w; boxes[k * 4 + 3] = y + spreadH
            x += w
        }
        return Laid(order, boxes, cw, ch)
    }

    /**
     * A spread fitted to its print: the box round every page's print fitted whole to the screen and centered, the white
     * round it past the screen's edges. The content is the screen, so the spread turns as one and a zoom pans over the
     * print alone; the pages keep their whole boxes, so whatever is placed on a page by its fractions lands as before.
     */
    private fun printed(pages: IntArray, widths: FloatArray, print: (Int) -> FloatArray?, areaW: Float, areaH: Float, rightToLeft: Boolean): Laid {
        // At a height of 1, from the spread's left: the box round the print.
        var x = 0f
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE
        var b = -Float.MAX_VALUE
        val order = IntArray(pages.size)
        for (k in pages.indices) {
            val n = if (rightToLeft) pages.size - 1 - k else k
            order[k] = pages[n]
            val c = print(pages[n])
            l = min(l, x + (c?.get(0) ?: 0f) * widths[n])
            r = max(r, x + (c?.get(2) ?: 1f) * widths[n])
            t = min(t, c?.get(1) ?: 0f)
            b = max(b, c?.get(3) ?: 1f)
            x += widths[n]
        }
        if (pages.isEmpty() || r <= l || b <= t) { l = 0f; r = max(x, 1e-3f); t = 0f; b = 1f }
        val scale = min(areaW / (r - l), areaH / (b - t))
        val left = (areaW - (r - l) * scale) / 2 - l * scale
        val top = (areaH - (b - t) * scale) / 2 - t * scale
        val boxes = FloatArray(pages.size * 4)
        x = 0f
        for (k in pages.indices) {
            val w = widths[if (rightToLeft) pages.size - 1 - k else k] * scale
            boxes[k * 4] = left + x; boxes[k * 4 + 1] = top; boxes[k * 4 + 2] = left + x + w; boxes[k * 4 + 3] = top + scale
            x += w
        }
        return Laid(order, boxes, areaW, areaH)
    }

    /** Every page in one row `gap` apart, each centered; read right to left, a row across runs from the right. */
    fun row(pageCount: Int, aspect: (Int) -> Float, fit: String, move: String, rightToLeft: Boolean, areaW: Float, areaH: Float, gap: Float): Laid {
        val pages = IntArray(pageCount) { it }
        val boxes = FloatArray(pageCount * 4)
        fun boxW(i: Int): Float { val r = aspect(i); return if (fit == PageFit.WIDTH) areaW else areaH / r }
        fun boxH(i: Int): Float { val r = aspect(i); return if (fit == PageFit.WIDTH) areaW * r else areaH }
        if (move == PageMove.DOWN) {
            var maxW = areaW
            for (i in 0 until pageCount) maxW = max(maxW, boxW(i))
            var y = 0f
            for (i in 0 until pageCount) {
                val bw = boxW(i)
                val bh = boxH(i)
                boxes[i * 4] = (maxW - bw) / 2; boxes[i * 4 + 1] = y; boxes[i * 4 + 2] = (maxW - bw) / 2 + bw; boxes[i * 4 + 3] = y + bh
                y += bh + gap
            }
            return Laid(pages, boxes, maxW, max(areaH, y - gap))
        }
        var maxH = areaH
        for (i in 0 until pageCount) maxH = max(maxH, boxH(i))
        var x = 0f
        for (i in 0 until pageCount) {
            val bw = boxW(i)
            val bh = boxH(i)
            boxes[i * 4] = x; boxes[i * 4 + 1] = (maxH - bh) / 2; boxes[i * 4 + 2] = x + bw; boxes[i * 4 + 3] = (maxH - bh) / 2 + bh
            x += bw + gap
        }
        val cw = max(areaW, x - gap)
        if (rightToLeft) for (i in 0 until pageCount) {
            val left = boxes[i * 4]
            boxes[i * 4] = cw - boxes[i * 4 + 2]
            boxes[i * 4 + 2] = cw - left
        }
        return Laid(pages, boxes, cw, maxH)
    }

    /** A spread wider than the screen starts at the side it is read from: where the screen's left edge stands. */
    fun startX(contentW: Float, areaW: Float, rightToLeft: Boolean): Float = if (rightToLeft) contentW - areaW else 0f

    /** Scrolled: the screen's (left, top) showing box `at` from its start, before [clamp]; null for no such box. */
    fun start(laid: Laid, at: Int, move: String, rightToLeft: Boolean, areaW: Float, areaH: Float): FloatArray? {
        if (at < 0 || at * 4 + 3 >= laid.boxes.size) return null
        val b = laid.boxes
        return if (move == PageMove.DOWN) floatArrayOf((laid.contentW - areaW) / 2, b[at * 4 + 1])
        else floatArrayOf(if (rightToLeft) b[at * 4 + 2] - areaW else b[at * 4], (laid.contentH - areaH) / 2)
    }

    /** One way of the screen kept on the content: centered where the content is no larger than what is seen. */
    fun clamp(off: Float, content: Float, seen: Float): Float = if (content <= seen) (content - seen) / 2 else off.coerceIn(0f, content - seen)

    /** The first and last box with any part in the rectangle seen, packed for [first] and [last]; -1 when none is. */
    fun visible(boxes: FloatArray, x0: Float, y0: Float, x1: Float, y1: Float): Long {
        var first = -1
        var last = -1
        for (i in 0 until boxes.size / 4) {
            if (boxes[i * 4 + 2] < x0 || boxes[i * 4] > x1 || boxes[i * 4 + 3] < y0 || boxes[i * 4 + 1] > y1) continue
            if (first < 0) first = i
            last = i
        }
        return if (first < 0) -1L else (first.toLong() shl 32) or last.toLong()
    }

    /** [visible] for a [row], found by halving: a frame of a long book touches a few pages, not every one. */
    fun visibleInRow(boxes: FloatArray, move: String, x0: Float, y0: Float, x1: Float, y1: Float): Long {
        val n = boxes.size / 4
        if (n == 0) return -1L
        val s = if (move == PageMove.DOWN) 1 else 0
        val v0 = if (s == 1) y0 else x0
        val v1 = if (s == 1) y1 else x1
        // A row read right to left runs backwards; p walks it from its lowest coordinate up.
        val forwards = boxes[s] <= boxes[(n - 1) * 4 + s]
        var lo = 0
        var hi = n
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            val i = if (forwards) m else n - 1 - m
            if (boxes[i * 4 + s + 2] < v0) lo = m + 1 else hi = m
        }
        var first = -1
        var last = -1
        var p = lo
        while (p < n) {
            val i = if (forwards) p else n - 1 - p
            if (boxes[i * 4 + s] > v1) break
            if (!(boxes[i * 4 + 2] < x0 || boxes[i * 4] > x1 || boxes[i * 4 + 3] < y0 || boxes[i * 4 + 1] > y1)) {
                if (first < 0 || i < first) first = i
                if (i > last) last = i
            }
            p++
        }
        return if (first < 0) -1L else (first.toLong() shl 32) or last.toLong()
    }

    /** A row's box nearest the line across it at `c`, the lowest index on a tie; -1 for none. Found by halving. */
    fun nearestInRow(boxes: FloatArray, move: String, c: Float): Int {
        val n = boxes.size / 4
        if (n == 0) return -1
        val s = if (move == PageMove.DOWN) 1 else 0
        val forwards = boxes[s] <= boxes[(n - 1) * 4 + s]
        var lo = 0
        var hi = n
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            val i = if (forwards) m else n - 1 - m
            if (boxes[i * 4 + s + 2] < c) lo = m + 1 else hi = m
        }
        // The nearest is the first box not wholly before c, or the one before it; a box touching it is as near.
        var best = -1
        var bestD = Float.MAX_VALUE
        for (p in lo - 1..lo + 1) {
            if (p !in 0 until n) continue
            val i = if (forwards) p else n - 1 - p
            val a = boxes[i * 4 + s]
            val b = boxes[i * 4 + s + 2]
            val d = if (c < a) a - c else if (c > b) c - b else 0f
            if (d < bestD || (d == bestD && i < best)) { bestD = d; best = i }
        }
        return best
    }

    fun first(packed: Long): Int = (packed ushr 32).toInt()
    fun last(packed: Long): Int = (packed and 0xFFFFFFFFL).toInt()

    /** A page's picture size, packed as [visible] packs: at zoom 1, at most [MAX_WHOLE_SCREENS] screens of pixels. */
    fun wholeSize(boxW: Float, boxH: Float, areaW: Float, areaH: Float): Long {
        var w = boxW
        var h = boxH
        val most = areaW * areaH * MAX_WHOLE_SCREENS
        if (w * h > most) {
            val k = sqrt(most / (w * h))
            w *= k
            h *= k
        }
        return (max(1, w.roundToInt()).toLong() shl 32) or max(1, h.roundToInt()).toLong()
    }

    /** The page under the screen's middle, where in it (fractions; NaN along a way shown whole), and the zoom. */
    class Kept(@JvmField val page: Int, @JvmField val fx: Float, @JvmField val fy: Float, @JvmField val zoom: Float)

    /** The place to keep, against the area the old layout was made for; null when nothing was scrolled or zoomed. */
    fun keep(laid: Laid, offX: Float, offY: Float, laidW: Float, laidH: Float, zoom: Float): Kept? {
        val n = laid.pages.size
        if (n == 0 || laidW <= 0f || laidH <= 0f) return null
        val seenW = laidW / zoom
        val seenH = laidH / zoom
        val wide = laid.contentW > seenW + 1f
        val tall = laid.contentH > seenH + 1f
        if (!wide && !tall) return null
        val cx = offX + seenW / 2
        val cy = offY + seenH / 2
        val b = laid.boxes
        var at = -1
        for (i in 0 until n) if (cx >= b[i * 4] && cx < b[i * 4 + 2] && cy >= b[i * 4 + 1] && cy < b[i * 4 + 3]) { at = i; break }
        if (at < 0) {
            var best = Float.MAX_VALUE
            for (i in 0 until n) {
                val d = maxOf(b[i * 4] - cx, cx - b[i * 4 + 2], 0f) + maxOf(b[i * 4 + 1] - cy, cy - b[i * 4 + 3], 0f)
                if (d < best) { best = d; at = i }
            }
            // A NaN middle is nearest none: the first box.
            if (at < 0) at = 0
        }
        val w = b[at * 4 + 2] - b[at * 4]
        val h = b[at * 4 + 3] - b[at * 4 + 1]
        if (w <= 0f || h <= 0f) return null
        val fx = if (wide) ((cx - b[at * 4]) / w).coerceIn(0f, 1f) else Float.NaN
        val fy = if (tall) ((cy - b[at * 4 + 1]) / h).coerceIn(0f, 1f) else Float.NaN
        return Kept(laid.pages[at], fx, fy, zoom)
    }

    /** The kept point back at the middle: (zoom, left, top) before [clamp], NaN where not kept; null if not laid out. */
    fun restore(k: Kept, laid: Laid, areaW: Float, areaH: Float, maxZoom: Float): FloatArray? {
        val at = laid.pages.indexOf(k.page)
        if (at < 0) return null
        val b = laid.boxes
        val zoom = k.zoom.coerceIn(1f, maxZoom)
        val left = if (k.fx.isNaN()) Float.NaN else b[at * 4] + k.fx * (b[at * 4 + 2] - b[at * 4]) - areaW / (2 * zoom)
        val top = if (k.fy.isNaN()) Float.NaN else b[at * 4 + 1] + k.fy * (b[at * 4 + 3] - b[at * 4 + 1]) - areaH / (2 * zoom)
        return floatArrayOf(zoom, left, top)
    }

    /** A whole page's picture holds at most this many screens of pixels (a double page fitted to the height). */
    const val MAX_WHOLE_SCREENS = 2.5f
}
