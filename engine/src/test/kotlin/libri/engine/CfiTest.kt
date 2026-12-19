package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import libri.engine.place.Cfi
import libri.engine.place.Place
import libri.engine.xml.Dom
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CFIs as the old app saved them: counted in a browser's tree of the chapter, where white space between
 * tags is text, a comment does not split a run of text and a CR LF is one char.
 */
class CfiTest {
    private val body = "\n<div id=\"d\">\n<p>One <i>two</i> three</p>\n<p id=\"x\">Four<!-- c --> five</p>\n<p>ab\r\ncd</p>\n</div>\n"

    /** Chapter 1 sits behind an itemref whose file is missing, as the third entry of the reading order, with an id. */
    private fun session(): BookSession = Books.session(Books.epub(listOf("<p>first</p>", body), spine = "<itemref idref=\"c0\"/><itemref idref=\"gone\"/><itemref idref=\"c1\" id=\"r1\"/>"))

    private fun text(dom: Dom, s: String): Int = (1 until dom.size).first { dom.isText(it) && String(dom.chars, dom.a0[it], dom.a1[it] - dom.a0[it]) == s }

    private fun place(s: BookSession, cfi: String): Place {
        val path = Cfi.parse(cfi)!!
        val chapter = Cfi.chapterOf(path, s.book)
        return Cfi.toPlace(path, chapter, s.tree(chapter))
    }

    @Test fun readsTheOldAppsCfis() {
        val s = session()
        val dom = s.tree(1)
        assertEquals("the missing entry still counts", 1, Cfi.chapterOf(Cfi.parse("epubcfi(/6/6!/4/1:0)")!!, s.book))
        assertEquals("the itemref's id wins over its number", 1, Cfi.chapterOf(Cfi.parse("epubcfi(/6/4[r1]!/4/1:0)")!!, s.book))
        assertEquals(Place(1, text(dom, " three"), 1), place(s, "epubcfi(/6/6!/4/2/2/3:1)"))
        assertEquals("a comment does not split the run: 'f' is char 5 of 'Four five'", Place(1, text(dom, " five"), 1), place(s, "epubcfi(/6/6!/4[nope]/2[d]/4[x]/1:5)"))
        assertEquals("a CR LF counts as one char", Place(1, text(dom, "ab\r\ncd"), 4), place(s, "epubcfi(/6/6!/4/2/6/1:3[c,d])"))
        val (from, to) = Cfi.rangeToPlaces("epubcfi(/6/6!/4/2/2,/1:0,/3:6)", s.book, dom)!!
        assertEquals(Place(1, text(dom, "One "), 0), from)
        assertEquals(Place(1, text(dom, " three"), 6), to)
        assertEquals("a range is read as its start", from, place(s, "epubcfi(/6/6!/4/2/2,/1:0,/3:6)"))
        assertEquals(0, Cfi.chapterOf(Cfi.parse("epubcfi(/6/2)")!!, s.book))
    }

    @Test fun forgivesWhatNoLongerFits() {
        val s = session()
        val dom = s.tree(1)
        val ps = (1 until dom.size).filter { dom.isElement(it) && dom.tag[it] == Name.P }
        assertEquals("a step past the last child goes to the last child", Place(1, ps[2], 0), place(s, "epubcfi(/6/6!/4/2/40/1:0)"))
        assertEquals("an offset past the text goes to its end", Place(1, text(dom, " five"), 5), place(s, "epubcfi(/6/6!/4/2/4[x]/1:500)"))
        assertEquals("an element that moved is found by its id", Place(1, text(dom, "Four"), 0), place(s, "epubcfi(/6/6!/4/2/2[x]/1:0)"))
        assertEquals(-1, Cfi.chapterOf(Cfi.parse("epubcfi(/6/99!/4/2)")!!, s.book))
        assertNull(Cfi.parse("chapter 3")); assertNull(Cfi.parse("epubcfi()"))
    }

    @Test fun writesWhatItReads() {
        val s = session()
        val dom = s.tree(1)
        assertEquals("epubcfi(/6/6[r1]!/4/2[d]/2/3:1)", Cfi.fromPlace(Place(1, text(dom, " three"), 1), s.book, dom))
        assertEquals("epubcfi(/6/6[r1]!/4/2[d]/4[x]/1:5)", Cfi.fromPlace(Place(1, text(dom, " five"), 1), s.book, dom))
        assertEquals("epubcfi(/6/6[r1]!/4/2[d]/6/1:3)", Cfi.fromPlace(Place(1, text(dom, "ab\r\ncd"), 4), s.book, dom))
        val from = Place(1, text(dom, "One "), 0)
        val to = Place(1, text(dom, " three"), 6)
        val range = Cfi.range(from, to, s.book, dom)
        assertEquals("epubcfi(/6/6[r1]!/4/2[d]/2,/1:0,/3:6)", range)
        assertEquals(from to to, Cfi.rangeToPlaces(range, s.book, dom))

        // Every page's first place, laid out narrow, goes to text and back unchanged.
        val l = ChapterLayout()
        s.layout(1, LayoutSpec(20f, 40f, 16f, "serif"), l) // a word to a row, so a row starts after the CR LF
        assertTrue(l.pageCount > 3)
        for (p in 0 until l.pageCount) {
            val first = HitTest.firstPlace(l, 1, p)
            val cfi = Cfi.fromPlace(first, s.book, dom)
            assertEquals(cfi, first, place(s, cfi))
        }
    }
}
