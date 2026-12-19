package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.floor

/**
 * Pages side by side that the reader swipes between. With `loop` they go round; without it the first and last are ends.
 * With `still` the pages do not move: one fades out over the first half of the way and the next fades in over the
 * second, each standing at the foot. Each page is made when first neared; a swipe is the pager's only when plainly
 * sideways. The pages move by translation, never laid out again, and [onSettle] comes when the glide ends.
 */
class Pager(context: Context, private val count: Int, private val loop: Boolean = true, private val still: Boolean = false,
            private val page: (Int) -> View) : ViewGroup(context), ClipFrame {
    init {
        clipToOwnBounds(this)
    }

    var current: Int = 0
        private set
    private val pages = arrayOfNulls<View>(count)
    private var slide: ((Int, Float) -> Unit)? = null
    private var settled: ((Int) -> Unit)? = null
    private val scroller = OverScroller(context)
    /** How far along the pages are, in px: page i rests at i times the width; past the ends while a swipe goes round. */
    private var offset = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var tracker: VelocityTracker? = null
    /** The page a glide under way settles on, told when it ends; -1 for none. */
    private var settling = -1

    init {
        ensure(0)
        post { nearby() }
    }

    /**
     * A still pager's neighbors, made once it rests: making one mid-swipe could stall the swipe enough to read as a slow
     * one, and the pages would go back.
     */
    private fun nearby() {
        if (!still) return
        for (i in intArrayOf(current - 1, current + 1)) if (loop || i in 0 until count) ensure(i)
        place()
    }

    /** Its pages' parts show their press at once; by default a cover's press would wait the system's tap delay. */
    override fun shouldDelayChildPressedState(): Boolean = false

    fun onSlide(action: (position: Int, fraction: Float) -> Unit) { slide = action }
    fun onSettle(action: (Int) -> Unit) { settled = action }

    fun pageAt(index: Int): View = ensure(index)

    private fun wrap(i: Int): Int = PagerMath.wrap(i, count)

    /** Goes to page `index`, the shorter way round where the pages go round. */
    fun show(index: Int, animate: Boolean = true) {
        if (!loop) { settleAt(index.coerceIn(0, count - 1), animate); return }
        val target = wrap(index)
        val w = width.toFloat()
        val pos = if (w > 0f) offset / w else current.toFloat()
        settleAt(PagerMath.nearest(target, pos, count), animate)
    }

    /** Moves to the place `at` (which may lie past either end), and calls that page the current one. */
    private fun settleAt(at: Int, animate: Boolean) {
        val target = wrap(at)
        ensure(target)
        val to = at * width.toFloat()
        current = target
        if (animate && width > 0 && to != offset) {
            settling = target
            scroller.startScroll(offset.toInt(), 0, (to - offset).toInt(), 0, Tokens.ms(Tokens.MOVE).toInt())
            postInvalidateOnAnimation()
        } else {
            settling = -1
            scroller.forceFinished(true)
            offset = target * width.toFloat()
            place()
            report()
            settled?.invoke(target)
            nearby()
        }
    }

    private fun ensure(index: Int): View {
        val i = wrap(index)
        pages[i]?.let { return it }
        val v = page(i)
        pages[i] = v
        addView(v)
        return v
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val across = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            val h = MeasureSpec.getSize(heightMeasureSpec)
            for (v in pages) v?.measure(across, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            setMeasuredDimension(w, h)
            return
        }
        // In a column that leaves the height open (a sheet): as tall as the tallest page made so far, each its own height.
        var tall = 0
        for (v in pages) v?.let { it.measure(across, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)); tall = maxOf(tall, it.measuredHeight) }
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) tall = minOf(tall, MeasureSpec.getSize(heightMeasureSpec))
        setMeasuredDimension(w, tall)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        if (w <= 0) return
        // At rest the pages stand on the current one, whichever way round they came (layout only asks whether the move
        // has finished: stepping it here would swallow its last step).
        if (scroller.isFinished && !dragging) offset = current * w.toFloat()
        // Still pages each at the foot, their own height: what they end with (the stars, the day) stays put from one to the next.
        for (v in pages) v?.let { if (still) it.layout(0, b - t - it.measuredHeight, w, b - t) else it.layout(0, 0, w, b - t) }
        place()
    }

    /** Stands each page where the pages are now, by its translation: nothing is laid out again. */
    private fun place() {
        val w = width
        if (w <= 0) return
        val pos = offset / w
        pages.forEachIndexed { i, v ->
            v ?: return@forEachIndexed
            val d = PagerMath.distance(i, pos, count, loop)
            if (still) {
                // In place, seen only near its own place; a page faded out takes no touches.
                val a = PagerMath.alpha(d)
                v.alpha = a
                v.visibility = if (a > 0f) VISIBLE else INVISIBLE
            } else v.translationX = d * w
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offset = scroller.currX.toFloat()
            if (scroller.isFinished) offset = current * width.toFloat()
            report()
            place()
            if (scroller.isFinished && settling >= 0) { val s = settling; settling = -1; settled?.invoke(s); nearby() } else postInvalidateOnAnimation()
        }
    }

    /** Tells [onSlide] where the pages are: a page and the share of the way to the next (round from the last to the first). */
    private fun report() {
        if (width == 0) return
        var pos = (offset / width) % count
        if (pos < 0) pos += count
        val i = pos.toInt().coerceIn(0, count - 1)
        slide?.invoke(i, pos - i)
    }

    private fun down(event: MotionEvent) {
        downX = event.x
        downY = event.y
        lastX = event.x
        dragging = false
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(event)
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (count > 1 && abs(dx) > slop && abs(dx) > abs(dy) * 1.5f) {
                    dragging = true
                    lastX = event.x
                    scroller.forceFinished(true)
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        t.addMovement(event)
        when (event.actionMasked) {
            // Down on nothing that takes touches: the pager has the gesture from the start, so sideways is told here.
            MotionEvent.ACTION_DOWN -> down(event)
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val dx = event.x - downX
                    if (count > 1 && abs(dx) > slop && abs(dx) > abs(event.y - downY) * 1.5f) {
                        dragging = true
                        lastX = event.x
                        scroller.forceFinished(true)
                        parent?.requestDisallowInterceptTouchEvent(true)
                    } else return true
                }
                // With E-ink on the pages do not move under the finger: the swipe turns one page when it lifts.
                if (Tokens.still) return true
                // Within a page of the one it started on either way, round past the ends.
                offset = PagerMath.held(offset - (event.x - lastX), width.toFloat(), current, count, loop)
                lastX = event.x
                // The pages to either side are made as they come into view.
                val at = floor(offset / width).toInt()
                ensure(at)
                ensure(at + 1)
                report()
                place()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                t.computeCurrentVelocity(1000)
                val v = t.xVelocity
                t.recycle()
                tracker = null
                if (dragging) {
                    dragging = false
                    if (!Tokens.still) settleAt(PagerMath.settle(offset / width, v, count, loop), true)
                    // With E-ink on a swipe taken back to where it began turns nothing.
                    else if (event.actionMasked == MotionEvent.ACTION_UP && abs(event.x - downX) > slop) show(current + (if (event.x < downX) 1 else -1), animate = false)
                }
            }
        }
        return true
    }
}

/** The Pager's arithmetic, apart from its view. Positions are in pages: page i rests at i. */
internal object PagerMath {
    fun wrap(i: Int, count: Int): Int = ((i % count) + count) % count

    /** Of the places page `target` stands at (target, target ± count, …), the nearest to `pos`, where the pages are now. */
    fun nearest(target: Int, pos: Float, count: Int): Int {
        var to = target.toFloat()
        while (to - pos > count / 2f) to -= count
        while (pos - to > count / 2f) to += count
        return to.toInt()
    }

    /** How many pages page `i` is from the place shown, `pos`: taken the short way round where the pages go round. */
    fun distance(i: Int, pos: Float, count: Int, loop: Boolean): Float {
        var d = i - pos
        if (loop && count > 1) {
            while (d < -count / 2f) d += count
            while (d >= count / 2f) d -= count
        }
        return d
    }

    /** A still pager's page at distance `d`: whole in its place, gone halfway to the next. */
    fun alpha(d: Float): Float = (1f - 2f * abs(d)).coerceIn(0f, 1f)

    /** Where a drag takes the pages, in px: within a page of `current` either way, held at the ends unless they go round. */
    fun held(to: Float, width: Float, current: Int, count: Int, loop: Boolean): Float {
        val lo = if (loop) current - 1 else maxOf(0, current - 1)
        val hi = if (loop) current + 1 else minOf(count - 1, current + 1)
        return to.coerceIn(lo * width, hi * width)
    }

    /**
     * Where a drag let go at `pos` settles, by `velocity` (px/s, negative toward the next page): a fling goes on or back a
     * page, a slow release to the nearest.
     */
    fun settle(pos: Float, velocity: Float, count: Int, loop: Boolean): Int {
        val target = when {
            velocity < -1000 -> floor(pos).toInt() + 1
            velocity > 1000 -> floor(pos).toInt()
            else -> Math.round(pos)
        }
        return if (loop) target else target.coerceIn(0, count - 1)
    }
}
