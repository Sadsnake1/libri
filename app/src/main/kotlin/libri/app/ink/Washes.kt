package libri.app.ink

import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A paper's washes, the vignette and the page's light as shaders, from the CSS gradients core's paperLayers writes. Only
 * its forms are read:
 *
 *   linear-gradient([to <side or corner>,] <stop>, …)
 *   radial-gradient(ellipse <w>% <h>% at center, <stop>, …)
 *
 * where a stop is `transparent`, `rgba(r,g,b,a)` or `rgb(r,g,b)`, with or without a percentage. CSS blends a gradient's
 * colors premultiplied; a transparent stop is given its neighbor's color at no alpha, which blends the same way.
 */
internal object Washes {
    /** The wash over a box of `w` × `h` pixels, or null for a form this does not read. */
    fun shader(css: String, w: Float, h: Float): Shader? {
        val open = css.indexOf('(')
        if (open < 0 || !css.endsWith(")")) return null
        val kind = css.substring(0, open).trim()
        val parts = split(css.substring(open + 1, css.length - 1))
        if (parts.isEmpty()) return null
        return when (kind) {
            "linear-gradient" -> linear(parts, w, h)
            "radial-gradient" -> radial(parts, w, h)
            else -> null
        }
    }

    private fun linear(parts: List<String>, w: Float, h: Float): Shader? {
        var dx = 0f
        var dy = 1f
        var stops = parts
        val first = parts[0]
        if (first.startsWith("to ")) {
            dx = 0f; dy = 0f
            for (word in first.substring(3).trim().split(SPACES)) when (word) {
                "top" -> dy = -1f
                "bottom" -> dy = 1f
                "left" -> dx = -1f
                "right" -> dx = 1f
            }
            stops = parts.drop(1)
        }
        // CSS's gradient line: through the middle, so that the corners it starts and ends at are exactly at 0% and 100%.
        var vx = dx
        var vy = dy
        if (dx != 0f && dy != 0f) { vx = dx * h; vy = dy * w }
        val len = hypot(vx, vy).takeIf { it > 0f } ?: return null
        vx /= len; vy /= len
        val half = abs(w / 2 * vx) + abs(h / 2 * vy)
        val cx = w / 2
        val cy = h / 2
        val (colors, positions) = stops(stops) ?: return null
        return LinearGradient(cx - vx * half, cy - vy * half, cx + vx * half, cy + vy * half, colors, positions, Shader.TileMode.CLAMP)
    }

    private fun radial(parts: List<String>, w: Float, h: Float): Shader? {
        val shape = ELLIPSE.find(parts[0].trim()) ?: return null
        val rx = w * shape.groupValues[1].toFloat() / 100
        val ry = h * shape.groupValues[2].toFloat() / 100
        if (rx <= 0f || ry <= 0f) return null
        val (colors, positions) = stops(parts.drop(1)) ?: return null
        val g = RadialGradient(w / 2, h / 2, rx, colors, positions, Shader.TileMode.CLAMP)
        g.setLocalMatrix(Matrix().apply { setScale(1f, ry / rx, w / 2, h / 2) })
        return g
    }

    /** The stops' colors and places (0..1), places left out spread evenly as CSS does. */
    private fun stops(stops: List<String>): Pair<IntArray, FloatArray>? {
        if (stops.size < 2) return null
        val colors = arrayOfNulls<Int>(stops.size)
        val places = arrayOfNulls<Float>(stops.size)
        for ((i, stop) in stops.withIndex()) {
            val s = stop.trim()
            val m = STOP.find(s) ?: return null
            val color = m.groupValues[1].trim()
            colors[i] = if (color == "transparent") null else (parseColor(color) ?: return null)
            places[i] = m.groupValues[2].takeIf { it.isNotEmpty() }?.toFloat()?.div(100)
        }
        // Transparent: the nearest color's, at no alpha.
        val out = IntArray(stops.size) { i ->
            colors[i] ?: run {
                val near = (1 until stops.size).firstNotNullOfOrNull { d -> colors.getOrNull(i - d) ?: colors.getOrNull(i + d) } ?: 0
                near and 0x00FFFFFF
            }
        }
        if (places[0] == null) places[0] = 0f
        if (places[places.size - 1] == null) places[places.size - 1] = 1f
        var i = 1
        while (i < places.size) {
            if (places[i] == null) {
                val from = i - 1
                var to = i
                while (places[to] == null) to++
                val a = places[from]!!
                val b = places[to]!!
                for (k in from + 1 until to) places[k] = a + (b - a) * (k - from) / (to - from)
                i = to
            }
            i++
        }
        // CSS holds a place that comes before an earlier one at the earlier one.
        var last = 0f
        val at = FloatArray(places.size) { k -> maxOf(last, places[k]!!).also { last = it } }
        return Pair(out, at)
    }

    private fun parseColor(s: String): Int? {
        val m = RGBA.find(s) ?: return try { Color.parseColor(s) } catch (e: IllegalArgumentException) { null }
        val v = m.groupValues[1].split(',').map { it.trim().toFloatOrNull() ?: return null }
        if (v.size < 3) return null
        val a = if (v.size > 3) v[3].coerceIn(0f, 1f) else 1f
        return Color.argb(Math.round(a * 255), v[0].toInt().coerceIn(0, 255), v[1].toInt().coerceIn(0, 255), v[2].toInt().coerceIn(0, 255))
    }

    /** The parts between top-level commas (an rgba() keeps its own). */
    private fun split(s: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var from = 0
        for ((i, ch) in s.withIndex()) {
            when (ch) {
                '(' -> depth++
                ')' -> depth--
                ',' -> if (depth == 0) { out.add(s.substring(from, i).trim()); from = i + 1 }
            }
        }
        out.add(s.substring(from).trim())
        return out.filter { it.isNotEmpty() }
    }

    private val SPACES = Regex("\\s+")
    /** A radial gradient's shape: "ellipse W% H% at center". */
    private val ELLIPSE = Regex("^ellipse\\s+([\\d.]+)%\\s+([\\d.]+)%\\s+at\\s+center$")
    /** A gradient stop: its color, then its place in percent if given. */
    private val STOP = Regex("^(.*?)(?:\\s+([\\d.]+)%)?$")
    private val RGBA = Regex("^rgba?\\(([^)]*)\\)$")
}
