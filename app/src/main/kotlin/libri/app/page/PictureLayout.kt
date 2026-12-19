package libri.app.page

import android.graphics.RectF
import libri.app.page.PicturePages.Slot
import libri.core.reader.ContentBox
import libri.core.reader.PageMove
import libri.core.reader.PictureLayout
import kotlin.math.max
import kotlin.math.min

/* PicturePages' layout at zoom 1 in view px; the arithmetic is libri.core.reader.PictureLayout's (tested there). */

internal fun PicturePages.makeSpreads(): List<IntArray> = PictureLayout.spreads(pageCount, spread) { aspect(it) }

private fun PicturePages.take(l: PictureLayout.Laid) {
    laid = l
    slots = slotsOf(l)
    contentW = l.contentW
    contentH = l.contentH
}

internal fun PicturePages.spreadLaid(k: Int): PictureLayout.Laid {
    val pages = spreads.getOrNull(k) ?: return PictureLayout.Laid(IntArray(0), FloatArray(0), area.width(), area.height())
    return PictureLayout.spread(pages, { aspect(it) }, fit, area.width(), area.height(), rightToLeft) { shownPrint(it) }
}

/**
 * Fit to content: page `i`'s print as it is shown, made as wide and as tall as the pages beside it need (ContentBox.steady);
 * null while not measured, when the page is shown whole.
 */
internal fun PicturePages.shownPrint(i: Int): FloatArray? {
    val own = prints[i] ?: return null
    return ContentBox.steady(own, prints[i - 1], prints[i + 1])
}

private fun slotsOf(l: PictureLayout.Laid): List<Slot> =
    List(l.pages.size) { k -> Slot(l.pages[k], RectF(l.boxes[k * 4], l.boxes[k * 4 + 1], l.boxes[k * 4 + 2], l.boxes[k * 4 + 3])) }

/** Spread `k`'s slots and the content's width and height. */
internal fun PicturePages.spreadSlots(k: Int): Triple<List<Slot>, Float, Float> {
    val l = spreadLaid(k)
    return Triple(slotsOf(l), l.contentW, l.contentH)
}

/** A spread wider than the screen starts at the side it is read from. */
internal fun PicturePages.startX(cw: Float): Float = PictureLayout.startX(cw, area.width(), rightToLeft)

internal fun PicturePages.layoutSpread() {
    take(spreadLaid(current))
    offX = startX(contentW)
    offY = 0f
    clamp()
}

/** Every page in one row, down or across; right to left, the row runs from the right. */
internal fun PicturePages.layoutRow() {
    take(PictureLayout.row(pageCount, { aspect(it) }, fit, move, rightToLeft, area.width(), area.height(), 8 * density))
}

/** Scrolled: page `at` at the top, or at the side the row is read from. */
internal fun PicturePages.startAt(at: Int) {
    val l = laid ?: return
    val o = PictureLayout.start(l, at, move, rightToLeft, area.width(), area.height()) ?: return
    offX = o[0]
    offY = o[1]
    clamp()
}

/** Keeps the screen on the content: centered where the content is smaller than it. */
internal fun PicturePages.clamp() {
    offX = PictureLayout.clamp(offX, contentW, area.width() / zoom)
    offY = PictureLayout.clamp(offY, contentH, area.height() / zoom)
}

/** The spread at a page view's offset (-1, 0, +1); right to left, the one to the right on screen comes before. */
internal fun PicturePages.spreadAt(offset: Int): Int? {
    if (move != PageMove.TURN || !laidOut) return if (offset == 0 && laidOut) current else null
    val k = current + if (rightToLeft) -offset else offset
    return if (k in spreads.indices) k else null
}

internal fun PicturePages.showsPage(offset: Int, i: Int): Boolean {
    if (move != PageMove.TURN) return offset == 0
    val k = spreadAt(offset) ?: return false
    return i in spreads[k]
}

/** Scrolled: the first and last page with any part on screen. */
internal fun PicturePages.visibleRange(): Pair<Int, Int> {
    val boxes = laid?.boxes ?: return page to page
    val x1 = offX + area.width() / zoom
    val y1 = offY + area.height() / zoom
    val v = if (move == PageMove.TURN) PictureLayout.visible(boxes, offX, offY, x1, y1) else PictureLayout.visibleInRow(boxes, move, offX, offY, x1, y1)
    if (v < 0) return page to page
    val first = PictureLayout.first(v)
    val last = PictureLayout.last(v)
    return min(first, last) to max(first, last)
}

/** A slot's picture size: its size at zoom 1, capped at a few screens of pixels. */
internal fun PicturePages.wholeSize(s: Slot): Pair<Int, Int> {
    val v = PictureLayout.wholeSize(s.box.width(), s.box.height(), area.width(), area.height())
    return PictureLayout.first(v) to PictureLayout.last(v)
}
