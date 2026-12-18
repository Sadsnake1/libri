package libri.app.screens.stats

import android.graphics.Canvas
import android.graphics.Paint
import libri.app.kit.Palette
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import kotlin.math.max
import kotlin.math.min

/**
 * The charts' grooves pressed into their card and the flat fills inside them. Drawn in a card's or a
 * sheet's layer, never in a scrolling list's cell.
 */
internal object Grooves {
    /** How far a fill keeps in from its groove's edges, in dp. */
    const val INSET = 2f

    /** [INSET] in px; where the grooves are flat (Style.wells 0) just their outline, so the fill meets it. */
    fun inset(p: Palette, density: Float): Float {
        val st = Style.of(p.dark)
        return if (st.wells <= 0f) st.outline * density else INSET * density
    }

    /** A fill's corner radius in px for a fill `across` px on its narrow side, as the look's Style.round says. */
    fun round(p: Palette, across: Float): Float = across / 2 * Style.of(p.dark).round

    /** At x, y, w × h (px), its ends fully round. */
    fun draw(canvas: Canvas, p: Palette, density: Float, x: Float, y: Float, w: Float, h: Float) {
        Surface.shared.draw(canvas, x, y, w, h, min(w, h) / 2, Tokens.LIFT_WELL * density, -1f, p, density)
    }

    fun shown(p: Palette): Boolean = Style.of(p.dark).wells > 0f

    /** As [draw], but none in the flat look, where an outlined box round every bar would read as progress bars. */
    fun bar(canvas: Canvas, p: Palette, density: Float, x: Float, y: Float, w: Float, h: Float) {
        if (shown(p)) draw(canvas, p, density, x, y, w, h)
    }

    /** A lying groove's (x, y, w × h, px) fill, `share` of the way along. */
    fun fillAlong(canvas: Canvas, paint: Paint, p: Palette, density: Float, x: Float, y: Float, w: Float, h: Float, share: Double, listen: Boolean) {
        val inset = inset(p, density)
        val room = w - 2 * inset
        val fh = h - 2 * inset
        if (share <= 0 || room <= 0 || fh <= 0) return
        val fw = max(fh, (share.coerceIn(0.0, 1.0) * room).toFloat())
        paint.color = if (listen) p.second else p.accent
        val r = round(p, fh)
        canvas.drawRoundRect(x + inset, y + inset, x + inset + fw, y + inset + fh, r, r, paint)
    }
}
