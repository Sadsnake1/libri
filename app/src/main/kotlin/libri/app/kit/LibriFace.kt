package libri.app.kit

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Libri, the bookmark, with the face for a rating. Drawn in its own 432 x 410 box (x from 40), so the same shapes draw on
 * the Rate sheet, the break card and the share pictures.
 */
object LibriFace {
    const val CURIOUS = "curious"
    const val UGH = "ugh"
    const val MEH = "meh"
    const val OK = "ok"
    const val HAPPY = "happy"
    const val PARTY = "party"

    /** The box's left edge, width and height in Libri's own units. */
    const val LEFT = 40f
    const val WIDTH = 432f
    const val HEIGHT = 410f

    /** One shape: filled in the body's color (`ink`) or the page's, or a round-capped line of `width` in one of them. */
    private class Shape(val path: Path, val ink: Boolean, val fill: Boolean, val width: Float = 0f)

    private fun dot(cx: Float, cy: Float, r: Float) = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
    private fun quad(x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float) = Path().apply { moveTo(x0, y0); quadTo(cx, cy, x1, y1) }
    private fun line(vararg xy: Float) = Path().apply {
        var i = 0
        while (i + 3 < xy.size) { moveTo(xy[i], xy[i + 1]); lineTo(xy[i + 2], xy[i + 3]); i += 4 }
    }

    private val body = Path().apply {
        moveTo(150f, -40f); lineTo(362f, -40f); lineTo(362f, 392f); lineTo(256f, 322f); lineTo(150f, 392f); close()
    }
    private val waveArm = quad(156f, 250f, 104f, 236f, 96f, 190f)
    private val upArm = quad(356f, 250f, 408f, 236f, 416f, 190f)
    private val downLeft = quad(156f, 250f, 104f, 264f, 92f, 310f)
    private val downRight = quad(356f, 250f, 408f, 264f, 420f, 310f)
    private val limpLeft = quad(156f, 250f, 116f, 262f, 112f, 326f)
    private val limpRight = quad(356f, 250f, 396f, 262f, 400f, 326f)
    private val roundEyes = listOf(Shape(dot(214f, 184f, 16f), ink = false, fill = true), Shape(dot(298f, 184f, 16f), ink = false, fill = true))

    /** Half-shut eyes, the lids drooping at the outer corners: the lower half of each eye under a slanting lid. */
    private val halfEyes = listOf(
        Shape(Path().apply { moveTo(198.2f, 186.5f); arcTo(RectF(198f, 168f, 230f, 200f), 171f, -180f, false); close() }, ink = false, fill = true),
        Shape(Path().apply { moveTo(282.2f, 181.5f); arcTo(RectF(282f, 168f, 314f, 200f), 189f, -180f, false); close() }, ink = false, fill = true),
    )

    private fun arm(p: Path) = Shape(p, ink = true, fill = false, width = 18f)
    private fun paperLine(p: Path, width: Float) = Shape(p, ink = false, fill = false, width = width)

    private val faces: Map<String, List<Shape>> = mapOf(
        CURIOUS to listOf(arm(downLeft), arm(downRight)) + roundEyes + Shape(dot(256f, 232f, 9f), ink = false, fill = true),
        UGH to listOf(
            arm(limpLeft), arm(limpRight),
            paperLine(line(198f, 186f, 230f, 186f, 282f, 186f, 314f, 186f), 12f),
            // q11 -10 22 0 t22 0: the second curve's control is the first's mirrored.
            paperLine(Path().apply { moveTo(234f, 238f); quadTo(245f, 228f, 256f, 238f); quadTo(267f, 248f, 278f, 238f) }, 11f),
        ),
        MEH to listOf(arm(limpLeft), arm(limpRight)) + halfEyes + paperLine(line(238f, 234f, 274f, 234f), 12f),
        OK to listOf(arm(downLeft), arm(downRight)) + roundEyes + paperLine(quad(240f, 230f, 256f, 238f, 272f, 230f), 12f),
        HAPPY to listOf(arm(waveArm), arm(downRight)) + roundEyes + paperLine(quad(234f, 222f, 256f, 246f, 278f, 222f), 12f),
        PARTY to listOf(
            arm(waveArm), arm(upArm),
            paperLine(Path().apply { moveTo(198f, 190f); quadTo(214f, 174f, 230f, 190f); moveTo(282f, 190f); quadTo(298f, 174f, 314f, 190f) }, 11f),
            Shape(Path().apply { moveTo(232f, 216f); quadTo(256f, 256f, 280f, 216f); close() }, ink = false, fill = true),
            paperLine(Path().apply { moveTo(232f, 216f); quadTo(256f, 256f, 280f, 216f); close() }, 8f),
        ),
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /**
     * Draws Libri with its top left at (x, y), `width` px wide, in `ink` on `paper`; `stretch` pulls it longer from its
     * top (1 is its own length). Synchronized: the paint is shared.
     */
    fun draw(canvas: Canvas, mood: String, x: Float, y: Float, width: Float, ink: Int, paper: Int, stretch: Float = 1f) = synchronized(paint) {
        val scale = width / WIDTH
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale * stretch)
        canvas.translate(-LEFT, 0f)
        canvas.clipRect(LEFT, 0f, LEFT + WIDTH, HEIGHT)
        val face = faces[mood] ?: faces.getValue(CURIOUS)
        // The arms behind, the body, the face.
        for (s in face.filter { it.ink }) stroke(canvas, s, ink)
        paint.style = Paint.Style.FILL
        paint.color = ink
        canvas.drawPath(body, paint)
        for (s in face.filter { !it.ink }) {
            if (s.fill) {
                paint.style = Paint.Style.FILL
                paint.color = paper
                canvas.drawPath(s.path, paint)
            } else stroke(canvas, s, paper)
        }
        canvas.restore()
    }

    private fun stroke(canvas: Canvas, s: Shape, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s.width
        paint.color = color
        canvas.drawPath(s.path, paint)
    }
}
