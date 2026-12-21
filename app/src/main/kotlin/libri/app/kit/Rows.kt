package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import kotlin.math.max

/** The room a view keeps round its shape (a part's or a panel's), 0 for any other view. */
val View.shapeRoom: Int get() = (this as? Part)?.room ?: (this as? Panel)?.room ?: 0

/**
 * A small gray heading over a group of rows. `onEdge`: its first letter on the outer line of the joined box under it
 * (Settings pages); else a little in, in line with separate keys that keep their shadow's room (the sheets).
 */
fun cardTitle(context: Context, words: String, onEdge: Boolean = false): Label = Label(context, Tokens.SMALL, 600, muted = true).apply {
    text = words
    setPadding(if (onEdge) 0 else Tokens.dp(context, Tokens.S2), Tokens.dp(context, 10f), 0, Tokens.dp(context, Tokens.S3))
    if (onEdge) toInk(words)
}

/**
 * Moves a line left by its first letter's side bearing, so the letter's ink, not its advance, starts on the edge: the
 * letter's outline gives the bearing in fractions of a pixel, where whole-pixel bounds leave it one or two short.
 */
private fun Label.toInk(words: String) {
    if (words.isEmpty()) return
    val outline = Path()
    paint.getTextPath(words, 0, 1, 0f, 0f, outline)
    val bounds = RectF()
    outline.computeBounds(bounds, true)
    if (!bounds.isEmpty) translationX = -bounds.left
}

/** A quiet line under a group of a Settings page: 12.5, gray, wrapping, its first letter on the box's outer line. */
fun quietLine(context: Context, words: String): Label = Label(context, Tokens.SMALL, muted = true).apply {
    text = words
    setPadding(0, Tokens.dp(context, Tokens.S3), 0, 0)
    lineHeightEm(1.35f)
    toInk(words)
}

/** A group of rows on a raised panel, the rows 6 dp in from its edges. */
fun group(context: Context): Panel = Panel(context, Tokens.LIFT_KEY_WIDE, Tokens.CARD).apply {
    setPadding(Tokens.dp(context, 6f), Tokens.dp(context, 6f), Tokens.dp(context, 6f), Tokens.dp(context, 6f))
}

/** The air between two groups of a page (Tokens.GROUP_GAP). Groups are told apart by their panels, never by a line. */
class GroupGap(context: Context) : View(context) {
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Tokens.dp(context, Tokens.GROUP_GAP))
    }
}

/** A square tick box, outlined when off, filled with a check when on; drawn at its center, [radius] its half side. */
class Lamp(context: Context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Tokens.dpf(context, 1.5f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = Tokens.dpf(context, 2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    val radius = Tokens.dpf(context, 9f)

    fun draw(canvas: Canvas, p: Palette, cx: Float, cy: Float, on: Boolean) {
        val r = radius
        if (on) {
            fill.color = p.ink
            canvas.drawRect(cx - r, cy - r, cx + r, cy + r, fill)
            tick.color = p.surface
            path.reset()
            path.moveTo(cx - r * 0.55f, cy + r * 0.02f)
            path.lineTo(cx - r * 0.15f, cy + r * 0.42f)
            path.lineTo(cx + r * 0.58f, cy - r * 0.38f)
            canvas.drawPath(path, tick)
        } else {
            ring.color = p.ink
            val h = ring.strokeWidth / 2
            canvas.drawRect(cx - r + h, cy - r + h, cx + r - h, cy + r - h, ring)
        }
    }
}

/**
 * A row of a list or a settings group: its icon in a pressed dish (bare without `dish`), the name, a quieter line under
 * it, a gray word at its end ([trailing]), a chevron when it opens a page; [checked] puts a check at its end. Level at
 * rest; sinks under the finger.
 */
open class Row(context: Context, text: String, sub: String? = null, private val icon: Icon? = null, private val chevron: Boolean = true,
    private val dish: Boolean = true, trailing: String? = null) : Part(context, Tokens.LIFT_KEY_WIDE, raisable = false) {
    var text: String = text
        set(value) { field = value; said(); invalidate() }
    var sub: String? = sub
        set(value) { field = value; said(); requestLayout(); invalidate() }
    var trailing: String? = trailing
        set(value) { field = value; said(); invalidate() }
    var checked: Boolean = false
        set(value) { field = value; said(); invalidate() }

    /** What TalkBack says, set again whenever any part of it changes. */
    private fun said() {
        contentDescription = listOfNotNull(text, sub, trailing).joinToString(". ")
        stateDescription = if (checked) Strings.Speak.CHOSEN else null
    }
    /** A chevron pointing down at its end, in place of the one pointing right: the row opens a dropdown of choices. */
    var dropdown: Boolean = false
        set(value) { field = value; end = null; invalidate() }
    /** The name's typeface; the interface's own until set (a font's name in itself). */
    var face: Typeface? = null
        set(value) { field = value; words.typeface = value ?: context.libri.type.ui(500); invalidate() }
    protected val words = textPaint(context, Tokens.BODY, 500)
    private val name = FaceName(words)
    private val small = textPaint(context, Tokens.SMALL)
    private var lead: Drawable? = null
    private var end: Drawable? = null
    private var tick: Drawable? = null

    init {
        said()
        jump()
    }

    override val restUp: Float get() = 0f
    override val corner: Float get() = Tokens.dpf(context, Tokens.ROW_CORNER)
    override val paintsShape: Boolean get() = depth < -0.02f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Tokens.dp(context, if (sub != null) 56f else Tokens.ROW)
        measureShape(max(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * room), h, widthMeasureSpec, heightMeasureSpec)
    }

    /** Where the words start: after the dish (or the bare icon), else at the row's own pad. */
    protected fun textLeft(): Float = shape.left + wordsIn()

    /** How far the words start in from the shape's left, in px. */
    private fun wordsIn(): Float {
        var x = Tokens.dpf(context, if (dish) 4f else PAD)
        if (icon != null || leading) x += Tokens.dpf(context, if (dish) 36f else 22f) + Tokens.dpf(context, Tokens.S4)
        return x
    }

    /**
     * The width in px the row needs to show its name and [trailing] whole, side by side on one line: its pads, its icon or
     * lamp, and the chevron and the check at its end.
     */
    fun oneLineWidth(): Float {
        var w = wordsIn() + words.measureText(text) + Tokens.dpf(context, END)
        trailing?.let { w += small.measureText(it) + Tokens.dpf(context, Tokens.S3) }
        if (chevron || dropdown) w += Tokens.dpf(context, Tokens.CHEVRON) + Tokens.dpf(context, Tokens.S3)
        if (checked) w += Tokens.dpf(context, CHECK) + Tokens.dpf(context, Tokens.S3)
        return w
    }

    /** Whether a subclass draws something of its own where the icon would be (a lamp). */
    protected open val leading: Boolean get() = false

    override fun drawContent(canvas: Canvas, p: Palette) {
        val cy = shape.centerY()
        icon?.let { ic ->
            val d = lead ?: ic.drawable(context, p.ink, 20f).also { lead = it }
            d.setTint(p.ink)
            var ix = shape.left + Tokens.dpf(context, PAD)
            if (dish) {
                val s = Tokens.dpf(context, 36f)
                val x = shape.left + Tokens.dpf(context, 4f)
                Surface.shared.draw(canvas, x, cy - s / 2, s, s, s / 2, Tokens.dpf(context, Tokens.LIFT_WELL), -1f, p, density)
                ix = x + (s - d.bounds.width()) / 2f
            }
            canvas.save()
            canvas.translate(ix, cy - d.bounds.height() / 2f)
            d.draw(canvas)
            canvas.restore()
        }
        drawLeading(canvas, p, cy)
        val x = textLeft()
        var right = shape.right - Tokens.dpf(context, END)
        if (chevron || dropdown) {
            val d = end ?: (if (dropdown) Icon.ChevronDown else Icon.ChevronRight).drawable(context, p.muted, Tokens.CHEVRON).also { end = it }
            d.setTint(p.muted)
            right = drawAtEnd(canvas, d, right, cy)
        }
        if (checked) {
            val d = tick ?: Icon.Check.drawable(context, p.accent, CHECK).also { tick = it }
            d.setTint(p.accent)
            right = drawAtEnd(canvas, d, right, cy)
        }
        small.color = p.muted
        trailing?.let { t ->
            val sfm = small.fontMetrics
            right -= small.measureText(t)
            canvas.drawText(t, right, cy - (sfm.ascent + sfm.descent) / 2f, small)
            right -= Tokens.dpf(context, Tokens.S3)
        }
        val roomW = right - x
        words.color = if (isEnabled) p.ink else p.second
        val s = sub
        if (face != null && s == null) {
            // A font's name in itself: fitted and set by its letters, whatever the font says of its line.
            val size = words.textSize
            canvas.drawText(name.fit(text, size, roomW, shape.height() * 0.8f), x, name.baseline(cy), words)
            words.textSize = size
            return
        }
        val fm = words.fontMetrics
        val line = TextUtils.ellipsize(text, words, roomW, TextUtils.TruncateAt.END).toString()
        if (s == null) {
            canvas.drawText(line, x, cy - (fm.ascent + fm.descent) / 2f, words)
        } else {
            val sfm = small.fontMetrics
            val gap = Tokens.dpf(context, 3f)
            val total = (fm.descent - fm.ascent) + gap + (sfm.descent - sfm.ascent)
            val top = cy - total / 2f
            canvas.drawText(line, x, top - fm.ascent, words)
            canvas.drawText(TextUtils.ellipsize(s, small, roomW, TextUtils.TruncateAt.END).toString(), x, top + (fm.descent - fm.ascent) + gap - sfm.ascent, small)
        }
    }

    /** Draws `d` with its right edge at `right`; returns where the next thing at the end ends. */
    private fun drawAtEnd(canvas: Canvas, d: Drawable, right: Float, cy: Float): Float {
        val left = right - d.bounds.width()
        canvas.save()
        canvas.translate(left, cy - d.bounds.height() / 2f)
        d.draw(canvas)
        canvas.restore()
        return left - Tokens.dpf(context, Tokens.S3)
    }

    protected open fun drawLeading(canvas: Canvas, p: Palette, cy: Float) {}

    companion object {
        /** A row's words, or its bare icon, start this far in from its shape, in dp. */
        const val PAD = 10f
        /** The room after its last word or mark, in dp. */
        private const val END = 6f
        /** The check's size at its end, in dp. */
        private const val CHECK = 18f
    }
}

/**
 * A row that only shows something (a folder, a meaning's source, a language on the phone): never pressed, and text, not
 * a button, to TalkBack. Its icon bare, no chevron.
 */
class ShowRow(context: Context, text: String, sub: String? = null, icon: Icon? = null, trailing: String? = null) :
    Row(context, text, sub, icon = icon, chevron = false, dish = false, trailing = trailing) {
    override val role: String get() = ROLE_TEXT

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

/** A setting on or off as a row, a lamp at its left; a checkbox to TalkBack. */
class TickRow(context: Context, text: String, sub: String? = null, trailing: String? = null) :
    Row(context, text, sub, icon = null, chevron = false, dish = false, trailing = trailing) {
    var on: Boolean = false
        set(value) { field = value; stateDescription = if (value) Strings.Settings.TICKED else Strings.Settings.NOT_TICKED; invalidate() }
    private val lamp = Lamp(context)

    override val leading: Boolean get() = true
    override val role: String get() = ROLE_CHECKBOX

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = on
    }

    override fun drawLeading(canvas: Canvas, p: Palette, cy: Float) {
        lamp.draw(canvas, p, shape.left + Tokens.dpf(context, PAD) + Tokens.dpf(context, 11f), cy, on)
    }
}

/** One of several on-off choices side by side: a compact raised switch with a lamp, never pressed in; with [fill] it takes the width its row gives it. */
class TickChip(context: Context, private val text: String, private val fill: Boolean = false) : Part(context, Tokens.LIFT_KEY_WIDE) {
    var on: Boolean = false
        set(value) {
            field = value
            stateDescription = if (value) Strings.Settings.TICKED else Strings.Settings.NOT_TICKED
            invalidate()
        }
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    private val lamp = Lamp(context)
    /** Its words, wrapped over two lines or more where one line does not hold them. */
    private val lines = KeyLines(words)

    init {
        contentDescription = text
    }

    override val role: String get() = ROLE_CHECKBOX

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val pad = Tokens.dpf(context, 14f) * 2
        val lampW = lamp.radius * 2 + Tokens.dpf(context, 10f)
        val w = words.measureText(text) + pad + lampW
        val most = MeasureSpec.getSize(widthMeasureSpec).takeIf { MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED }?.minus(2 * room) ?: Int.MAX_VALUE
        // The width it gets: all of its share in a row (fill), else its words' own, the room there is at most.
        val shapeW = if (fill && most != Int.MAX_VALUE) most else minOf(w.toInt() + 1, most)
        val h = maxOf(Tokens.dpf(context, Tokens.TOUCH), lines.measure(text, shapeW - pad - lampW) + 2 * Tokens.dpf(context, KeyLines.PAD)).toInt()
        // Beside another in a row (equalRow), as tall as the taller.
        if (fill) measureShape(w.toInt() + 1, h, widthMeasureSpec, heightMeasureSpec)
        else measureShape(shapeW, h, MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        var x = shape.left + Tokens.dpf(context, 14f)
        lamp.draw(canvas, p, x + lamp.radius, shape.centerY(), on)
        x += lamp.radius * 2 + Tokens.dpf(context, 10f)
        words.color = if (isEnabled) p.ink else p.second
        lines.draw(canvas, text, x, shape.centerY())
    }
}

/** Views in lines that wrap, Tokens.GAP apart both ways between their shapes (the switches of a group). */
class FlowRow(context: Context) : ViewGroup(context) {
    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val gap = Tokens.dp(context, Tokens.GAP)
        var x = 0
        var y = 0
        var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val r = c.shapeRoom
            c.measure(MeasureSpec.makeMeasureSpec(width + 2 * r, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val w = c.measuredWidth - 2 * r
            if (x > 0 && x + w > width) {
                x = 0
                y += lineH + gap
                lineH = 0
            }
            x += w + gap
            lineH = max(lineH, c.measuredHeight - 2 * r)
        }
        setMeasuredDimension(width, y + lineH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val width = r - l
        val gap = Tokens.dp(context, Tokens.GAP)
        var x = 0
        var y = 0
        var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val room = c.shapeRoom
            val w = c.measuredWidth - 2 * room
            val h = c.measuredHeight - 2 * room
            if (x > 0 && x + w > width) {
                x = 0
                y += lineH + gap
                lineH = 0
            }
            c.layout(x - room, y - room, x - room + c.measuredWidth, y - room + c.measuredHeight)
            x += w + gap
            lineH = max(lineH, h)
        }
    }
}

/** Views side by side in equal widths, Tokens.GAP apart between their shapes (drawn cards, two keys). */
fun equalRow(context: Context, views: List<View>): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    clipChildren = false
    clipToPadding = false
    views.forEachIndexed { i, v ->
        // As tall as the tallest of them (one whose words take two lines at a large font size).
        addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            if (i > 0) leftMargin = Tokens.dp(context, Tokens.GAP)
        })
    }
}

/** A bare icon drawn in the text color, not pressable: what a row is, before its words. */
class IconMark(context: Context, icon: Icon, private val sizeDp: Float = 20f) : View(context) {
    private val drawable = icon.drawable(context, 0, sizeDp)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Tokens.dp(context, sizeDp)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        drawable.setTint(p.ink)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
    }
}
