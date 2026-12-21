package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import kotlin.math.max
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.shapeRoom
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.ShelfPage

/**
 * Reviews' grid of tiles, its columns, covers and gaps the Read shelf's: the outer covers' edges on the bars' lines, as
 * many columns as the shelf has at this width. Rows are as high as their highest tile. Tiles are placed by their shape
 * (shapeRoom left out), and nothing is clipped, as the covers' shadows reach past the tiles.
 */
internal class GridBox(context: Context) : ViewGroup(context) {
    private var columns = 3
    /** The shelf's cells: the gap between two, and the room each keeps on either side of its cover. */
    private val cellGap = Tokens.dp(context, ShelfPage.GRID_GAP)
    private val side = Tokens.dp(context, CoverFrame.SIDE)
    private val gap = cellGap + 2 * side
    private val padTop = Tokens.dp(context, 6f)
    private val padBottom = Tokens.dp(context, 6f)
    /** Each row's height, its cell's pads in it. */
    private var rows = IntArray(0)

    init {
        clipChildren = false
        clipToPadding = false
    }

    private fun tileW(w: Int) = max(1, (w - (columns - 1) * gap) / columns)

    // The rows' array is made again only when their count changes.
    @SuppressLint("DrawAllocation")
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        columns = max(1, (w + 2 * side + cellGap) / (ShelfPage.leastCover(context) + cellGap))
        val tw = tileW(w)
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
            val x = if (columns > 1) column * (w - tileW(w)) / (columns - 1) else 0
            c.layout(x - room, y + padTop - room, x - room + c.measuredWidth, y + padTop - room + c.measuredHeight)
            if (column == columns - 1) y += rows[i / columns]
        }
    }
}
