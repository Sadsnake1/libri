package libri.app.page

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Page touches for text, PDF and comics alike. A tap acts at finger-up; it waits for a double tap only when [doubleTap]
 * is on and [Listener.tapWaits] allows, so a page-turning tap is never held back. A sideways drag turns the page; a
 * vertical one along a side strip slides the brightness when [edgeSlide] is on; other vertical drags are ignored. Where
 * [Listener.pans] says so (zoomed pictures, scrolled text), a drag pans and flings instead; scrolled text keeps the
 * left strip's brightness slide. With [pinch], two fingers zoom about their midpoint and pan.
 */
class Gestures(context: Context, val listener: Listener) {
    var doubleTap: Boolean = false
    var pinch: Boolean = false
    var edgeSlide: Boolean = false
    /** A sideways drag turns the page ("Swipe to turn"). */
    var swipe: Boolean = true
    /** A book read right to left (its Reading direction): a swipe to the right turns forward. */
    var rightToLeft: Boolean = false
    /** Off for pages of pictures, where a held finger may still pan. */
    var longPress: Boolean = true

    private val config = ViewConfiguration.get(context)
    private val slop = config.scaledTouchSlop
    private val density = context.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var mode = NONE
    private var lastTapUp = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var pendingTap: Runnable? = null
    private var lastY = 0f
    /** The finger moved past the slop after a long press: the selection's end follows it from then on. */
    private var longMoving = false
    /** The fingers' midpoint at the last move, and whether this touch pinched. */
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var pinched = false

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = pinch && mode == PINCH

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            listener.onPinch(detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val longPressed = Runnable {
        if (mode == DOWN) {
            mode = LONG
            listener.onLongPress(downX, downY)
        }
    }

    fun onTouch(event: MotionEvent, width: Int): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        t.addMovement(event)
        if (pinch) scaler.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                longMoving = false
                lastY = event.y
                lastFocusX = event.x
                lastFocusY = event.y
                pinched = false
                mode = DOWN
                if (longPress) handler.postDelayed(longPressed, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A second finger: no tap, no turn; a drag-select ends as if lifted, never left half made.
                cancelPress()
                if (mode == DRAG) listener.onDragEnd(0)
                if (mode == EDGE) listener.onEdgeSlideEnd()
                if (mode == LONG) listener.onLongPressUp()
                mode = if (pinch) PINCH else IGNORED
                pinched = pinch
                focus(event, -1)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == PINCH) {
                    focus(event, event.actionIndex)
                    if (event.pointerCount - 1 < 2) {
                        listener.onPinchEnd()
                        mode = PAN
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                when (mode) {
                    DOWN -> if (abs(dx) > slop || abs(dy) > slop) {
                        cancelPress()
                        // Brightness strips: a quarter of the width each side, past the first 24 dp (Android's back gesture).
                        val skip = 24f * density
                        val strip = width * 0.25f
                        val inLeft = downX > skip && downX < strip
                        val inStrip = inLeft || (downX < width - skip && downX > width - strip)
                        val pans = listener.pans(dx, dy)
                        mode = when {
                            pans && edgeSlide && inLeft && listener.slidesBesidePan -> EDGE
                            pans -> PAN
                            abs(dx) > abs(dy) && swipe -> DRAG
                            abs(dy) > abs(dx) && edgeSlide && inStrip -> EDGE
                            else -> IGNORED
                        }
                        lastY = event.y
                        if (mode == EDGE) listener.onEdgeSlideStart()
                        if (mode == PAN) {
                            // Follow from where the finger passed the slop, or a slow drag would start with a jump.
                            val way = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            val past = if (way > 0f) (way - slop).coerceAtLeast(0f) / way else 0f
                            listener.onPan(dx * past, dy * past)
                            lastFocusX = event.x
                            lastFocusY = event.y
                        }
                    }
                    DRAG -> listener.onDrag(dx)
                    EDGE -> {
                        listener.onEdgeSlide(event.y - lastY)
                        lastY = event.y
                    }
                    PAN, PINCH -> {
                        val (fx, fy) = focusOf(event, -1)
                        listener.onPan(fx - lastFocusX, fy - lastFocusY)
                        lastFocusX = fx
                        lastFocusY = fy
                    }
                    LONG -> {
                        // Past the slop only: a wobble as the long press ends must not shrink the word.
                        if (longMoving || abs(dx) > slop || abs(dy) > slop) {
                            longMoving = true
                            listener.onLongPressMove(event.x, event.y)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelPress()
                when (mode) {
                    DOWN -> tapAt(event.x, event.y, event.eventTime)
                    LONG -> listener.onLongPressUp()
                    EDGE -> listener.onEdgeSlideEnd()
                    DRAG -> {
                        t.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                        val v = t.xVelocity
                        val dx = event.x - downX
                        // A fling turns at any distance; a slow drag past a third of the page.
                        val turn = when {
                            abs(v) > config.scaledMinimumFlingVelocity * 4 -> if ((v < 0) != rightToLeft) 1 else -1
                            abs(dx) > width / 3f -> if ((dx < 0) != rightToLeft) 1 else -1
                            else -> 0
                        }
                        listener.onDragEnd(turn)
                    }
                    PAN -> {
                        t.computeCurrentVelocity(1000, config.scaledMaximumFlingVelocity.toFloat())
                        // After a pinch the last finger's speed is no fling.
                        if (pinched) listener.onPanEnd(0f, 0f) else listener.onPanEnd(t.xVelocity, t.yVelocity)
                    }
                    PINCH -> listener.onPinchEnd()
                }
                mode = NONE
                t.recycle()
                tracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelPress()
                when (mode) {
                    DRAG -> listener.onDragEnd(0)
                    EDGE -> listener.onEdgeSlideEnd()
                    PAN -> listener.onPanEnd(0f, 0f)
                    PINCH -> listener.onPinchEnd()
                    LONG -> listener.onLongPressUp()
                }
                mode = NONE
                t.recycle()
                tracker = null
            }
        }
        return true
    }

    /** Keeps the midpoint of the fingers still down, leaving out index `leaving` (lifting). */
    private fun focus(event: MotionEvent, leaving: Int) {
        val (x, y) = focusOf(event, leaving)
        lastFocusX = x
        lastFocusY = y
    }

    private fun focusOf(event: MotionEvent, leaving: Int): Pair<Float, Float> {
        var sx = 0f
        var sy = 0f
        var n = 0
        for (i in 0 until event.pointerCount) {
            if (i == leaving) continue
            sx += event.getX(i)
            sy += event.getY(i)
            n++
        }
        return if (n == 0) event.x to event.y else sx / n to sy / n
    }

    private fun tapAt(x: Float, y: Float, time: Long) {
        if (!doubleTap) {
            listener.onTap(x, y)
            return
        }
        val near = abs(x - lastTapX) < slop * 3 && abs(y - lastTapY) < slop * 3
        val waiting = pendingTap
        if (waiting != null && near && time - lastTapUp < ViewConfiguration.getDoubleTapTimeout()) {
            handler.removeCallbacks(waiting)
            pendingTap = null
            listener.onDoubleTap(x, y)
            return
        }
        // A tap already waiting elsewhere is acted on now, before this one.
        if (waiting != null) {
            handler.removeCallbacks(waiting)
            pendingTap = null
            waiting.run()
        }
        if (!listener.tapWaits(x, y)) {
            listener.onTap(x, y)
            return
        }
        lastTapUp = time
        lastTapX = x
        lastTapY = y
        val tap = Runnable { pendingTap = null; listener.onTap(x, y) }
        pendingTap = tap
        handler.postDelayed(tap, ViewConfiguration.getDoubleTapTimeout().toLong())
    }

    private fun cancelPress() = handler.removeCallbacks(longPressed)

    interface Listener {
        /** A tap at a point, in view px. */
        fun onTap(x: Float, y: Float)
        fun onDoubleTap(x: Float, y: Float) {}

        /** With double taps on: whether a tap here waits for a second one, or acts at once. */
        fun tapWaits(x: Float, y: Float): Boolean = true

        /** The menu asked for by name (TalkBack), wherever a tap would show it. */
        fun onMenu() {}

        fun onLongPress(x: Float, y: Float) {}

        /** The finger moves on after a long press without lifting: the selection's end follows it. */
        fun onLongPressMove(x: Float, y: Float) {}

        fun onLongPressUp() {}

        /** A sideways drag in progress, px from where it began. */
        fun onDrag(dx: Float)

        /** `turn` is -1, 0 (snap back) or +1. */
        fun onDragEnd(turn: Int)

        fun onEdgeSlide(dy: Float) {}

        fun onEdgeSlideStart() {}
        fun onEdgeSlideEnd() {}

        /** Asked as a drag starts (`dx`, `dy` from the down point): true to pan the page instead of turning it. */
        fun pans(dx: Float, dy: Float): Boolean = false

        /** Whether the left strip still slides the brightness where drags pan (scrolled text). */
        val slidesBesidePan: Boolean get() = false

        /** Scale since the last step, about the fingers' midpoint. */
        fun onPinch(scale: Float, focusX: Float, focusY: Float) {}
        fun onPinchEnd() {}

        /** Px since the last step. */
        fun onPan(dx: Float, dy: Float) {}

        /** Fling speed in px/s. */
        fun onPanEnd(vx: Float, vy: Float) {}
    }

    private companion object {
        const val NONE = 0
        const val DOWN = 1
        const val DRAG = 2
        const val EDGE = 3
        const val LONG = 4
        const val IGNORED = 5
        const val PAN = 6
        const val PINCH = 7
    }
}
