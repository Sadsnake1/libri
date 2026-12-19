package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View
import libri.app.kit.blend
import libri.app.kit.libri

/** Dashed lines round the text area while the Margins card is open, the side changed last in the accent. */
class MarginLines(context: Context) : View(context) {
    private val box = FloatArray(4)
    private var side = TOP
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(6 * density, 5 * density), 0f)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** `area` is left, top, right, bottom in px. */
    fun show(area: FloatArray, side: String) {
        area.copyInto(box, 0, 0, 4)
        this.side = side
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        // Opaque, so no brighter dot shows where lines cross.
        val faint = blend(p.surface, p.muted, 0.6f)
        fun line(on: Boolean, x0: Float, y0: Float, x1: Float, y1: Float) {
            paint.color = if (on) p.accent else faint
            canvas.drawLine(x0, y0, x1, y1, paint)
        }
        val (l, t, r, b) = box
        line(side == TOP, l, t, r, t)
        line(side == BOTTOM, l, b, r, b)
        line(side == SIDES, l, t, l, b)
        line(side == SIDES, r, t, r, b)
    }

    companion object {
        const val TOP = "top"
        const val SIDES = "sides"
        const val BOTTOM = "bottom"
    }
}
