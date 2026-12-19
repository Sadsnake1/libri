package libri.engine

import libri.engine.cache.PageIndex
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.place.Cfi
import libri.engine.place.Progress
import libri.engine.util.NaturalOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first half holds the old app's natural-sort cases: books must keep the order they had there. */
class OrderAndIndexTest {
    private fun sign(n: Int) = Integer.signum(n)
    private fun order(a: String, b: String) = sign(NaturalOrder.compare(a, b))

    @Test fun ordersNumbersByValue() {
        assertEquals(
            listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3", "Chapter 11.mp3", "Chapter 100.mp3"),
            listOf("Chapter 10.mp3", "Chapter 2.mp3", "Chapter 1.mp3", "Chapter 100.mp3", "Chapter 11.mp3").sortedWith(NaturalOrder),
        )
    }

    @Test fun ignoresCase() {
        assertEquals(-1, order("apple", "Banana"))
        assertEquals(-1, order("CHAPTER 2", "chapter 10"))
        assertEquals(listOf("A", "a", "B", "b", "c"), listOf("b", "A", "c", "B", "a").sortedWith(NaturalOrder))
    }

    @Test fun comparesNumbersPastLeadingZerosAndPutsFewerZerosFirstOnATie() {
        assertEquals(-1, order("Part 007", "Part 8"))
        assertEquals(1, order("Part 010", "Part 9"))
        assertEquals(listOf("0", "00", "1", "01", "001"), listOf("001", "1", "01", "0", "00").sortedWith(NaturalOrder))
        assertEquals(-1, order("01a", "1b"))
        assertEquals(-1, order("1a", "01a"))
    }

    @Test fun handlesDigitRunsFarBeyondNumberPrecision() {
        assertEquals(-1, order("x" + "9".repeat(40), "x1" + "0".repeat(40)))
        assertEquals(-1, order("v" + "1".repeat(30) + "2", "v" + "1".repeat(30) + "3"))
        assertEquals(1, order("n" + "0".repeat(500) + "5", "n5"))
    }

    @Test fun sortsPrefixesFirstAndDigitsBeforeLetters() {
        assertEquals(-1, order("Track", "Track 1"))
        assertEquals(-1, order("Disc 1 Track 2", "Disc 1 Track 10"))
        assertEquals(-1, order("Disc 2 Track 1", "Disc 10 Track 1"))
        assertEquals(-1, order("a1", "ab"))
    }

    @Test fun returnsZeroOnlyForIdenticalStringsAndIsAntisymmetric() {
        val samples = listOf("a", "A", "a1", "a01", "A01", "a1b", "a10", "é", "z", "x🎧", "x￿", "")
        for (x in samples) for (y in samples) {
            val forward = NaturalOrder.compare(x, y)
            assertEquals(x == y, forward == 0)
            assertEquals(0, sign(NaturalOrder.compare(y, x)) + sign(forward))
        }
    }

    @Test fun thePageIndexKnowsWhereEveryPageStarts() {
        val six = "aaaa bbbb ".repeat(6).trim()
        val session = Books.session(Books.epub(listOf("<p>$six</p><p>${"cccc dddd ".repeat(3).trim()}</p>", "<p>aa</p>")))
        val spec = LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}")
        val index = PageIndex(2, spec.key)
        val l = ChapterLayout()
        session.layout(0, spec, l)
        index.set(0, l)
        assertEquals(-1, index.total)
        assertEquals(2, index.pagesIn(0))
        assertEquals("page 2 starts in the first paragraph, four rows in", 0, index.paragraphOf(0, 1))
        assertEquals(4, index.rowsBefore(0, 1))
        session.layout(1, spec, l)
        index.set(1, l)
        assertEquals(3, index.total)
        assertEquals(2, index.pageNumber(1, 0))
        assertEquals((1L shl 32) or 0L, index.locate(2))
        val again = PageIndex.read(index.write(), 2, spec.key)!!
        assertEquals(3, again.total); assertEquals(4, again.rowsBefore(0, 1))
        assertNull(PageIndex.read(index.write(), 3, spec.key))
        assertNull(PageIndex.read(ByteArray(5), 2, spec.key))
        // The page laid out alone from the index starts with the same words as the page of the full layout.
        session.layout(0, spec, l)
        val firstSegOfPage2 = l.rowSeg0[l.pageRow[1]]
        val from = l.segFrom[firstSegOfPage2]
        val alone = ChapterLayout()
        session.layout(0, spec, alone, startParagraph = index.paragraphOf(0, 1), stopAtHeight = 20f * (index.rowsBefore(0, 1) + 5))
        assertEquals(from, alone.segFrom[alone.rowSeg0[index.rowsBefore(0, 1)]])
    }

    // (before / total) * total can come out just under before in doubles; the fraction of a chapter's first page must
    // still open that chapter, not the one before it (1 and 48 bytes: 1/49 * 49 < 1).
    @Test fun theFractionOfAChaptersStartIsInThatChapter() {
        val progress = Progress(doubleArrayOf(1.0, 48.0))
        assertEquals(1, progress.chapterAt(progress.fraction(1, 0.0)))
        assertEquals(0.0, progress.within(progress.fraction(1, 0.0), 1), 0.0)
    }

    @Test fun progressIsCountedInStoredBytes() {
        val session = Books.session(Books.epub(listOf("<p>a</p>", "<p>${"b".repeat(1000)}</p>")))
        val book = session.book
        val progress = Progress(book)
        val a = book.chapterSize(0).toDouble()
        val b = book.chapterSize(1).toDouble()
        assertEquals(0.0, progress.fraction(0, 0.0), 0.0)
        assertEquals(a / (a + b), progress.fraction(1, 0.0), 1e-9)
        assertEquals(1.0, progress.fraction(1, 1.0), 0.0)
        assertEquals(1, progress.chapterAt(0.99)); assertEquals(0, progress.chapterAt(0.0))
        assertEquals(0.5, progress.within(progress.fraction(1, 0.5), 1), 1e-9)
        assertTrue(b > a)
    }

    @Test fun aPageOfAComicIsACfi() {
        assertEquals("epubcfi(/6/2)", Cfi.forPage(0))
        assertEquals(41, Cfi.pageOf(Cfi.forPage(41)))
        assertEquals(-1, Cfi.pageOf("epubcfi(/6/3)"))
        assertEquals(-1, Cfi.pageOf("nonsense"))
    }
}
