package libri.app.screens.reader

import libri.app.platform.PdfDoc
import libri.app.platform.PdfMatch
import libri.app.shell.Threads
import libri.engine.book.Reader
import libri.engine.book.SearchHit
import libri.engine.place.Cfi
import libri.engine.place.Fold
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * Search in a PDF with PdfRenderer.Page.searchText, on the reading thread where the renderer lives, a
 * few pages a turn so the pages being read are still drawn between turns. The renderer minds accents, so it is asked for the
 * words and then for each other spelling of them on the page ([Fold.spellings]), as a book's own search finds them. A find's place is `epubcfi(/6/N!/0:start)`;
 * its boxes are kept by that place for the outline. At most [Reader.SEARCH_LIMIT] finds are made; the rest are counted.
 * Main thread, but for the asking.
 */
class PdfSearch(private val doc: PdfDoc, private val threads: Threads, private val pageCount: Int) {
    private val run = AtomicInteger()
    /** Each find's boxes, as fractions of its page (left, top, right, bottom), by its place. Main thread. */
    private val boxes = HashMap<String, FloatArray>()

    /** From `from` (the page shown) to the end, then from the first page back to it, so near finds come first. */
    fun start(query: String, from: Int, hit: (SearchHit) -> Unit, done: (Int) -> Unit) {
        val id = run.incrementAndGet()
        boxes.clear()
        textUnread = false
        unreadPages = 0
        if (query.isBlank() || pageCount <= 0) { done(0); return }
        first = from.coerceIn(0, pageCount - 1)
        step(id, query, 0, 0, hit, done)
    }

    /** The n-th page searched is (first + n) mod the page count. */
    private var first = 0
    /** Pages searched so far whose glyphs gave no words. Reading thread. */
    @Volatile private var unreadPages = 0

    fun stop() { run.incrementAndGet() }

    fun boxesOf(cfi: String): FloatArray? = boxes[cfi]

    /**
     * Whether the last search found nothing because the pages' text could not be read: most of the pages searched show
     * glyphs that give no words ([PdfDoc.unread]). Main thread, once its `done` is told.
     */
    var textUnread = false
        private set

    private val fold = Fold()
    private class Match(val words: String, val at: PdfMatch)

    /** Every find of a page in its order, and the page's text. Reading thread. */
    private fun findsOn(page: Int, query: String): Pair<String, List<Match>> {
        val text = try { doc.text(page) } catch (e: Exception) { "" }
        val all = (listOf(query) + fold.spellings(text, query)).flatMap { words ->
            try { doc.matches(page, words).map { Match(words, it) } } catch (e: Exception) { emptyList() }
        }
        return text to all.sortedBy { it.at.start }.distinctBy { it.at.start }
    }

    private class Find(val hit: SearchHit, val boxes: FloatArray)

    /** From the `from`-th page on until a turn's time is up (one page at least); then the finds go out and the next turn is asked. */
    private fun step(id: Int, query: String, from: Int, counted: Int, hit: (SearchHit) -> Unit, done: (Int) -> Unit) {
        threads.reading {
            if (run.get() != id) return@reading
            val started = System.nanoTime()
            var n = from
            val start = first
            var total = counted
            val found = ArrayList<Find>()
            while (n < pageCount && (n == from || System.nanoTime() - started < TURN_NS)) {
                val i = (start + n) % pageCount
                val (text, matches) = findsOn(i, query)
                if (matches.isNotEmpty() && total < Reader.SEARCH_LIMIT) {
                    val size = try { doc.size(i) } catch (e: Exception) { floatArrayOf(0f, 0f) }
                    var after = 0
                    for (m in matches) {
                        if (++total > Reader.SEARCH_LIMIT) continue
                        val at = startOf(text, m.words, m.at.start, after)
                        val end = min(text.length, at + m.words.length)
                        after = end
                        val (words, a, b) = excerptOf(text, at, end)
                        val place = placeOf(i, m.at.start)
                        found += Find(SearchHit(place, i, words, a, b, (i + 1.0) / pageCount), fractions(m.at.boxes, size))
                    }
                } else {
                    total += matches.size
                }
                if (matches.isEmpty() && (try { doc.unread(i) } catch (e: Exception) { false })) unreadPages++
                n++
                if (run.get() != id) return@reading
            }
            val next = n
            threads.main {
                if (run.get() != id) return@main
                for (f in found) { boxes[f.hit.cfi] = f.boxes; hit(f.hit) }
                if (next >= pageCount) {
                    textUnread = total == 0 && unreadPages * 2 > pageCount
                    done(total)
                } else step(id, query, next, total, hit, done)
            }
        }
    }

    companion object {
        private const val TURN_NS = 40_000_000L
        /** Chars an excerpt shows at most on each side of a find. */
        private const val CONTEXT = 50

        /**
         * Where a find starts in its page's text: at [reported] when the query is there; else its next match from [after]
         * (the end of the previous find); else [reported], held to the text.
         */
        internal fun startOf(text: String, query: String, reported: Int, after: Int): Int {
            var at = reported
            if (at < 0 || !text.regionMatches(at, query, 0, query.length, ignoreCase = true)) {
                at = text.indexOf(query, after, ignoreCase = true).takeIf { it >= 0 } ?: reported.coerceIn(0, text.length)
            }
            return at
        }

        /** `epubcfi(/6/N!/0:start)`. */
        internal fun placeOf(page: Int, start: Int): String = Cfi.forPage(page).dropLast(1) + "!/0:${max(0, start)})"

        /** [points] (page points) as fractions of [size], held to 0..1; none on a page of no size. */
        internal fun fractions(points: FloatArray, size: FloatArray): FloatArray {
            val w = size[0]
            val h = size[1]
            if (w <= 0f || h <= 0f) return FloatArray(0)
            return FloatArray(points.size) { k -> (points[k] / if (k % 2 == 0) w else h).coerceIn(0f, 1f) }
        }

        /**
         * The words round `start` until `end`, cut at a space when one is near, with an ellipsis where cut, white space as
         * one space. Returns the excerpt and where the find is in it.
         */
        fun excerptOf(text: String, start: Int, end: Int): Triple<String, Int, Int> {
            fun gap(c: Char) = c.isWhitespace() || c < ' '
            val s0 = start.coerceIn(0, text.length)
            val e0 = end.coerceIn(s0, text.length)
            var a = max(0, s0 - CONTEXT)
            val cutBefore = a > 0
            if (cutBefore) { var s = a; while (s < s0 && s < a + 16 && !gap(text[s])) s++; if (s < s0 && gap(text[s])) a = s }
            var b = min(text.length, e0 + CONTEXT)
            val cutAfter = b < text.length
            if (cutAfter) { var s = b; while (s > e0 && s > b - 16 && !gap(text[s - 1])) s--; if (s > e0 && gap(text[s - 1])) b = s }
            val out = StringBuilder(b - a + 2)
            if (cutBefore) out.append('…')
            val lead = out.length
            var ms = -1
            var me = -1
            for (k in a until b) {
                if (k == s0) ms = out.length
                if (k == e0) me = out.length
                val c = text[k]
                if (gap(c)) { if (out.length > lead && out[out.length - 1] != ' ') out.append(' ') } else out.append(c)
            }
            if (ms < 0) ms = out.length
            if (me < 0) me = out.length
            while (out.length > lead && out[out.length - 1] == ' ') out.setLength(out.length - 1)
            me = min(me, out.length)
            ms = min(ms, me)
            if (cutAfter) out.append('…')
            return Triple(out.toString(), ms, me)
        }
    }
}
