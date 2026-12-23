package libri.app.page

import android.graphics.Canvas
import android.graphics.Color
import libri.app.shell.CrashLog

/* How a PageView records its kept pages' layers (marks, pictures, clean or inked text) and draws them each frame. */

/** A software canvas (a screenshot of the view): the shown page drawn directly, flat and clean, nothing kept. */
internal fun PageView.drawSoftware(canvas: Canvas) {
    canvas.drawColor(if (flat) flatColor else paper.page)
    canvas.save()
    canvas.translate(shift, 0f)
    drawMarks(canvas, 0)
    source?.draw(canvas, 0, previewText ?: textColor)
    canvas.restore()
}

internal fun PageView.drawPage(canvas: Canvas, offset: Int, x: Float, alpha: Float, y: Float = 0f) {
    // In a turn from scrolled text the page moving away is what the text showed, not the shown page.
    val shown = shownNow
    if (offset == 0 && scrollTurn != 0 && shown != null && shown.hasDisplayList()) {
        shown.translationX = x
        shown.translationY = 0f
        shown.alpha = alpha
        canvas.drawRenderNode(shown)
        return
    }
    val s = slots[offset + 1]
    val n = s.node
    // Android's renderer frees the layers of a node left out of a frame while it still counts as recorded, so it would
    // show bare paper when turned to. A page not in the last frame, or whose recording is gone, is recorded again.
    val outOfTree = s.drawnAt != frame - 1 && s.drawnAt != frame
    if (outOfTree || !n.hasDisplayList()) {
        s.recorded = false
        s.inkOf = null
        if (s.fadeFrom != 0L) { s.fadeFrom = 0L; s.showedClean = false; s.ink.alpha = 1f }
    }
    // KeptPage.heldBack: a held-back recording is stale once the page moves or the hold ends.
    val waiting = offset == 0 && s.swapUntil != 0L && n.hasDisplayList() && n.width == width && n.height == height
    if (!waiting && (!s.recorded || n.width != width || n.height != height || (s.heldBack && (offset != 0 || !held())))) record(offset)
    s.drawnAt = frame
    // After a turn from scrolled text, the next page comes in up by its landing, its lines above the text area hidden.
    val landing = if (offset == 1 && scrollTurn > 0) scrollLanding else 0f
    if (landing > 0f) { canvas.save(); scroll.clipLanding(canvas, landing, width.toFloat()) }
    n.translationX = x
    n.translationY = y - landing
    n.alpha = alpha
    canvas.drawRenderNode(n)
    if (landing > 0f) canvas.restore()
}

private fun PageView.record(offset: Int) {
    val s = slots[offset + 1]
    val n = s.node
    n.setPosition(0, 0, width, height)
    val src = source
    val key = inkKey(s)
    if (inking && !inkWaits && src != null && s.inkedFor != key && s.asked != key && !s.failed) inkPage(offset, s, key)
    s.heldBack = false
    val c = n.beginRecording(width, height)
    try {
        drawMarks(c, offset)
        // A page not ready records its marks alone; onReady records it again.
        if (src != null) {
            if (!inking) {
                // A text color being slid shows at the ink's strength, as the inked text will.
                val preview = previewText?.let { if (!flat && ink.params != null && src.inked) withAlpha(it, ink.params?.opacity ?: 1f) else it }
                val drawn = src.draw(c, offset, preview ?: textColor)
                if (!drawn && offset == 0 && src.has(0)) CrashLog.step("shown page drew nothing (plain)")
            } else {
                src.drawPictures(c, offset, withAlpha(textColor, ink.params?.opacity ?: 1f))
                drawInked(c, offset, s, key)
            }
        }
    } finally {
        n.endRecording()
    }
    s.recorded = true
}

/**
 * An inked page's text: its inked picture (or a stand-in) over the clean text while the ink fades in. Before the
 * picture comes: nothing while the shown page is held, then clean text at the ink's strength (for good if inking failed).
 */
private fun PageView.drawInked(c: Canvas, offset: Int, s: KeptPage, key: String) {
    val picture = s.inked
    if (picture != null && (s.inkedFor == key || s.standIn)) {
        if (s.inkOf !== picture) {
            s.ink.setPosition(0, 0, width, height)
            val ic = s.ink.beginRecording(width, height)
            try { ic.drawBitmap(picture, 0f, 0f, null) } finally { s.ink.endRecording() }
            s.inkOf = picture
        }
        if (s.fadeFrom == 0L) s.ink.alpha = 1f
        c.drawRenderNode(s.ink)
        if (s.fadeFrom != 0L) c.drawRenderNode(s.clean)
        return
    }
    s.fadeFrom = 0L
    if (offset == 0 && !s.failed && held()) { s.showedClean = false; s.heldBack = true; return }
    s.clean.setPosition(0, 0, width, height)
    val cc = s.clean.beginRecording(width, height)
    val drawn = try { source?.drawText(cc, offset, withAlpha(textColor, ink.params?.opacity ?: 1f)) == true } finally { s.clean.endRecording() }
    s.clean.alpha = 1f
    if (drawn) c.drawRenderNode(s.clean)
    else if (offset == 0 && source?.has(0) == true) CrashLog.step("shown page drew no text")
    s.showedClean = drawn
    if (drawn) s.cleanSeed = source?.seed(offset) ?: offset
}

internal fun PageView.withAlpha(color: Int, alpha: Float): Int = (Math.round(Color.alpha(color) * alpha.coerceIn(0f, 1f)) shl 24) or (color and 0xFFFFFF)

internal fun PageView.drawMarks(c: Canvas, offset: Int) {
    val s = slots[offset + 1]
    val rects = s.rects
    val colors = s.colors
    val kinds = s.lines
    val d = resources.displayMetrics.density
    // Each highlight (a run of rectangles of one color) as MarkerStroke lines: its band, then its deeper ends; with
    // E-ink by day a flat band and its line.
    val n = minOf(colors.size, rects.size / 4)
    var i = 0
    while (i < n) {
        var j = i + 1
        while (j < n && colors[j] == colors[i]) j++
        val lines = MarkerStroke.lines(rects, i, j, d)
        val kind = kinds?.getOrNull(i)
        if (kind != null) {
            markPaint.color = colors[i]
            for (k in 0 until lines.size / 4) markLines.line(c, lines[k * 4], lines[k * 4 + 1], lines[k * 4 + 2], lines[k * 4 + 3], markPaint, kind, textColor)
            i = j
            continue
        }
        for (k in 0 until lines.size / 4) {
            band.reset()
            pools.reset()
            MarkerStroke.line(lines[k * 4], lines[k * 4 + 1], lines[k * 4 + 2], lines[k * 4 + 3], d, band, pools, snug = marksOnDark)
            markPaint.color = colors[i]
            c.drawPath(band, markPaint)
            markPaint.color = withAlpha(colors[i], POOL)
            c.drawPath(pools, markPaint)
        }
        i = j
    }
    if (offset != 0 || outlineRects.size < 4) return
    outlinePaint.color = outlineColor
    outlinePaint.strokeWidth = (if (outlineUnder) PageView.LINE_THICK else 2f) * d
    val pad = 1.5f * d
    for (i in 0 until outlineRects.size / 4) {
        if (outlineUnder) {
            c.drawLine(outlineRects[i * 4], outlineRects[i * 4 + 3], outlineRects[i * 4 + 2], outlineRects[i * 4 + 3], outlinePaint)
            continue
        }
        c.drawRect(outlineRects[i * 4] - pad, outlineRects[i * 4 + 1], outlineRects[i * 4 + 2] + pad, outlineRects[i * 4 + 3], outlinePaint)
    }
}

/** Alpha of the highlighter's deeper ends relative to its band. */
private const val POOL = 0.14f
