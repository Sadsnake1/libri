package libri.app.screens.reader

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import libri.app.kit.PageCard
import libri.app.kit.lineHeightEm
import libri.app.kit.Label
import libri.app.kit.ScrollBox
import libri.app.kit.Strings
import libri.app.kit.TextAction
import libri.app.kit.Tokens
import libri.engine.book.Footnote

/**
 * A note in a card by its mark, above it when there is room, else below; the page does not dim. It covers the whole
 * screen to catch a tap outside, which closes it. The card is the dictionary's: as wide, centered, its
 * text as the entry's, scrolling as high.
 */
class FootnoteCard(
    context: Context,
    note: Footnote,
    /** Where the mark is, in view pixels: left, top, right, bottom. */
    private val near: FloatArray,
    private val safe: () -> IntArray,
    go: (String) -> Unit,
    private val onClosed: () -> Unit,
) : FrameLayout(context) {
    private var closed = false
    private val card = PageCard(context)

    init {
        // The link key at the foot brings its own room under it.
        card.setPadding(Tokens.dp(context, PageCard.SIDE), Tokens.dp(context, PageCard.TOP), Tokens.dp(context, PageCard.SIDE), Tokens.dp(context, 2f))
        val words = Label(context, Tokens.BODY).apply {
            text = note.text
            lineHeightEm(1.4f)
        }
        val most = { (resources.displayMetrics.heightPixels * DictionarySheet.TALLEST).toInt() }
        card.addView(ScrollBox(context, most).apply { addView(words) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val goTo = TextAction(context, Strings.Note.GO).apply {
            onTap {
                close()
                go(note.href)
            }
        }
        card.addView(goTo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
        // The card's own width: its shadow's room is added by the card itself (Room.grow), and its margins pulled in by it.
        val w = DictionarySheet.textWidth(context) + 2 * Tokens.dp(context, PageCard.SIDE)
        addView(card, LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        card.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
    }

    private fun place() {
        // The card's shape, without the room for its shadow.
        val r = card.room
        val w = card.width - 2 * r
        val h = card.height - 2 * r
        if (w <= 0 || h <= 0 || width == 0) return
        val gap = Tokens.dpf(context, 10f)
        val edge = Tokens.dpf(context, 12f)
        val s = safe()
        val aboveTop = near[1] - gap - h
        val y = if (aboveTop >= s[0] + edge) aboveTop else minOf(near[3] + gap, height - s[1] - h - edge).coerceAtLeast(s[0] + edge)
        // The card's margins already stand it back by its room, so its shape stands where it is moved to.
        card.translationX = (width - w) / 2f
        card.translationY = y
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        place()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Consumed, so the page does not turn under it.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) close()
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        (parent as? ViewGroup)?.removeView(this)
        onClosed()
    }
}
