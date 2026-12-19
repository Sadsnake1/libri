package libri.app.screens.player

import android.content.Context
import android.view.View
import android.view.ViewGroup
import libri.app.kit.Tokens
import libri.core.audio.DeckSizes
import kotlin.math.max

/**
 * The player's body: the deck centered in the column (at most Tokens.WIDEST), the game exactly over the cover, and the
 * way back ([back]) over both, at the cover's bottom or, where the cover is too small, over the chapter's name. Never
 * over the times' row, where it would take the slider's touches.
 */
internal class PlayerBody(
    context: Context, private val box: DeckPanel, private val game: View, private val back: View,
) : ViewGroup(context) {
    /** The way back stands at the cover's bottom (else over the chapter's name), as last measured. */
    private var backOnCover = true

    internal fun backOnFrame(): Boolean = back.visibility == View.VISIBLE && !backOnCover

    /** A cover with no way back on its foot: a docked card may stand there. */
    internal fun coverFree(): Boolean = box.coverSide > 0 && !(back.visibility == View.VISIBLE && backOnCover)
    /** The air under the way back on the cover, and the cover's frame margin it may reach into, in px. */
    private val backLift = Tokens.dp(context, 4f)
    private val coverPad = Tokens.dp(context, DeckSizes.PAD)

    private companion object {
        /** The chapter's name's index in the chapter line, between the two chapter keys. */
        const val NAME = 1
    }

    init {
        // The deck's and keys' shadows fall into the padding.
        clipChildren = false
        clipToPadding = false
        addView(box)
        addView(game)
        addView(back)
    }

    private var columnLeft = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val r = box.room
        val column = minOf(w, Tokens.dp(context, Tokens.WIDEST))
        columnLeft = (w - column) / 2
        // The padding is where the deck's boxes stand: the room for their shadows reaches out into it.
        val across = max(0, column - paddingLeft - paddingRight + 2 * (r + box.lineEdge))
        val tall = max(0, h - paddingTop - paddingBottom + 2 * r)
        box.measure(MeasureSpec.makeMeasureSpec(across, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(tall, MeasureSpec.AT_MOST))
        val side = MeasureSpec.makeMeasureSpec(box.coverSide, MeasureSpec.EXACTLY)
        game.measure(side, side)
        // The way back on the cover only if it fits inside the cover and its margin; else over the chapter's name.
        val s = box.coverSide
        back.measure(MeasureSpec.makeMeasureSpec(s, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(s, MeasureSpec.AT_MOST))
        backOnCover = back.measuredWidth <= s + 2 * coverPad && back.measuredHeight + backLift <= s
        if (!backOnCover) back.measure(MeasureSpec.makeMeasureSpec(nameWide(), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        // An exact height is taken whole, the deck in its middle; else as tall as the deck and padding.
        val content = paddingTop + paddingBottom + max(0, box.measuredHeight - 2 * r)
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) h else minOf(h, content))
        free = max(0, measuredHeight - content)
    }

    private fun nameWide(): Int = box.line.getChildAt(NAME)?.measuredWidth?.takeIf { it > 0 } ?: box.rowsWide

    /** The height left over round the deck, as last measured: half above it, half under it. */
    private var free = 0

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val x = columnLeft + paddingLeft - box.room - box.lineEdge
        val y = paddingTop - box.room + free / 2
        box.layout(x, y, x + box.measuredWidth, y + box.measuredHeight)
        val gx = x + box.coverLeft
        val gy = y + box.coverTop
        game.layout(gx, gy, gx + game.measuredWidth, gy + game.measuredHeight)
        val bw = back.measuredWidth
        val bh = back.measuredHeight
        // Centered at the cover's bottom, or on the chapter's name.
        val name = box.line.getChildAt(NAME)
        val nameLeft = x + box.rowsLeft + (name?.left ?: 0)
        val nameTop = y + box.line.top + (name?.top ?: 0)
        val bx = if (backOnCover) gx + (box.coverSide - bw) / 2 else nameLeft + (nameWide() - bw) / 2
        val by = if (backOnCover) gy + box.coverSide - backLift - bh else nameTop + ((name?.height ?: box.line.height) - bh) / 2
        back.layout(bx, by, bx + bw, by + bh)
    }
}
