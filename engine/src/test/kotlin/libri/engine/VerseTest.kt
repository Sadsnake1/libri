package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verse in Libri's way: lines ended by `<br>`, set in by a margin meant for a wide page (a public-domain epic's
 * `p.poem { margin-left: 30% }`). The margin gives way so its lines are not turned over, and verse is never justified.
 * With [FakeText] every letter is 8 px at 16 px and a space 4; the page is 400 px wide.
 */
class VerseTest {
    private val css = "p{margin:0} p.poem{margin-left:30%; text-align:justify} p.prose{margin-left:10%; text-align:justify}"

    private fun layout(body: String, libri: Boolean = true): Pair<ChapterLayout, BookSession> {
        val s = Books.session(Books.epub(listOf(body), css), FakeText())
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(400f, 2000f, 16f, "serif", "p{line-height:20px}", "en", libriSetting = libri), l)
        return l to s
    }

    /** `n` words of four letters: 36n - 4 px. */
    private fun line(n: Int) = (1..n).joinToString(" ") { "word" }

    /** The widest space after a word on row `row`: 4 px as set, more by the row's stretch where it is justified. */
    private fun widestSpace(l: ChapterLayout, row: Int): Float = (l.rowSeg0[row] until l.rowSeg1[row] - 1).maxOf { l.segSpace[it] } + l.rowStretch[row]

    @Test fun aWidePagesMarginGivesWayToTheLinesOfVerse() {
        // Nine words: 320 px. A 30% margin (120 px), cut to Libri's quarter (100 px), leaves 300: each line would turn over.
        val (l, _) = layout("<p class=\"poem\">${line(9)}<br/>${line(9)}<br/>${line(9)}<br/>${line(9)}</p>")
        assertEquals("one row a line", 4, l.rowCount)
        for (r in 0 until l.rowCount) {
            assertTrue("still set in: ${l.rowX[r]}", l.rowX[r] > 0f)
            assertTrue("in less than the quarter: ${l.rowX[r]}", l.rowX[r] < 100f)
        }
    }

    @Test fun shortVerseKeepsItsMargin() {
        // Four words: 140 px, well inside what a quarter's margin leaves.
        val (l, _) = layout("<p class=\"poem\">${line(4)}<br/>${line(4)}<br/>${line(4)}</p>")
        assertEquals(3, l.rowCount)
        assertEquals("Libri's quarter of the width", 100f, l.rowX[0], 0.5f)
    }

    @Test fun verseIsNeverJustified() {
        // Three short lines and one too long for any margin (428 px): it turns over, and its first row is not stretched.
        val (l, _) = layout("<p class=\"poem\">${line(4)}<br/>${line(4)}<br/>${line(4)}<br/>${line(12)}</p>")
        assertEquals("the long line on two rows", 5, l.rowCount)
        assertEquals("not stretched", 4f, widestSpace(l, 3), 0.01f)
    }

    @Test fun proseWhoseParagraphsAreBrokenByBrIsNotVerse() {
        // Lines of twenty words (716 px) never fit: prose, justified as the book asks, its margin as before.
        val (l, _) = layout("<p class=\"prose\">${line(20)}<br/>${line(20)}<br/>${line(20)}</p>")
        assertEquals("its margin", 40f, l.rowX[0], 0.5f)
        assertTrue("justified: ${widestSpace(l, 0)}", widestSpace(l, 0) > 4.1f)
    }

    @Test fun inTheBooksOwnWayNothingChanges() {
        val (l, _) = layout("<p class=\"poem\">${line(9)}<br/>${line(9)}</p>", libri = false)
        assertEquals("the book's 30%", 120f, l.rowX[0], 0.5f)
        assertEquals("each line turned over", 4, l.rowCount)
    }
}
