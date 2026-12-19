package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout

/**
 * A value from 0 to 1 on a line: a pressed track, the part passed filled with the accent (or a color bar's [gradient]),
 * a raised round knob. [onMove] follows the finger, [onDone] comes once at its lift. A tap on the line jumps there.
 * With E-ink on nothing follows the finger: the knob is not drawn held and the value stays until the lift, which takes
 * it where the finger is, calls [onMove] then [onDone] and paints once, as a tap does.
 */
class Slider(context: Context) : View(context) {
    var value: Double = 0.0
        set(v) { field = v.coerceIn(0.0, 1.0); invalidate() }
    /** A thin tick across the line at this share (where a jump came from), or null for none. */
    var tick: Double? = null
        set(v) { field = v; invalidate() }
    /** Colors the track shows from end to end instead of its line (a color's bars), or null for the plain line. */
    var gradient: IntArray? = null
        set(v) { field = v; shader = null; invalidate() }
    private var shader: LinearGradient? = null
    private var move: ((Double) -> Unit)? = null
    private var done: ((Double) -> Unit)? = null
    private var held = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun onMove(action: (Double) -> Unit) { move = action }
    fun onDone(action: (Double) -> Unit) { done = action }

    /** Whether the finger is on it now (the screen does not move the value under the finger). */
    val holding: Boolean get() = held

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), resolveSize(Tokens.dp(context, Tokens.TOUCH), heightMeasureSpec))
    }

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private val knob get() = Tokens.dpf(context, 26f)

    private fun at(x: Float): Double = ((x - knob / 2) / (width - knob).coerceAtLeast(1f)).toDouble().coerceIn(0.0, 1.0)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                held = true
                parent?.requestDisallowInterceptTouchEvent(true)
                if (!Tokens.still) {
                    value = at(event.x)
                    move?.invoke(value)
                }
            }
            MotionEvent.ACTION_MOVE -> if (held && !Tokens.still) {
                value = at(event.x)
                move?.invoke(value)
            }
            MotionEvent.ACTION_UP -> if (held) {
                held = false
                value = at(event.x)
                // Still, nothing moved before the lift: the screen hears of the value as it would have under the finger.
                if (Tokens.still) move?.invoke(value)
                done?.invoke(value)
            }
            // Still, a touch taken away changed nothing, and there is nothing to end.
            MotionEvent.ACTION_CANCEL -> if (held) {
                held = false
                if (!Tokens.still) done?.invoke(value)
            }
        }
        return true
    }

    /** What TalkBack says for a value (the screen's own words, "16 px"); the share as a percent until a screen sets it. */
    var said: ((Double) -> String)? = null

    /** How far one swipe up or down with TalkBack moves it. */
    var step: Double = 0.05

    private fun describe(): String = said?.invoke(value) ?: Strings.Speak.percent(Math.round(value * 100).toInt())

    override fun getAccessibilityClassName(): CharSequence = "android.widget.SeekBar"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 100f, (value * 100).toFloat())
        info.stateDescription = describe()
        if (!isEnabled) return
        if (value > 0.0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (value < 1.0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (!isEnabled) return super.performAccessibilityAction(action, arguments)
        val to = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> value + step
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> value - step
            android.R.id.accessibilityActionSetProgress ->
                (arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false) / 100.0
            else -> return super.performAccessibilityAction(action, arguments)
        }
        value = to
        move?.invoke(value)
        done?.invoke(value)
        stateDescription = describe()
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { shader = null }

    // The gradient is made once and kept (shader), not at each draw.
    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val density = resources.displayMetrics.density
        val k = knob
        val y = height / 2f
        val track = TRACK * density
        val x = k / 2 + (width - k) * value.toFloat()
        // The pressed track, end to end under the knob.
        Surface.shared.draw(canvas, 0f, y - track / 2, width.toFloat(), track, track / 2, Tokens.LIFT_WELL * density, -1f, p, density)
        val inset = 2.5f * density
        // The fill's ends as the look rounds the track's: square in a square look, round in a round one.
        val r = (track / 2 - inset).coerceAtLeast(0f) * Style.of(p.dark).corners
        val colors = gradient
        if (colors != null) {
            val s = shader ?: LinearGradient(inset, 0f, width - inset, 0f, colors, null, Shader.TileMode.CLAMP).also { shader = it }
            paint.shader = s
            canvas.drawRoundRect(inset, y - track / 2 + inset, width - inset, y + track / 2 - inset, r, r, paint)
            paint.shader = null
        } else if (x > inset) {
            paint.color = if (isEnabled) p.accent else p.second
            canvas.drawRoundRect(inset, y - track / 2 + inset, x.coerceAtLeast(track), y + track / 2 - inset, r, r, paint)
        }
        tick?.let { t ->
            paint.color = p.muted
            val tx = k / 2 + (width - k) * t.toFloat()
            canvas.drawRect(tx - density / 2, y - track / 2 - 3 * density, tx + density / 2, y + track / 2 + 3 * density, paint)
        }
        Surface.shared.draw(canvas, x - k / 2, y - k / 2, k, k, k / 2, Tokens.LIFT_KEY_WIDE * density, if (held && !Tokens.still) 0.6f else 1f, p, density)
    }

    private companion object {
        /** The track's height, in dp. */
        const val TRACK = 12f
    }
}

/** A slider the row's width but for its key (Auto, On), which stands after it on the same row (the Light sheets). */
fun sliderRow(context: Context, slider: View, key: Part, icon: Icon? = null): LinearLayout =
    LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // What the row is, as an icon at its start (the Light sheet's sun and moon), in the ink.
        if (icon != null) addView(IconMark(context, icon),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = Tokens.dp(context, 10f) })
        addView(slider, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Every key the same width, so the sliders above one another end at the same place.
        addView(key, LinearLayout.LayoutParams(Tokens.dp(context, KEY_BESIDE) + 2 * key.room, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, 10f) })
    }

/** The width of a key beside a slider (sliderRow), in dp: "Auto" with its lamp and air. */
private const val KEY_BESIDE = 96f
