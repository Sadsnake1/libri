package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Palette
import libri.app.kit.Panel
import libri.app.kit.Part
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.app.shell.App

/**
 * The brightness while a page edge is slid: a pill at the left holding the sun, the level and an Auto key. It lingers
 * after the finger lifts so Auto can be tapped. Main thread.
 */
class BrightnessHint(private val app: App, private val root: FrameLayout) {
    private var pill: Panel? = null
    private lateinit var level: Label
    private lateinit var sun: SunView
    private lateinit var auto: AutoKey
    private val hide = Runnable {
        val p = pill ?: return@Runnable
        p.animate().alpha(0f).setDuration(Tokens.ms(Tokens.MOVE)).withEndAction { p.visibility = View.GONE }
    }

    /** Shows `percent`, or Auto when null, until [later]. */
    fun show(percent: Int?) {
        val p = pill ?: make().also { pill = it }
        p.animate().cancel()
        p.alpha = 1f
        p.visibility = View.VISIBLE
        level.visibility = if (percent == null) View.GONE else View.VISIBLE
        if (percent != null) level.text = Strings.Reader.levelPercent(percent)
        sun.invalidate()
        auto.on = percent == null
        root.removeCallbacks(hide)
    }

    fun later() {
        root.removeCallbacks(hide)
        root.postDelayed(hide, LINGER_MS)
    }

    private fun make(): Panel {
        val c = root.context
        val p = Panel(c, Tokens.LIFT_CARD, PILL_H / 2).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Tokens.dp(c, 14f), Tokens.dp(c, 6f), Tokens.dp(c, 6f), Tokens.dp(c, 6f))
        }
        sun = SunView(c)
        p.addView(sun, LinearLayout.LayoutParams(Tokens.dp(c, 22f), Tokens.dp(c, 22f)))
        level = Label(c, Tokens.KEY_TEXT, 600).apply {
            fontFeatureSettings = "'tnum'"
            minWidth = Tokens.dp(c, 44f)
        }
        p.addView(level, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(c, 8f) })
        auto = AutoKey(c).apply {
            contentDescription = Strings.Reader.AUTO_BRIGHTNESS
            onTap { toggle() }
        }
        p.addView(auto, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Tokens.dp(c, 36f)).apply { leftMargin = Tokens.dp(c, 8f) })
        root.addView(p, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = Tokens.dp(c, 20f)
        })
        return p
    }

    /** Auto on, or off again to the level last set by hand. */
    private fun toggle() {
        val s = app.settings
        val next: Double? = if (s.brightness == null) s.brightnessHand.coerceIn(0.01, 1.0) else null
        app.saveSettings(s.copy(brightness = next))
        app.platform.system.setBrightness(next?.toFloat() ?: -1f)
        show(next?.let { Math.round(it * 100).toInt() })
        later()
    }

    private class SunView(context: Context) : View(context) {
        private val d = Icon.Sun.drawable(context, 0, 22f)
        override fun onDraw(canvas: Canvas) {
            d.setTint(context.libri.palette.ink)
            d.setBounds(0, 0, width, height)
            d.draw(canvas)
        }
    }

    /** Pressed in while the brightness is the phone's own. */
    private class AutoKey(context: Context) : Part(context, Tokens.LIFT_KEY_WIDE) {
        var on = false
            set(value) { if (field != value) { field = value; sunk = value; invalidate() } }
        private val text = textPaint(context, Tokens.KEY_TEXT, 600)
        private val word = Strings.Reader.AUTO
        private val fm = Paint.FontMetrics()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureShape((text.measureText(word) + Tokens.dpf(context, 28f)).toInt(), Tokens.dp(context, 36f), widthMeasureSpec, heightMeasureSpec)
        }

        override fun drawContent(canvas: Canvas, p: Palette) {
            text.color = if (on) p.accent else p.ink
            text.getFontMetrics(fm)
            canvas.drawText(word, shape.centerX() - text.measureText(word) / 2, shape.centerY() - (fm.ascent + fm.descent) / 2, text)
        }
    }

    private companion object {
        const val PILL_H = 52f // dp
        const val LINGER_MS = 1400L
    }
}
