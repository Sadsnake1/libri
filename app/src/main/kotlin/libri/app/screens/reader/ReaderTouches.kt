package libri.app.screens.reader

import libri.app.kit.Tokens
import libri.app.page.Gestures
import libri.core.reader.PageDirection
import libri.core.reader.TapAction
import libri.core.reader.tapAction

/** What a finger does on the page of a book of text. */
internal class ReaderTouches(private val screen: ReaderScreen) : Gestures.Listener {
    override fun onTap(x: Float, y: Float) {
        screen.time.activity()
        // A tap ends a selection (or closes its popup, or a note) and does nothing else.
        if (screen.selection.active) { screen.selection.end(); return }
        if (screen.bars.shown) { screen.showBars(false); return }
        screen.marks.highlightAt(x, y, Tokens.dpf(screen.root.context, 4f))?.let { (h, box) -> screen.selection.openHighlight(h, box); return }
        // A tap opens a picture, but not on a page of pictures alone, where it would take every tap meant to turn: there a
        // long press opens it.
        screen.selection.tap(x, y) { if (screen.pages?.wordless != false || !screen.pictures.openPictureAt(x, y)) tapZone(x, y) }
    }

    override fun onMenu() = screen.showBars(true)

    private fun tapZone(x: Float, y: Float) {
        if (screen.bars.shown || screen.selection.active) return
        val s = screen.app.settings
        // Scrolled text is turned by taps only with Tap & scroll; with Scroll alone a tap opens the menus.
        val turns = s.tapToTurn && (!s.scrollText || s.scrollTaps)
        // Read right to left, the sides swap: the left one turns forward.
        val tx = if (s.pageDirection == PageDirection.RTL) screen.page.width - x else x
        when (tapAction(turns, tx.toDouble(), screen.page.width.toDouble())) {
            TapAction.PREV -> screen.page.turn(-1)
            TapAction.NEXT -> screen.page.turn(1)
            else -> screen.showBars(true)
        }
    }

    // ---- the brightness slide along the page's edges, not under the bars ----

    private val brightness by lazy { EdgeBrightness(screen.app, screen.root) }

    override fun onEdgeSlideStart() {
        if (screen.bars.shown) return
        brightness.start()
    }

    override fun onEdgeSlide(dy: Float) = brightness.slide(dy, screen.page.height)

    override fun onEdgeSlideEnd() = brightness.end()

    override fun onLongPress(x: Float, y: Float) {
        val pages = screen.pages ?: return
        if (pages.wordless && screen.pictures.openPictureAt(x, y)) return
        screen.selection.longPress(x, y)
    }

    // Dragging on from the long press without lifting moves the selection's end, as a handle does.
    private var longMoved = false

    override fun onLongPressMove(x: Float, y: Float) {
        longMoved = true
        screen.selection.onHandle(false, x, y)
    }

    override fun onLongPressUp() {
        if (longMoved) screen.selection.onSettled()
        longMoved = false
    }

    override fun onDrag(dx: Float) {
        if (screen.bars.shown) return
        if (screen.selection.active) screen.selection.end()
        screen.page.drag(dx)
    }

    override fun onDragEnd(turn: Int) {
        if (screen.bars.shown) { screen.showBars(false); return }
        screen.page.release(turn)
    }

    // ---- scrolled text ----

    /** With scrolled text, a drag that goes up or down first moves it. */
    override fun pans(dx: Float, dy: Float): Boolean = screen.page.scrolling && !screen.bars.shown && Math.abs(dy) > Math.abs(dx)

    override val slidesBesidePan: Boolean get() = screen.page.scrolling

    override fun onPan(dx: Float, dy: Float) {
        if (screen.selection.active) screen.selection.end()
        // E-ink: the text does not follow the finger; the drag, when it ends, moves it a screenful.
        screen.listening.looked()
        if (Tokens.still) { stillDrag += dy; return }
        screen.page.pan(dy)
    }

    override fun onPanEnd(vx: Float, vy: Float) {
        screen.listening.lifted()
        if (Tokens.still) {
            val way = stillTurn(stillDrag, screen.density)
            if (way != 0) screen.page.turn(way)
            stillDrag = 0f
            return
        }
        screen.page.fling(vy)
    }

    /** How far the finger has dragged the scrolled text with E-ink on, which moves only when it lifts. */
    private var stillDrag = 0f

    internal companion object {
        /** How far a drag goes, with E-ink on, before its end moves the text a screenful (dp). */
        const val STILL_DRAG_DP = 24f

        /** The turn an E-ink drag of `drag` px down makes as it ends: 1 for up, -1 for down, 0 when too short. */
        fun stillTurn(drag: Float, density: Float): Int =
            if (Math.abs(drag) > STILL_DRAG_DP * density) (if (drag < 0f) 1 else -1) else 0
    }
}
