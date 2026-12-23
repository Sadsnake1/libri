package libri.app.screens.reader

import android.graphics.Color
import android.os.SystemClock
import libri.app.kit.Tokens
import libri.app.page.PageView
import libri.app.page.TextPages
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.model.Bookmark
import libri.core.model.Highlight
import libri.core.reader.Annotations
import libri.core.reader.HighlightLine
import libri.core.reader.bookmarkOnPage
import libri.core.reader.highlightLine
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.TextBook
import libri.engine.place.Cfi

/**
 * A book's bookmarks and highlights while it is read, stored on the database thread. Highlights are drawn on the three
 * kept pages, so a turned-to page shows its own at once; each page's rectangles are asked of the engine once and kept
 * until the highlights or the layout change. Also the search's outline. A failed write calls `notSaved`. Main thread.
 */
class ReaderMarks(private val app: App, bookId: String, private val view: PageView, private val notSaved: () -> Unit) {
    private val annotations = Annotations(app.platform.storage, bookId)
    private var reader: Reader? = null
    private var pages: TextPages? = null
    private var book: TextBook? = null

    var bookmarks: List<Bookmark> = emptyList()
        private set
    var highlights: List<Highlight> = emptyList()
        private set
    /** Each highlight's chapter, by its id; -1 when its CFI names no chapter of this book. */
    private var chapterOf: Map<String, Int> = emptyMap()

    var onChanged: (() -> Unit)? = null

    /** Before, shown, after. */
    private val kept = arrayOfNulls<Page>(3)
    /** The highlights' rectangles on a page, in page px, by the page's key; empty for a page with none. */
    private val known = HashMap<Long, List<Pair<Highlight, FloatArray>>>()
    private val asking = HashSet<Long>()
    /** Raised when the highlights or the layout change: answers asked before are dropped. */
    private var generation = 0
    private var dark = false
    /** E-ink, as the marks were last pushed: by day each highlight is a flat band with its line (highlightLine). */
    private var still = false
    private var outlineColor = Color.BLACK
    private var outlineRun = 0
    /**
     * The range outlined (a search's find) or underlined (a jump's sentence), looked for on the page shown and again when
     * new pages come. `outlineEnds` is 0 until it is first drawn.
     */
    private var outlining: String? = null
    private var outlineUnder = false
    private var outlineAsked = 0L
    private var outlineEnds = 0L

    fun attach(reader: Reader, pages: TextPages, book: TextBook) {
        this.reader = reader
        this.pages = pages
        this.book = book
        load()
    }

    /**
     * On a dark page highlights are laid on fainter, so light words read on them; the outline takes the text color. With
     * E-ink on by day each has its line.
     */
    fun look(dark: Boolean, textColor: Int) {
        view.marksOnDark = dark
        if (dark == this.dark && textColor == outlineColor && Tokens.still == still) return
        this.dark = dark
        still = Tokens.still
        outlineColor = textColor
        for (o in -1..1) push(o)
    }

    // ---- reading and writing ----

    private fun load(done: (() -> Unit)? = null) {
        val b = book
        app.threads.load({
            // Not read: the page keeps the marks it shows, and `done` still runs (a save waits on it).
            runCatching {
                val marks = annotations.bookmarks()
                val lights = annotations.highlights()
                val chapters = HashMap<String, Int>()
                for (h in lights) chapters[h.id] = b?.let { bk -> Cfi.parse(h.cfi)?.let { Cfi.chapterOf(it, bk) } } ?: -1
                Triple(marks, lights, chapters)
            }.onFailure { e -> CrashLog.step("bookmarks and highlights not read (${e.javaClass.simpleName})") }
        }) { result ->
            result.onSuccess { (marks, lights, chapters) ->
                bookmarks = marks
                highlights = lights
                chapterOf = chapters
                redraw()
                onChanged?.invoke()
            }
            done?.invoke()
        }
    }

    private fun write(work: () -> Unit, done: (Boolean) -> Unit = {}) {
        app.threads.load({ runCatching(work).isSuccess }) { ok ->
            if (!ok) notSaved()
            load { done(ok) }
        }
    }

    /** A bookmark whose fraction lies between this page's and the next one's. */
    fun bookmarkHere(): Bookmark? {
        val page = kept[1] ?: return null
        return bookmarkOnPage(bookmarks, page.fraction, kept[2]?.fraction ?: page.fraction)
    }

    /** Every one, as another made at another type size would keep the page marked. */
    fun removeBookmarksHere(done: () -> Unit) {
        val page = kept[1] ?: return
        val end = kept[2]?.fraction ?: page.fraction
        val gone = ArrayList<String>()
        var left = bookmarks
        while (true) {
            val b = bookmarkOnPage(left, page.fraction, end) ?: break
            gone += b.id
            left = left.filter { it.id != b.id }
        }
        write({ for (id in gone) annotations.removeBookmark(id) }) { done() }
    }

    fun addBookmark(cfi: String, fraction: Double, chapter: String, excerpt: String, done: () -> Unit) {
        val now = System.currentTimeMillis()
        write({ annotations.addBookmark(cfi, fraction, chapter, excerpt, now) }) { done() }
    }

    fun removeBookmark(id: String) = write({ annotations.removeBookmark(id) })

    /** `done` gets it as saved, or null. */
    fun addHighlight(cfi: String, text: String, color: String, chapter: String, fraction: Double, done: (Highlight?) -> Unit) {
        val now = System.currentTimeMillis()
        var made: Highlight? = null
        write({ made = annotations.saveHighlight(cfi, text, color, chapter, fraction, now) }) { ok -> done(if (ok) made else null) }
    }

    fun recolor(h: Highlight, color: String, done: (Highlight?) -> Unit = {}) {
        var made: Highlight? = null
        write({ made = annotations.saveHighlight(h.cfi, h.text, color, h.chapter, h.fraction, h.created, h.id) }) { ok -> done(if (ok) made else null) }
    }

    fun removeHighlight(id: String) = write({ annotations.removeHighlight(id) })

    // ---- on the pages ----

    fun onPages(previous: Page?, current: Page, next: Page?) {
        kept[0] = previous; kept[1] = current; kept[2] = next
        for (o in -1..1) show(o)
        if (outlining != null) drawOutline()
    }

    /** After a turn the kept pages shift as PageView shifted their marks; the page beyond comes with [onPages]. */
    fun onShown(page: Page) {
        when {
            same(page, kept[2]) -> { kept[0] = kept[1]; kept[1] = kept[2]; kept[2] = null }
            same(page, kept[0]) -> { kept[2] = kept[1]; kept[1] = kept[0]; kept[0] = null }
            !same(page, kept[1]) -> { kept[0] = null; kept[1] = page; kept[2] = null; show(0) }
        }
    }

    /** A new layout is coming: every page's rectangles are asked for again. */
    fun relaid() {
        for (i in 0..2) kept[i] = null
        // The highlights on screen stay until the new pages come, so they do not blink as a setting changes.
        generation++
        known.clear()
        asking.clear()
    }

    /** The highlight under a view point and its words' box in view px; with the text scrolled, on the page under the point. */
    fun highlightAt(x: Float, y: Float, slop: Float): Pair<Highlight, FloatArray>? {
        val tp = pages ?: return null
        val at = view.scrolledPageAt(y)
        val page = kept[at + 1] ?: kept[1] ?: return null
        val top = tp.top + tp.scrolled + (if (kept[at + 1] != null) view.scrolledOffset(at) else 0f)
        val px = (x - tp.left) / tp.scale
        val py = (y - top) / tp.scale
        val reach = slop / tp.scale
        for ((h, r) in known[key(page)] ?: return null) {
            for (i in 0 until r.size / 4) {
                if (px >= r[i * 4] - reach && px <= r[i * 4 + 2] + reach && py >= r[i * 4 + 1] && py <= r[i * 4 + 3]) return h to box(r, top)
            }
        }
        return null
    }

    /** The box round rectangles `r` of a page whose text area's top stands at `y0` in the view. */
    private fun box(r: FloatArray, y0: Float): FloatArray {
        val tp = pages!!
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var rt = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until r.size / 4) {
            l = minOf(l, r[i * 4]); t = minOf(t, r[i * 4 + 1]); rt = maxOf(rt, r[i * 4 + 2]); b = maxOf(b, r[i * 4 + 3])
        }
        return floatArrayOf(tp.left + l * tp.scale, y0 + t * tp.scale, tp.left + rt * tp.scale, y0 + b * tp.scale)
    }

    /** A range CFI outlined, or underlined (`under`), on the page shown for [OUTLINE_MS] or until the next turn. */
    fun outline(cfi: String, under: Boolean) {
        outlining = cfi
        outlineUnder = under
        outlineAsked = SystemClock.uptimeMillis()
        outlineEnds = 0L
        drawOutline()
    }

    private fun drawOutline() {
        val cfi = outlining ?: return
        val now = SystemClock.uptimeMillis()
        // Not drawn in time, or its time up: dropped, so it never shows late.
        val late = if (outlineEnds == 0L) now - outlineAsked > OUTLINE_MS else now >= outlineEnds
        if (late) { outlining = null; return }
        val r = reader ?: return
        val page = kept[1] ?: return
        val run = ++outlineRun
        r.rectsOf(cfi, page, outlineUnder) { rects ->
            if (run != outlineRun || !same(page, kept[1])) return@rectsOf
            if (rects.isEmpty()) {
                // Gone to another page while it stood: it goes, as this asking has ended its own time.
                if (outlineEnds != 0L) { outlining = null; view.outline(EMPTY, outlineColor) }
                return@rectsOf
            }
            view.outline(toView(rects), outlineColor, outlineUnder)
            if (outlineEnds == 0L) outlineEnds = SystemClock.uptimeMillis() + OUTLINE_MS
            app.threads.later(maxOf(0L, outlineEnds - SystemClock.uptimeMillis())) {
                if (run == outlineRun) { outlining = null; view.outline(EMPTY, outlineColor) }
            }
        }
    }

    private fun redraw() {
        generation++
        known.clear()
        asking.clear()
        for (o in -1..1) show(o)
    }

    private fun show(offset: Int) {
        val page = kept[offset + 1]
        if (page == null) { view.marks(offset, EMPTY, NO_COLORS); return }
        val k = key(page)
        if (known.containsKey(k)) { push(offset); return }
        view.marks(offset, EMPTY, NO_COLORS)
        ask(page)
    }

    /** Asks for the rectangles of the page's chapter's highlights, all in one. */
    private fun ask(page: Page) {
        val r = reader ?: return
        val k = key(page)
        if (!asking.add(k)) return
        val mine = highlights.filter { chapterOf[it.id] == page.chapter }
        if (mine.isEmpty()) {
            asking.remove(k)
            known[k] = emptyList()
            pushPage(k)
            return
        }
        val gen = generation
        r.rectsOfAll(mine.map { it.cfi }, page) { rects ->
            if (gen != generation) return@rectsOfAll
            asking.remove(k)
            known[k] = mine.zip(rects).filter { it.second.isNotEmpty() }
            pushPage(k)
        }
    }

    private fun pushPage(k: Long) {
        for (o in -1..1) if (kept[o + 1]?.let { key(it) } == k) push(o)
    }

    private fun push(offset: Int) {
        val page = kept[offset + 1] ?: return
        val items = known[key(page)] ?: return
        var n = 0
        for ((_, r) in items) n += r.size / 4
        val rects = FloatArray(n * 4)
        val colors = IntArray(n)
        val lines = if (still && !dark) Array(n) { HighlightLine.SOLID } else null
        var at = 0
        val alpha = ((if (dark) NIGHT_STRENGTH else DAY_STRENGTH) * 255).toInt()
        for ((h, r) in items) {
            val c = highlightColor(h.color)
            val argb = (alpha shl 24) or (c and 0x00FFFFFF)
            val line = highlightLine(h.color)
            val v = toView(r)
            for (i in 0 until r.size / 4) {
                v.copyInto(rects, at * 4, i * 4, i * 4 + 4)
                lines?.set(at, line)
                colors[at++] = argb
            }
        }
        view.marks(offset, rects, colors, lines)
    }

    /** Page px to whole view px, so two rows that meet share their edge and none is laid on twice. */
    private fun toView(r: FloatArray): FloatArray {
        val tp = pages ?: return EMPTY
        val out = FloatArray(r.size)
        fun px(v: Float) = Math.round(v).toFloat()
        for (i in 0 until r.size / 4) {
            out[i * 4] = px(tp.left + r[i * 4] * tp.scale)
            out[i * 4 + 1] = px(tp.top + r[i * 4 + 1] * tp.scale)
            out[i * 4 + 2] = px(tp.left + r[i * 4 + 2] * tp.scale)
            out[i * 4 + 3] = px(tp.top + r[i * 4 + 3] * tp.scale)
        }
        return out
    }

    private fun key(p: Page): Long = (p.chapter.toLong() shl 32) or (p.index.toLong() and 0xFFFFFFFFL)

    private fun same(a: Page?, b: Page?): Boolean = a != null && b != null && a.chapter == b.chapter && a.index == b.index

    private companion object {
        val EMPTY = FloatArray(0)
        val NO_COLORS = IntArray(0)
        const val OUTLINE_MS = 4000L
        /** A highlight's alpha on a light page and on a dark one, where it stays darker than the light words. */
        const val DAY_STRENGTH = 0.5
        const val NIGHT_STRENGTH = 0.28
    }
}
