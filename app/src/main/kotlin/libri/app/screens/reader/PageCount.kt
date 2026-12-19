package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import libri.app.kit.Tokens
import libri.app.kit.libri

/**
 * "12/340" small in the page's lower right corner, outlined in the page's ground so it reads over any picture. Hidden
 * from TalkBack: the bars say the page.
 */
class PageCount(context: Context) : View(context) {
    var text: String = ""
        set(value) { if (field != value) { field = value; requestLayout(); invalidate() } }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = Tokens.sp(context, Tokens.MICRO)
        typeface = context.libri.type.ui(500)
        fontFeatureSettings = "'tnum'"
    }
    private val outline = Paint(words).apply {
        style = Paint.Style.STROKE
        strokeWidth = Tokens.dpf(context, 2.5f)
        strokeJoin = Paint.Join.ROUND
    }
    private val pad = Tokens.dpf(context, 2.5f)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun colors(ink: Int, page: Int) {
        words.color = (ink and 0xFFFFFF) or (0xE6 shl 24)
        outline.color = (page and 0xFFFFFF) or (0xD9 shl 24)
        invalidate()
    }

    /** The words' metrics, read again at each measure and draw into this one object. */
    private val fm = Paint.FontMetrics()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        words.getFontMetrics(fm)
        val w = words.measureText(text) + pad * 2
        val h = (fm.descent - fm.ascent) + pad * 2
        setMeasuredDimension(Math.ceil(w.toDouble()).toInt(), Math.ceil(h.toDouble()).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (text.isEmpty()) return
        words.getFontMetrics(fm)
        val x = pad
        val y = height / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, y, outline)
        canvas.drawText(text, x, y, words)
    }
}
