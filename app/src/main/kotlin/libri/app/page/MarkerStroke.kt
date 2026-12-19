package libri.app.page

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import libri.core.reader.HighlightLine
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/**
 * A highlight as a highlighter's stroke: a band per line with wandering, rough edges, chisel-cut ends and deeper ink
 * where the pen came down and lifted. Plain paths, no filters, so page turns stay smooth; the wobble is seeded by the
 * line's place, so a place always gives the same stroke. Sizes are in dp.
 */
internal object MarkerStroke {
    /**
     * Merges rectangles `from` until `to` of `rects` (left, top, right, bottom) into lines (left, top, width, height):
     * duplicates, boxes holding others (a paragraph's) and boxes much taller than a line (a picture) are dropped.
     */
    fun lines(rects: FloatArray, from: Int, to: Int, density: Float): FloatArray {
        val tol = 0.5f * density
        val boxes = ArrayList<FloatArray>()
        for (i in from until to) {
            val b = floatArrayOf(rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2] - rects[i * 4], rects[i * 4 + 3] - rects[i * 4 + 1])
            if (b[2] <= 0f || b[3] <= 0f) continue
            if (boxes.none { q -> abs(q[0] - b[0]) <= tol && abs(q[1] - b[1]) <= tol && abs(q[2] - b[2]) <= tol && abs(q[3] - b[3]) <= tol }) boxes.add(b)
        }
        fun holds(o: FloatArray, i: FloatArray) = o !== i && i[0] >= o[0] - tol && i[1] >= o[1] - tol &&
            i[0] + i[2] <= o[0] + o[2] + tol && i[1] + i[3] <= o[1] + o[3] + tol
        val words = boxes.filter { b -> boxes.none { q -> holds(b, q) } }
        if (words.isEmpty()) return FloatArray(0)
        val heights = words.map { it[3] }.sorted()
        val lineHeight = heights[heights.size / 2]
        val pieces = words.filter { it[3] <= lineHeight * 2 }.sortedWith(compareBy({ it[1] }, { it[0] }))
        // Each line: left, top, width, height, and the widest piece's width (its height is the line's).
        val lines = ArrayList<FloatArray>()
        for (p in pieces) {
            val line = lines.firstOrNull { l ->
                val overlap = min(l[1] + l[3], p[1] + p[3]) - max(l[1], p[1])
                val gap = max(p[0] - (l[0] + l[2]), l[0] - (p[0] + p[2]))
                val shorter = min(l[3], p[3])
                overlap > shorter * 0.5f && gap <= shorter * 0.6f
            }
            if (line == null) { lines.add(floatArrayOf(p[0], p[1], p[2], p[3], p[2])); continue }
            val right = max(line[0] + line[2], p[0] + p[2])
            line[0] = min(line[0], p[0])
            line[2] = right - line[0]
            if (p[2] > line[4]) { line[1] = p[1]; line[3] = p[3]; line[4] = p[2] }
        }
        val out = FloatArray(lines.size * 4)
        lines.forEachIndexed { i, l -> l.copyInto(out, i * 4, 0, 4) }
        return out
    }

    /**
     * Adds one line's band to `band` and its deeper ends to `pools`. The band is a little taller than the line so adjacent
     * bands meet; `snug` (a dark page) makes it a little shorter so none covers the next line's words.
     */
    fun line(left: Float, top: Float, width: Float, height: Float, density: Float, band: Path, pools: Path, snug: Boolean = false) {
        val d = density
        val seed = left / d * 0.37f + top / d * 1.13f
        val pad = if (snug) -min(2f * d, height * 0.06f) else max(1f * d, height * 0.1f)
        val slant = min(height * 0.2f, 3f * d)
        val t = top - pad + rand(seed + 11) * height * 0.02f
        val b = top + height + pad + rand(seed + 12) * height * 0.02f
        val l = left - 1f * d + rand(seed + 13) * 0.6f * d
        val r = left + width + 1f * d + rand(seed + 14) * 0.6f * d
        val lean = rand(seed + 15) * min(1f * d, height * 0.05f)
        val h = b - t
        outline(band, edge(l + slant, r, t, h, seed + 20, lean, d), edge(r - slant, l, b, h, seed + 40, lean, d), seed, d)
        val pool = min(9f * d, max(4f * d, width * 0.08f))
        // An end's pool between x0 and x1; `step` moves its random numbers off the other end's.
        fun poolAt(x0: Float, x1: Float, step: Float) {
            val poolTop = edge(x0 + slant * (if (x0 == l) 1 else 0), x1, t + 0.5f * d, h, seed + step, 0f, d)
            val poolBottom = edge(x1 - slant * (if (x1 == r) 1 else 0), x0, b - 0.5f * d, h, seed + step + 5, 0f, d)
            outline(pools, poolTop, poolBottom, seed + step, d)
        }
        poolAt(l, l + slant + pool, 60f)
        poolAt(r - slant - pool, r, 70f)
    }

    /** A deterministic pseudo-random number in -0.5..0.5. */
    private fun rand(seed: Float): Float {
        val s = sin(seed * 12.9898 + 78.233) * 43758.5453
        return (s - floor(s) - 0.5).toFloat()
    }

    /** One edge from x0 to x1 at about y: a slow wander, finer grain and a lean; x, y pairs about every 10 dp. */
    private fun edge(x0: Float, x1: Float, y: Float, h: Float, seed: Float, lean: Float, d: Float): FloatArray {
        val steps = max(2, round(abs(x1 - x0) / (10f * d)).toInt())
        val phase = rand(seed) * 6.28f
        val waves = 1f + abs(rand(seed + 1)) * 2f
        val points = FloatArray((steps + 1) * 2)
        for (i in 0..steps) {
            val along = i.toFloat() / steps
            val x = x0 + (x1 - x0) * along
            val wander = sin(phase + along * waves * Math.PI).toFloat() * h * 0.025f
            val grain = rand(seed + 7 + i * 1.7f) * h * 0.02f
            points[i * 2] = x
            points[i * 2 + 1] = y + wander + grain + lean * (if (x0 < x1) along else 1 - along)
        }
        return points
    }

    /** A closed outline from a top edge (left to right) and bottom edge (right to left), smoothed through the midpoints. */
    private fun outline(into: Path, top: FloatArray, bottom: FloatArray, seed: Float, d: Float) {
        val pts = top + bottom
        val n = pts.size / 2
        if (n < 2) return
        // One corner of each end nudged in: a frayed tip.
        val tip = top.size / 2 - 1
        pts[tip * 2] -= (0.5f + abs(rand(seed + 3)) * 0.6f) * d
        pts[tip * 2 + 1] += 0.3f * d
        val tail = n - 1
        pts[tail * 2] += (0.5f + abs(rand(seed + 4)) * 0.6f) * d
        pts[tail * 2 + 1] -= 0.3f * d
        into.moveTo((pts[tail * 2] + pts[0]) / 2, (pts[tail * 2 + 1] + pts[1]) / 2)
        for (i in 0 until n) {
            val j = (i + 1) % n
            into.quadTo(pts[i * 2], pts[i * 2 + 1], (pts[i * 2] + pts[j * 2]) / 2, (pts[i * 2 + 1] + pts[j * 2 + 1]) / 2)
        }
        into.close()
    }
}

/**
 * A highlight with E-ink on, by day: a flat band in its color (a highlighter's wandering edges and deeper ends are only
 * noise on 16 grays) with a line along its foot in the ink, solid, dashed or dotted (core's highlightLine), which tells
 * the colors apart where a gray panel shows them alike. The band keeps its color for a color panel. The line is whole
 * pixels, unblended, so a panel's black-and-white modes keep it. Paints made once.
 */
internal class MarkerLines(density: Float) {
    private val width = max(1f, round(LINE_DP * density))
    private val solid = Paint().apply { style = Paint.Style.STROKE; strokeWidth = width }
    private val dashed = Paint(solid).apply { pathEffect = DashPathEffect(floatArrayOf(width * 4, width * 2), 0f) }
    private val dotted = Paint(solid).apply { pathEffect = DashPathEffect(floatArrayOf(width, width * 1.5f), 0f) }

    /** One line's band, `left`, `top`, `width`, `height` as MarkerStroke.lines gives it, and its line in `ink`. */
    fun line(canvas: Canvas, left: Float, top: Float, width: Float, height: Float, band: Paint, kind: HighlightLine, ink: Int) {
        canvas.drawRect(left, top, left + width, top + height, band)
        under(canvas, kind, left, left + width, top + height, ink)
    }

    /** The line alone, from `left` to `right`, its foot at `bottom`. */
    fun under(canvas: Canvas, kind: HighlightLine, left: Float, right: Float, bottom: Float, ink: Int) {
        val p = when (kind) {
            HighlightLine.SOLID -> solid
            HighlightLine.DASHED -> dashed
            HighlightLine.DOTTED -> dotted
        }
        p.color = ink
        val y = round(bottom) - width / 2
        canvas.drawLine(round(left), y, round(right), y, p)
    }

    private companion object {
        /** The line's thickness, in dp. */
        const val LINE_DP = 1.5f
    }
}
