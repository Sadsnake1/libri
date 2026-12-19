package libri.app.screens.library

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import kotlin.math.max
import libri.app.kit.BookRow
import libri.app.kit.CoverDim
import libri.app.kit.libri
import libri.app.shared.CoverCache
import libri.core.library.ShelfSort
import libri.core.library.doneProgress
import libri.core.library.extOf
import libri.core.library.itemBytes
import libri.core.library.kindTag
import libri.core.library.sortable
import libri.core.model.BookRecord

/**
 * One book on the shelf, drawn by hand in one view so a shelf of thousands scrolls at the screen's rate: in the grid
 * the framed cover with no title (TalkBack says it), in the list a small cover beside its words.
 */
class BookCell(context: Context, private val covers: CoverCache, private val made: MadeCoverPainter) : View(context) {
    /** One listener for the cell, so asking again while a cover comes adds nothing. */
    // With E-ink on, a cover that comes just after its page shows is painted with the page's others (ShelfGrid).
    private val coverCame: (String) -> Unit = { id -> if (book?.id == id && (parent as? ShelfGrid)?.coverCame() != true) invalidate() }
    var list = false

    /** The shelf is selecting: every cover shows its tick box, the ones not picked faded. */
    var picking = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var picked = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val tickFill = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawPicked(canvas: Canvas) {
        if (picking) CoverFrame.picked(canvas, box, picked, context.libri.palette, density, tickFill)
    }
    private var book: BookRecord? = null
    private var sort = ShelfSort.RECENT

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()
    private val box = RectF()
    private val src = Rect()
    private val frame = CoverFrame(context)
    private val row = ShelfRow(context)

    /** `sort` says whether the list says "Added". */
    fun bind(book: BookRecord, sort: String) {
        this.book = book
        this.sort = sort
        val said = CoverFrame.said(doneProgress(sortable(book)), book.opened != null, audio = false)
        contentDescription = listOf(book.title, book.author, said).filter { it.isNotEmpty() }.joinToString(", ")
        invalidate()
    }

    /** Pressed shows at once (ShelfGrid does not delay it). */
    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val b = book ?: return
        if (list) drawRow(canvas, b) else drawCard(canvas, b)
    }

    // ---------- The grid ----------

    private fun drawCard(canvas: Canvas, b: BookRecord) {
        val p = context.libri.palette
        val w = width.toFloat()
        val c = frame.coverBox(w, RATIO)
        box.set(c[0], c[1], c[0] + c[2], c[1] + c[3])
        frame.drawShadow(canvas, box, isPressed, p)
        drawCover(canvas, b, c[0], c[1], c[2], c[3], frame.corner(c[2], p) / density, marks = true)
        box.set(c[0], c[1], c[0] + c[2], c[1] + c[3])
        frame.drawProgress(canvas, box, sortable(b), p)
        frame.drawOutline(canvas, box, p)
        // A file that is not an EPUB: its kind's seal at the top right ("PDF").
        if (b.format != "epub") frame.drawSeal(canvas, box, kind = kindTag(b.format))
        drawPicked(canvas)
    }

    /** The picture cropped to the frame (or the made cover), its eased edge, and on the grid a missing book faded. */
    private fun drawCover(canvas: Canvas, b: BookRecord, x: Float, y: Float, w: Float, h: Float, cornerDp: Float, marks: Boolean) {
        val p = context.libri.palette
        val r = dp(cornerDp)
        box.set(x, y, x + w, y + h)
        clip.reset()
        clip.addRoundRect(box, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        fill.color = p.surface
        canvas.drawRect(box, fill)
        val bitmap: Bitmap? = if (b.hasCover) covers.get(b.id, w.toInt(), coverCame) else null
        if (bitmap != null) {
            // object-fit: cover, centered.
            val scale = max(w / bitmap.width, h / bitmap.height)
            val sw = (w / scale).toInt()
            val sh = (h / scale).toInt()
            val sx = (bitmap.width - sw) / 2
            val sy = (bitmap.height - sh) / 2
            src.set(sx, sy, sx + sw, sy + sh)
            picture.colorFilter = CoverDim.filter(p.dark)
            canvas.drawBitmap(bitmap, src, box, picture)
        } else if (!b.hasCover || covers.hasNone(b.id)) {
            made.draw(canvas, box, b.title, b.author, small = w < dp(40f))
            CoverDim.over(canvas, box, p.dark)
        }
        CoverFrame.easedEdge(canvas, x, y, x + w, y + h, density, edge)
        if (marks && b.missing) {
            fill.color = (p.surface and 0x00FFFFFF) or (0xA0 shl 24)
            canvas.drawRect(x, y, x + w, y + h, fill)
        }
        canvas.restore()
    }

    // ---------- The list ----------

    private fun drawRow(canvas: Canvas, b: BookRecord) {
        val p = context.libri.palette
        // The cover as on the grid, smaller, its outline thinner.
        val coverW = dp(LIST_COVER_W)
        val coverH = coverW * RATIO
        val left = dp(CoverFrame.SIDE)
        val coverY = (height - coverH) / 2
        box.set(left, coverY, left + coverW, coverY + coverH)
        frame.drawShadow(canvas, box, isPressed, p)
        drawCover(canvas, b, left, coverY, coverW, coverH, frame.corner(coverW, p) / density, marks = false)
        box.set(left, coverY, left + coverW, coverY + coverH)
        frame.drawOutline(canvas, box, p, LIST_OUTLINE)
        drawPicked(canvas)
        val x = left + coverW + dp(BookRow.GAP)
        row.draw(canvas, x, width - x, height.toFloat(), b.title, b.author, kindTag(extOf(b.file.name).ifEmpty { b.format }).text, itemBytes(b),
            sortable(b), b.opened, b.added, audio = false, byAdded = sort == ShelfSort.ADDED)
    }

    companion object {
        /** A cover's height over its width on the grid. */
        const val RATIO = 1.5f

        /** The list's cover width in dp (2:3), and its outline width as a share of the grid's. */
        const val LIST_COVER_W = BookRow.COVER
        const val LIST_OUTLINE = 0.6f

        /** Between grid rows, in dp: about as much as between two covers side by side. */
        const val ROW_GAP = 4f

        /** A grid cell's height for its width: the cover and room under it for its shadow. */
        fun cardHeight(context: Context, w: Int, ratio: Float = RATIO): Int {
            // One frame kept for the sums: a new one at every measure would make three paints and a path each time.
            val d = context.resources.displayMetrics.density
            val f = measurer?.takeIf { measuredAt == d } ?: CoverFrame(context.applicationContext).also { measurer = it; measuredAt = d }
            return f.height(w.toFloat(), ratio).toInt()
        }
        // Made on the application's context: no screen is held.
        @SuppressLint("StaticFieldLeak")
        private var measurer: CoverFrame? = null
        private var measuredAt = 0f
    }
}
