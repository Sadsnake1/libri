package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import libri.core.paging.stillWheelStep
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * A number in a well, the setting's name small over its value. Pressed in; in a number row the wells not picked are
 * raised, to be picked.
 */
class Well(context: Context, name: String, raisable: Boolean = false) : Part(context, Tokens.LIFT_KEY_WIDE, raisable) {
    var name: String = name
        set(value) { if (field == value) return; field = value; contentDescription = "$value ${this.value}"; requestLayout(); invalidate() }
    var value: String = ""
        set(value) { if (field == value) return; field = value; invalidate(); contentDescription = "$name $value" }
    private val small = textPaint(context, Tokens.TINY, 500)
    private val big = textPaint(context, Tokens.KEY_TEXT, 600).apply { fontFeatureSettings = "'tnum'" }
    private val measuring = TextPaint(small)
    /** Its corners in dp, a rounded square; below 0, a pill (the default). */
    var cornerDp: Float = -1f
        set(value) { field = value; invalidate() }
    override val corner: Float get() = if (cornerDp >= 0f) Tokens.dpf(context, cornerDp) else super.corner
    /** Its value's size and its own height, in sp and dp: larger for a number that is the point (Go to page's). */
    var valueSp: Float = Tokens.KEY_TEXT
        set(value) { field = value; big.textSize = Tokens.sp(context, value); requestLayout(); invalidate() }
    var heightDp: Float = Tokens.TOUCH
        set(value) { field = value; requestLayout() }

    init {
        sunk = true
        jump()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = maxOf(small.measureText(name), big.measureText(value)) + Tokens.dpf(context, 20f)
        // As tall as its two lines need at a large font size, its own height at least.
        val sm = small.fontMetrics
        val bm = big.fontMetrics
        val lines = (sm.descent - sm.ascent) + Tokens.dpf(context, 2f) + (bm.descent - bm.ascent) + Tokens.dpf(context, 8f)
        measureShape(maxOf(w.toInt(), Tokens.dp(context, 56f)), maxOf(Tokens.dpf(context, heightDp), lines).toInt(), widthMeasureSpec, heightMeasureSpec)
    }

    private val smallSize = small.textSize

    /** Sets `paint` back to `size`, smaller if `text` would not fit `room` (not below `least` of it). */
    private fun fit(paint: Paint, size: Float, text: String, room: Float, least: Float) {
        paint.textSize = size
        val wide = paint.measureText(text)
        // A little under the room: measured to its very edge, the dots would still be put on it.
        if (wide > room && wide > 0f) paint.textSize = size * maxOf(least, room / wide * 0.96f)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        small.color = p.muted
        big.color = if (isEnabled) p.ink else p.second
        val room = shape.width() - Tokens.dpf(context, 8f)
        fit(small, smallSize, name, room, NAME_SMALLEST)
        fit(big, Tokens.sp(context, valueSp), value, room, SMALLEST)
        measuring.textSize = small.textSize
        val sm = small.fontMetrics
        val bm = big.fontMetrics
        val gap = Tokens.dpf(context, 2f)
        val total = (sm.descent - sm.ascent) + gap + (bm.descent - bm.ascent)
        val top = shape.centerY() - total / 2f
        // A name too long for a narrow well ends in an ellipsis.
        val shown = TextUtils.ellipsize(name, measuring, shape.width() - Tokens.dpf(context, 8f), TextUtils.TruncateAt.END)
        canvas.drawText(shown, 0, shown.length, shape.centerX() - small.measureText(shown, 0, shown.length) / 2f, top - sm.ascent, small)
        canvas.drawText(value, shape.centerX() - big.measureText(value) / 2f, top + (sm.descent - sm.ascent) + gap - bm.ascent, big)
        small.textSize = smallSize
    }

    private companion object {
        /** The least share of its size a word in a well is drawn at to fit, before it would end in dots. */
        const val SMALLEST = 0.7f
        /** The same for its name, a small caption over the value: it may go smaller still. */
        const val NAME_SMALLEST = 0.55f
    }
}

/** A number the reader steps: minus key, a well, plus key. Holding a key repeats, faster the longer it is held. */
class Stepper(context: Context, name: String) : LinearLayout(context) {
    var value: String
        get() = well.value
        set(v) { well.value = v }
    private val well = Well(context, name)
    private val minus = Key(context, Icon.Minus, Strings.Speak.less(name), Tokens.KEY, 18f)
    private val plus = Key(context, Icon.Plus, Strings.Speak.more(name), Tokens.KEY, 18f)
    private var step: ((Int) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        minus.onRepeat { step?.invoke(-1) }
        plus.onRepeat { step?.invoke(1) }
        val gap = Tokens.dp(context, Tokens.S3)
        addView(minus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(well, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap; rightMargin = gap })
        addView(plus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun onStep(action: (direction: Int) -> Unit) { step = action }

    /** Whether each key can step now (off at the ends of the range). */
    fun ends(canLess: Boolean, canMore: Boolean) {
        minus.isEnabled = canLess
        plus.isEnabled = canMore
    }

    /** Rounded squares in place of round keys and a round well. */
    fun square() {
        well.cornerDp = SQUARE_CORNER
        minus.cornerDp = SQUARE_CORNER
        plus.cornerDp = SQUARE_CORNER
    }
}

/** A square stepper's or number row's corners, in dp. */
private const val SQUARE_CORNER = 12f

/**
 * Several numbers served by one minus and one plus: the picked well pressed in, the others raised so a tap picks one. A
 * dimmed well ([enable]) cannot be picked or stepped.
 */
class NumberRow(context: Context, names: List<String>) : LinearLayout(context) {
    var values: List<String> = emptyList()
        set(v) { field = v; wells.forEachIndexed { i, w -> w.value = v.getOrElse(i) { "" } } }
    var selected: Int = 0
        set(v) { field = v; wells.forEachIndexed { i, w -> w.sunk = i == v } }
    private val wells = names.map { Well(context, it, raisable = true) }
    private val minus = Key(context, Icon.Minus, Strings.Speak.LESS, Tokens.KEY, 18f)
    private val plus = Key(context, Icon.Plus, Strings.Speak.MORE, Tokens.KEY, 18f)
    private var pick: ((Int) -> Unit)? = null
    private var step: ((Int, Int) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        minus.onRepeat { if (wells[selected].isEnabled) step?.invoke(selected, -1) }
        plus.onRepeat { if (wells[selected].isEnabled) step?.invoke(selected, 1) }
        val gap = Tokens.dp(context, Tokens.S3)
        addView(minus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        wells.forEachIndexed { i, w ->
            w.sunk = i == selected
            w.onTap {
                selected = i
                pick?.invoke(i)
            }
            addView(w, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = gap })
        }
        addView(plus, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
    }

    fun onPick(action: (Int) -> Unit) { pick = action }

    fun enable(index: Int, on: Boolean) { wells[index].isEnabled = on }

    /** Rounded squares in place of round keys and round wells. */
    fun square() {
        for (w in wells) w.cornerDp = SQUARE_CORNER
        minus.cornerDp = SQUARE_CORNER
        plus.cornerDp = SQUARE_CORNER
    }
    fun onStep(action: (index: Int, direction: Int) -> Unit) { step = action }
}

/**
 * The page over the last page, pressed into the foot pill with a groove between them. A key too: a tap opens Go to page.
 * It deepens while pressed.
 */
class CountWell(context: Context) : Part(context, Tokens.LIFT_KEY_WIDE, raisable = false) {
    var top: String = ""
        set(value) { if (field == value) return; field = value; invalidate(); said() }
    var bottom: String = ""
        set(value) { if (field == value) return; field = value; invalidate(); said() }
    /** What TalkBack says for it ("Page 12 of 300. Go to page"); the two lines until a screen sets it. */
    var spoken: ((String, String) -> String)? = null
    // The page and the count the same size, the page in bold.
    private val big = textPaint(context, Tokens.SMALL, 700).apply { fontFeatureSettings = "'tnum'" }
    private val small = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }
    private val groove = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        sunk = true
        jump()
    }

    private fun said() {
        contentDescription = spoken?.invoke(top, bottom) ?: "$top, $bottom"
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // A flat cell in a boxed bar is as wide as a key there, so the cells sit even.
        val w = if (flatCell) Tokens.KEY_PILL else Tokens.WELL_W
        measureShape(Tokens.dp(context, w), Tokens.dp(context, Tokens.WELL_H), widthMeasureSpec, heightMeasureSpec)
    }

    override val corner: Float get() = Tokens.dpf(context, Tokens.COUNT_WELL)

    /** Whether it is a flat cell in a bar now (Part.inBox with the style's flat keys), not a pressed well. */
    private val flatCell: Boolean get() = inBox && Style.of(context.libri.palette.dark).flatKeys

    override val washWhenSunk: Boolean get() = false

    override fun drawShape(canvas: Canvas, p: Palette) {
        // Deepens while pressed: the same well, its inner shadow wider.
        val l = lift * (1f + 0.5f * push.coerceIn(0f, 1f))
        Surface.shared.draw(canvas, shape.left, shape.top, shape.width(), shape.height(), corner, l, -1f, p, density)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        // Both numbers and the rule in the text's own color, no gray.
        big.color = p.ink
        small.color = p.ink
        val bm = big.fontMetrics
        val sm = small.fontMetrics
        if (bottom.isEmpty()) {
            // Only a share while the pages are counted ("2%"): alone in the middle, with no rule over an empty line.
            canvas.drawText(top, shape.centerX() - big.measureText(top) / 2f, shape.centerY() - (bm.ascent + bm.descent) / 2f, big)
            return
        }
        val gap = Tokens.dpf(context, 4f)
        val line = Tokens.dpf(context, 2f)
        // The two numbers a little smaller where they would not fit the well (the phone's largest font size), never cut.
        val own = big.textSize
        val wide = maxOf(big.measureText(top), small.measureText(bottom))
        val tall = (bm.descent - bm.ascent) * 0.8f + (sm.descent - sm.ascent) * 0.8f
        val fit = minOf(1f, (shape.height() - 2 * gap - line - Tokens.dpf(context, 2f)) / tall, (shape.width() - Tokens.dpf(context, 6f)) / wide).coerceAtLeast(0.5f)
        if (fit < 1f) { big.textSize = own * fit; small.textSize = own * fit }
        val bmf = big.fontMetrics
        val smf = small.fontMetrics
        drawPair(canvas, p, bmf, smf, gap, line)
        big.textSize = own
        small.textSize = own
    }

    private fun drawPair(canvas: Canvas, p: Palette, bm: Paint.FontMetrics, sm: Paint.FontMetrics, gap: Float, line: Float) {
        val total = (bm.descent - bm.ascent) * 0.8f + gap + line + gap + (sm.descent - sm.ascent) * 0.8f
        var y = shape.centerY() - total / 2f
        val bigH = (bm.descent - bm.ascent) * 0.8f
        // The page a little lower, nearer the rule.
        canvas.drawText(top, shape.centerX() - big.measureText(top) / 2f, y + bigH - bm.descent * 0.6f + Tokens.dpf(context, 2f), big)
        y += bigH + gap
        if (flatCell) {
            // In a flat cell a plain rule: the pressed groove's shades vanish on a dark page.
            val inset = Tokens.dpf(context, 8f)
            groove.color = p.ink
            canvas.drawRect(shape.left + inset, y, shape.right - inset, y + line * 0.75f, groove)
        } else {
            val inset = Tokens.dpf(context, 13f)
            groove.color = p.shadowDark
            canvas.drawRoundRect(shape.left + inset, y, shape.right - inset, y + line, line / 2, line / 2, groove)
            groove.color = p.shadowLight
            canvas.drawRect(shape.left + inset, y + line, shape.right - inset, y + line + Tokens.dpf(context, 1f), groove)
        }
        y += line + gap
        val smallH = (sm.descent - sm.ascent) * 0.8f
        canvas.drawText(bottom, shape.centerX() - small.measureText(bottom) / 2f, y + smallH - sm.descent * 0.6f, small)
    }
}

/**
 * A wheel (the font, the ink, the paper texture): a raised frame, the picked row pressed in, its neighbors peeking above
 * and below ([peekDp] high). It follows the finger, settles with a small overshoot and goes round; a tap on a peek turns
 * to it. [face] gives a row its typeface (null for the interface's). With E-ink on it does not roll under the finger: at
 * the lift a swipe turns one row and a tap turns to its peek (stillWheelStep).
 */
class Wheel(context: Context, private val values: List<String>, private val face: (Int) -> Typeface? = { null }) : View(context) {
    var selected: Int = 0
        set(value) { field = wrap(value); offset = 0f; invalidate() }
    /** How high each neighbor peeks, in dp. */
    var peekDp: Float = 20f
        set(value) { field = value; requestLayout() }
    private var pick: ((Int) -> Unit)? = null
    private val density = resources.displayMetrics.density
    private val room = ceil(2 * density).toInt()
    private val pad = 4 * density
    private val keyH = Tokens.TOUCH * density
    private val names = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var mark: Drawable? = null
    /** How far the rows are moved from the picked one, in px (a finger's drag, or a settling); one row is [step] px. */
    private var offset = 0f
    private val step: Float get() = (keyH + peekDp * density) / 2
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var settleFrom = 0f
    private var settleAt = 0L

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isFocusable = true
    }

    fun onPick(action: (Int) -> Unit) { pick = action }

    private fun wrap(i: Int): Int = if (values.isEmpty()) 0 else ((i % values.size) + values.size) % values.size

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (keyH + 2 * peekDp * density + 2 * pad).roundToInt() + 2 * room)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.NumberPicker"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.text = values.getOrNull(selected)
        if (values.size > 1) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val way = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
            else -> return super.performAccessibilityAction(action, arguments)
        }
        turn(way)
        return true
    }

    /** One row on (1) or back (-1), round past the ends; the picture moves from where it is. */
    private fun turn(way: Int) {
        if (values.size < 2) return
        offset -= way * step
        field(selected + way)
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        pick?.invoke(selected)
        settle()
    }

    /** Sets the picked row without touching the offset. */
    private fun field(to: Int) {
        val keep = offset
        selected = to
        offset = keep
    }

    private fun settle() {
        settleFrom = offset
        settleAt = SystemClock.uptimeMillis()
        if (Tokens.calm) { offset = 0f; settleAt = 0L }
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downY = event.y
                lastY = event.y
                dragging = false
                settleAt = 0L
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(event.y - downY) > slop) dragging = true
                if (dragging && values.size > 1 && !Tokens.still) {
                    offset += lastY - event.y
                    lastY = event.y
                    // Rows passed under the middle become the picked one as the finger moves them, round past the ends.
                    while (offset > step / 2) { offset -= step; field(selected + 1); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    while (offset < -step / 2) { offset += step; field(selected - 1); performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (Tokens.still) {
                    val middle = height / 2f
                    val way = stillWheelStep(dragging, downY, event.y, middle - keyH / 2, middle + keyH / 2)
                    if (way != 0) turn(way)
                } else if (dragging) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    pick?.invoke(selected)
                    settle()
                } else {
                    val middle = height / 2f
                    when {
                        event.y < middle - keyH / 2 -> turn(-1)
                        event.y > middle + keyH / 2 -> turn(1)
                    }
                }
                dragging = false
            }
            // Still, nothing moved: nothing to settle and nothing to draw.
            MotionEvent.ACTION_CANCEL -> { dragging = false; if (!Tokens.still) settle() }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        if (settleAt != 0L) {
            val t = ((SystemClock.uptimeMillis() - settleAt).toFloat() / Tokens.RELEASE).coerceIn(0f, 1f)
            offset = settleFrom * (1f - SETTLE.getInterpolation(t))
            if (t >= 1f) { offset = 0f; settleAt = 0L } else postInvalidateOnAnimation()
        }
        val r = room.toFloat()
        val w = width - 2 * r
        val h = height - 2 * r
        // The frame raised, the picked row pressed in inside it.
        Surface.shared.draw(canvas, r, r, w, h, 26 * density, Tokens.LIFT_KEY_WIDE * density, 1f, p, density)
        val mid = r + h / 2
        val keyTop = mid - keyH / 2
        Chosen.inset(canvas, r + pad, keyTop, w - 2 * pad, keyH, keyH / 2, p, density)
        val cx = r + w / 2
        val markRoom = 18 * density
        canvas.save()
        canvas.clipRect(r + pad, r + pad, r + w - pad, r + h - pad)
        for (k in -2..2) {
            if (values.isEmpty()) break
            val i = wrap(selected + k)
            val y = mid + k * step - offset
            val near = 1f - (abs(y - mid) / step).coerceIn(0f, 1f)
            names.typeface = face(i) ?: context.libri.type.ui(if (near > 0.5f) 600 else 400)
            names.textSize = Tokens.sp(context, Tokens.SMALL + (Tokens.BODY - Tokens.SMALL) * near)
            names.color = blend(p.muted, p.ink, near)
            val roomW = w - 2 * pad - 2 * markRoom
            val text = TextUtils.ellipsize(values[i], names, roomW, TextUtils.TruncateAt.END).toString()
            val fm = names.fontMetrics
            canvas.drawText(text, cx - names.measureText(text) / 2f - markRoom * near / 2, y - (fm.ascent + fm.descent) / 2f, names)
        }
        canvas.restore()
        val d = mark ?: Icon.Wheel.drawable(context, p.muted, 16f).also { mark = it }
        d.setTint(p.muted)
        canvas.save()
        canvas.translate(r + w - pad - 10 * density - d.bounds.width(), mid - d.bounds.height() / 2f)
        d.draw(canvas)
        canvas.restore()
    }

    private companion object {
        val SETTLE = OvershootInterpolator(1.0f)
    }
}
