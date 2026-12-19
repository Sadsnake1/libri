package libri.app.screens.stats

import libri.core.stats.FinishedItem
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import libri.app.kit.Icon
import libri.app.kit.Strings
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.core.stats.BoardKind
import libri.core.stats.titleSize
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The share screen's picture, as big as the stage allows, with a shadow and outline that are not on the picture shared.
 * Dots under the title say it can be typed; a picked cover stands clear of a dim with a × on its corner. A tap picks a
 * cover or opens the title, a held press shows it full screen, a swipe changes the board.
 */
internal class PictureView(context: Context, private val screen: ShareScreen, private val asks: Asks) : View(context) {
    /** What the picture asks of its screen. */
    interface Asks {
        fun titleFor(board: String): String
        fun placeTitle()
        fun startTitle()
        fun pickCover(item: FinishedItem)
        fun clearPick()
        fun takeOff(item: FinishedItem)
        fun showBoardBeside(way: Int)
        fun showFull()
    }

    private var bitmap: Bitmap? = null
    private var hits: List<ShareBoards.CoverHit> = emptyList()
    /** The title's lines, in the picture's px. */
    private var titleLines: List<RectF> = emptyList()
    /** The title's field is over it: no dots. */
    var typing = false
        set(value) { field = value; invalidate() }
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f * resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(0.01f, 4f * resources.displayMetrics.density), 0f)
    }
    var picked: String? = null
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val veil = Paint()
    private val shadow = LoneShadow(context, Tokens.dpf(context, Tokens.LIFT_CARD))
    private val empty = textPaint(context, Tokens.BODY)
    private val src = Rect()
    private val dst = RectF()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var held = false
    private var pressing = false
    private val hold = Runnable { if (pressing) { held = true; pressing = false; asks.showFull() } }
    private var close: Drawable? = null

    fun show(b: Bitmap?, h: List<ShareBoards.CoverHit>, title: List<RectF>) {
        bitmap = b
        hits = h
        titleLines = title
        invalidate()
    }

    /**
     * In a column (upright): the room the screen keeps under the picture for its controls, for the view's width, in px; the
     * view is then as tall as the picture at its width, no taller than the room left. Null: the view fills what it is given.
     */
    var roomBelow: ((Int) -> Int)? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val below = roomBelow
        if (below == null || MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.AT_MOST) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val tall = (w.toLong() * ShareBoards.PICTURE_H / SharePictures.W).toInt()
        setMeasuredDimension(w, maxOf(0, minOf(tall, MeasureSpec.getSize(heightMeasureSpec) - below(w))))
    }

    /** One book's title is its book's, never typed. */
    private val titled: Boolean get() = screen.kind != BoardKind.ONE

    /** Where the picture stands in the view, or null while there is none. */
    fun box(): RectF? {
        val b = bitmap ?: return null
        if (width == 0 || height == 0) return null
        val scale = min(width.toFloat() / b.width, height.toFloat() / b.height)
        val w = b.width * scale
        val h = b.height * scale
        return RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { asks.placeTitle(); asks.clearPick() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        shadow.forget()
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val b = bitmap
        val box = box()
        if (b == null || box == null) {
            if (screen.loaded && screen.onPicture.isEmpty()) {
                empty.color = p.muted
                val lines = SharePictures.wrap(empty, Strings.Share.EMPTY, min(width.toFloat(), empty.textSize * 15), 4)
                val lh = empty.textSize * 1.4f
                var y = height / 2f - lines.size * lh / 2 + empty.textSize
                for (l in lines) { canvas.drawText(l, (width - empty.measureText(l)) / 2, y, empty); y += lh }
            }
            return
        }
        shadow.draw(canvas, box)
        src.set(0, 0, b.width, b.height)
        canvas.drawBitmap(b, src, box, paint)
        Surface.shared.outlineBox(canvas, box.left, box.top, box.width(), box.height(), 0f, p, resources.displayMetrics.density)
        if (titled && !typing) drawTitleDots(canvas, box, b.width)
        val key = picked ?: return
        val hit = hits.firstOrNull { it.key == key } ?: return
        hitRect(hit, box, dst)
        veil.color = p.dim
        canvas.save()
        canvas.clipOutRect(dst)
        canvas.drawRect(box, veil)
        canvas.restore()
        // The ×: a small raised round key on the cover's top right corner. Raised only part of the way: at a card's
        // depth its shadow stood near half as big as the key.
        val x = xBox(dst)
        Surface.shared.draw(canvas, x.left, x.top, x.width(), x.height(), x.width() / 2, Tokens.dpf(context, Tokens.LIFT_WELL), X_DEPTH, p,
            resources.displayMetrics.density)
        val s = Tokens.dp(context, 12f)
        val d = close ?: Icon.Close.drawable(context, p.ink, 12f).also { close = it }
        d.setTint(p.ink)
        val cx = x.centerX().toInt()
        val cy = x.centerY().toInt()
        d.setBounds(cx - s / 2, cy - s / 2, cx - s / 2 + s, cy - s / 2 + s)
        d.draw(canvas)
    }

    private fun hitRect(hit: ShareBoards.CoverHit, box: RectF, out: RectF) {
        val b = bitmap ?: return
        val scale = box.width() / b.width
        out.set(box.left + hit.x * scale, box.top + hit.y * scale, box.left + (hit.x + hit.w) * scale, box.top + (hit.y + hit.h) * scale)
    }

    /** The × on a cover's corner: 22 dp square, 9 dp out past its top right corner. */
    private fun xBox(cover: RectF): RectF {
        val s = Tokens.dpf(context, 22f)
        val out = Tokens.dpf(context, 9f)
        return RectF(cover.right + out - s, cover.top - out, cover.right + out, cover.top - out + s)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                held = false
                pressing = true
                postDelayed(hold, HOLD_MS)
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (pressing && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) {
                pressing = false
                removeCallbacks(hold)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(hold)
                val wasPress = pressing
                pressing = false
                if (held) return true
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) >= Tokens.dpf(context, SWIPE_DP) && abs(dx) > abs(dy)) {
                    asks.showBoardBeside(if (dx < 0) 1 else -1)
                    return true
                }
                if (wasPress) {
                    performClick()
                    tap(event.x, event.y)
                }
            }
            MotionEvent.ACTION_CANCEL -> { pressing = false; removeCallbacks(hold) }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    /** Dots under each title line; with no title, under its place, as wide as a short one. */
    private fun drawTitleDots(canvas: Canvas, box: RectF, pictureW: Int) {
        val scale = box.width() / pictureW
        val d = resources.displayMetrics.density
        dots.color = SharePictures.LOOKS.getValue(if (context.libri.palette.dark) SharePictures.EBONY else SharePictures.IVORY).muted
        val under = 4f * d
        if (titleLines.isEmpty()) {
            val u = box.width() / ShareBoards.PAGE_W
            val y = box.top + (ShareBoards.TITLE_TOP + 30f) * u + under
            val mid = box.left + ShareBoards.PAGE_W / 2 * u
            canvas.drawLine(mid - 60f * u, y, mid + 60f * u, y, dots)
            return
        }
        for (r in titleLines) {
            val y = box.top + r.bottom * scale + under
            canvas.drawLine(box.left + r.left * scale, y, box.left + r.right * scale, y, dots)
        }
    }

    private fun tap(x: Float, y: Float) {
        val box = box() ?: return
        val r = RectF()
        picked?.let { key ->
            val hit = hits.firstOrNull { it.key == key }
            if (hit != null) {
                hitRect(hit, box, r)
                val xb = xBox(r)
                val reach = Tokens.dpf(context, 11f)
                if (x >= xb.left - reach && x <= xb.right + reach && y >= xb.top - reach && y <= xb.bottom + reach) {
                    screen.books.firstOrNull { it.key == key }?.let { asks.takeOff(it) }
                    return
                }
            }
        }
        for (hit in hits) {
            hitRect(hit, box, r)
            if (r.contains(x, y)) {
                val item = screen.books.firstOrNull { it.key == hit.key } ?: return
                asks.pickCover(item)
                return
            }
        }
        // The title's place: type it.
        val scale = box.width() / ShareBoards.PAGE_W
        val size = titleSize(asks.titleFor(screen.kind).ifEmpty { Strings.Share.ADD_TITLE }).toFloat() * scale
        val left = box.left + ShareBoards.TITLE_X * scale
        val top = box.top + ShareBoards.TITLE_TOP * scale
        if (titled && x >= left && x <= left + ShareBoards.TITLE_W * scale && y >= top && y <= top + max(size * 1.15f, Tokens.dpf(context, 30f))) {
            asks.startTitle()
            return
        }
        asks.clearPick()
    }

    private companion object {
        /** A press held this long shows the picture full screen. */
        const val HOLD_MS = 550L
        const val SWIPE_DP = 48f
        /** How far the × on a cover stands raised, of a raised part's whole depth: its shadow in scale with its size. */
        const val X_DEPTH = 0.6f
    }
}

/** The picture full screen on a dark veil; a tap closes it. */
internal class FullView(context: Context, private val bitmap: Bitmap) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val src = Rect(0, 0, bitmap.width, bitmap.height)
    private val dst = RectF()

    init {
        contentDescription = Strings.Share.FULL
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xDB000000.toInt())
        val pad = Tokens.dpf(context, 12f)
        val w = width - pad * 2
        val h = height - pad * 2
        val scale = min(w / bitmap.width, h / bitmap.height)
        val bw = bitmap.width * scale
        val bh = bitmap.height * scale
        dst.set((width - bw) / 2, (height - bh) / 2, (width + bw) / 2, (height + bh) / 2)
        canvas.drawBitmap(bitmap, src, dst, paint)
    }
}
