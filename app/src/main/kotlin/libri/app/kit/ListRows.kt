package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * One entry of a drawer's list (a chapter, a part of the contents): its title on one line, set in by `indent` px, its page
 * or start time in gray at the right; pressed in and semi-bold while it is the one being read or played ([mark]).
 */
class ListRow(context: Context, private val title: String, said: String, private val end: String?, private val indent: Float = 0f, act: () -> Unit) :
    Part(context, Tokens.LIFT_KEY_WIDE, raisable = false) {
    private var current = false
    private var faded = false
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    private val small = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }

    init {
        contentDescription = said
        onTap(act)
        jump()
    }

    override val restUp: Float get() = 0f
    override val corner: Float get() = Tokens.dpf(context, Tokens.ROW_CORNER)
    override val paintsShape: Boolean get() = current || depth < -0.02f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureShape(maxOf(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * room), Tokens.dp(context, HEIGHT), widthMeasureSpec, heightMeasureSpec)
    }

    /** Whether it is the one being read or played, and whether its title is gray. */
    fun mark(current: Boolean, faded: Boolean) {
        if (current == this.current && faded == this.faded) return
        this.current = current
        this.faded = faded
        words.typeface = context.libri.type.ui(if (current) 600 else 500)
        sunk = current
        invalidate()
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val pad = Tokens.dpf(context, PAD)
        val cy = shape.centerY()
        var right = shape.right - pad
        if (!end.isNullOrEmpty()) {
            small.color = p.muted
            val sm = small.fontMetrics
            right -= small.measureText(end)
            canvas.drawText(end, right, cy - (sm.ascent + sm.descent) / 2f, small)
            right -= Tokens.dpf(context, GAP)
        }
        words.color = if (faded && !current) p.muted else p.ink
        val x = shape.left + pad + indent
        val line = TextUtils.ellipsize(title, words, (right - x).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        val fm = words.fontMetrics
        canvas.drawText(line, x, cy - (fm.ascent + fm.descent) / 2f, words)
    }

    companion object {
        /** A row's height, the room at its sides, and the gap before what is at its right, in dp. */
        const val HEIGHT = 48f
        const val PAD = 12f
        const val GAP = 12f
    }
}

/**
 * A mark in a list (a bookmark, a highlight): `lead` (its mark, 14 square) and `where` in gray, its words under them up to
 * `lines` lines, the bin at the right; a tap opens it, the bin runs `remove` with the row.
 */
fun markRow(context: Context, lead: Drawable, where: String, words: String, lines: Int, binSaid: String, open: () -> Unit, remove: (View) -> Unit): LinearLayout {
    val s = Tokens.dp(context, 14f)
    lead.setBounds(0, 0, s, s)
    val meta = Label(context, Tokens.SMALL, muted = true).oneLine().apply {
        text = where
        setCompoundDrawables(lead, null, null, null)
        compoundDrawablePadding = Tokens.dp(context, Tokens.S3)
        gravity = Gravity.CENTER_VERTICAL
    }
    val body = Label(context, Tokens.KEY_TEXT).apply {
        text = words
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        lineHeightEm(1.3f)
    }
    val main = PressRow(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Tokens.dp(context, ListRow.PAD)
        setPadding(pad, Tokens.dp(context, 10f), pad, Tokens.dp(context, 10f))
        addView(meta)
        addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 4f) })
        onTap(open)
    }
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
    }
    val bin = IconTap(context, Icon.Trash, binSaid, 20f, muted = true).apply { onTap { remove(row) } }
    row.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    row.addView(bin, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    return row
}

/** A book's row, alike wherever books are listed; a compact row (a day's books, in a sheet) has a smaller cover and title. */
object BookRow {
    const val COVER = 48f
    const val TITLE = Tokens.BODY
    const val TITLE_WEIGHT = 600
    const val COVER_COMPACT = 30f
    const val TITLE_COMPACT = Tokens.KEY_TEXT
    /** Between a row's cover and its words, and above and below the taller of them, in dp. */
    const val GAP = Tokens.S4
    const val PAD_Y = Tokens.S3
}
