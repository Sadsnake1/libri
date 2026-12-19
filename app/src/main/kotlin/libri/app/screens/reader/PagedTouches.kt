package libri.app.screens.reader

import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.page.Gestures
import libri.app.platform.PdfLink
import libri.core.reader.PageMove
import libri.core.reader.PdfMark
import libri.core.reader.TapAction
import libri.core.reader.TapZones
import libri.core.reader.tapAction
import kotlin.math.abs

/**
 * Touches on a PDF's or a comic's pages. A zoomed page pushed on past an edge it was already at turns; a slide up or down
 * a side of an unzoomed page sets the brightness. With E-ink nothing follows the finger: scrolled pages move a screenful
 * and a zoomed page a part when it lifts, and a pinch zooms when the fingers lift.
 */
internal class PagedTouches(private val screen: PagedScreen) : Gestures.Listener {
    private val edgePush = EdgePush()
    /** The drag so far with E-ink on (scrolled pages, a zoomed page), which moves only when it lifts. */
    private var stillX = 0f
    private var stillY = 0f
    /** E-ink: a pinch under way (its scale so far and where it began), and whether this touch pinched. */
    private var pinching = false
    private var pinched = false
    private var pinchScale = 1f
    private var pinchX = 0f
    private var pinchY = 0f
    lateinit var brightness: EdgeBrightness

    override fun onTap(x: Float, y: Float) {
        screen.time.activity()
        // A tap ends a selection and does nothing else.
        if (screen.selection.picked != null) { screen.selection.clearSelection(); return }
        if (screen.bars.shown) { screen.showBars(false); return }
        val p = screen.pages ?: return
        if (screen.isPdf) p.highlightAt(x, y)?.let { (i, page) ->
            screen.marks.highlights.filter { PdfMark.pageOf(it.cfi) == page && PdfMark.boxesOf(it.cfi).isNotEmpty() }
                .getOrNull(i)?.let { screen.selection.openHighlight(it); return }
        }
        // A tap on a zoomed page shows it whole; with E-ink one at a side goes a part on or back (PagedScreen.onward).
        if (p.zoomed && !Tokens.still) { p.unzoom(); return }
        if (!p.zoomed) screen.pdf?.linkAt(x, y)?.let { follow(it); return }
        val s = screen.app.settings
        when (tapAction(s.tapToTurn, x.toDouble(), screen.page.width.toDouble(), screen.page.height.toDouble(), s.tapZones, y.toDouble())) {
            TapAction.PREV -> if (s.tapZones == TapZones.SIDES) screen.sideways(-1) else screen.onward(false)
            TapAction.NEXT -> if (s.tapZones == TapZones.SIDES) screen.sideways(1) else screen.onward(true)
            else -> if (p.zoomed) p.unzoom() else screen.showBars(true)
        }
    }

    /** Only where a tap would show the bars: a tap that turns is never held back. */
    override fun tapWaits(x: Float, y: Float): Boolean {
        if (screen.bars.shown || screen.pages?.zoomed == true) return false
        if (screen.pdf?.linkAt(x, y) != null) return false
        val s = screen.app.settings
        return tapAction(s.tapToTurn, x.toDouble(), screen.page.width.toDouble(), screen.page.height.toDouble(), s.tapZones, y.toDouble()) == TapAction.MENU
    }

    override fun onLongPress(x: Float, y: Float) = screen.selection.onLongPress(x, y)

    override fun onLongPressMove(x: Float, y: Float) = screen.selection.onLongPressMove(x, y)

    override fun onLongPressUp() = screen.selection.onLongPressUp()

    override fun onDoubleTap(x: Float, y: Float) {
        if (screen.bars.shown) { screen.showBars(false); return }
        screen.pages?.toggleZoom(x, y)
    }

    private fun follow(link: PdfLink) {
        if (link.page >= 0) { screen.goTo(link.page); return }
        val url = link.url ?: return
        if (!screen.app.platform.system.openLink(url)) screen.host.toast(Strings.Marks.LINK_NOT_OPENED)
    }

    // A slide works while the bars show too; only taps go to the bars.

    override fun pans(dx: Float, dy: Float): Boolean {
        val p = screen.pages ?: return false
        // A new touch: a pinch's or an earlier drag's leftovers go.
        pinched = false
        stillX = 0f
        stillY = 0f
        val yes = p.pans(dx, dy)
        if (yes) edgePush.start(p.atEdge(-1), p.atEdge(1))
        return yes
    }

    override fun onPan(dx: Float, dy: Float) {
        val p = screen.pages ?: return
        if (screen.selection.picked != null) screen.selection.clearSelection()
        // E-ink: nothing moves under the finger (each move would be a paint): the drag's end moves the pages.
        if (Tokens.still) { stillX += dx; stillY += dy; return }
        val left = p.panBy(dx, dy)
        if (p.move != PageMove.TURN || abs(dx) <= abs(dy)) return
        edgePush.push(left)
    }

    override fun onPanEnd(vx: Float, vy: Float) {
        val p = screen.pages ?: return
        if (Tokens.still && (pinched || p.move != PageMove.TURN || p.zoomed)) {
            // A pinch's fingers moved too: its zoom, taken as they lifted, is all the touch does.
            if (!pinched) {
                if (p.zoomed) partStep(stillX, stillY, p.rightToLeft, screen.density)?.let { screen.onward(it) }
                else stillStep(p.move, p.rightToLeft, stillX, stillY, screen.density)?.let { p.step(it) }
            }
            stillX = 0f
            stillY = 0f
            return
        }
        if (Tokens.still) {
            // A turned page takes the whole drag at once as the finger lifts, one paint; a push past its edge counts as
            // it would have, move by move.
            val left = p.panBy(stillX, stillY)
            if (abs(stillX) > abs(stillY)) edgePush.push(left)
            stillX = 0f
            stillY = 0f
        }
        if (p.move == PageMove.TURN && edgePush.turns(screen.density) && screen.page.turn(edgePush.way)) {
            edgePush.clear()
            return
        }
        edgePush.clear()
        if (!Tokens.still && abs(vx) + abs(vy) > 300 * screen.density) p.fling(vx, vy) else p.rest()
    }

    override fun onPinch(scale: Float, focusX: Float, focusY: Float) {
        // E-ink: nothing is drawn while the fingers are down.
        if (Tokens.still) {
            if (!pinching) { pinching = true; pinched = true; pinchScale = 1f; pinchX = focusX; pinchY = focusY }
            pinchScale *= scale
            return
        }
        screen.pages?.zoomBy(scale, focusX, focusY)
    }

    override fun onPinchEnd() {
        if (Tokens.still) {
            // The zoom the fingers made, about where they began, taken once.
            val p = screen.pages
            if (pinching && p != null) p.zoomStill(p.zoom * pinchScale, pinchX, pinchY)
            pinching = false
            return
        }
        screen.pages?.rest()
    }

    override fun onDrag(dx: Float) {
        screen.page.drag(dx)
    }

    override fun onDragEnd(turn: Int) {
        screen.page.release(turn)
    }

    // Brightness: not on a zoomed page and not under the bars. Gestures asks pans first, so a scrolled page takes its slides.

    override fun onEdgeSlideStart() {
        if (screen.bars.shown || screen.pages?.zoomed == true) return
        brightness.start()
    }

    override fun onEdgeSlide(dy: Float) = brightness.slide(dy, screen.page.height)

    override fun onEdgeSlideEnd() = brightness.end()

    /**
     * A sideways pan's push (screen px) past the edge the page was at when the finger came down, and its way: right 1,
     * left -1. A step the other way, or one the page took all of itself, starts the count over.
     */
    internal class EdgePush {
        var past = 0f
            private set
        var way = 0
            private set
        private var edgesAtDown = 0

        fun start(atLeft: Boolean, atRight: Boolean) {
            past = 0f
            way = 0
            edgesAtDown = (if (atLeft) 1 else 0) or (if (atRight) 2 else 0)
        }

        /** `left`: how far the page could not follow the finger (PicturePages.panBy). */
        fun push(left: Float) {
            if (abs(left) < 0.5f) { past = 0f; return }
            // The finger moved left past the right edge: towards the page on the right (+1).
            val to = if (left < 0) 1 else -1
            val edge = if (to > 0) 2 else 1
            if (edgesAtDown and edge == 0) return
            if (to != way) { way = to; past = 0f }
            past += abs(left)
        }

        fun turns(density: Float): Boolean = past > OVERSHOOT * density

        fun clear() { past = 0f }
    }

    internal companion object {
        /** How far a drag goes with E-ink on before its end moves scrolled pages a screenful (dp). */
        const val STILL_DRAG_DP = 24f
        /** How far past an edge a page is pushed to turn (dp). */
        const val OVERSHOOT = 70f

        /**
         * The whole drag of scrolled pages with E-ink on (screen px) as it ends: a screenful forward (true), back (false),
         * or none (null) when too short. Across in a right-to-left book, forward is to the right.
         */
        fun stillStep(move: String, rightToLeft: Boolean, dx: Float, dy: Float, density: Float): Boolean? {
            val along = if (move == PageMove.DOWN) dy else dx
            val forward = if (move == PageMove.DOWN || !rightToLeft) along < 0f else along > 0f
            return if (abs(along) > STILL_DRAG_DP * density) forward else null
        }

        /**
         * The whole drag on a zoomed page with E-ink on (screen px) as it ends: a part on (true), back (false), or none
         * (null) when too short. The longer way counts: left or up goes on, and across in a right-to-left book, right.
         */
        fun partStep(dx: Float, dy: Float, rightToLeft: Boolean, density: Float): Boolean? {
            val across = abs(dx) >= abs(dy)
            val along = if (across) dx else dy
            if (abs(along) <= STILL_DRAG_DP * density) return null
            return if (across && rightToLeft) along > 0f else along < 0f
        }
    }
}
