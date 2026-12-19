package libri.engine

import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.Zip
import libri.engine.place.Progress
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Test

/** A cover page kept out of the reading order ahead of it is read as the book's first page. */
class CoverPageTest {
    private val page = "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><body><div><img src=\"../images/cover.jpg\"/></div></body></html>"

    private fun book(items: String, spine: String): EpubBook {
        val epub = Books.epub(listOf("<p>Title</p>", "<p>One</p>"), items = items, spine = spine,
            extra = mapOf("OEBPS/text/front.xhtml" to page.toByteArray(), "OEBPS/images/cover.jpg" to ByteArray(16)))
        return EpubBook(Zip(ArraySource(epub)), Name.interner())
    }

    private fun linear(b: EpubBook) = (0 until b.chapterCount).map { b.chapterIsLinear(it) }

    @Test fun readsACoverPageNamedSoAheadOfTheReadingOrder() {
        val b = book("<item id=\"cover\" href=\"text/front.xhtml\" media-type=\"application/xhtml+xml\"/>",
            "<itemref idref=\"cover\" linear=\"no\"/><itemref idref=\"c0\"/><itemref idref=\"c1\"/>")
        assertEquals(listOf(true, true, true), linear(b))
        assertEquals("a new book opens on its cover", 0, Progress(b).chapterAt(0.0))
    }

    @Test fun readsTheGuidesCoverPageAheadOfTheReadingOrder() {
        val b = book("<item id=\"p1\" href=\"text/front.xhtml\" media-type=\"application/xhtml+xml\"/>",
            "<itemref idref=\"p1\" linear=\"no\"/><itemref idref=\"c0\"/><itemref idref=\"c1\"/></spine><guide><reference type=\"cover\" href=\"text/front.xhtml\"/></guide><spine>")
        assertEquals(listOf(true, true, true), linear(b))
    }

    @Test fun keepsOtherPagesOutOfTheReadingOrderOut() {
        // A page ahead of the reading order that is no cover, a cover after it starts, a "discover" page.
        val b = book("<item id=\"cover\" href=\"text/front.xhtml\" media-type=\"application/xhtml+xml\"/>",
            "<itemref idref=\"c1\" linear=\"no\"/><itemref idref=\"c0\"/><itemref idref=\"cover\" linear=\"no\"/>")
        assertEquals(listOf(false, true, false), linear(b))
        val d = book("<item id=\"discover\" href=\"text/front.xhtml\" media-type=\"application/xhtml+xml\"/>",
            "<itemref idref=\"discover\" linear=\"no\"/><itemref idref=\"c0\"/>")
        assertEquals("front.xhtml, discover: neither is a cover by name", listOf(false, true), linear(d))
        assertEquals(1, Progress(d).chapterAt(0.0))
    }
}
