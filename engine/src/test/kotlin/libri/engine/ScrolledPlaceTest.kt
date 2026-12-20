package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Scrolled text's place (20 December: reopened, the text went back to its page's top, up to a screen above the line
 * left at): the first line mostly seen `y` px down a page (half of it or more), and back from that place to how far down its page it stands.
 * Lines 20 px apart, pages 200 px (ten lines); with [FakeText] a letter is 8 px.
 */
class ScrolledPlaceTest {
    private fun layout(): Pair<ChapterLayout, BookSession> {
        val words = (1..400).joinToString(" ") { "w%03d".format(it) }
        val session = Books.session(Books.epub(listOf("<p>$words</p>")), FakeText())
        val l = ChapterLayout()
        session.layout(0, LayoutSpec(200f, 200f, 16f, "serif", "p{margin:0;line-height:20px}", ""), l)
        return l to session
    }

    @Test fun theFirstLineStillSeenIsThePlace() {
        val (l, _) = layout()
        val page = 1
        val first = l.pageRow[page]
        assertEquals("not scrolled: the page's first place", HitTest.firstPlace(l, 0, page), HitTest.placeFrom(l, 0, page, 0f))
        assertEquals("the first line half gone: still it", HitTest.firstPlace(l, 0, page), HitTest.placeFrom(l, 0, page, 10f))
        assertEquals("the first line three quarters gone: the second", first + 1, HitTest.rowOf(l, HitTest.placeFrom(l, 0, page, 15f)))
        val third = HitTest.placeFrom(l, 0, page, 45f)
        assertEquals("two lines and a quarter up: the third line's start", first + 2, HitTest.rowOf(l, third))
    }

    @Test fun aPlaceComesBackToItsLinesHeightOnItsPage() {
        val (l, _) = layout()
        val page = 1
        for (y in listOf(0f, 25f, 60f, 140f)) {
            val p = HitTest.placeFrom(l, 0, page, y)
            val top = HitTest.rowTopOn(l, page, p)!!
            // The line put at the top is the one mostly seen at the top: at most half a line's height from y.
            assertEquals("at $y px", y, top, 10f)
            assertEquals("at $y px, the same place again", p, HitTest.placeFrom(l, 0, page, top))
        }
        assertNull("a place on another page", HitTest.rowTopOn(l, 0, HitTest.placeFrom(l, 0, page, 60f)))
    }
}
