package libri.app.page

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import libri.core.reader.HighlightLine

/** One highlight on a page of pictures: its boxes as page fractions, its ARGB color, and its line (E-ink by day) or null. */
class PageLight(@JvmField val boxes: FloatArray, @JvmField val color: Int, @JvmField val line: HighlightLine?)

/**
 * What is drawn over a page picture: a search's find, and a PDF's highlights and selection. `dst` is the rectangle of the
 * page just drawn, set by PicturePages before each draw. Main thread.
 */
internal class PictureMarks(private val pages: PicturePages, private val dst: RectF, private val density: Float) {

    // ---- a search's find, outlined ----

    var foundPage = -1
    /** Fractions of the page: left, top, right, bottom each. */
    private var foundBoxes = FloatArray(0)
    private val foundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val foundRect = RectF()

    /** Outlines a find on page `i` until [clearFound], a turn or another jump, moving it into view. */
    fun outlineFound(i: Int, boxes: FloatArray, color: Int) {
        foundPage = i
        foundBoxes = boxes
        foundPaint.color = color
        pages.reveal(i, boxes)
        pages.listener?.onReady(0)
    }

    fun clearFound() {
        if (foundPage < 0) return
        foundPage = -1
        pages.listener?.onReady(0)
    }

    /** A little wider than the words, as the text reader outlines them. */
    fun drawFound(canvas: Canvas) {
        val pad = 1.5f * density
        val b = foundBoxes
        for (k in 0 until b.size / 4) {
            foundRect.set(dst.left + b[k * 4] * dst.width() - pad, dst.top + b[k * 4 + 1] * dst.height(), dst.left + b[k * 4 + 2] * dst.width() + pad,
                dst.top + b[k * 4 + 3] * dst.height())
            canvas.drawRect(foundRect, foundPaint)
        }
    }

    // ---- highlights (a PDF's) ----

    /**
     * Per page: each highlight's boxes as page fractions and its color, drawn as MarkerStroke (multiplied by day); with a
     * line (E-ink by day), a flat band and that line in [lineInk] (MarkerLines).
     */
    private var lights: Map<Int, List<PageLight>> = emptyMap()
    private var lineInk = 0
    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lightBand = Path()
    private val lightPools = Path()
    private val lightRects = FloatArray(64)
    private val lightLines by lazy { MarkerLines(density) }

    fun highlights(byPage: Map<Int, List<PageLight>>, ink: Int) {
        lights = byPage
        lineInk = ink
        pages.listener?.onReady(0)
    }

    fun drawHighlights(canvas: Canvas, page: Int) {
        val list = lights[page] ?: return
        lightPaint.blendMode = if (pages.night) null else BlendMode.MULTIPLY
        for (light in list) {
            val boxes = light.boxes
            val color = light.color
            val n = boxes.size / 4
            val rects = if (n * 4 <= lightRects.size) lightRects else FloatArray(n * 4)
            for (k in 0 until n) {
                rects[k * 4] = dst.left + boxes[k * 4] * dst.width()
                rects[k * 4 + 1] = dst.top + boxes[k * 4 + 1] * dst.height()
                rects[k * 4 + 2] = dst.left + boxes[k * 4 + 2] * dst.width()
                rects[k * 4 + 3] = dst.top + boxes[k * 4 + 3] * dst.height()
            }
            val lines = MarkerStroke.lines(rects, 0, n, density)
            val kind = light.line
            if (kind != null) {
                lightPaint.color = color
                for (k in 0 until lines.size / 4) lightLines.line(canvas, lines[k * 4], lines[k * 4 + 1], lines[k * 4 + 2], lines[k * 4 + 3], lightPaint, kind, lineInk)
                continue
            }
            for (k in 0 until lines.size / 4) {
                lightBand.reset()
                lightPools.reset()
                MarkerStroke.line(lines[k * 4], lines[k * 4 + 1], lines[k * 4 + 2], lines[k * 4 + 3], density, lightBand, lightPools)
                lightPaint.color = color
                canvas.drawPath(lightBand, lightPaint)
                lightPaint.color = (color and 0x00FFFFFF) or ((((color ushr 24) * 0.14f).toInt()) shl 24)
                canvas.drawPath(lightPools, lightPaint)
            }
        }
    }

    /** The highlight under a view point: its index in its page's list, and the page; null for none. */
    fun highlightAt(x: Float, y: Float): Pair<Int, Int>? {
        val (page, fx, fy) = pages.pointOnPage(x, y) ?: return null
        val list = lights[page] ?: return null
        val reach = 0.006f
        list.forEachIndexed { i, light ->
            val boxes = light.boxes
            for (k in 0 until boxes.size / 4) {
                if (fx >= boxes[k * 4] - reach && fx <= boxes[k * 4 + 2] + reach && fy >= boxes[k * 4 + 1] - reach && fy <= boxes[k * 4 + 3] + reach) return i to page
            }
        }
        return null
    }

    // ---- selected words (a PDF's) ----

    var selectedPage = -1
        private set
    private var selectedBoxes = FloatArray(0)
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectedPath = Path()
    private val selectedRow = Path()

    /** Words selected on page `i` (boxes as page fractions), washed in `color`. */
    fun select(i: Int, boxes: FloatArray, color: Int) {
        selectedPage = i
        selectedBoxes = boxes
        selectedPaint.color = color
        pages.listener?.onReady(0)
    }

    fun clearSelection() {
        if (selectedPage < 0) return
        selectedPage = -1
        pages.listener?.onReady(0)
    }

    /** The selection's box in the view now; null when none. */
    fun selectedBox(): FloatArray? = if (selectedPage < 0) null else pages.boxInView(selectedPage, selectedBoxes)

    /** The selection's page and boxes, for a highlight made of it; null when none. */
    fun selection(): Pair<Int, FloatArray>? = if (selectedPage < 0) null else selectedPage to selectedBoxes

    /** One blended shape under the words, as the text reader's selection (Selection.kt). */
    fun drawSelected(canvas: Canvas) {
        val b = selectedBoxes
        selectedPath.reset()
        for (k in 0 until b.size / 4) {
            selectedRow.reset()
            selectedRow.addRect(dst.left + b[k * 4] * dst.width(), dst.top + b[k * 4 + 1] * dst.height(), dst.left + b[k * 4 + 2] * dst.width(),
                dst.top + b[k * 4 + 3] * dst.height(), Path.Direction.CW)
            selectedPath.op(selectedRow, Path.Op.UNION)
        }
        selectedPaint.blendMode = if (pages.night) BlendMode.SCREEN else BlendMode.MULTIPLY
        canvas.drawPath(selectedPath, selectedPaint)
        pages.onSelectionDrawn?.invoke()
    }
}
