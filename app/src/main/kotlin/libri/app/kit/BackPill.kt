package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.ceil

/**
 * The way back after a jump: one raised capsule of two halves, the undo mark and its words in the larger, the close mark
 * in the smaller; the half under the finger sinks. To TalkBack the words go back, and an action named `closeWords` puts
 * it away.
 */
class BackPill(context: Context, private val closeWords: String, private val back: () -> Unit, private val close: () -> Unit) : View(context) {
    var text: String = ""
        set(value) { if (field == value) return; field = value; contentDescription = value; requestLayout(); invalidate() }
    /** Fewer words for when [text] does not fit; null to keep [text] always. */
    var shorter: String? = null
        set(value) { if (field == value) return; field = value; requestLayout(); invalidate() }
    /** [text], or [shorter] when only that fits; chosen as it is measured. */
    private var shown = text

    private val density = resources.displayMetrics.density
    private val room = ceil(Surface.margin(Tokens.LIFT_KEY_WIDE * density)).toInt()
    private val words = textPaint(context, Tokens.KEY_TEXT, 600)
    private val metrics = Paint.FontMetrics()
    private var undo: Drawable? = null
    private var cross: Drawable? = null
    /** The half under the finger: 0 none, 1 back, 2 close. */
    private var pressed = 0

    init {
        isClickable = true
        isFocusable = true
        contentDescription = text
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun dp(v: Float) = v * density
    private fun closeW() = dp(CLOSE_W)

    /** The capsule's width with these words, its shadow's room not counted. */
    private fun capsuleW(with: String): Float = dp(PAD) + dp(ICON) + dp(GAP) + words.measureText(with) + dp(PAD) + closeW()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fewer = shorter
        val fits = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || capsuleW(text) <= MeasureSpec.getSize(widthMeasureSpec)
        shown = if (fewer == null || fits) text else fewer
        setMeasuredDimension(capsuleW(shown).toInt() + 2 * room, dp(HEIGHT).toInt() + 2 * room)
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette.overPage
        val l = room.toFloat()
        val t = room.toFloat()
        val w = width - 2f * room
        val h = height - 2f * room
        Surface.shared.draw(canvas, l, t, w, h, h / 2, Tokens.LIFT_KEY_WIDE * density, 1f, p, density)
        val split = l + w - closeW()
        Surface.shared.separator(canvas, split, t, t + h, p, density)
        // A press colors nothing: what is under the finger nudges, as a key's content does.
        val nudge = density
        val s = dp(ICON).toInt()
        val u = undo ?: Icon.Undo.drawable(context, p.ink, ICON).also { undo = it }
        u.setTint(p.ink)
        val undoNudge = if (pressed == 1) nudge else 0f
        val ix = (l + dp(PAD) + undoNudge).toInt()
        val iy = (t + (h - s) / 2 + undoNudge).toInt()
        u.setBounds(ix, iy, ix + s, iy + s)
        u.draw(canvas)
        words.color = p.ink
        words.getFontMetrics(metrics)
        canvas.drawText(shown, l + dp(PAD) + s + dp(GAP) + undoNudge, t + h / 2 - (metrics.ascent + metrics.descent) / 2 + undoNudge, words)
        val c = cross ?: Icon.Close.drawable(context, p.muted, CLOSE_ICON).also { cross = it }
        c.setTint(p.muted)
        val cs = dp(CLOSE_ICON).toInt()
        val closeNudge = if (pressed == 2) nudge else 0f
        val cx = (split + (closeW() - cs) / 2 + closeNudge).toInt()
        val cy = (t + (h - cs) / 2 + closeNudge).toInt()
        c.setBounds(cx, cy, cx + cs, cy + cs)
        c.draw(canvas)
    }

    private fun halfAt(x: Float): Int = if (x < width - room - closeW()) 1 else 2

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = halfAt(event.x); invalidate() }
            MotionEvent.ACTION_MOVE -> if (pressed != 0 && (event.y < 0 || event.y > height || halfAt(event.x) != pressed)) { pressed = 0; invalidate() }
            MotionEvent.ACTION_UP -> {
                val half = pressed
                pressed = 0
                invalidate()
                when (half) { 1 -> back(); 2 -> close() }
            }
            MotionEvent.ACTION_CANCEL -> { pressed = 0; invalidate() }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(R_CLOSE, closeWords))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == R_CLOSE) { close(); return true }
        if (action == AccessibilityNodeInfo.ACTION_CLICK) { back(); return true }
        return super.performAccessibilityAction(action, arguments)
    }

    private companion object {
        /** The capsule's height, its side padding, the undo mark and its gap to the words, and the close half, in dp. */
        const val HEIGHT = 46f
        const val PAD = 16f
        const val ICON = 18f
        const val GAP = 8f
        const val CLOSE_W = 46f
        const val CLOSE_ICON = 16f
        val R_CLOSE = android.R.id.closeButton
    }
}
