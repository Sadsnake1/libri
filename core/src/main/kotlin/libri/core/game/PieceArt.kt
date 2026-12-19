package libri.core.game

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/*
 * How a piece is drawn: rectangles only, in ink, paper, the gray and the faint line, inside a box whose top is the top
 * Libri runs on. A round shape is rows of one-unit rectangles. Rounding is half up everywhere. Every function here and in
 * the Pieces*.kt files is the prototype's (run-libri-run-pieces, between "the pieces" and "which piece may stand where"),
 * number for number.
 */

/** A piece's drawing: its rectangles, in order, inside a box `w` by `h` units (its top left the origin, y down). */
class Art(val w: Double, val h: Double) {
    val rects = ArrayList<BookRect>()

    /** A rectangle in a Tone; one with no width or no height is left out. */
    fun r(x: Double, y: Double, w: Double, h: Double, tone: Int) {
        if (w > 0 && h > 0) rects += BookRect(x, y, w, h, tone)
    }
}

/** Rounded half up. */
fun half(v: Double): Double = floor(v + 0.5)

/** A disc of radius `rad` round (cx, cy): for each whole row it crosses, one rectangle as wide as the disc is there. */
fun Art.disc(cx: Double, cy: Double, rad: Double, tone: Int) {
    var y = floor(cy - rad)
    while (y < cy + rad) {
        val dy = y + 0.5 - cy
        if (abs(dy) < rad) {
            val s = sqrt(rad * rad - dy * dy)
            val x0 = half(cx - s)
            val x1 = half(cx + s)
            r(x0, y, x1 - x0, 1.0, tone)
        }
        y++
    }
}

/** A ring: a disc, a disc 1.5 smaller in `inner` over it, and, when `hole` is more than 0, a hole that big in the ring's tone. */
fun Art.ring(cx: Double, cy: Double, rad: Double, tone: Int, inner: Int, hole: Double = 0.0) {
    disc(cx, cy, rad, tone)
    disc(cx, cy, rad - 1.5, inner)
    if (hole > 0) disc(cx, cy, hole, tone)
}

/** Another drawing's rectangles, its top left at (x, y). */
fun Art.put(b: Art, x: Double, y: Double) {
    for (q in b.rects) r(x + q.x, y + q.y, q.w, q.h, q.tone)
}

/** A tone's fill: ink for leather, the gray for gray, paper for cloth. */
fun fillOf(tone: String): Int = when (tone) {
    Binding.LEATHER -> Tone.INK
    Binding.GRAY -> Tone.GRAY
    else -> Tone.PAPER
}

/** The color of the marks on a tone: paper on leather, ink on the others. */
fun markOf(tone: String): Int = if (tone == Binding.LEATHER) Tone.PAPER else Tone.INK

/** How far in a mark keeps from the edge: an ink piece has no outline of its own, so none. */
fun insetOf(tone: String): Double = if (tone == Binding.LEATHER) 0.0 else 1.0

/**
 * A plain body: an ink box, filled inside a one-unit outline unless leather (two units off its foot with `foot`), its top
 * corners cut by half a unit.
 */
fun shell(w: Double, h: Double, tone: String, foot: Boolean): Art {
    val a = Art(w, h)
    a.r(0.0, 0.0, w, h, Tone.INK)
    if (tone != Binding.LEATHER) a.r(1.0, 1.0, w - 2, h - (if (foot) 2 else 1), fillOf(tone))
    a.r(0.0, 0.0, .5, .5, Tone.PAPER)
    a.r(w - .5, 0.0, .5, .5, Tone.PAPER)
    return a
}

/** A label: paper on leather; on the others paper inside an ink outline. */
fun Art.label(tone: String, x: Double, y: Double, w: Double, h: Double) {
    if (tone == Binding.LEATHER) r(x, y, w, h, Tone.PAPER)
    else {
        r(x, y, w, h, Tone.INK)
        r(x + 1, y + 1, w - 2, h - 2, Tone.PAPER)
    }
}
