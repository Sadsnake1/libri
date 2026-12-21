package libri.app.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import libri.engine.render.DisplayList
import libri.engine.render.PageLines

/**
 * A page's lines in view px, for the inks: x-height top and baseline pairs, top to bottom ([lines]), and its drop caps
 * ([caps], as PageLines.caps gives them), inked at their own size and with no "toward the foot" tone.
 */
class PageLetters(val lines: FloatArray, val caps: FloatArray? = null)

/**
 * A page's lines as a picture for the lab ink shader, made once per page when it is baked: one px wide and as tall as
 * the page, its red "toward the foot" (0 at a line's x-height top, 1 at its baseline), its green the line's number.
 */
object FootStrip {
    /** The page's lines from its display list placed at `left`, `top` and scaled; null for a page with no glyphs. */
    fun letters(list: DisplayList, left: Float, top: Float, scale: Float): PageLetters? =
        PageLines.of(list, top, scale)?.let { PageLetters(it, PageLines.caps(list, left, top, scale)) }

    /** The strip for a page `height` px tall; each row belongs to the nearest line (the gap between two split in half). */
    fun shader(lines: FloatArray, height: Int): Shader? {
        val n = lines.size / 2
        if (n == 0 || height <= 0) return null
        val px = IntArray(height)
        for (i in 0 until n) {
            val xTop = lines[i * 2]
            val base = lines[i * 2 + 1]
            val from = if (i == 0) 0 else ((lines[i * 2 - 1] + xTop) / 2).toInt().coerceIn(0, height)
            val to = if (i == n - 1) height else ((base + lines[i * 2 + 2]) / 2).toInt().coerceIn(0, height)
            val span = maxOf(base - xTop, 1f)
            val number = i.coerceAtMost(255)
            for (y in from until to) {
                val v = Math.round(((y + 0.5f - xTop) / span).coerceIn(0f, 1f) * 255)
                px[y] = (0xFF shl 24) or (v shl 16) or (number shl 8)
            }
        }
        // Read pixel for pixel, never blended between rows.
        return BitmapShader(Bitmap.createBitmap(px, 1, height, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { filterMode = BitmapShader.FILTER_MODE_NEAREST }
    }
}
