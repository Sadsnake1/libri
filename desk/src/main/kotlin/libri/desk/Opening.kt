package libri.desk

import libri.engine.book.BookSession
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.TextBook
import libri.engine.book.TextBooks
import libri.engine.book.Work
import libri.engine.cache.MadeStore
import libri.engine.io.BookError
import libri.engine.io.ChannelSource
import libri.engine.layout.ChapterLayout
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import libri.engine.place.Cfi
import libri.engine.place.Progress
import libri.engine.text.Hyphenator
import libri.engine.xml.Name
import java.io.File

/**
 * What the reader waits for through [Reader] itself, timed on the desk: a book opened at a saved place with no page index
 * saved, and a jump to a chapter not visited yet. Each run is a new reader with nothing shaped. The reader's work is run
 * where it is handed (one thread, in order), so the times are the reading thread's: from the call to the first page handed
 * over, and to the last (the page again with its chapter laid out).
 *
 *   open <book> <chapter> [at] [runs]   at a saved place `at` of the way into the chapter (0.5: its middle page)
 *   jump <book> <chapter> [runs] [at]   from the book's first page, its page index saved, to the chapter's start; with
 *                                       `at`, to the page `at` of the way into it, by its share of the book (the
 *                                       scrubber) and by its saved place (a bookmark)
 */
object Opening {
    private object Here : Work {
        override fun reading(task: Runnable) = task.run()
        override fun background(task: Runnable) = task.run()
        override fun main(task: Runnable) = task.run()
    }

    /** A store that keeps what it is given; [keep] false keeps nothing (a book never opened with these settings). */
    private class Store(private val keep: Boolean) : MadeStore {
        val files = HashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { if (keep) files["$kind/$key"] = bytes }
        override fun drop(bookId: String) = files.clear()
    }

    /** The pages handed over since [clear], with when each came. */
    private class Seen : ReaderListener {
        val pages = ArrayList<Page>()
        val times = ArrayList<Long>()
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages += current; times += System.nanoTime() }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { println("error: $error"); error.cause?.printStackTrace() }
        fun clear() { pages.clear(); times.clear() }
    }

    private fun reader(file: File, font: File, store: MadeStore, seen: Seen, hyphens: Hyphenator): Reader {
        val names = Name.interner()
        val text = AwtText(font)
        return Reader(TextBooks.open(ChannelSource.of(file), names), "desk", names, text, text, "serif", store, Here, seen, hyphens)
    }

    private fun median(a: List<Double>): Double = a.sorted()[a.size / 2]

    private fun report(what: String, starts: List<Double>, ends: List<Double>, first: Page, last: Page) {
        val same = first.place == last.place && first.list.glyphCount == last.list.glyphCount
        println("%s: first page shown %.1f ms (median; %.1f to %.1f), the page with its chapter laid out %.1f ms (%.1f to %.1f)".format(
            what, median(starts), starts.min(), starts.max(), median(ends), ends.min(), ends.max()))
        println("  first page handed over: chapter ${first.chapter} page ${first.index} of ${first.chapterPages}; last: page ${last.index} of ${last.chapterPages}; ${if (same) "the same page" else "NOT the same page"}")
    }

    fun open(file: File, font: File, spec: LayoutSpec, chapter: Int, at: Double, runs: Int, hyphens: Hyphenator) {
        // The saved place: the first word of the page `at` of the way through the chapter, as the reader saves it.
        val names = Name.interner()
        val text = AwtText(font)
        val book = TextBooks.open(ChannelSource.of(file), names)
        val session = BookSession(book, names, text, text, "serif", hyphens)
        val l = ChapterLayout()
        session.layout(chapter, spec, l)
        val page = pageAt(l, at)
        val (cfi, fraction) = savedAt(book, l, chapter, page)
        println("saved place: page $page of ${l.pageCount} in chapter $chapter, $cfi")
        val starts = ArrayList<Double>()
        val ends = ArrayList<Double>()
        var first: Page? = null
        var last: Page? = null
        for (run in 0..runs) {
            val seen = Seen()
            val r = reader(file, font, Store(false), seen, hyphens)
            val t = System.nanoTime()
            r.open(spec, cfi, fraction)
            r.close()
            if (seen.pages.isEmpty()) { println("no page was handed over"); return }
            val start = (seen.times.first() - t) / 1e6
            val end = (seen.times.last() - t) / 1e6
            if (run == 0) { println("first run in a new process: first page %.1f ms, chapter laid out %.1f ms".format(start, end)); continue }
            starts += start; ends += end
            first = seen.pages.first(); last = seen.pages.last()
        }
        report("open at a saved place, no index", starts, ends, first!!, last!!)
        // The first page's two steps, each run in a new session (nothing shaped): the chapter's file read and parsed, then
        // the part laid out from the place's paragraph (the paragraphs before it walked, not set).
        val place = HitTest.firstPlace(l, chapter, page)
        val reads = ArrayList<Double>()
        val parts = ArrayList<Double>()
        val walks = ArrayList<Double>()
        repeat(runs) {
            val fresh = AwtText(font)
            val s = BookSession(book, names, fresh, fresh, "serif", hyphens)
            var t = System.nanoTime()
            val tree = s.tree(chapter)
            reads += (System.nanoTime() - t) / 1e6
            t = System.nanoTime()
            s.layout(chapter, spec, ChapterLayout(), stopAtHeight = spec.height * 3, startNode = place.node, tree = tree)
            parts += (System.nanoTime() - t) / 1e6
            // The whole chapter walked and nothing set: what passing over the paragraphs before a place costs, at most.
            t = System.nanoTime()
            s.layout(chapter, spec, ChapterLayout(), startNode = tree.size, tree = tree)
            walks += (System.nanoTime() - t) / 1e6
        }
        println("  of the first page: the chapter's tree read %.1f ms, the part from the place's paragraph %.1f ms (medians); the whole chapter walked, nothing set, %.1f ms".format(median(reads), median(parts), median(walks)))
    }

    /** The page `at` of the way through laid-out chapter `l` (0.5: its middle page). */
    private fun pageAt(l: ChapterLayout, at: Double): Int = (at * l.pageCount).toInt().coerceIn(0, maxOf(0, l.pageCount - 1))

    /** Page `page` of chapter `chapter`, laid out in `l`, as the reader saves it: its first word's CFI and its share of the book. */
    private fun savedAt(book: TextBook, l: ChapterLayout, chapter: Int, page: Int): Pair<String, Double> =
        Cfi.fromPlace(HitTest.firstPlace(l, chapter, page), book, l.dom!!) to
            Progress(book).fraction(chapter, if (l.pageCount > 0) page.toDouble() / l.pageCount else 0.0)

    fun jump(file: File, font: File, spec: LayoutSpec, chapter: Int, runs: Int, hyphens: Hyphenator, at: Double) {
        // The page index made once and saved, so opening lays out the first chapter only and the jump finds its words new.
        val store = Store(true)
        reader(file, font, store, Seen(), hyphens).apply { open(spec, null, 0.0); close() }
        if (at < 0.0) { timeJump("jump to chapter $chapter, first visit", file, font, store, spec, runs, hyphens) { it.goToChapter(chapter, null) }; return }
        // The page `at` of the way in, as a reader that laid the chapter out would show it.
        val names = Name.interner()
        val text = AwtText(font)
        val book = TextBooks.open(ChannelSource.of(file), names)
        val l = ChapterLayout()
        BookSession(book, names, text, text, "serif", hyphens).layout(chapter, spec, l)
        val page = pageAt(l, at)
        val (cfi, fraction) = savedAt(book, l, chapter, page)
        println("the place: page $page of ${l.pageCount} in chapter $chapter, $cfi")
        timeJump("jump by share, ${Math.round(at * 100)}% into chapter $chapter", file, font, store, spec, runs, hyphens) { it.goToFraction(fraction) }
        timeJump("jump to a saved place, ${Math.round(at * 100)}% into chapter $chapter", file, font, store, spec, runs, hyphens) { it.goToCfi(cfi) }
    }

    /** Times `jump` from the book's first page in a new reader each run, nothing shaped; the first run, in a new process, alone. */
    private fun timeJump(what: String, file: File, font: File, store: MadeStore, spec: LayoutSpec, runs: Int, hyphens: Hyphenator, jump: (Reader) -> Unit) {
        val starts = ArrayList<Double>()
        val ends = ArrayList<Double>()
        var first: Page? = null
        var last: Page? = null
        for (run in 0..runs) {
            val seen = Seen()
            val r = reader(file, font, store, seen, hyphens)
            r.open(spec, null, 0.0)
            seen.clear()
            val t = System.nanoTime()
            jump(r)
            r.close()
            if (seen.pages.isEmpty()) { println("no page was handed over"); return }
            val start = (seen.times.first() - t) / 1e6
            val end = (seen.times.last() - t) / 1e6
            if (run == 0) { println("first run in a new process: first page %.1f ms, chapter laid out %.1f ms".format(start, end)); continue }
            starts += start; ends += end
            first = seen.pages.first(); last = seen.pages.last()
        }
        report(what, starts, ends, first!!, last!!)
    }
}
