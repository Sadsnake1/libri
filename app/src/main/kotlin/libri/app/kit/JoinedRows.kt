package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import kotlin.math.ceil

/**
 * Keys one under another in one raised box, lines between them (a Settings group): each key a flat cell (Part.inBox),
 * the box drawn round them all with one shadow. A key's own shadow room is left out of the stacking.
 */
class JoinedRows(context: Context) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val lift = Tokens.LIFT_KEY_WIDE * density
    /** The room round the box for its shadow, in px. */
    private val room = ceil(Surface.margin(lift)).toInt()
    /** Its margins pulled out by the room, so the box's edges line up with the bars and keys above and below it. */
    private val rooms = Room(room)

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams) {
        rooms.grow(params)
        super.setLayoutParams(params)
    }

    fun row(key: Part) {
        key.inBox = true
        addView(key)
    }

    /** A row of cells side by side ([JoinedCells]): each a view and its weight, 0 for as wide as it is. */
    fun cells(vararg cells: Pair<View, Float>): JoinedCells {
        val row = JoinedCells(context)
        for ((v, weight) in cells) row.cell(v, weight)
        addView(row)
        return row
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (w - 2 * room).coerceAtLeast(0)
        var h = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(inner + 2 * c.shapeRoom, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            h += c.measuredHeight - 2 * c.shapeRoom
        }
        setMeasuredDimension(w, h + 2 * room)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = room
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val cr = c.shapeRoom
            c.layout(room - cr, y - cr, room - cr + c.measuredWidth, y - cr + c.measuredHeight)
            y += c.measuredHeight - 2 * cr
        }
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val r = room.toFloat()
        Surface.shared.draw(canvas, r, r, width - 2 * r, height - 2 * r, Tokens.dpf(context, Tokens.CARD), lift, 1f, p, density)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // A line where one row ends and the next begins, across the box.
        val p = context.libri.palette
        var y = room.toFloat()
        for (i in 0 until childCount - 1) {
            val c = getChildAt(i)
            y += c.measuredHeight - 2 * c.shapeRoom
            Surface.shared.separator(canvas, room.toFloat(), y, 0f, p, density, across = true, toX = (width - room).toFloat())
        }
    }
}
