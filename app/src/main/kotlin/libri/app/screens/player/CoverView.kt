package libri.app.screens.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import kotlin.math.max
import libri.app.kit.Style
import libri.app.kit.libri
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.MadeCoverPainter

/**
 * The player's cover: the picture cropped to the square in the shelf's line frame, the made cover until a picture comes,
 * with the shelf's link seal ([linked]). Its shadow is the deck's, round it and the chapter line as one frame.
 */
internal class CoverView(context: Context, private val made: MadeCoverPainter) : View(context) {
    var bitmap: Bitmap? = null
        set(value) { field = value; invalidate() }
    var title = ""
    var author = ""
    var linked = false
        set(value) { if (field != value) { field = value; invalidate() } }
    private val marks = CoverFrame(context)

    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()
    private val src = Rect()
    private val clip = Path()
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val r = CoverFrame.cornerOf(width.toFloat(), resources.displayMetrics.density) * Style.of(p.dark).corners
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.reset()
        clip.addRoundRect(box, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(p.surface)
        val b = bitmap
        if (b != null) {
            val scale = max(width.toFloat() / b.width, height.toFloat() / b.height)
            val sw = (width / scale).toInt()
            val sh = (height / scale).toInt()
            src.set((b.width - sw) / 2, (b.height - sh) / 2, (b.width + sw) / 2, (b.height + sh) / 2)
            canvas.drawBitmap(b, src, box, picture)
        } else {
            made.draw(canvas, box, title, author, small = false, ratio = 1.0)
        }
        canvas.restore()
        CoverFrame.outline(canvas, box, r, p, resources.displayMetrics.density, frame)
        marks.drawSeal(canvas, box, linked = linked)
    }
}
