package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import kotlin.math.max

/**
 * A row of cells side by side in [JoinedRows] (a folder and its close key; Add a folder and Add files): each an equal
 * share of the row, or as wide as it is ([JoinedRows.cells]). A Part among them is a flat cell (Part.inBox), its shadow
 * room taken out from side to side as the rows' is from top to bottom; an upright line stands between each two; every
 * cell is as tall as the tallest. A cell that only shows something (a gray "Last looked 1 h ago") is a plain view, not
 * a key: not pressable, and no button to TalkBack.
 */
class JoinedCells(context: Context) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    /** Each cell's weight, its own width as measured and its width in the row, by its place; grown as cells are added. */
    private var weights = FloatArray(0)
    private var own = IntArray(0)
    private var widths = IntArray(0)

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    /** Adds a cell: a share of the row by `weight`, or as wide as it is when `weight` is 0. */
    fun cell(v: View, weight: Float = 1f) {
        (v as? Part)?.inBox = true
        weights = weights.copyOf(weights.size + 1).also { it[weights.size] = weight }
        own = IntArray(weights.size)
        widths = IntArray(weights.size)
        addView(v)
    }

    /** An empty cell keeping a short last row's columns in line with the rows above: no line is drawn into it. */
    fun gap(weight: Float = 1f) = cell(Gap(context), weight)

    private class Gap(context: Context) : View(context) {
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val n = childCount
        for (i in 0 until n) {
            if (weights[i] > 0f) continue
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(w + 2 * c.shapeRoom, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            own[i] = c.measuredWidth - 2 * c.shapeRoom
        }
        CellMath.widths(w, own, weights, widths)
        var h = 0
        for (i in 0 until n) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(widths[i] + 2 * c.shapeRoom, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            h = max(h, c.measuredHeight - 2 * c.shapeRoom)
        }
        // Every cell as tall as the tallest, so the lines between them run the row's height and each key fills its cell.
        for (i in 0 until n) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(widths[i] + 2 * c.shapeRoom, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h + 2 * c.shapeRoom, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var x = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val cr = c.shapeRoom
            c.layout(x - cr, -cr, x - cr + c.measuredWidth, -cr + c.measuredHeight)
            x += widths[i]
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val p = context.libri.palette
        var x = 0
        for (i in 0 until childCount - 1) {
            x += widths[i]
            // The last cell before the gaps is closed by its line; none stands between two gaps.
            if (getChildAt(i) !is Gap) Surface.shared.separator(canvas, x.toFloat(), 0f, height.toFloat(), p, density)
        }
    }
}

/** The arithmetic of [JoinedCells], kept apart so a test can hold it. */
object CellMath {
    /**
     * The cells' widths in px across `total`, into `out`, which it returns: a cell of weight 0 as wide as it is (`own`),
     * the others sharing what is left by their weights, the last of them taking the odd pixels so the row ends on the
     * box's edge.
     */
    fun widths(total: Int, own: IntArray, weights: FloatArray, out: IntArray): IntArray {
        var fixed = 0
        var shares = 0f
        var last = -1
        for (i in weights.indices) {
            if (weights[i] > 0f) { shares += weights[i]; last = i } else { out[i] = own[i]; fixed += own[i] }
        }
        val left = max(0, total - fixed)
        var given = 0
        for (i in weights.indices) {
            if (weights[i] <= 0f || i == last) continue
            out[i] = (left * weights[i] / shares).toInt()
            given += out[i]
        }
        if (last >= 0) out[last] = left - given
        return out
    }
}
