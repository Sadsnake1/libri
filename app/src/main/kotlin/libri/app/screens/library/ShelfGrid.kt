package libri.app.screens.library

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.Bundle
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EdgeEffect
import android.widget.OverScroller
import libri.app.kit.ClipFrame
import libri.app.kit.PageFoot
import libri.app.kit.Pull
import libri.app.kit.Tokens
import libri.app.kit.showScrollBar
import libri.core.paging.StillFit
import libri.core.paging.StillPages
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A grid (or, with one column, a list) that keeps only the visible cells alive and reuses them, for shelves of thousands
 * of books. Its header stays at the top once scrolled past. Cells are bound on the main thread from data in memory.
 */
class ShelfGrid(context: Context) : ViewGroup(context), ClipFrame {
    private var make: (() -> View)? = null
    private var bind: ((View, Int) -> Unit)? = null
    private var count = 0

    var columns = 3
        private set
    private var cellW = 0
    private var cellH = 0
    /** Gaps between cells, and the margin at the sides, in px. */
    var gapX = 0
    var gapY = 0
    var side = 0
    /** The gap between rows as laid out: [gapY], or with E-ink on what the page's room gives it ([fitToPage]). */
    private var rowGap = 0
    /** Room above the first row (after the header) and under the last, in px. */
    var padTop = 0
    var padBottom = 0

    /** A pull down at the top, fed to a refresh; none, and the top only glows as usual. */
    var pull: Pull? = null
        set(value) {
            field?.let { removeView(it.mark) }
            field = value
            value?.let { addView(it.mark) }
        }
    /** Room opened over the first row while it is pulled, in px. */
    var pullRoom = 0
        set(value) { if (field != value) { field = value; requestLayout() } }
    /** How far the finger has pulled down past the top, in px. */
    private var pulled = 0

    var header: View? = null
        set(value) {
            field?.let { removeView(it) }
            field = value
            value?.let { addView(it) }
            requestLayout()
        }

    private val live = HashMap<Int, View>()
    private val spare = ArrayList<View>()
    private var scroll = 0
    private val scroller = OverScroller(context)
    private var tracker: VelocityTracker? = null
    private val config = ViewConfiguration.get(context)
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private val top = EdgeEffect(context)
    private val bottom = EdgeEffect(context)

    /**
     * With E-ink on: where the shelf's pages begin, whole rows only (StillPages, in scroll px from under the header);
     * null with E-ink off. Made again in [onMeasure] when the rows or the room change.
     */
    private var stillPages: StillPages? = null
    /** The height of a page's rows the pages were made for, in px, and what else they were made from. */
    private var stillRoom = 0
    private val stillFor = IntArray(5) { -1 }
    /** The page's place and keys, over the tabs, while E-ink is on and there is more than one page. */
    private val foot = PageFoot(context, back = { page(false) }, on = { page(true) }).apply { visibility = GONE }
    /** Air kept over a page's first row, under the header, with E-ink on. */
    private val stillAir = Tokens.dp(context, Tokens.S4)

    /**
     * With E-ink on, the covers that come in the first moments after a page shows are painted together, once, instead
     * of each its own cell as it comes ([coverCame]).
     */
    private var holdingCovers = false
    private var coversCame = false
    private var shownFirst = -1
    private val releaseCovers = Runnable {
        holdingCovers = false
        if (coversCame) {
            coversCame = false
            for (v in live.values) v.invalidate()
        }
    }

    /** A cell's cover came: true when the grid paints it with the others (E-ink on, a page just shown). */
    fun coverCame(): Boolean {
        if (!holdingCovers) return false
        coversCame = true
        return true
    }

    var heightFor: (cellWidth: Int, columns: Int) -> Int = { w, _ -> w * 3 / 2 }

    var columnsFor: (innerWidth: Int) -> Int = { 3 }

    init {
        setWillNotDraw(false)
        // A cover's shadow lies past the cell's edge.
        clipChildren = false
        showScrollBar(this)
        addView(foot)
    }

    /** Shows `count` items, keeping the scroll place when it can. */
    fun show(count: Int, make: () -> View, bind: (View, Int) -> Unit) {
        this.count = count
        this.make = make
        this.bind = bind
        for ((_, v) in live) recycle(v)
        live.clear()
        scroll = min(scroll, maxScroll())
        requestLayout()
        invalidate()
    }

    /** Binds the visible cells again (a cover decoded, a progress changed), without making them anew. */
    fun refresh() {
        val b = bind ?: return
        for ((i, v) in live) b(v, i)
    }

    /** The item a cell shows now, or -1. */
    fun indexOf(view: View): Int = live.entries.firstOrNull { it.value === view }?.key ?: -1

    /** A page on or back, at once, with E-ink on: a swipe, a page key, the foot's keys. */
    fun page(forward: Boolean) {
        val pages = stillPages ?: return
        scroller.forceFinished(true)
        val at = scroll + stillAir
        val to = max(0, (if (forward) pages.next(at) else pages.back(at)) - stillAir)
        if (to == scroll) return
        scroll = to
        requestLayout()
        invalidate()
    }

    /** With E-ink on, the pages again for this height; the foot told the page, and shown only for more than one. */
    private fun pagesFor(h: Int) {
        if (!Tokens.still || cellH <= 0) {
            stillPages = null
            foot.visibility = GONE
            return
        }
        val first = padTop + pullRoom
        val visible = h - headerHeight() - paddingBottom - stillAir
        val footRoom = foot.measuredHeight + Tokens.dp(context, Tokens.GAP)
        val f = stillFor
        if (stillPages == null || f[0] != first || f[1] != cellH + rowGap || f[2] != rows() || f[3] != visible || f[4] != footRoom) {
            f[0] = first; f[1] = cellH + rowGap; f[2] = rows(); f[3] = visible; f[4] = footRoom
            val overlap = Tokens.dp(context, OVERLAP_DP)
            stillRoom = visible - footRoom
            var pages = StillPages.even(first, cellH, rowGap, rows(), stillRoom, overlap)
            if (pages.count == 1) {
                stillRoom = visible
                pages = StillPages.even(first, cellH, rowGap, rows(), stillRoom, overlap)
            }
            stillPages = pages
        }
        val pages = stillPages ?: return
        foot.visibility = if (pages.count > 1) VISIBLE else GONE
        foot.at(pages.pageAt(scroll + stillAir), pages.count)
    }

    /**
     * With E-ink on, a grid of more than a page has its rows sized to the page's room (StillFit.grid): the covers a
     * little smaller where one more row then fits, else the rest shared between the rows, so no band is left above the
     * pager. Where a page would still be more than a tenth empty, one column more is tried, which makes every row
     * shorter. A cover keeps its shape. A grid of one page is left as it is, its rows at the top.
     */
    private fun fitToPage(inner: Int, h: Int) {
        if (cellH <= 0) return
        val visible = h - headerHeight() - paddingBottom - stillAir
        // One page as pagesFor counts it, under the top's room: left as it is (1.5 of the review of 20 December).
        if (padTop + pullRoom + rows() * (cellH + gapY) - gapY <= visible) return
        // The first page's room, the least: its rows start under the top's room (padTop), a later page's at its top.
        val room = visible - foot.measuredHeight - Tokens.dp(context, Tokens.GAP) - padTop - pullRoom
        if (room <= 0) return
        var fit = StillFit.grid(room, cellH, gapY)
        var cols = columns
        var w = cellW
        var natural = cellH
        if (room - fit.used > room / EMPTY_MOST) {
            val c = columns + 1
            val w2 = max(1, (inner - (c - 1) * gapX) / c)
            val h2 = heightFor(w2, c)
            val more = StillFit.grid(room, h2, gapY)
            if (more.used > fit.used) { fit = more; cols = c; w = w2; natural = h2 }
        }
        columns = cols
        cellW = if (fit.height < natural) max(1, w * fit.height / natural) else w
        cellH = fit.height
        rowGap = fit.gap
    }

    fun scrollToTop() {
        scroller.forceFinished(true)
        scroll = 0
        requestLayout()
    }

    fun headerHeight(): Int = header?.measuredHeight ?: 0

    /** Room over the first row past its own, in px: the air under the head's line the page runs up into. */
    fun roomAbove(px: Int) {
        val top = Tokens.dp(context, Tokens.S4) + px
        if (padTop == top) return
        padTop = top
        requestLayout()
    }

    /** Room under the last row for what covers the foot, in px. */
    fun roomBelow(px: Int) {
        padBottom = px + Tokens.dp(context, Tokens.S7)
        // The grid's own padding insets the scroll bar, so it stops above the foot's frame instead of running under the tabs;
        // the covers are not clipped by it, but by the grid's edge, the tabs' line.
        setPadding(0, 0, 0, px)
        clipToPadding = false
        scrollBarStyle = SCROLLBARS_INSIDE_INSET
        requestLayout()
    }

    private fun rows(): Int = (count + columns - 1) / max(1, columns)

    private fun contentHeight(): Int = headerHeight() + padTop + pullRoom + max(0, rows() * (cellH + rowGap) - rowGap) + padBottom

    /** With E-ink on, the last page may begin past where the list could scroll to: it shows room under its end. */
    private fun maxScroll(): Int {
        val most = max(0, contentHeight() - height)
        val pages = stillPages ?: return most
        return max(most, pages.top(pages.count - 1) - stillAir)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val inner = w - 2 * side
        columns = max(1, columnsFor(inner))
        cellW = max(1, (inner - (columns - 1) * gapX) / columns)
        cellH = heightFor(cellW, columns)
        rowGap = gapY
        header?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        foot.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        if (Tokens.still) fitToPage(inner, h)
        val cellSpecW = MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY)
        val cellSpecH = MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY)
        for ((_, v) in live) v.measure(cellSpecW, cellSpecH)
        pagesFor(h)
        isVerticalScrollBarEnabled = stillPages == null
        pull?.mark?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pullRoom, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        scroll = scroll.coerceIn(0, maxScroll())
        val hh = headerHeight()
        val above = hh + padTop + pullRoom
        // With E-ink on, only the page's whole rows: none shows cut under the header or over the foot.
        val pitch = max(1, cellH + rowGap)
        val stillTop = scroll + stillAir - padTop - pullRoom
        val first = if (stillPages != null) max(0, (stillTop + pitch - 1) / pitch) * columns else max(0, (scroll - above) / pitch) * columns
        val shown = stillPages?.let { (stillTop + stillRoom + rowGap) / pitch }
        val last = min(count - 1, if (shown != null) shown * columns - 1 else ((scroll + height - above) / pitch + 1) * columns + columns - 1)
        if (stillPages != null && first != shownFirst) {
            shownFirst = first
            holdingCovers = true
            removeCallbacks(releaseCovers)
            postDelayed(releaseCovers, COVERS_HELD_MS)
        }
        val gone = live.keys.filter { it < first || it > last }
        for (i in gone) live.remove(i)?.let { recycle(it) }
        val cellSpecW = MeasureSpec.makeMeasureSpec(cellW, MeasureSpec.EXACTLY)
        val cellSpecH = MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY)
        for (i in first..last) {
            if (i < 0) continue
            var v = live[i]
            if (v == null) {
                v = if (spare.isNotEmpty()) spare.removeAt(spare.size - 1) else make?.invoke() ?: continue
                if (v.parent == null) addViewInLayout(v, -1, generateDefaultLayoutParams(), true)
                v.visibility = VISIBLE
                bind?.invoke(v, i)
                v.measure(cellSpecW, cellSpecH)
                live[i] = v
            }
            val row = i / columns
            val col = i % columns
            // The px the cells' width rounded away go into the gaps, so the last column ends at the side as the first begins.
            val x = if (columns > 1) side + (col * (width - 2 * side - cellW) / (columns - 1)) else side
            val y = above + row * (cellH + rowGap) - scroll
            v.layout(x, y, x + cellW, y + cellH)
        }
        pull?.mark?.let {
            it.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(pullRoom, MeasureSpec.EXACTLY))
            it.layout(0, hh - scroll, width, hh - scroll + pullRoom)
        }
        header?.let {
            // At its place while it shows, then held at the top (drawn last, over the cells).
            val y = max(0, -scroll)
            it.layout(0, y, it.measuredWidth, y + it.measuredHeight)
            it.bringToFront()
        }
        if (foot.visibility != GONE) {
            val y = height - paddingBottom - Tokens.dp(context, Tokens.GAP) - foot.measuredHeight
            foot.layout(0, y, width, y + foot.measuredHeight)
            foot.bringToFront()
        }
    }

    private fun recycle(v: View) {
        v.visibility = INVISIBLE
        spare += v
    }

    override fun generateDefaultLayoutParams(): LayoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    // ---------- Scrolling ----------

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                lastY = event.y
                dragging = !scroller.isFinished
                scroller.forceFinished(true)
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && abs(event.y - downY) > config.scaledTouchSlop) {
                dragging = true
                lastY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        t.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastY = event.y
                scroller.forceFinished(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.y - downY) > config.scaledTouchSlop) dragging = true
                // E-ink: the shelf does not follow the finger; the swipe, when it ends, moves it a screenful.
                if (dragging && !Tokens.still) {
                    val dy = (lastY - event.y).toInt()
                    lastY = event.y
                    // At the top a pull down is the refresh's; pushed back up, it gives way to scrolling again.
                    val refresh = pull
                    if (refresh != null && !refresh.refreshing && (pulled > 0 || (scroll == 0 && dy < 0))) {
                        pulled = max(0, pulled - dy)
                        refresh.drag(pulled.toFloat())
                        return true
                    }
                    val next = scroll + dy
                    if (next < 0) top.onPullDistance(-next.toFloat() / height, event.x / width)
                    else if (next > maxScroll()) bottom.onPullDistance((next - maxScroll()).toFloat() / height, 1f - event.x / width)
                    scroll = next.coerceIn(0, maxScroll())
                    awakenScrollBars()
                    requestLayout()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pulled > 0) {
                    pulled = 0
                    pull?.release()
                } else if (dragging && Tokens.still) {
                    // A touch the system takes away (a back swipe from the edge) turns nothing: only a lift turns.
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val forward = downY > event.y
                        // Down on the first page: the refresh, at once, as a pull let go past its mark.
                        val refresh = pull
                        if (!forward && scroll == 0 && refresh != null && !refresh.refreshing) {
                            refresh.drag(Float.MAX_VALUE)
                            refresh.release()
                        } else {
                            page(forward)
                        }
                    }
                } else if (dragging) {
                    t.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                    val v = -t.yVelocity.toInt()
                    if (abs(v) > config.scaledMinimumFlingVelocity) {
                        scroller.fling(0, scroll, 0, v, 0, 0, 0, maxScroll())
                        postInvalidateOnAnimation()
                    }
                }
                dragging = false
                top.onRelease()
                bottom.onRelease()
                t.recycle()
                tracker = null
            }
        }
        return true
    }

    /** To TalkBack a scrolling list or grid, so swiping past the last cell shown scrolls on to the next ones. */
    override fun getAccessibilityClassName(): CharSequence = if (columns > 1) "android.widget.GridView" else "android.widget.ListView"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = maxScroll() > 0
        info.collectionInfo = AccessibilityNodeInfo.CollectionInfo(rows(), max(1, columns), false)
        if (scroll > 0) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
        }
        if (scroll < maxScroll()) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (stillPages != null) {
            val forward = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> true
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> false
                else -> return super.performAccessibilityAction(action, arguments)
            }
            val was = scroll
            page(forward)
            if (scroll == was) return false
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
            return true
        }
        val page = max(1, height - headerHeight() - (cellH + rowGap) / 2)
        val to = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> scroll + page
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> scroll - page
            else -> return super.performAccessibilityAction(action, arguments)
        }.coerceIn(0, maxScroll())
        if (to == scroll) return false
        scroller.forceFinished(true)
        scroll = to
        requestLayout()
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
        return true
    }

    // The scroll bar's place: the grid scrolls by laying its cells out afresh, not by scrollY.
    override fun computeVerticalScrollRange(): Int = contentHeight()
    override fun computeVerticalScrollOffset(): Int = scroll
    override fun computeVerticalScrollExtent(): Int = height

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = scroller.currY.coerceIn(0, maxScroll())
            awakenScrollBars()
            requestLayout()
            postInvalidateOnAnimation()
        }
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (!top.isFinished) {
            top.setSize(width, height)
            if (top.draw(canvas)) postInvalidateOnAnimation()
        }
        if (!bottom.isFinished) {
            canvas.save()
            canvas.rotate(180f, width / 2f, height / 2f)
            bottom.setSize(width, height)
            if (bottom.draw(canvas)) postInvalidateOnAnimation()
            canvas.restore()
        }
    }

    /** A cell shows its press at once, on finger-down. */
    override fun shouldDelayChildPressedState(): Boolean = false

    override fun canScrollVertically(direction: Int): Boolean = if (direction < 0) scroll > 0 else scroll < maxScroll()
}

/** Seen again from one page to the next where a cell is taller than a page, in dp. */
private const val OVERLAP_DP = 24f
/** With E-ink on, a page of covers more empty than one part in this many tries one column more. */
private const val EMPTY_MOST = 10

/** How long a page just shown with E-ink on gathers its covers before painting them, in ms. */
private const val COVERS_HELD_MS = 300L
