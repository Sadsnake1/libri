package libri.app.screens.library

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
import libri.app.kit.Strings
import libri.app.kit.libri
import libri.app.shared.CoverCache
import libri.core.library.ShelfSort
import libri.core.library.doneProgress
import libri.core.library.extOf
import libri.core.library.itemBytes
import libri.core.library.kindTag
import libri.core.library.sortable
import libri.core.model.AudiobookRecord

/** One audiobook on the Listen shelf, drawn as BookCell draws a book, with a square cover. */
class AudioCell(context: Context, private val covers: CoverCache, private val made: MadeCoverPainter) : View(context) {
    /** One listener for the cell, so asking again while a cover comes adds nothing. */
    // With E-ink on, a cover that comes just after its page shows is painted with the page's others (ShelfGrid).
    private val coverCame: (String) -> Unit = { id -> if (book?.id == id && (parent as? ShelfGrid)?.coverCame() != true) invalidate() }
    var list = false
        set(value) { field = value; invalidate() }
    private var book: AudiobookRecord? = null
    private var sort = ShelfSort.RECENT
    private var paired = false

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

    /** The shelf is selecting: every cover shows its tick box, the ones not picked faded. */
    var picking = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var picked = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val tickFill = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawPicked(canvas: Canvas) {
        if (picking) CoverFrame.picked(canvas, box, picked, context.libri.palette, density, tickFill)
    }

    fun bind(book: AudiobookRecord, sort: String, paired: Boolean) {
        this.book = book
        this.sort = sort
        this.paired = paired
        val said = CoverFrame.said(doneProgress(sortable(book)), book.opened != null, audio = true)
        contentDescription = listOf(book.title, book.author, said, if (paired) Strings.Sync.PAIRED_SAID else "")
            .filter { it.isNotEmpty() }.joinToString(", ")
        invalidate()
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val b = book ?: return
        if (list) drawRow(canvas, b) else drawCard(canvas, b)
    }

    private fun drawCard(canvas: Canvas, b: AudiobookRecord) {
        val p = context.libri.palette
        val w = width.toFloat()
        val c = frame.coverBox(w, 1f)
        box.set(c[0], c[1], c[0] + c[2], c[1] + c[3])
        frame.drawShadow(canvas, box, isPressed, p)
        drawCover(canvas, b, c[0], c[1], c[2], c[3], frame.corner(c[2], p) / density)
        box.set(c[0], c[1], c[0] + c[2], c[1] + c[3])
        frame.drawProgress(canvas, box, sortable(b), p)
        frame.drawOutline(canvas, box, p)
        frame.drawSeal(canvas, box, linked = paired)
        drawPicked(canvas)
    }

    private fun drawCover(canvas: Canvas, b: AudiobookRecord, x: Float, y: Float, w: Float, h: Float, cornerDp: Float) {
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
            val scale = max(w / bitmap.width, h / bitmap.height)
            val sw = (w / scale).toInt()
            val sh = (h / scale).toInt()
            val sx = (bitmap.width - sw) / 2
            val sy = (bitmap.height - sh) / 2
            src.set(sx, sy, sx + sw, sy + sh)
            picture.colorFilter = CoverDim.filter(p.dark)
            canvas.drawBitmap(bitmap, src, box, picture)
        } else if (!b.hasCover || covers.hasNone(b.id)) {
            made.draw(canvas, box, b.title, b.author, small = w < dp(40f), ratio = 1.0)
            CoverDim.over(canvas, box, p.dark)
        }
        CoverFrame.easedEdge(canvas, x, y, x + w, y + h, density, edge)
        canvas.restore()
    }

    // ---------- The list ----------

    private fun drawRow(canvas: Canvas, b: AudiobookRecord) {
        val p = context.libri.palette
        val side = dp(LIST_COVER)
        val left = dp(CoverFrame.SIDE)
        val coverY = (height - side) / 2
        box.set(left, coverY, left + side, coverY + side)
        frame.drawShadow(canvas, box, isPressed, p)
        drawCover(canvas, b, left, coverY, side, side, frame.corner(side, p) / density)
        box.set(left, coverY, left + side, coverY + side)
        frame.drawOutline(canvas, box, p, BookCell.LIST_OUTLINE)
        drawPicked(canvas)
        val x = left + side + dp(BookRow.GAP)
        val fileName = if (b.source.kind == "file") b.source.file?.name ?: b.tracks.firstOrNull()?.name ?: "" else b.tracks.firstOrNull()?.name ?: ""
        row.draw(canvas, x, width - x, height.toFloat(), b.title, b.author, kindTag(extOf(fileName), audio = true).text, itemBytes(b),
            sortable(b), b.opened, b.added, audio = true, byAdded = sort == ShelfSort.ADDED)
    }

    companion object {
        /** The list's square cover side in dp. */
        const val LIST_COVER = BookCell.LIST_COVER_W * BookCell.RATIO * 0.85f
    }
}
