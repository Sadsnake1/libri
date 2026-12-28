package libri.app.screens.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import libri.app.kit.libri
import libri.core.library.MadeCover
import libri.core.library.MadeShape
import libri.core.library.madeCover

/**
 * A cover made for a book without one (MadeCover decides it from the title and author, so a book always gets the same
 * one), stretched to its frame's shape. Serif words in Literata; the rest in the phone's sans.
 */
class MadeCoverPainter(private val context: Context) {
    private val made = LruCache<String, MadeCover>(400)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val path = Path()

    /** `ratio`: the made cover's height over its width (1.5 a book, 1 an audiobook's square). */
    fun draw(canvas: Canvas, box: RectF, title: String, author: String, small: Boolean, ratio: Double = 1.5) {
        val key = "$title\n$author\n$small\n$ratio"
        val cover = made.get(key) ?: madeCover(title, author, ratio, small).also { made.put(key, it) }
        canvas.save()
        canvas.translate(box.left, box.top)
        canvas.scale(box.width() / cover.width.toFloat(), box.height() / cover.height.toFloat())
        fill.alpha = 255
        fill.color = Color.parseColor(cover.background)
        canvas.drawRect(0f, 0f, cover.width.toFloat(), cover.height.toFloat(), fill)
        for (s in cover.shapes) {
            when (s) {
                is MadeShape.Rect -> {
                    fill.color = alpha(s.color, s.opacity)
                    canvas.drawRect(s.x.toFloat(), s.y.toFloat(), (s.x + s.w).toFloat(), (s.y + s.h).toFloat(), fill)
                }
                is MadeShape.Frame -> {
                    stroke.color = Color.parseColor(s.color)
                    stroke.strokeWidth = s.line.toFloat()
                    canvas.drawRect(s.x.toFloat(), s.y.toFloat(), (s.x + s.w).toFloat(), (s.y + s.h).toFloat(), stroke)
                }
                is MadeShape.Circle -> {
                    fill.color = Color.parseColor(s.color)
                    canvas.drawCircle(s.cx.toFloat(), s.cy.toFloat(), s.r.toFloat(), fill)
                }
                is MadeShape.Poly -> {
                    path.reset()
                    s.points.forEachIndexed { i, (x, y) -> if (i == 0) path.moveTo(x.toFloat(), y.toFloat()) else path.lineTo(x.toFloat(), y.toFloat()) }
                    path.close()
                    fill.color = Color.parseColor(s.color)
                    canvas.drawPath(path, fill)
                }
                is MadeShape.Line -> {
                    stroke.color = alpha(s.color, s.opacity)
                    stroke.strokeWidth = s.line.toFloat()
                    canvas.drawLine(s.x1.toFloat(), s.y1.toFloat(), s.x2.toFloat(), s.y2.toFloat(), stroke)
                }
            }
        }
        canvas.restore()
        // The words at their screen size, not under the scale: text drawn small and scaled up has its letters placed at
        // the small size's whole pixels, and runs together.
        val sx = box.width() / cover.width.toFloat()
        val sy = box.height() / cover.height.toFloat()
        for (t in cover.texts) {
            words.typeface = if (t.face == "book") context.libri.type.serif(t.weight) else Typeface.create(Typeface.SANS_SERIF, t.weight, false)
            words.textSize = t.size.toFloat() * sy
            words.textScaleX = sx / sy
            words.letterSpacing = if (t.size > 0) (t.spacing / t.size).toFloat() else 0f
            words.color = alpha(t.color, t.opacity)
            val w = words.measureText(t.text)
            val x = box.left + t.x.toFloat() * sx
            val left = when (t.anchor) { "middle" -> x - w / 2; "end" -> x - w; else -> x }
            canvas.drawText(t.text, left, box.top + t.y.toFloat() * sy, words)
        }
    }

    /** An audiobook's small made cover as a picture of its own, for where one is drawn at every frame. */
    fun square(title: String, author: String, side: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), RectF(0f, 0f, side.toFloat(), side.toFloat()), title, author, small = true, ratio = 1.0)
        return bitmap
    }

    private fun alpha(hex: String, opacity: Double): Int {
        val c = Color.parseColor(hex)
        return Color.argb((opacity.coerceIn(0.0, 1.0) * 255).toInt(), Color.red(c), Color.green(c), Color.blue(c))
    }
}
