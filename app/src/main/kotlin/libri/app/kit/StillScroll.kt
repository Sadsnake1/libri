package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import libri.core.paging.StillFit
import libri.core.paging.StillPages

/**
 * A scrolling list that, with E-ink on, turns a page at a time: a drag moves nothing while the finger is down, and
 * when it lifts past the slop the list goes one page on or back at once (StillPages over its rows: no row cut). Only
 * the page's whole rows are drawn. Its place goes to a [PageFoot] the kit makes ([foot]), or, for a small box, to a
 * "2 of 3" drawn in its corner ([cornerMark]). With E-ink off it is a plain ScrollView.
 */
open class PageScrollView(context: Context) : ScrollView(context) {
    /** Draws "2 of 3" in the corner instead of a foot: the small boxes (a meaning, a note), and lists with a foot of their own. */
    var cornerMark = false

    /**
     * Px of the view, past its padding, that bars lying over it cover at its head and foot (a tab page under the head
     * and over the tabs): a page shows its rows between them, its first row where the list's first stands at rest.
     */
    var coverTop = 0
    var coverBottom = 0

    private var footView: PageFoot? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var paging = false
    private var pages: StillPages? = null
    /** Rows' tops and bottoms in px from the column's top, reused; how many, and the page height they were paged for. */
    private var tops = IntArray(32)
    private var bottoms = IntArray(32)
    private var rows = 0
    private var pagedFor = -1
    /** The column's own least height, put back when E-ink goes off. */
    private var ownMinHeight = -1
    private val shown = Rect()
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    /** The corner's words for the page shown, made when the page changes, not at each draw. */
    private var markWords = ""

    /** The foot with the page's place and keys, made once; the screen sets it under the list. */
    fun foot(): PageFoot = footView ?: PageFoot(context, back = { turn(false) }, on = { turn(true) }).also {
        it.visibility = GONE
        footView = it
    }

    /** The page the list shows, from 0, and how many there are; 0 of 1 with E-ink off. */
    val page: Int get() = pages?.pageAt(scrollY) ?: 0
    val pageCount: Int get() = pages?.count ?: 1

    /** One page on or back, at once; nothing with E-ink off or on a list of one page. */
    fun turn(on: Boolean) {
        val p = pages ?: return
        val to = if (on) p.next(scrollY) else p.back(scrollY)
        if (to != scrollY) scrollTo(0, to)
    }

    /** Opens on the page that holds `y` px down the column (Contents at the chapter read). */
    fun showPageOf(y: Int) {
        val p = pages
        if (p == null) {
            post { pages?.let { scrollTo(0, it.top(it.pageAt(y - coverTop))) } }
            return
        }
        scrollTo(0, p.top(p.pageAt(y - coverTop)))
    }

    /** With E-ink on, the list's pull to refresh: a swipe down on the first page lets this have it first. */
    protected open fun swipedDownAtTop(): Boolean = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!Tokens.still) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; paging = false }
            MotionEvent.ACTION_MOVE -> if (!paging && abs(ev.y - downY) > slop && pageCount > 1) {
                paging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!Tokens.still) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; paging = false }
            MotionEvent.ACTION_MOVE -> if (abs(ev.y - downY) > slop) paging = true
            MotionEvent.ACTION_UP -> {
                if (paging || abs(ev.y - downY) > slop) {
                    val on = ev.y < downY
                    if (on || scrollY > 0 || !swipedDownAtTop()) turn(on)
                }
                paging = false
            }
            MotionEvent.ACTION_CANCEL -> paging = false
        }
        return true
    }

    /**
     * With E-ink on, keys go past the list (Space, the page keys, arrows): ScrollView would scroll by its own rule, eased
     * and to no page's top, and never hand them on to the screen's page keys.
     */
    override fun executeKeyEvent(event: KeyEvent): Boolean = if (Tokens.still) false else super.executeKeyEvent(event)

    /** With E-ink on, TalkBack's scroll on or back turns a page, as a swipe does. */
    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (pages == null || pageCount <= 1) return super.performAccessibilityAction(action, arguments)
        val on = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, android.R.id.accessibilityActionScrollDown -> true
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, android.R.id.accessibilityActionScrollUp -> false
            else -> return super.performAccessibilityAction(action, arguments)
        }
        val was = scrollY
        turn(on)
        return scrollY != was
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        pageAgain()
    }

    /** With E-ink on, the pages over the column's rows as laid out now; the column given room for the last page. */
    private fun pageAgain() {
        val column = if (childCount > 0) getChildAt(0) else null
        unspread()
        if (!Tokens.still || column == null) {
            if (pages != null) {
                pages = null
                pagedFor = -1
                if (ownMinHeight >= 0) column?.minimumHeight = ownMinHeight
                clipBounds = null
                isVerticalScrollBarEnabled = verticalScrollbarWanted
            }
            footView?.visibility = GONE
            return
        }
        val view = height - paddingTop - paddingBottom
        val room = view - coverTop - coverBottom
        if (room <= 0) return
        rows = 0
        // In scroll px: a row at y shows at the head of the page when the list is scrolled to y less the head's cover.
        collect(column, -column.top - coverTop, room)
        pages = StillPages.of(tops, bottoms, rows, room, Tokens.dp(context, OVERLAP_DP))
        pagedFor = room
        isVerticalScrollBarEnabled = false
        val p = pages ?: return
        spread(p, room)
        // Room under the column's end, so the last page can begin on its row.
        if (ownMinHeight < 0) ownMinHeight = column.minimumHeight
        val need = maxOf(ownMinHeight, p.top(p.count - 1) + view)
        if (p.count > 1 && column.minimumHeight != need && column.height < need) column.minimumHeight = need
        footView?.visibility = if (p.count > 1) VISIBLE else GONE
        placeTold(p)
        clipToPage()
        // Paged again (turned, the keyboard up, a row grown): the list goes to the top of the page it was on, not left
        // between two with the row across its head cut.
        val top = p.top(p.pageAt(scrollY))
        if (scrollY != top) scrollTo(0, top)
    }

    /**
     * The rows: a view at most a page high is a row; a taller column of views is opened into its own, and a taller text
     * into its lines.
     */
    private fun collect(v: View, offset: Int, room: Int) {
        // A plain view is room between rows, not a row: a page that showed it whole would reach the next row's edge.
        if (v.javaClass == View::class.java) return
        val lines = (v as? TextView)?.layout
        if (lines != null && v.height > room) {
            for (i in 0 until lines.lineCount) add(offset + v.top + v.paddingTop + lines.getLineTop(i), offset + v.top + v.paddingTop + lines.getLineBottom(i))
            return
        }
        val tall = contentHeight(v)
        if (v is ViewGroup && tall > room) {
            if (stacked(v)) {
                for (i in 0 until v.childCount) {
                    val c = v.getChildAt(i)
                    if (c.visibility == GONE) continue
                    collect(c, offset + v.top, room)
                }
                return
            }
            if (banded(v, offset + v.top)) return
        }
        // Only the column's own rows may be spread: a row inside a group (a card) would leave the group's ground.
        if (tall > 0) add(offset + v.top, offset + v.top + tall, v.takeIf { it.parent === getChildAt(0) })
    }

    /**
     * A grid taller than a page (cells side by side, rows under rows), opened into its rows: the cells that overlap
     * one another down the page make one row. False when its children make one row only.
     */
    private fun banded(g: ViewGroup, offset: Int): Boolean {
        val spans = ArrayList<IntArray>()
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.visibility != GONE && c.height > 0) spans += intArrayOf(c.top, c.bottom)
        }
        spans.sortBy { it[0] }
        var from = 0
        var bands = 0
        while (from < spans.size) {
            var bottom = spans[from][1]
            var to = from + 1
            while (to < spans.size && spans[to][0] < bottom) bottom = maxOf(bottom, spans[to++][1])
            if (bands == 0 && to == spans.size) return false
            add(offset + spans[from][0], offset + bottom)
            bands++
            from = to
        }
        return bands > 0
    }

    /** A group's height to its last child and its padding: never the room under it given for the last page. */
    private fun contentHeight(v: View): Int {
        if (v !is ViewGroup || v.childCount == 0) return v.height
        var bottom = 0
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c.visibility != GONE) bottom = maxOf(bottom, c.bottom)
        }
        return minOf(v.height, bottom + v.paddingBottom)
    }

    /** A row at `top` to `bottom`; `view` when the row is one view whole (a text's line or a band of cells is not). */
    private fun add(top: Int, bottom: Int, view: View? = null) {
        if (rows == tops.size) {
            tops = tops.copyOf(rows * 2)
            bottoms = bottoms.copyOf(rows * 2)
            rowViews = rowViews.copyOf(rows * 2)
        }
        tops[rows] = top
        bottoms[rows] = bottom
        rowViews[rows] = view
        rows++
    }

    /** Each row's view when it is one whole ([add]). */
    private var rowViews = arrayOfNulls<View>(32)
    /** The views moved down for the page shown ([showSpread]), put back by [unspread]. */
    private val spreadViews = ArrayList<View>()
    /** Each page's spread: its first row, how many rows, and their shifts (StillFit.shifts); null when it has none. */
    private var spreads = arrayOfNulls<Spread>(0)
    private class Spread(val first: Int, val count: Int, val shifts: IntArray)
    /** The page whose rows are moved now; -1 for none. */
    private var spreadShown = -1

    /**
     * With E-ink on, a page of whole rows that takes most of the room (StillFit.shifts) has what is left shared between
     * its rows, so its last row ends at the page's foot and no band is left over the pager. Only the page shown is moved,
     * at each page change ([showSpread]), and the first row after it moves past the foot, so it is never drawn over the
     * page's last row (the review of 20 December, 1.1). Rows only move as they are drawn (translationY): the layout, and
     * so the pages, stay as they are. A page with a text's lines, a band of cells or rows that touch (a group's shared
     * border) is left as it is, as is a short last page, and one whose next row cannot be moved.
     */
    private fun spread(p: StillPages, room: Int) {
        spreads = arrayOfNulls(p.count)
        spreadShown = -1
        var i = 0
        for (page in 0 until p.count) {
            val top = p.top(page)
            while (i < rows && tops[i] < top) i++
            var last = i
            var whole = true
            while (last < rows && bottoms[last] <= top + room) {
                if (rowViews[last] == null || (last > i && tops[last] <= bottoms[last - 1])) whole = false
                last++
            }
            val count = last - i
            // The row after the page must move with it, or it would stand over the page's last row.
            if (!whole || count < 2 || (last < rows && rowViews[last] == null)) continue
            val shifts = StillFit.shifts(room, bottoms[last - 1] - top, count)
            if (shifts.isNotEmpty()) spreads[page] = Spread(i, count, shifts)
        }
        showSpread(p.pageAt(scrollY))
    }

    /** The rows of page `page` moved to their spread, every other row where its layout has it. */
    private fun showSpread(page: Int) {
        if (page == spreadShown) return
        for (v in spreadViews) v.translationY = 0f
        spreadViews.clear()
        spreadShown = page
        val s = spreads.getOrNull(page) ?: return
        for (k in 1..s.count) {
            val v = if (s.first + k < rows) rowViews[s.first + k] else null
            v?.let { it.translationY = s.shifts[k].toFloat(); spreadViews += it }
        }
    }

    /** The rows [spread] moved, put back where their layout has them. */
    private fun unspread() {
        for (v in spreadViews) v.translationY = 0f
        spreadViews.clear()
        spreads = arrayOfNulls(0)
        spreadShown = -1
    }

    /**
     * Whether a group's shown children stand one under the next, none beside another: rows may overlap a little (a
     * shared border), not by half of either.
     */
    private fun stacked(g: ViewGroup): Boolean {
        var below = Int.MIN_VALUE
        var lastHeight = 0
        var any = false
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.visibility == GONE) continue
            if (below != Int.MIN_VALUE && c.top < below - minOf(c.height, lastHeight) / 2) return false
            below = c.bottom
            lastHeight = c.height
            any = true
        }
        return any
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val p = pages ?: return
        placeTold(p)
        showSpread(p.pageAt(scrollY))
        clipToPage()
    }

    /** The page's place, to the foot and the corner, when it changes. */
    private fun placeTold(p: StillPages) {
        val page = p.pageAt(scrollY)
        footView?.at(page, p.count)
        if (cornerMark) markWords = Strings.Common.nOf(page + 1, p.count)
    }

    /** Only the page's whole rows are drawn: none shows cut at the head or over the foot. */
    private fun clipToPage() {
        val p = pages ?: return
        if (p.count <= 1) {
            clipBounds = null
            return
        }
        val top = scrollY
        val room = pagedFor
        // A page filled to its foot ([spread]): its rows, moved down, end there.
        val page = p.pageAt(top)
        if (spreads.getOrNull(page) != null && p.top(page) == top) {
            val from = if (scrollY == 0) 0 else paddingTop + coverTop
            shown.set(0, from, width, paddingTop + coverTop + room)
            if (clipBounds != shown) clipBounds = shown
            return
        }
        var end = top
        var cut = Int.MAX_VALUE
        var above = top
        for (i in 0 until rows) {
            if (tops[i] < top) {
                above = maxOf(above, bottoms[i])
                continue
            }
            if (bottoms[i] <= top + room) end = maxOf(end, bottoms[i]) else cut = minOf(cut, tops[i])
        }
        if (end == top) end = top + room
        // Where the last whole row and the first not shown overlap (parts share their shadow room), halfway between:
        // the one's edge drawn, the other's not.
        if (cut in (top + 1) until end) end = (cut + end) / 2
        // At the first page the head is the list's own (its title, the air over its first row): shown whole. Further on,
        // where the row above overlaps the page's first, from halfway: the first's edge drawn, the one above's not.
        val from = if (scrollY == 0) 0 else paddingTop + coverTop + (above - top).coerceAtMost(room) / 2
        shown.set(0, from, width, paddingTop + coverTop + (end - top))
        if (clipBounds != shown) clipBounds = shown
    }

    private var verticalScrollbarWanted = true

    override fun setVerticalScrollBarEnabled(verticalScrollBarEnabled: Boolean) {
        if (!Tokens.still) verticalScrollbarWanted = verticalScrollBarEnabled
        super.setVerticalScrollBarEnabled(verticalScrollBarEnabled)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val p = pages ?: return
        if (!cornerMark || p.count <= 1) return
        markPaint.color = context.libri.palette.ink
        markPaint.textSize = Tokens.sp(context, Tokens.SMALL)
        markPaint.typeface = context.libri.type.ui(400)
        val pad = Tokens.dpf(context, Tokens.S2)
        canvas.drawText(markWords, scrollX + width - paddingRight - pad, scrollY + shown.bottom - pad, markPaint)
    }

    private companion object {
        /** Seen again from one page to the next in a row taller than a page, in dp. */
        const val OVERLAP_DP = 24f
    }
}
