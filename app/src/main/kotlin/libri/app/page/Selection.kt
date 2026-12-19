package libri.app.page

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.libri
import kotlin.math.abs

/**
 * Text selection over a page: a gray wash under the words and two house-shaped handles in the keys' color with the
 * look's outline and no shadow; near the view's foot a handle turns over, above the words. Rectangles come from the engine
 * in the page's px; the layer only maps and draws them. Dragging a handle reports the finger; the screen asks the engine
 * for the new range.
 */
class SelectionLayer(context: Context, private val listener: Listener) : View(context) {
    private var rects = FloatArray(0)
    private var shown = false
    private var held = 0 // 0 none, 1 the start handle, 2 the end handle
    /** A dark page: the wash lightens the paper, else it darkens it. */
    private var darkPage = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wash = Path()
    private val row = Path()
    /** The page's text area origin in the view, and view px per page px. */
    private var left = 0f
    private var top = 0f
    private var scale = 1f
    /** How far a held handle's point sits from the finger, so the finger does not hide the letters. */
    private var grabDy = 0f
    /** Where a held handle is drawn while dragged (the finger moved by [grabDy]), not at its letter. */
    private var dragX = 0f
    private var dragY = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Handles only: the page draws its own wash (PicturePages), and the rectangles are in view px. */
    var washless = false

    /** The page's text area on the view, as TextPages draws it. */
    fun frame(left: Float, top: Float, scale: Float) {
        this.left = left
        this.top = top
        this.scale = scale
        invalidate()
    }

    /** Whether the page is dark: the wash multiplies on a light page and screens on a dark one, keeping the letters. */
    fun pageDark(dark: Boolean) {
        if (darkPage == dark) return
        darkPage = dark
        invalidate()
    }

    /** The selection's bounds in view px, for the popup to stand by. */
    fun wordsBox(): FloatArray? {
        if (!shown) return null
        var t = Float.MAX_VALUE; var b = -Float.MAX_VALUE; var l = Float.MAX_VALUE; var r = -Float.MAX_VALUE
        for (i in 0 until rects.size / 4) {
            l = minOf(l, left + rects[i * 4] * scale); t = minOf(t, top + rects[i * 4 + 1] * scale)
            r = maxOf(r, left + rects[i * 4 + 2] * scale); b = maxOf(b, top + rects[i * 4 + 3] * scale)
        }
        return floatArrayOf(l, t, r, b)
    }

    /** Rectangles in the page's px, four numbers each, in reading order. */
    fun show(rects: FloatArray) {
        this.rects = rects
        shown = rects.size >= 4
        // A handle dragged past the other swaps ends: held follows the end under the finger, so the fixed end keeps its handle.
        if (held != 0 && shown) held = moving()
        invalidate()
    }

    /** The end nearer the finger (1 the start, 2 the end), lines weighing most. */
    private fun moving(): Int {
        fun far(p: FloatArray): Float = abs((p[1] + p[2]) / 2 - dragY) * 4 + abs(p[0] - dragX)
        return if (far(point(true)) <= far(point(false))) 1 else 2
    }

    fun clear() {
        shown = false
        held = 0
        rects = FloatArray(0)
        invalidate()
    }

    val active: Boolean get() = shown

    /** The start or end handle's point in view px, written into `out`: x, and the rectangle's top and bottom. */
    private fun point(start: Boolean, out: FloatArray = FloatArray(3)): FloatArray {
        val i = if (start) 0 else rects.size - 4
        out[0] = left + (if (start) rects[i] else rects[i + 2]) * scale
        out[1] = top + rects[i + 1] * scale
        out[2] = top + rects[i + 3] * scale
        return out
    }

    /** Where the two handles are drawn, reused at every draw. */
    private val startDrawn = FloatArray(3)
    private val endDrawn = FloatArray(3)

    /** Whether handles of a line ending at `lineBottom` stand over the words, too near the view's foot to fit under. */
    fun handlesOver(lineBottom: Float): Boolean = lineBottom + Tokens.dpf(context, FLIP_ROOM) > height

    /** How far a handle and its touch area reach from the words, in px: the popup stands past it, never over a handle. */
    fun handleRoom(): Float = Tokens.dpf(context, (ROOF + BODY) / 2 + 2f + REACH)

    override fun onDraw(canvas: Canvas) {
        if (!shown) return
        val st = Style.of(context.libri.palette.dark)
        fill.color = if (darkPage) WASH_NIGHT else WASH_DAY
        fill.blendMode = if (darkPage) BlendMode.SCREEN else BlendMode.MULTIPLY
        // A faint outline when the look has none, or handles melt into paper of their own color.
        val pal = context.libri.palette
        val outlined = st.outline > 0f && st.outlineStrength > 0f
        edgeWidth = (if (outlined) maxOf(st.outline, 1f) else 1f) * resources.displayMetrics.density
        edgeColor = ((((if (outlined) st.outlineStrength else KEYS_EDGE) * 255).toInt().coerceIn(0, 255)) shl 24) or (pal.ink and 0xFFFFFF)
        if (!washless) drawRects(canvas)
        drawHandle(canvas, aimed(true, startDrawn))
        drawHandle(canvas, aimed(false, endDrawn))
    }

    /** Where a handle is drawn, into `out`: a held one glides with the finger while the words follow a letter at a time. */
    private fun aimed(start: Boolean, out: FloatArray): FloatArray {
        val p = point(start, out)
        if (held != (if (start) 1 else 2)) return p
        val half = (p[2] - p[1]) / 2
        p[0] = dragX
        p[1] = dragY - half
        p[2] = dragY + half
        return p
    }

    /** The rectangles as one shape on whole pixels, so rows share edges with no seam and no pixel is washed twice. */
    private fun drawRects(canvas: Canvas) {
        fun px(v: Float) = Math.round(v).toFloat()
        wash.reset()
        for (i in 0 until rects.size / 4) {
            val t = px(top + rects[i * 4 + 1] * scale)
            val b = px(top + rects[i * 4 + 3] * scale)
            row.reset()
            row.addRect(px(left + rects[i * 4] * scale), t, px(left + rects[i * 4 + 2] * scale), b, Path.Direction.CW)
            wash.op(row, Path.Op.UNION)
        }
        canvas.drawPath(wash, fill)
    }

    /** The style's handle outline at the last draw. */
    private var edgeWidth = 0f
    private var edgeColor = 0

    /** One handle: a house with a 45-degree gable, its point at the foot of the end's letter; flipped near the view's foot. */
    private fun drawHandle(canvas: Canvas, p: FloatArray) {
        val flipped = handlesOver(p[2])
        val w = Tokens.dpf(context, HALF_W)
        val roof = Tokens.dpf(context, ROOF)
        val h = Tokens.dpf(context, ROOF + BODY)
        if (shapeFor != w) {
            shapeFor = w
            housePath.reset()
            housePath.moveTo(0f, 0f); housePath.lineTo(w, roof); housePath.lineTo(w, h); housePath.lineTo(-w, h); housePath.lineTo(-w, roof); housePath.close()
            val round = CornerPathEffect(Tokens.dpf(context, 1.3f))
            plainPaint.pathEffect = round; edgePaint.pathEffect = round
        }
        val baseY = if (flipped) p[1] else p[2]
        plainPaint.color = context.libri.palette.surface
        drawHouse(canvas, p[0], baseY, flipped, plainPaint)
        if (edgeWidth > 0f) {
            edgePaint.strokeWidth = edgeWidth
            edgePaint.color = edgeColor
            drawHouse(canvas, p[0], baseY, flipped, edgePaint)
        }
    }

    private fun drawHouse(canvas: Canvas, x: Float, y: Float, flipped: Boolean, paint: Paint) {
        canvas.save()
        canvas.translate(x, y)
        if (flipped) canvas.scale(1f, -1f)
        canvas.drawPath(housePath, paint)
        canvas.restore()
    }
    private val plainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }

    private val housePath = Path()
    private var shapeFor = -1f

    /** Which handle a touch at (x, y) takes, 0 for none; the nearer when both are in reach (a short word). */
    private fun handleAt(x: Float, y: Float): Int {
        if (!shown) return 0
        val reach = Tokens.dpf(context, REACH)
        var best = 0
        var bestDistance = Float.MAX_VALUE
        val middle = Tokens.dpf(context, (ROOF + BODY) / 2 + 2f)
        for (n in 1..2) {
            val p = point(n == 1)
            val cy = if (handlesOver(p[2])) p[1] - middle else p[2] + middle
            val dx = abs(x - p[0])
            val dy = abs(y - cy)
            if (dx < reach && dy < reach && dx + dy < bestDistance) { best = n; bestDistance = dx + dy }
        }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = handleAt(event.x, event.y)
                if (held == 0) return false // not on a handle: the page takes the touch (a tap there ends the selection)
                val p = point(held == 1)
                grabDy = (p[1] + p[2]) / 2 - event.y
                dragX = p[0]
                dragY = (p[1] + p[2]) / 2
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> if (held != 0) {
                dragX = event.x
                dragY = event.y + grabDy
                // With E-ink on the handle does not follow the finger: it is drawn where the finger is when the words are.
                if (!Tokens.still) invalidate()
                listener.onHandle(held == 1, dragX, dragY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (held != 0) {
                held = 0
                // With E-ink on the listener draws the words once more as it settles them, the handle back at its letter.
                if (!Tokens.still) invalidate()
                listener.onSettled()
            }
        }
        return held != 0
    }

    companion object {
        /** The house: half its width, the roof's height and the walls', in dp (24 by 38.4 in all). */
        const val HALF_W = 12f
        const val ROOF = 12f
        const val BODY = 26.4f
        /** The faint outline's strength when the style has none. */
        const val KEYS_EDGE = 0.45f
        /** Touch reach from a handle's middle, in dp. */
        const val REACH = 29f
        /** Within this many dp of the view's foot, handles turn over. */
        const val FLIP_ROOM = 46f
        /** The wash: multiplied with a light page, screened with a dark one. */
        const val WASH_DAY = 0xFFD2D2D2.toInt()
        const val WASH_NIGHT = 0xFF484848.toInt()
    }

    interface Listener {
        /** A handle was dragged to a point; `start` says which handle. With E-ink on the layer draws nothing for it. */
        fun onHandle(start: Boolean, x: Float, y: Float)

        /** The handle let go. With E-ink on the layer draws nothing for it: the listener draws it again (show or invalidate). */
        fun onSettled()
    }
}
