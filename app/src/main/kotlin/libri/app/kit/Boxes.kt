package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.round

/** A small raised pill with a few words and an icon after them ("More ›" on the dictionary card), 44 dp high. */
class SmallBox(context: Context, text: String, private val icon: Icon? = null, weight: Int = 500) : Part(context, Tokens.LIFT_KEY_WIDE) {
    var text: String = text
        set(value) { field = value; contentDescription = value; requestLayout(); invalidate() }
    private val words = textPaint(context, Tokens.KEY_TEXT, weight)
    private var drawable: Drawable? = null

    init {
        contentDescription = text
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Tokens.dp(context, Tokens.TOUCH)
        val iconW = if (icon != null) Tokens.dpf(context, 18f) else 0f
        val pad = Tokens.dpf(context, 14f)
        val w = (pad + words.measureText(text) + iconW + pad).toInt()
        measureShape(max(w, h), h, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        words.color = if (isEnabled) p.ink else p.second
        val fm = words.fontMetrics
        val iconW = if (icon != null) Tokens.dpf(context, 18f) else 0f
        val x = shape.centerX() - (words.measureText(text) + iconW) / 2f
        canvas.drawText(text, x, shape.centerY() - (fm.ascent + fm.descent) / 2f, words)
        icon?.let { ic ->
            val d = drawable ?: ic.drawable(context, p.muted, Tokens.CHEVRON_SMALL).also { drawable = it }
            d.setTint(p.muted)
            canvas.save()
            canvas.translate(x + words.measureText(text) + Tokens.dpf(context, 2f), shape.centerY() - d.bounds.height() / 2f)
            d.draw(canvas)
            canvas.restore()
        }
    }
}

/**
 * A few words that do something, with no shape of their own, 44 dp high to touch. `atStart` sets the words at its left
 * edge, in line with text above them.
 */
class TextAction(context: Context, private val text: String, private val atStart: Boolean = false) :
    Part(context, Tokens.LIFT_WELL, raisable = false) {
    private val words = textPaint(context, Tokens.KEY_TEXT, 600)

    init {
        contentDescription = text
    }

    override val paintsShape: Boolean get() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Tokens.dp(context, Tokens.TOUCH)
        measureShape((words.measureText(text) + Tokens.dpf(context, Tokens.S3) * 2).toInt(), h, widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        words.color = p.ink
        val fm = words.fontMetrics
        val x = if (atStart) shape.left else shape.centerX() - words.measureText(text) / 2f
        canvas.drawText(text, x, shape.centerY() - (fm.ascent + fm.descent) / 2f, words)
    }
}

/**
 * A row of views that is pressed as one (a bookmark, a highlight, a search's find): level at rest, pressed in under the
 * finger; the action on finger-up, a long press for a second action.
 */
class PressRow(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density

    init {
        setWillNotDraw(false)
        isClickable = true
    }

    fun onTap(action: () -> Unit) = setOnClickListener { action() }
    fun onHold(action: () -> Unit) = setOnLongClickListener { action(); true }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!isPressed) return
        val inset = 2 * density
        Surface.shared.draw(canvas, inset, inset, width - 2 * inset, height - 2 * inset, Tokens.ROW_CORNER * density, Tokens.LIFT_KEY_WIDE * density, -1f, context.libri.palette, density)
    }
}

/** A scrolling box no taller than `most()` pixels (a long meaning, a long note, a list of languages). */
class ScrollBox(context: Context, private val most: () -> Int) : PageScrollView(context) {
    init {
        // With E-ink on a box turns by the page, its place in its corner: no keys in a box so small.
        cornerMark = true
        showScrollBar(this)
        overScrollMode = OVER_SCROLL_NEVER
    }

    /** Its bar in the margin beside it, not over its words: the box starts `room` px further left and its words that far in. */
    fun barInMargin(room: Int) {
        setPadding(room, 0, 0, 0)
        clipToPadding = false
        scrollBarStyle = SCROLLBARS_OUTSIDE_OVERLAY
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = most().coerceAtLeast(Tokens.dp(context, 40f))
        val given = MeasureSpec.getSize(heightMeasureSpec)
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) cap else minOf(cap, given)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}

/** Lines `em` times the type size apart, baseline to baseline, whatever the face's own leading. */
fun TextView.lineHeightEm(em: Float) {
    lineHeight = round(textSize * em).toInt()
}
