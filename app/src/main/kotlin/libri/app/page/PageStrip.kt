package libri.app.page

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.Scroller
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The page strip of a PDF or comic, shown with the reader's bars: a row of small numbered pages, the one read ringed in
 * the accent. It slides and flings, settling on a page; the middle page is reported ([onCenter]), a tap on a page reads it
 * ([onPick]) and a tap beside closes the bars ([onDismiss]). Thumbnails are made as pages come near and dropped far
 * away. Its padding is the room the bars take.
 */
class PageStrip(
    context: Context,
    private val pages: PicturePages,
    private val count: Int,
    val rtl: Boolean,
    private val onCenter: (Int) -> Unit,
    private val onPick: (Int) -> Unit,
    private val onDismiss: () -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val gap = 22 * density
    /** Px along the row: page i is in the middle at i * [step]. */
    private var offset = 0f
    private var reading = 0
    @Volatile private var middle = 0
    // Scroller, not OverScroller, for setFinalX: a fling's end is moved onto the nearest page so it lands in one motion.
    private val scroller = Scroller(context, DecelerateInterpolator(2f))
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var lastX = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val pictures = HashMap<Int, Bitmap>()
    private val asked = HashSet<Int>()
    private val number = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeJoin = Paint.Join.MITER }
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawn = RectF()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Pages shown dark, as the PDF's own (PicturePages.night). */
    var night: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            bitmapPaint.colorFilter = if (value) ColorMatrixColorFilter(PicturePages.DARK_PAGES) else null
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** A page's height to its width: its picture's once drawn, else its size as the pages know it. */
    private fun aspect(i: Int): Float = pictures[i]?.let { it.height.toFloat() / it.width } ?: pages.aspectOf(i, 1.41f)

    /**
     * Each page's slot: 80% of the room between the bars tall, as wide as the page read is at that height, at most 72%
     * of the width. Each page is drawn in its slot at its own shape.
     */
    private val slotH: Float get() {
        val h = ((height - paddingTop - paddingBottom) * 0.8f).coerceAtLeast(60 * density)
        val a = aspect(reading)
        return if (h / a > width * 0.72f) width * 0.72f * a else h
    }
    private val pageW: Float get() = slotH / aspect(reading)
    private val pageH: Float get() = slotH
    private val step: Float get() = pageW + gap

    /** Page i's sheet in its slot at `left`, `top`: its own shape, as large as fits, centered. */
    private fun sheetOf(i: Int, left: Float, top: Float, out: RectF) {
        val a = aspect(i)
        var w = pageW
        var h = w * a
        if (h > pageH) { h = pageH; w = h / a }
        val x = left + (pageW - w) / 2
        val y = top + (pageH - h) / 2
        out.set(x, y, x + w, y + h)
    }

    fun open(current: Int) {
        reading = current.coerceIn(0, count - 1)
        middle = reading
        scroller.forceFinished(true)
        if (width > 0) offset = reading * step else post { offset = reading * step; invalidate() }
        visibility = VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(Tokens.ms(Tokens.MOVE)).start()
        invalidate()
    }

    /** Page `i` in the middle as the one read, at once: a jump made while the strip shows lands here too. */
    fun moveTo(i: Int) {
        if (!isOpen) return
        reading = i.coerceIn(0, count - 1)
        middle = reading
        scroller.forceFinished(true)
        if (width > 0) offset = reading * step
        invalidate()
    }

    fun close() {
        if (visibility != VISIBLE) return
        scroller.forceFinished(true)
        animate().alpha(0f).setDuration(Tokens.ms(Tokens.MOVE)).withEndAction {
            visibility = GONE
            pictures.clear()
            asked.clear()
        }.start()
    }

    val isOpen: Boolean get() = visibility == VISIBLE

    /** Page i's left edge in the view; the row runs right to left for a manga. */
    private fun leftOf(i: Int): Float {
        val center = width / 2f + (if (rtl) -1 else 1) * (i * step - offset)
        return center - pageW / 2
    }

    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(9 * density, 0f, 3 * density, 0x33000000)
    }
    private val sheet = Paint().apply { color = 0xFFFFFFFF.toInt() }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }

    override fun onDraw(canvas: Canvas) {
        if (count <= 0 || width == 0) return
        val p = context.libri.palette
        val top = paddingTop + ((height - paddingTop - paddingBottom) - pageH - 26 * density) / 2
        val first = ((offset - width / 2f) / step).toInt() - 1
        val last = ((offset + width / 2f) / step).toInt() + 1
        val mid = (offset / step).roundToInt().coerceIn(0, count - 1)
        if (mid != middle) { middle = mid; onCenter(mid) }
        for (i in first.coerceAtLeast(0)..last.coerceAtMost(count - 1)) {
            val left = leftOf(i)
            sheetOf(i, left, top, drawn)
            // By day with E-ink on the sheet casts no shadow.
            canvas.drawRect(drawn, if (Tokens.still && !night) sheet else shadow)
            val b = pictures[i]
            if (b != null) {
                canvas.drawBitmap(b, null, drawn, bitmapPaint)
            } else {
                paper.color = p.surface
                canvas.drawRect(drawn, paper)
                want(i)
            }
            // A thin rim, so a white page stands apart from a light ground.
            rim.color = (0x38 shl 24) or (p.ink and 0xFFFFFF)
            canvas.drawRect(drawn.left + rim.strokeWidth / 2, drawn.top + rim.strokeWidth / 2, drawn.right - rim.strokeWidth / 2, drawn.bottom - rim.strokeWidth / 2, rim)
            if (i == reading) {
                // Just outside the page's edge, no gap.
                ring.color = p.accent
                val r = ring.strokeWidth / 2
                canvas.drawRect(drawn.left - r, drawn.top - r, drawn.right + r, drawn.bottom + r, ring)
            }
            number.color = if (i == reading) p.ink else p.muted
            val n = (i + 1).toString()
            canvas.drawText(n, drawn.centerX() - number.measureText(n) / 2, top + pageH + 22 * density, number)
        }
        val far = pictures.keys.filter { abs(it - mid) > KEEP_AROUND }
        for (k in far) pictures.remove(k)
    }

    /** Asks for page i's picture once; skipped if the strip has slid far past by then. */
    private fun want(i: Int) {
        if (!asked.add(i)) return
        val w = (pageW * 1.5f).toInt().coerceIn(64, 720)
        pages.thumbnail(i, w, wanted = { abs(i - middle) <= KEEP_AROUND / 2 }) { b ->
            asked.remove(i)
            if (b != null && isOpen) { pictures[i] = b; invalidate() }
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            offset = scroller.currX.toFloat()
            invalidate()
            if (scroller.isFinished) settle()
        }
    }

    private fun settle() {
        val target = ((offset / step).roundToInt().coerceIn(0, count - 1) * step)
        if (abs(target - offset) < 1f) return
        scroller.startScroll(offset.toInt(), 0, (target - offset).toInt(), 0, Tokens.ms(SETTLE_MS.toLong()).toInt())
        postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        t.addMovement(e)
        val sign = if (rtl) -1 else 1
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                scroller.forceFinished(true)
                downX = e.x
                lastX = e.x
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop) dragging = true
                // With E-ink on the strip does not follow the finger: the swipe moves it when it lifts.
                if (dragging && !Tokens.still) {
                    offset = (offset - sign * (e.x - lastX)).coerceIn(-step / 2, (count - 1) * step + step / 2)
                    lastX = e.x
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                t.computeCurrentVelocity(1000)
                val v = -sign * t.xVelocity * FLING_BOOST
                t.recycle()
                tracker = null
                if (dragging && Tokens.still) {
                    // A strip's worth on or back, at once: as many pages as stand across it.
                    val across = maxOf(1, (width / step).toInt())
                    val on = sign * (downX - e.x) > 0
                    val at = (offset / step).roundToInt() + if (on) across else -across
                    offset = at.coerceIn(0, count - 1) * step
                    invalidate()
                } else if (dragging) {
                    if (abs(v) < MIN_FLING || Tokens.calm) {
                        settle()
                    } else {
                        // The fling's end moved onto the nearest page.
                        scroller.fling(offset.toInt(), 0, v.toInt(), 0, 0, ((count - 1) * step).toInt(), 0, 0)
                        val target = ((scroller.finalX / step).roundToInt().coerceIn(0, count - 1) * step).toInt()
                        scroller.finalX = target
                        // A glide too short for its new distance gets time to ease in.
                        if (scroller.duration < SETTLE_MS) scroller.extendDuration(SETTLE_MS - scroller.duration)
                        postInvalidateOnAnimation()
                    }
                } else {
                    val i = pageAt(e.x, e.y)
                    if (i >= 0) onPick(i) else onDismiss()
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                t.recycle()
                tracker = null
                dragging = false
                settle()
            }
        }
        return true
    }

    /** The page under a tap, or -1 beside the pages. */
    private fun pageAt(x: Float, y: Float): Int {
        val top = paddingTop + ((height - paddingTop - paddingBottom) - pageH - 26 * density) / 2
        if (y < top - 8 * density || y > top + pageH + 30 * density) return -1
        val first = ((offset - width / 2f) / step).toInt() - 1
        val last = ((offset + width / 2f) / step).toInt() + 1
        for (i in first.coerceAtLeast(0)..last.coerceAtMost(count - 1)) {
            val left = leftOf(i)
            if (x >= left - gap / 2 && x <= left + pageW + gap / 2) return i
        }
        return -1
    }

    private companion object {
        /** Pages each side of the middle whose pictures are kept; each costs memory (24 a side would be about 140 MB). */
        const val KEEP_AROUND = 8
        const val FLING_BOOST = 2.2f
        /** Px/s below which a release is no flick. */
        const val MIN_FLING = 600f
        const val SETTLE_MS = 200
    }
}
