package libri.engine

import libri.engine.book.ContentsEntry
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.SearchHit
import libri.engine.book.TextBooks
import libri.engine.cache.MadeStore
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.LayoutSpec
import libri.engine.place.Search
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentsTest {
    private fun contents(epub: ByteArray): List<String> =
        EpubBook(Zip(ArraySource(epub)), Name.interner()).contents().map { "${it.depth}|${it.title}|${it.chapter}|${it.fragment}" }

    private val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body>" +
        "<nav epub:type=\"landmarks\"><ol><li><a href=\"text/c1.xhtml\">Start</a></li></ol></nav>" +
        "<nav epub:type=\"toc\"><ol>\n<li><a href=\"text/c0.xhtml\">One</a></li>\n" +
        "<li><span>Part\n   Two</span><ol><li><a href=\"text/c1.xhtml#s2\">Two, <i>second</i> half</a></li><li><a href=\"http://example.com/\">Away</a></li></ol></li>" +
        "</ol></nav></body></html>").toByteArray()

    private val ncx = ("<?xml version=\"1.0\"?><ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><navMap>" +
        "<navPoint id=\"a\"><navLabel><text>First</text></navLabel><content src=\"text/c0.xhtml\"/>" +
        "<navPoint id=\"b\"><navLabel><text>Inner</text></navLabel><content src=\"text/C1.XHTML#s2\"/></navPoint></navPoint>" +
        "</navMap></ncx>").toByteArray()

    private val chapters = listOf("<h2>Begin</h2><p>a</p>", "<p>no heading</p>")

    @Test fun readsTheNavElseTheNcxElseTheHeadings() {
        assertEquals(
            "the toc list, not the landmarks; a heading with no link takes its first entry's place; a link out of the book is left out",
            listOf("0|One|0|null", "0|Part Two|1|s2", "1|Two, second half|1|s2"),
            contents(Books.epub(chapters, items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>", extra = mapOf("OEBPS/nav.xhtml" to nav))),
        )
        assertEquals(
            "a path in the wrong case still finds its chapter",
            listOf("0|First|0|null", "1|Inner|1|s2"),
            contents(Books.epub(chapters, items = "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>", extra = mapOf("OEBPS/toc.ncx" to ncx))),
        )
        assertEquals("no list of its own: a chapter's first heading, else no title for the app to fill", listOf("0|Begin|0|null", "0||1|null"), contents(Books.epub(chapters)))
    }

    @Test fun aFindInAFileOfManyChaptersNamesItsOwnEntry() {
        // One file holding two chapters by anchors, as Gutenberg's files do, with words before the first.
        val nav = ("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body>" +
            "<nav epub:type=\"toc\"><ol><li><a href=\"text/c0.xhtml\">Front</a></li><li><a href=\"text/c1.xhtml#ch1\">Chapter 1</a></li>" +
            "<li><a href=\"text/c1.xhtml#ch2\">Chapter 2</a></li></ol></nav></body></html>").toByteArray()
        val chapters = listOf("<p>front</p>", "<p>a prologue line</p><h2 id=\"ch1\">Chapter 1</h2><p>the whale one</p><h2 id=\"ch2\">Chapter 2</h2><p>the whale two</p>")
        val book = EpubBook(Zip(ArraySource(Books.epub(chapters, items = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
            extra = mapOf("OEBPS/nav.xhtml" to nav)))), Name.interner())
        val titles = book.contents().map { it.title }
        fun entriesOf(query: String): List<String> {
            val hits = ArrayList<SearchHit>()
            Search(book).find(query, Reader.SEARCH_LIMIT) { hits += it; true }
            return hits.map { titles.getOrElse(it.entry) { "none" } }
        }
        assertEquals("each find by the chapter it is in, not the file's last", listOf("Chapter 1", "Chapter 2"), entriesOf("whale"))
        assertEquals("words before the file's first anchor: the entry before, as a page there", listOf("Front"), entriesOf("prologue"))
    }

    @Test fun jumpsToAnEntryInsideAChapter() {
        val body = (0 until 20).joinToString("") { "<p>w$it x$it</p>" } + "<h2 id=\"s2\">Second</h2><p>end</p>"
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(Books.epub(listOf("<p>a</p>", body)))), names)
        var shown: Page? = null
        var after: Page? = null
        val r = Reader(book, "b", names, FakeText(), FakeText(), "serif", object : MadeStore {
            override fun get(kind: String, key: String): ByteArray? = null
            override fun put(kind: String, key: String, bytes: ByteArray) {}
            override fun drop(bookId: String) {}
        }, InlineWork, object : ReaderListener {
            override fun onPages(previous: Page?, current: Page, next: Page?) { shown = current; after = next }
            override fun onIndexed(known: Int, total: Int) {}
            override fun onError(error: BookError) { throw error }
        })
        r.open(LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}"), null, 0.0)
        val entry = ContentsEntry("Second", 1, "s2", 0)
        r.goToChapter(entry.chapter, entry.fragment)
        val heading = r.session.tree(1).let { dom -> (1 until dom.size).first { dom.isElement(it) && dom.idOf[it] == names.find("s2") } }
        val page = shown!!
        assertEquals(1, page.chapter)
        assertTrue("well into the chapter", page.index > 2)
        assertTrue("the page starts at or before the heading's text", page.place.node <= heading + 1)
        assertTrue("and the next page after it", after == null || after!!.place.node > heading + 1)
    }

    /** The review's G: a title on two lines has a space where the line ends. */
    @Test fun aTitleOnTwoLinesKeepsThemApart() {
        assertEquals(listOf("0|Chapter 1 The Harbor|0|null", "0|One word|1|null"), contents(Books.epub(listOf("<h1>Chapter 1<br/>The Harbor</h1><p>a</p>", "<h1>One <i>wo</i>rd</h1>"))))
        val names = Name.interner()
        val fb2 = TextBooks.open(ArraySource(OtherBooks.fb2("<body><section><title><p>Chapter 1</p><p>The Harbor</p></title><p>a</p></section></body>")), names)
        assertEquals(listOf("Chapter 1 The Harbor"), fb2.contents().map { it.title })
    }
}
