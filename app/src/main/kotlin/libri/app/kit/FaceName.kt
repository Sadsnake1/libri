package libri.app.kit

import android.graphics.Rect
import android.text.TextPaint
import android.text.TextUtils

/** How much of its size a font's name keeps to fit its room. */
object NameFit {
    /** Never under this share of its size: what is still too wide then ends in dots. */
    const val LEAST = 0.7f

    /** The share for a name `w` by `h` px at its full size in a room `roomW` by `roomH`. */
    fun share(w: Float, h: Float, roomW: Float, roomH: Float): Float {
        val across = if (w > roomW) roomW / w else 1f
        val down = if (h > roomH) roomH / h else 1f
        return minOf(across, down).coerceIn(LEAST, 1f)
    }
}

/**
 * A font's name in its own face, for a list of fonts. A font from the reader's folder may draw far wider or taller than
 * the interface's at one size, and may say its line stands anywhere: the name is made smaller before any of it is cut,
 * and set by its capitals, not by what the font says of its line, so every name stands in its row's middle.
 */
internal class FaceName(private val paint: TextPaint) {
    private val bounds = Rect()

    /** Sets [paint] to the size `text` fits at, `size` px at most, and gives the words to draw. */
    fun fit(text: String, size: Float, roomW: Float, roomH: Float): String {
        paint.textSize = size
        paint.getTextBounds(text, 0, text.length, bounds)
        // By the wider of its advance and its letters, which in a script reach past it.
        val share = NameFit.share(maxOf(paint.measureText(text), bounds.width().toFloat()), bounds.height().toFloat(), roomW, roomH)
        if (share < 1f) paint.textSize = size * share
        // Made smaller it fits, but for a hair at its size's rounding: only what is still far too wide ends in dots.
        if (share > NameFit.LEAST) return text
        return TextUtils.ellipsize(text, paint, roomW, TextUtils.TruncateAt.END).toString()
    }

    /** The baseline that puts the capitals' middle at `cy`, at [paint]'s size. */
    fun baseline(cy: Float): Float {
        paint.getTextBounds("H", 0, 1, bounds)
        return cy + bounds.height() / 2f
    }
}
