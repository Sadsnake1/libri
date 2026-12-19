package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.min
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.shapeRoom

/**
 * A page's grid of tiles: as many columns as fit some 132 dp across (three at least), each tile centered in its cell
 * at most 108 dp wide, rows as high as their highest tile. Tiles are placed by their shape (shapeRoom left out), and
 * nothing is clipped, as the covers' shadows reach past the tiles.
 */
internal class GridBox(context: Context) : ViewGroup(context) {
    private var columns = 3
    private val widest = Tokens.dp(context, 108f)
    private val roomy = Tokens.dp(context, 24f)
    private val padX = Tokens.dp(context, 14f)
    private val padTop = Tokens.dp(context, 6f)
    private val padBottom = Tokens.dp(context, 6f)
    /** Each row's height, its cell's pads in it. */
    private var rows = IntArray(0)

    init {
        clipChildren = false
        clipToPadding = false
    }

    private fun cellLeft(i: Int, w: Int) = i * w / columns

    private fun tileW(w: Int) = min(widest, w / columns - 2 * padX)

    // The rows' array is made again only when their count changes.
    @SuppressLint("DrawAllocation")
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        columns = max(3, (w + roomy) / (widest + roomy))
        val tw = max(1, tileW(w))
        val n = (childCount + columns - 1) / columns
        if (rows.size != n) rows = IntArray(n) else rows.fill(0)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val r = c.shapeRoom
            c.measure(MeasureSpec.makeMeasureSpec(tw + 2 * r, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val row = i / columns
            rows[row] = max(rows[row], padTop + c.measuredHeight - 2 * r + padBottom)
        }
        setMeasuredDimension(w, rows.sum())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        var y = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val room = c.shapeRoom
            val column = i % columns
            val x = cellLeft(column, w) + (cellLeft(column + 1, w) - cellLeft(column, w) - (c.measuredWidth - 2 * room)) / 2
            c.layout(x - room, y + padTop - room, x - room + c.measuredWidth, y + padTop - room + c.measuredHeight)
            if (column == columns - 1) y += rows[i / columns]
        }
    }
}
