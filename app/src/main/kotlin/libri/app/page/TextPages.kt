package libri.app.page

import android.graphics.Canvas
import android.graphics.PointF
import libri.app.ink.FootStrip
import libri.app.ink.PageLetters
import libri.app.kit.Strings
import libri.app.platform.AndroidPen
import libri.app.platform.Pictures
import libri.app.shell.CrashLog
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.io.BookError
import java.util.Locale

/**
 * Pages of a book of text: the glue between the engine's [Reader] and the [PageView], holding the three pages the reader
 * handed over and drawing each with the pen. Main thread only. The text area sits at [left], [top] in view px; display
 * lists are in CSS px and [scale] is view px per CSS px.
 */
class TextPages(private val reader: Reader, private val pen: AndroidPen, private val pictures: Pictures, private val host: Host) : PageSource, ReaderListener {
    override var listener: PageSource.Listener? = null
    override val inked: Boolean get() = true

    var left = 0f
    var top = 0f
    var scale = 1f

    private var before: Page? = null
    private var shown: Page? = null
    private var after: Page? = null

    val current: Page? get() = shown
    val next: Page? get() = after
    val previous: Page? get() = before

    override fun has(offset: Int): Boolean = when {
        offset > 0 -> after != null || reader.canNext
        offset < 0 -> before != null || reader.canPrevious
        else -> shown != null
    }

    override fun ready(offset: Int): Boolean = pageAt(offset) != null

    override fun scrolledHeight(offset: Int): Float = pageAt(offset)?.bottom?.takeIf { it > 0f }?.let { it * scale } ?: 0f

    override fun rowTops(offset: Int): FloatArray? = scaled(pageAt(offset)?.rowTops)

    override fun rowBottoms(offset: Int): FloatArray? = scaled(pageAt(offset)?.rowBottoms)

    private fun scaled(a: FloatArray?): FloatArray? = if (a == null || a.isEmpty()) null else FloatArray(a.size) { a[it] * scale }

    override fun draw(canvas: Canvas, offset: Int, textColor: Int): Boolean = drawPart(canvas, offset, textColor, AndroidPen.ALL)

    override fun drawText(canvas: Canvas, offset: Int, textColor: Int): Boolean = drawPart(canvas, offset, textColor, AndroidPen.TEXT)

    override fun drawPictures(canvas: Canvas, offset: Int, textColor: Int) { drawPart(canvas, offset, textColor, AndroidPen.PICTURES) }

    override fun opensEntry(offset: Int): Boolean = pageAt(offset)?.entryOpens == true

    override fun nextChapter(offset: Int): String? = pageAt(offset)?.let { host.chapterAfter(it) }

    override fun openNextChapter(offset: Int) {
        pageAt(offset)?.let { host.openChapterAfter(it) }
    }

    override fun endsChapter(offset: Int): Boolean {
        val p = pageAt(offset) ?: return false
        if (p.endsEntry) return true
        if (p.chapterPages > 0) return p.index == p.chapterPages - 1
        // Its chapter not counted yet: the next kept page tells.
        val n = (if (offset < 1) pageAt(offset + 1) else null) ?: return false
        return n.chapter != p.chapter
    }

    // A page not here yet is taken to have text; it is asked again when it comes.
    override fun hasText(offset: Int): Boolean = pageAt(offset)?.list?.let { it.glyphCount > 0 || it.ruleCount > 0 } ?: true

    override fun letters(offset: Int): PageLetters? = pageAt(offset)?.let { FootStrip.letters(it.list, left, top, scale) }

    /** From the chapter and first word, not the page number, which a page laid out before its chapter does not know yet. */
    override fun seed(offset: Int): Int = pageAt(offset)?.let { (it.chapter * 7919 + it.place.node) * 31 + it.place.offset } ?: offset

    private fun drawPart(canvas: Canvas, offset: Int, textColor: Int, part: Int): Boolean {
        val page = pageAt(offset) ?: return false
        // Pictures let go while the app was hidden: the three pages ask again, each drawn once more as its picture arrives.
        if (pictures.takeLost()) {
            before?.let { askPictures(it) }
            shown?.let { askPictures(it) }
            after?.let { askPictures(it) }
        }
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        pen.begin(canvas, textColor, page.chapter, part)
        try {
            page.list.draw(pen)
        } finally {
            pen.end()
            canvas.restore()
        }
        return true
    }

    override fun turn(offset: Int) {
        if (offset > 0) {
            before = shown; shown = after; after = null
            reader.next()
        } else if (offset < 0) {
            after = shown; shown = before; before = null
            reader.previous()
        }
        if (offset != 0) CrashLog.step("turn ${if (offset > 0) "on" else "back"}: now ${tag(shown)} (before ${tag(before)}, after ${tag(after)})")
        if (offset != 0 && shown == null) CrashLog.step(if (offset > 0) "turned forward onto a page not made yet" else "turned back onto a page not made yet")
        shown?.let { host.onPage(it, turn = true) }
    }

    /** A page as "chapter/page" for the crash log; numbers only, never the book's text. */
    private fun tag(p: Page?): String = if (p == null) "-" else "${p.chapter}/${p.index}" + (if (p.list.glyphCount == 0 && p.list.pictureCount == 0) " (empty)" else "")

    /** A hash of a page's glyph count and positions for the log, so a relaid page shows a new mark. Not the book's words. */
    private fun look(p: Page): String {
        val l = p.list
        var sum = 0L
        for (g in 0 until l.glyphCount) sum = sum * 31 + (l.glyphPositions[g * 2] * 4f).toLong() + (l.glyphPositions[g * 2 + 1] * 4f).toLong() * 7
        return "${l.glyphCount}g ${(sum and 0xFFFFF).toString(16)}"
    }

    override fun size(width: Int, height: Int) = host.onSize(width, height)

    override fun onPages(previous: Page?, current: Page, next: Page?) {
        // The reader hands pages again after every turn: a page that draws the same is not recorded again, unless relaid().
        val b = before; val s = shown; val a = after
        before = previous; shown = current; after = next
        val fresh = relaidAll
        relaidAll = false
        val changed = fresh || !same(b, previous) || !same(s, current) || !same(a, next)
        if (changed) CrashLog.step("pages: ${tag(current)} (before ${tag(previous)}, after ${tag(next)}), set ${look(current)}" +
            (if (s != null && !fresh && same(s, current)) ", shown page kept" else ""))
        if (fresh || !same(b, previous)) listener?.onReady(-1)
        if (fresh || !same(s, current)) listener?.onReady(0)
        if (fresh || !same(a, next)) listener?.onReady(1)
        for (p in arrayOf(previous, current, next)) if (p != null) askPictures(p)
        if (current.list.glyphCount == 0 && current.list.pictureCount == 0 && current.list.ruleCount == 0)
            CrashLog.step("page with no glyphs and no pictures shown")
        host.onPage(current)
    }

    /** Whether the shown page has pictures and no words (a cover, a plate). */
    val wordless: Boolean get() = shown?.list?.let { it.glyphCount == 0 && it.pictureCount > 0 } ?: false

    /** The picture under view point (x, y), as its chapter and node; null for none. */
    fun pictureAt(x: Float, y: Float): Pair<Int, Int>? {
        val page = shown ?: return null
        val list = page.list
        val px = (x - left) / scale
        val py = (y - top - scrolled) / scale
        for (i in 0 until list.pictureCount) {
            val r = list.pictureRect
            if (px >= r[i * 4] && px <= r[i * 4 + 2] && py >= r[i * 4 + 1] && py <= r[i * 4 + 3]) return page.chapter to list.pictureNode[i]
        }
        return null
    }

    /** The text area's right edge in view px (TalkBack's boxes span the text's width). */
    var right = 0f

    override fun speakable(width: Int, height: Int, done: (List<Spoken>) -> Unit) {
        val page = shown ?: return
        val r = if (right > left) right else width - left
        reader.piecesOf(page) { pieces ->
            if (shown !== page) return@piecesOf
            done(pieces.map { Spoken(it.text, left, top + it.top * scale, r, top + it.bottom * scale, linkIn(page.links, it.top, it.bottom)) })
        }
    }

    /** The middle, in view px, of the first of the links (four page px each) standing between two heights of the page; null for none. */
    private fun linkIn(links: FloatArray, from: Float, to: Float): PointF? {
        for (i in 0 until links.size / 4) {
            val y = (links[i * 4 + 1] + links[i * 4 + 3]) / 2
            if (y >= from && y <= to) return PointF(left + (links[i * 4] + links[i * 4 + 2]) / 2 * scale, top + y * scale)
        }
        return null
    }

    override fun pageLabel(): String = shown?.let { Strings.Speak.page(it.number, it.of) } ?: ""

    override fun onIndexed(known: Int, total: Int) = host.onPageNumbers(known >= total)

    /** Logs the size only, no name. */
    override fun onChapterTooLarge(bytes: Long) = CrashLog.step("a chapter of %,d bytes ran out of memory as it was laid out: passed over".format(Locale.US, bytes))

    override fun onError(error: BookError) = host.onError(error)

    /** A new layout is coming: its pages are each drawn afresh, even one that looks the [same]. */
    fun relaid() { relaidAll = true }
    private var relaidAll = false

    /** How far scrolled text has moved the shown page, in px, for finding what is under a finger. */
    var scrolled = 0f

    /**
     * Whether two pages draw the same: chapter, number, first word and counts of glyphs, pictures and rules. The number is
     * not compared while either chapter is uncounted (Reader's quick page at opening, its number a guess).
     */
    private fun same(a: Page?, b: Page?): Boolean =
        if (a == null || b == null) a === b
        else a.chapter == b.chapter && (a.index == b.index || a.chapterPages < 0 || b.chapterPages < 0) && a.place == b.place &&
            a.list.glyphCount == b.list.glyphCount && a.list.pictureCount == b.list.pictureCount && a.list.ruleCount == b.list.ruleCount

    private fun pageAt(offset: Int): Page? = when {
        offset > 0 -> after
        offset < 0 -> before
        else -> shown
    }

    /** Asks for the page's undecoded pictures at their shown size. */
    private fun askPictures(page: Page) {
        val list = page.list
        for (i in 0 until list.pictureCount) {
            val node = list.pictureNode[i]
            if (pictures.ready(page.chapter, node) != null) continue
            val w = ((list.pictureRect[i * 4 + 2] - list.pictureRect[i * 4]) * scale).toInt().coerceAtLeast(1)
            val h = ((list.pictureRect[i * 4 + 3] - list.pictureRect[i * 4 + 1]) * scale).toInt().coerceAtLeast(1)
            val chapter = page.chapter
            pictures.want(chapter, node, w, h, { reader.session.pictureBytes(chapter, node) }) { redrawWith(chapter) }
        }
    }

    private fun redrawWith(chapter: Int) {
        for (o in -1..1) if (pageAt(o)?.chapter == chapter) listener?.onPicture(o)
    }

    /** What the reading screen is told. */
    interface Host {
        /** `turn`: turned to, else handed over by the reader (gone to, or laid out anew). */
        fun onPage(page: Page, turn: Boolean = false)
        fun onPageNumbers(ready: Boolean)
        fun onError(error: BookError)
        /** The page view's size in px: the screen works out the text area and lays out for it. */
        fun onSize(width: Int, height: Int)
        /** Null at the book's end. */
        fun chapterAfter(page: Page): String?
        fun openChapterAfter(page: Page)
    }
}
