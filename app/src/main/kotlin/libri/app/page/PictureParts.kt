package libri.app.page

import libri.app.kit.Tokens
import libri.core.reader.PageMove
import libri.core.reader.ZoomParts
import kotlin.math.max
import kotlin.math.min

/*
 * E-ink: a zoomed page moves by parts (core's ZoomParts), read across then down: a swipe, a tap at a side and a page key
 * go a part on or back, each move painted once with its sharp picture (PicturePages.paintMoved). Past a turned spread's
 * last part the page turns, and the next lands on its first part at the same zoom.
 */

/** Whether the page shown moves by parts: E-ink on and the page zoomed. */
internal val PicturePages.byParts: Boolean get() = Tokens.still && laidOut && zoomed

/**
 * The parts over page `i` (scrolled) or over the spread on screen (turned: `i` -1), as the view's corner in content px;
 * none when nothing is laid out there. A page fitted to its print reaches past the content: its parts stay on the content.
 */
internal fun PicturePages.partsOf(i: Int): FloatArray {
    var l = Float.MAX_VALUE
    var t = Float.MAX_VALUE
    var r = -Float.MAX_VALUE
    var b = -Float.MAX_VALUE
    for (s in slots) {
        if (i >= 0 && s.page != i) continue
        l = min(l, s.box.left)
        t = min(t, s.box.top)
        r = max(r, s.box.right)
        b = max(b, s.box.bottom)
    }
    l = max(l, 0f)
    t = max(t, 0f)
    r = min(r, contentW)
    b = min(b, contentH)
    if (r <= l || b <= t) return NO_PARTS
    val p = ZoomParts.of(r - l, b - t, area.width(), area.height(), zoom, rightToLeft)
    for (k in 0 until p.size / 2) {
        p[k * 2] += l
        p[k * 2 + 1] += t
    }
    return p
}

/** The parts of what is read: the spread on screen, or (scrolled) the page read. */
private fun PicturePages.partsHere(): FloatArray = partsOf(if (move == PageMove.TURN) -1 else page)

/** The part on screen (from 0) and how many there are, for "Part 2 of 4"; null when the page does not move by parts. */
internal fun PicturePages.partNow(): IntArray? {
    if (!byParts) return null
    val p = partsHere()
    if (p.size < 4) return null
    return intArrayOf(ZoomParts.nearest(p, offX, offY), p.size / 2)
}

/**
 * A part on or back. False past either end of a turned spread: the page turns ([landOnPart]). Scrolled, past a page's
 * last part comes the next page's first (or back, the last of the page before).
 */
internal fun PicturePages.stepPart(forward: Boolean): Boolean {
    val p = partsHere()
    val to = if (p.isEmpty()) null else ZoomParts.next(ZoomParts.nearest(p, offX, offY), p.size / 2, forward)
    if (to != null) { showPart(p, to); return true }
    if (move == PageMove.TURN) return false
    val next = partsOf(page + if (forward) 1 else -1)
    if (next.isNotEmpty()) showPart(next, ZoomParts.landing(next.size / 2, forward))
    return true
}

/** The view on part `at` of `parts`, painted once. */
private fun PicturePages.showPart(parts: FloatArray, at: Int) {
    stopMoving()
    viewOn(parts, at)
    if (move != PageMove.TURN) updatePage()
    paintMoved()
}

/** A spread turned to while zoomed: the view on its first part going on, its last going back. */
internal fun PicturePages.landOnPart(forward: Boolean) {
    if (!byParts) return
    val p = partsOf(-1)
    if (p.isNotEmpty()) viewOn(p, ZoomParts.landing(p.size / 2, forward))
}

/** After a zoom: the view on the part nearest it. */
internal fun PicturePages.toNearestPart() {
    if (!byParts) return
    val p = partsHere()
    if (p.isNotEmpty()) viewOn(p, ZoomParts.nearest(p, offX, offY))
}

/** The view's corner on part `at` of `parts`. */
private fun PicturePages.viewOn(parts: FloatArray, at: Int) {
    offX = parts[at * 2]
    offY = parts[at * 2 + 1]
    clamp()
}

private val NO_PARTS = FloatArray(0)
