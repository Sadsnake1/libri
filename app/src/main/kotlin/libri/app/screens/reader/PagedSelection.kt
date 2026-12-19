package libri.app.screens.reader

import android.content.Context
import android.os.SystemClock
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.page.PageLight
import libri.app.page.SelectionLayer
import libri.app.platform.Translation
import libri.app.screens.stats.QuoteShare
import libri.core.model.Highlight
import libri.core.reader.PdfMark
import libri.core.reader.STILL_SELECTION_MS
import libri.core.reader.drawSelectionNow
import libri.core.reader.highlightLine
import libri.core.reader.wordsIn
import java.net.URLEncoder

/** A PDF's selection by long press, with handles and the selection bar, and its highlights drawn on the pages. */
internal class PagedSelection(private val screen: PagedScreen) {
    /** The words selected; the long press's page and point (fractions of the page). */
    var picked: String? = null
        private set
    private var pickPage = -1
    private var pickX = 0f
    private var pickY = 0f
    /** A selection asked of the renderer and not back yet, and the finger's last point meanwhile (fractions of the page). */
    private var picking = false
    private var pickNext: FloatArray? = null
    /** The finger left while an answer was still coming: the bar opens with the last one. */
    private var barAfter = false
    private var selectBar: SelectionBar? = null
    /** ML Kit's translators, made when Translate is first tapped and let go when the book closes. */
    private var translation: Translation? = null
    private val translator: TranslatePanel by lazy {
        TranslatePanel(screen.app, { translation ?: Translation(screen.app).also { translation = it } }, screen.book.id) { screen.book.language }
    }

    private lateinit var handles: SelectionLayer
    /** The handles' rectangles last shown (view px), so a redraw with the words in place moves nothing. */
    private var handleRects = FloatArray(0)
    /** A handle is being dragged: the other end is the fixed point (pickX, pickY). */
    private var dragging = false

    /** With E-ink on: a handle or the held finger moves, so answers are drawn as drawSelectionNow says. */
    private var moving = false
    /** With E-ink on: when the words were last drawn, and how many they were then. */
    private var drawnAt = 0L
    private var drawnWords = 0
    /** With E-ink on: the newest answer, not drawn yet. */
    private var undrawn: Undrawn? = null

    private class Undrawn(val page: Int, val boxes: FloatArray, val wash: Int, val words: Int)

    /** The page draws the wash, so the layer is washless. */
    fun makeHandles(context: Context): SelectionLayer {
        handles = SelectionLayer(context, handleListener).apply { washless = true }
        return handles
    }

    /** None when there is no selection or its page is off screen. */
    fun placeHandles() {
        if (!::handles.isInitialized) return
        val p = screen.pages
        val sel = p?.selection()
        val rects = if (sel == null) null else p.boxesInView(sel.first, sel.second)
        if (rects == null || rects.size < 4) {
            if (handles.active) handles.clear()
            handleRects = FloatArray(0)
            return
        }
        if (handles.active && rects.contentEquals(handleRects)) return
        handleRects = rects
        handles.frame(0f, 0f, 1f)
        handles.pageDark(p?.night == true)
        handles.show(rects)
    }

    private val handleListener = object : SelectionLayer.Listener {
        override fun onHandle(start: Boolean, x: Float, y: Float) {
            val p = screen.pages ?: return
            val (page, boxes) = p.selection() ?: return
            if (!dragging) {
                // The end not held stays: a point just inside its first or last letter.
                dragging = true
                selectBar?.close(false)
                selectBar = null
                val k = if (start) boxes.size - 4 else 0
                val w = boxes[k + 2] - boxes[k]
                val inset = minOf(0.004f, w / 4)
                pickPage = page
                pickX = if (start) boxes[k + 2] - inset else boxes[k] + inset
                pickY = (boxes[k + 1] + boxes[k + 3]) / 2
                // With E-ink on the drag's start counts as the words' last drawing (the bar goes in its paint).
                if (Tokens.still) { moving = true; drawnAt = SystemClock.uptimeMillis(); drawnWords = wordsIn(picked ?: "") }
            }
            val (i, fx, fy) = p.pointOnPage(x, y) ?: return
            if (i != pickPage) return
            selectTo(fx, fy)
        }

        override fun onSettled() {
            dragging = false
            // With E-ink on the layer drew nothing as the handle was let go: drawn here, with the last words.
            if (Tokens.still) { lifted(); handles.invalidate() }
            if (picked != null && !picking) openSelectionBar()
            else if (picking) barAfter = true
        }
    }

    /** Selects the word under the finger (none on a scanned page). */
    fun onLongPress(x: Float, y: Float) {
        if (screen.bars.shown || screen.doc == null) return
        val (i, fx, fy) = screen.pages?.pointOnPage(x, y) ?: return
        clearSelection()
        pickPage = i
        pickX = fx
        pickY = fy
        selectTo(fx, fy)
    }

    fun onLongPressMove(x: Float, y: Float) {
        if (pickPage < 0) return
        val (i, fx, fy) = screen.pages?.pointOnPage(x, y) ?: return
        if (i != pickPage) return
        // With E-ink on the held finger's words are drawn as drawSelectionNow says, from the held word's drawing on.
        if (Tokens.still) moving = true
        selectTo(fx, fy)
    }

    fun onLongPressUp() {
        if (Tokens.still) lifted()
        if (picked != null && !picking) openSelectionBar()
        else if (picking) barAfter = true
    }

    /** Asks the renderer for the words from the long press to (fx, fy); one question at a time, the newest point next. */
    private fun selectTo(fx: Float, fy: Float) {
        val d = screen.doc ?: return
        if (picking) { pickNext = floatArrayOf(fx, fy); return }
        picking = true
        val i = pickPage
        val x0 = pickX
        val y0 = pickY
        screen.app.threads.reading {
            // A page whose words the renderer cannot give selects nothing.
            val got = runCatching {
                val size = d.size(i)
                d.select(i, x0 * size[0], y0 * size[1], fx * size[0], fy * size[1])?.let { it to size }
            }.getOrNull()
            screen.app.threads.main {
                picking = false
                if (screen.closed || i != pickPage) return@main
                if (got != null) {
                    val (m, size) = got
                    val b = m.boxes
                    val fractions = FloatArray(b.size) { k -> b[k] / size[k % 2] }
                    val p = screen.pages ?: return@main
                    val wash = if (p.night) SelectionLayer.WASH_NIGHT else SelectionLayer.WASH_DAY
                    if (Tokens.still) undrawn = Undrawn(i, fractions, wash, wordsIn(m.text)) else p.select(i, fractions, wash)
                    picked = m.text
                }
                val next = pickNext
                pickNext = null
                // With E-ink on: while the finger moves, as drawSelectionNow says; else at once, unless a later point is
                // asked next (its answer is the one drawn).
                if (Tokens.still) { if (moving) drawWhenDue() else if (next == null) drawUndrawn() }
                if (next != null) selectTo(next[0], next[1])
                else if (barAfter) { barAfter = false; if (picked != null) openSelectionBar() }
            }
        }
    }

    /** With E-ink on, the newest answer drawn now if drawSelectionNow says so, else when its time comes. */
    private fun drawWhenDue() {
        val u = undrawn ?: return
        val now = SystemClock.uptimeMillis()
        if (drawSelectionNow(drawnAt, now, u.words != drawnWords)) drawUndrawn()
        else if (u.words != drawnWords) {
            screen.root.removeCallbacks(drawDue)
            screen.root.postDelayed(drawDue, drawnAt + STILL_SELECTION_MS - now)
        }
    }

    private val drawDue = Runnable { if (moving) drawWhenDue() }

    /** With E-ink on, the newest answer drawn. */
    private fun drawUndrawn() {
        val u = undrawn ?: return
        undrawn = null
        screen.root.removeCallbacks(drawDue)
        if (u.page != pickPage) return
        screen.pages?.select(u.page, u.boxes, u.wash)
        drawnAt = SystemClock.uptimeMillis()
        drawnWords = u.words
    }

    /** With E-ink on, the finger lifted: the last answer is drawn now, or as it comes. */
    private fun lifted() {
        moving = false
        if (!picking) drawUndrawn()
    }

    /** Each PDF highlight's boxes to its page, in its color; with E-ink on by day, with its line in the ink. */
    fun pushHighlights() {
        val p = screen.pages ?: return
        if (!screen.isPdf) return
        val alpha = ((if (p.night) 0.42 else 0.5) * 255).toInt()
        val lined = Tokens.still && !p.night
        val byPage = HashMap<Int, MutableList<PageLight>>()
        for (h in screen.marks.highlights) {
            val page = PdfMark.pageOf(h.cfi)
            val boxes = PdfMark.boxesOf(h.cfi)
            if (page < 0 || boxes.isEmpty()) continue
            val c = highlightColor(h.color)
            byPage.getOrPut(page) { ArrayList() } += PageLight(boxes, (alpha shl 24) or (c and 0x00FFFFFF), if (lined) highlightLine(h.color) else null)
        }
        p.highlights(byPage, screen.app.palette.ink)
    }

    /** A tapped highlight's own bar, to recolor or remove it. */
    fun openHighlight(h: Highlight) {
        val page = PdfMark.pageOf(h.cfi)
        val box = screen.pages?.boxInView(page, PdfMark.boxesOf(h.cfi)) ?: return
        openSelectionBar(h.text, box, h)
    }

    private fun openSelectionBar() {
        val text = picked ?: return
        val box = screen.pages?.selectedBox() ?: return
        openSelectionBar(text, box, null)
    }

    private fun openSelectionBar(text: String, box: FloatArray, highlight: Highlight?) {
        selectBar?.close(false)
        val b = SelectionBar(screen.root.context, text, highlight?.color, SelectionBar.Options(
            onCopy = { words -> TranslatePanel.copyText(screen.root.context, words).also { if (!it) screen.host.toast(Strings.Marks.NOT_COPIED) } },
            onSearch = { words ->
                if (!screen.app.platform.system.openLink("https://www.google.com/search?q=" + URLEncoder.encode(words, "UTF-8"))) screen.host.toast(Strings.Marks.LINK_NOT_OPENED)
            },
            onShare = { QuoteShare.open(screen.host, text, screen.book.title, screen.book.author) },
            onHighlight = { color ->
                if (highlight != null) screen.marks.recolor(highlight, color)
                else {
                    val (page, boxes) = screen.pages?.selection() ?: return@Options
                    screen.marks.addHighlight(PdfMark.place(page, boxes), text, color, screen.chapterOf(page), screen.shareOf(page))
                    clearSelection()
                }
            },
            onRemove = { highlight?.let { screen.marks.removeHighlight(it.id) } },
            onDefine = { word -> screen.host.sheets.show(DictionarySheet(ReaderSelection.Dictionaries.lookup(screen.app), word, screen.book.language)) },
            lookup = if (screen.app.settings.lookUpWords) ReaderSelection.Dictionaries.lookup(screen.app) else null,
            language = screen.book.language,
            translator = translator,
            onClose = { dismissed ->
                selectBar = null
                if (dismissed) clearSelection()
            },
            safe = { intArrayOf(screen.insets[0], screen.insets[1]) },
        ))
        selectBar = b
        screen.root.addView(b, b.params())
        // Clear of the handles when there are any (a highlight's bar has none).
        val withHandles = highlight == null && ::handles.isInitialized && handles.active
        val reach = if (withHandles) handles.handleRoom() else 0f
        val flipped = withHandles && handles.handlesOver(box[3])
        b.anchor(SelectionBar.Words(box[0], box[1], box[2], box[3], if (flipped) 0f else reach, if (flipped) reach else 0f))
        b.start()
    }

    fun clearSelection() {
        picked = null
        pickPage = -1
        pickNext = null
        barAfter = false
        dragging = false
        moving = false
        undrawn = null
        drawnWords = 0
        screen.pages?.clearSelection()
        if (::handles.isInitialized) handles.clear()
        handleRects = FloatArray(0)
        val b = selectBar
        selectBar = null
        b?.close(false)
    }

    fun close() {
        selectBar?.close(false)
        // A translation under way stops before its translators go, or it could answer into a closed screen.
        translator.cancel()
        translation?.close()
        translation = null
    }
}
