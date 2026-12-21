package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import libri.app.kit.Icon
import libri.app.kit.Pills
import libri.app.kit.Palette
import libri.app.kit.Part
import libri.app.kit.Tokens
import libri.app.kit.textPaint
import kotlin.math.max

/**
 * A row that opens something, a box of its own 44 dp high: an outlined star (unless `star` is off), its words, a gray
 * count ([trailing]) and a chevron.
 */
internal class RateBox(context: Context, private val star: Boolean = true) : Part(context, Tokens.LIFT_KEY_WIDE) {
    var text: String = ""
        set(value) { field = value; contentDescription = value; invalidate() }
    var trailing: String = ""
        set(value) { field = value; invalidate() }
    private val words = TextPaint(textPaint(context, Tokens.KEY_TEXT, 500))
    private val wordsSize = words.textSize
    private val small = textPaint(context, Tokens.SMALL).apply { fontFeatureSettings = "'tnum'" }
    private var chevron: Drawable? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureShape(max(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * room), Tokens.dp(context, Tokens.TOUCH), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val fg = if (isEnabled) p.ink else p.second
        val lead = Tokens.dpf(context, 18f)
        val left = shape.left + Tokens.dpf(context, Tokens.S5)
        var x = left
        if (star) {
            Stars.draw(canvas, Stars.OUTLINE, left, shape.centerY() - lead / 2, lead, fg)
            x += lead + Tokens.dpf(context, 10f)
        }
        val cs = Tokens.dp(context, Tokens.CHEVRON)
        val right = (shape.right - Tokens.dpf(context, 12f)).toInt()
        val count = if (trailing.isEmpty()) 0f else small.measureText(trailing) + Tokens.dpf(context, 8f)
        // Short of room the chevron goes first, then the words shrink to 85%; only then are they cut.
        words.textSize = wordsSize
        val withChevron = right - cs - Tokens.dpf(context, 8f) - x - count
        val chevronShown = words.measureText(text) <= withChevron
        val room = if (chevronShown) withChevron else right - x - count
        if (!chevronShown) words.textSize *= (room / words.measureText(text)).coerceIn(0.85f, 1f)
        val end = if (chevronShown) right - cs - Tokens.dpf(context, 8f) else right.toFloat()
        if (chevronShown) {
            val d = chevron ?: Icon.ChevronRight.drawable(context, p.muted, Tokens.CHEVRON).also { chevron = it }
            d.setTint(p.muted)
            val top = (shape.centerY() - cs / 2f).toInt()
            d.setBounds(right - cs, top, right, top + cs)
            d.draw(canvas)
        }
        if (trailing.isNotEmpty()) {
            small.color = p.muted
            val sfm = small.fontMetrics
            canvas.drawText(trailing, end - small.measureText(trailing), shape.centerY() - (sfm.ascent + sfm.descent) / 2, small)
        }
        words.color = fg
        val shown = TextUtils.ellipsize(text, words, max(0f, room), TextUtils.TruncateAt.END)
        val fm = words.fontMetrics
        canvas.drawText(shown, 0, shown.length, x, shape.centerY() - (fm.ascent + fm.descent) / 2, words)
    }
}

/** A pill of what differs from the usual: a tap on its words opens Sort and filter, a tap on its × puts the usual back. */
// Its onTouchEvent only notes where a finger went down, then hands the touch on: the platform's own click runs.
@SuppressLint("ClickableViewAccessibility")
internal class OnPill(context: Context, private val label: String, clearLabel: String, private val open: () -> Unit, private val clear: () -> Unit) :
    Part(context, Tokens.LIFT_KEY_WIDE) {
    private val words = Pills.words(context)
    private var x: Drawable? = null
    private var downX = 0f

    init {
        contentDescription = "$label. $clearLabel"
        onTap { if (downX > shape.right - Tokens.dpf(context, 36f)) clear() else open() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) downX = event.x
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureShape(Pills.width(context, label, words).toInt() + 1, Tokens.dp(context, Pills.BOX), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val d = x ?: Icon.Close.drawable(context, p.muted, Pills.ICON).also { x = it }
        Pills.drawContent(canvas, context, shape.left, shape.centerY(), label, d, words, p)
    }
}
