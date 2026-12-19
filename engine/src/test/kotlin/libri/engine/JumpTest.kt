package libri.engine

import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.Work
import libri.engine.cache.MadeStore
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.LayoutSpec
import libri.engine.place.Place
import libri.engine.xml.Name
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A jump deep into a long chapter not laid out yet hands its page over first, as an opening does, before the chapter is
 * laid out in full: on a phone shaping a big chapter's words is most of a jump. Each way to jump, and Back.
 */
class JumpTest {
    private class Kept : MadeStore {
        val files = HashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { files["$kind/$key"] = bytes }
        override fun drop(bookId: String) { files.clear() }
    }

    /** Every page handed over, with how many words had been shaped by then. */
    private class Handed(private val text: FakeText) : ReaderListener {
        val pages = ArrayList<Page>()
        val shaped = ArrayList<Int>()
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages += current; shaped += text.shapedRuns }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { throw AssertionError(error) }
    }

    /** Reading and main at once, the background held: the page index is not made again, so what is shaped is the jump's. */
    private object Held : Work {
        override fun reading(task: Runnable) = task.run()
        override fun background(task: Runnable) {}
        override fun main(task: Runnable) = task.run()
    }

    private fun words(n: Int, from: Int) = (from until from + n).joinToString(" ") { "w$it" }
    private fun paragraphs(n: Int, from: Int) = (0 until n).joinToString("") { "<p>${words(8, from + it * 8)}</p>" }

    /** A short chapter (some eight pages), a long one (1,100 paragraphs, 8,800 words, some 53,000 characters), a short one. */
    private val bytes by lazy { Books.epub(listOf(paragraphs(10, 10), paragraphs(1100, 100), paragraphs(5, 20000))) }
    private fun spec(size: Float = 16f) = LayoutSpec(80f, 100f, size, "serif", "p{line-height:20px}")

    /** How far through the book the deep place is: past the 40,000 characters a jump lays out from its chapter's start. */
    private val deep = 0.85

    private val made = Kept()

    /** The deep page as a reader that lays everything out shows it; both sizes' page indexes saved on the way. */
    private val left: Page by lazy {
        val names = Name.interner()
        val seen = Handed(FakeText())
        val r = Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-12-1", names, FakeText(), FakeText(), "serif", made, InlineWork, seen)
        r.open(spec(18f), null, 0.0)
        r.respec(spec())
        r.goToFraction(deep)
        r.close()
        seen.pages.last()
    }

    private fun cfiOfLeft(): String {
        val names = Name.interner()
        val r = Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-12-1", names, FakeText(), FakeText(), "serif", Kept(), InlineWork, Handed(FakeText()))
        r.open(spec(), null, 0.0)
        var cfi = ""
        r.cfiOf(left.place) { cfi = it }
        r.close()
        return cfi
    }

    /** A reader opened at the book's start with the page index kept; nothing of the long chapter shaped. */
    private fun jumper(text: FakeText, seen: Handed): Reader {
        left
        val names = Name.interner()
        return Reader(EpubBook(Zip(ArraySource(bytes)), names), "book-12-1", names, text, text, "serif", made, Held, seen).also { it.open(spec(), null, 0.0) }
    }

    /** Jumps by `jump` and checks the first page handed: quick, and the very page the reader then settles on. */
    private fun jumpsQuickly(what: String, jump: (Reader) -> Unit) {
        val text = FakeText()
        val seen = Handed(text)
        val r = jumper(text, seen)
        assertEquals(0, seen.pages.last().chapter)
        val before = seen.pages.size
        val shaped = text.shapedRuns
        jump(r)
        val first = seen.pages[before]
        val settled = seen.pages.last()
        assertTrue("$what: two hand-overs, the quick page and the page with its chapter (${seen.pages.size - before})", seen.pages.size - before >= 2)
        assertTrue("$what: only the page's own paragraphs shaped before it, not the chapter's 8,800 words: ${seen.shaped[before] - shaped}", seen.shaped[before] - shaped in 1..60)
        assertEquals("$what: the deep page", left.place, settled.place)
        sameDrawing(settled, first)
    }

    private fun sameDrawing(a: Page, b: Page) {
        assertEquals(a.place, b.place)
        assertEquals(a.list.glyphCount, b.list.glyphCount)
        assertArrayEquals(a.list.glyphIds.copyOf(a.list.glyphCount), b.list.glyphIds.copyOf(b.list.glyphCount))
        assertArrayEquals(a.list.glyphPositions.copyOf(a.list.glyphCount * 2), b.list.glyphPositions.copyOf(b.list.glyphCount * 2), 0.01f)
    }

    /** The scrubber: by its share of the book, the page from its own paragraph by the index, its number known. */
    @Test fun aJumpByShareHandsItsPageFirst() = jumpsQuickly("by share") { it.goToFraction(left.fraction) }

    /** A page number of the whole book. */
    @Test fun aJumpToABookPageHandsItsPageFirst() = jumpsQuickly("to a book page") { assertTrue(it.goToPage(left.number)) }

    /** A bookmark or a highlight: a saved place deep in its chapter, laid out from the place's paragraph. */
    @Test fun aJumpToASavedPlaceHandsItsPageFirst() {
        val cfi = cfiOfLeft()
        jumpsQuickly("to a saved place") { it.goToCfi(cfi) }
    }

    /** A place, as a search hit gives it. */
    @Test fun aJumpToAPlaceHandsItsPageFirst() = jumpsQuickly("to a place") { it.goTo(Place(left.chapter, left.place.node, left.place.offset)) }

    /**
     * Back to a deep place after a new type size: its chapter is laid out again for the new size, its page handed first
     * (a new size shapes no word again: what the quick page spares is the chapter's layout).
     */
    @Test fun backToADeepPlaceAfterANewTypeSizeHandsItsPageFirst() {
        val text = FakeText()
        val seen = Handed(text)
        val r = jumper(text, seen)
        r.goToFraction(left.fraction)
        r.goToChapter(0, null)
        r.respec(spec(18f))
        assertEquals(0, seen.pages.last().chapter)
        val before = seen.pages.size
        assertTrue(r.back())
        assertTrue("two hand-overs, the quick page and the page with its chapter (${seen.pages.size - before})", seen.pages.size - before >= 2)
        assertEquals("the quick page in the deep place's chapter", 1, seen.pages[before].chapter)
        val settled = seen.pages.last()
        assertEquals(1, settled.chapter)
        assertEquals("back at the deep place", left.fraction, settled.fraction, 0.01)
    }
}
