package libri.desk

import libri.engine.render.Pen
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D

/** Draws a page's display list on a Java image: the desk tool's stand-in for Android's canvas. */
class AwtPen(private val g: Graphics2D, private val text: AwtText, private val scale: Float, private val ink: Color) : Pen {
    init {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
    }

    override fun glyphs(face: Int, size: Float, color: Int, ids: IntArray, positions: FloatArray, start: Int, count: Int) {
        if (count == 0) return
        val font = text.font(face).deriveFont(size * scale)
        val vector = font.createGlyphVector(FontRenderContext(null, true, true), ids.copyOfRange(start, start + count))
        val at = Point2D.Float()
        for (i in 0 until count) {
            at.setLocation((positions[(start + i) * 2] * scale).toDouble(), (positions[(start + i) * 2 + 1] * scale).toDouble())
            vector.setGlyphPosition(i, at)
        }
        g.color = if (color == 0) ink else Color(color, true)
        g.drawGlyphVector(vector, 0f, 0f)
    }

    override fun picture(node: Int, left: Float, top: Float, right: Float, bottom: Float) {
        g.color = Color(0, 0, 0, 40)
        g.drawRect((left * scale).toInt(), (top * scale).toInt(), ((right - left) * scale).toInt(), ((bottom - top) * scale).toInt())
    }

    override fun rule(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        g.color = if (color == 0) ink else Color(color, true)
        g.fill(Rectangle2D.Float(left * scale, top * scale, (right - left) * scale, maxOf(1f, (bottom - top) * scale)))
    }
}
