package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.view.accessibility.AccessibilityNodeInfo

/**
 * One choice of a switch: a raised pill, pressed in while chosen, its words gray when not chosen and set smaller where
 * the cell is narrow. As wide as its words and 44 dp high.
 */
class ChoiceCell(context: Context, private val words: String) : Part(context, Tokens.LIFT_KEY_WIDE) {
    var on = false
        set(value) { if (field != value) { field = value; sunk = value; invalidate() } }
    private val text = textPaint(context, Tokens.KEY_TEXT, 500).apply { fontFeatureSettings = "'tnum'" }

    init {
        contentDescription = words
    }

    override val role: String get() = ROLE_RADIO

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = on
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measureShape((text.measureText(words) + Tokens.dpf(context, 2 * SIDE)).toInt(), Tokens.dp(context, Tokens.TOUCH), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        text.typeface = context.libri.type.ui(if (on) Chosen.WEIGHT else 500)
        text.color = if (on) Chosen.on(p) else p.muted
        text.textSize = Tokens.sp(context, Tokens.KEY_TEXT)
        val room = shape.width() - Tokens.dpf(context, 12f)
        val w = text.measureText(words)
        if (w > room) text.textSize *= room / w
        val fm = text.fontMetrics
        canvas.drawText(words, shape.centerX() - text.measureText(words) / 2, shape.centerY() - (fm.ascent + fm.descent) / 2, text)
    }

    private companion object {
        /** The room at each side of the words, in dp. */
        const val SIDE = 14f
    }
}
