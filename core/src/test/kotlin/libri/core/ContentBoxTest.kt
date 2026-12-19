package libri.core

import libri.core.reader.ContentBox
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fit to content: the print's box measured on a page's small gray picture, and steadied by the pages beside it. The
 * pages are made here, 100 by 150 px like a measuring picture's, white paper unless said; the room kept round the
 * print is 3 px (1.5% of the long side).
 */
class ContentBoxTest {
    private val w = 100
    private val h = 150

    private fun page(paper: Int = 255): IntArray = IntArray(w * h) { paper }

    /** Ink of gray `ink` from (x0, y0) up to (x1, y1), not included. */
    private fun IntArray.ink(x0: Int, y0: Int, x1: Int, y1: Int, ink: Int = 0): IntArray {
        for (y in y0 until y1) for (x in x0 until x1) this[y * w + x] = ink
        return this
    }

    private fun box(left: Int, top: Int, right: Int, bottom: Int) = floatArrayOf(left / 100f, top / 150f, right / 100f, bottom / 150f)

    @Test fun evenMarginsAreLeftOffWithALittleRoom() {
        assertArrayEquals(box(17, 27, 83, 123), ContentBox.measure(page().ink(20, 30, 80, 120), w, h), 1e-5f)
    }

    @Test fun oneWideMarginIsLeftOffAsTheOthers() {
        assertArrayEquals(box(37, 7, 93, 133), ContentBox.measure(page().ink(40, 10, 90, 130), w, h), 1e-5f)
    }

    @Test fun aPageNumberAloneInACornerIsKept() {
        // The text block, and a page number of a few gray pixels at the foot's right corner.
        val p = page().ink(20, 30, 80, 120).ink(90, 140, 93, 143, ink = 180)
        assertArrayEquals(box(17, 27, 96, 146), ContentBox.measure(p, w, h), 1e-5f)
    }

    @Test fun aBlankPageIsShownWhole() {
        assertArrayEquals(ContentBox.whole(), ContentBox.measure(page(), w, h), 0f)
        assertArrayEquals(ContentBox.whole(), ContentBox.measure(page(paper = 238), w, h), 0f)
    }

    @Test fun aPageThatIsAllPictureIsShownWhole() {
        // A photograph: grays all over the page, no paper.
        val photo = IntArray(w * h) { i -> (i % w * 7 + i / w * 13) % 256 }
        assertArrayEquals(ContentBox.whole(), ContentBox.measure(photo, w, h), 0f)
        // A picture to every edge on white paper.
        assertArrayEquals(ContentBox.whole(), ContentBox.measure(page().ink(0, 0, 100, 150, ink = 90), w, h), 0f)
    }

    @Test fun aScansCreamPaperIsPaperAndItsSpecklesAreNot() {
        // Cream paper (222) with faint speckles a few steps darker, and the print.
        val p = page(paper = 222).ink(5, 5, 6, 6, ink = 212).ink(20, 30, 80, 120, ink = 40)
        assertArrayEquals(box(17, 27, 83, 123), ContentBox.measure(p, w, h), 1e-5f)
    }

    @Test fun aWiderPageBesideWidensItAboutItsMiddle() {
        val own = floatArrayOf(0.3f, 0.1f, 0.7f, 0.9f)
        val wider = floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f), ContentBox.steady(own, wider, null), 1e-5f)
        // Near an edge it stays on the page.
        assertArrayEquals(floatArrayOf(0f, 0.1f, 0.8f, 0.9f), ContentBox.steady(floatArrayOf(0f, 0.1f, 0.4f, 0.9f), null, wider), 1e-5f)
        // A narrower one beside it changes nothing.
        assertArrayEquals(wider, ContentBox.steady(wider, own, own), 1e-5f)
    }

    @Test fun aShorterPageGrowsDownFromItsTop() {
        // A chapter's last lines: as tall as the pages before, from its own top.
        val last = floatArrayOf(0.1f, 0.1f, 0.9f, 0.3f)
        val full = floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f)
        assertArrayEquals(full, ContentBox.steady(last, full, null), 1e-5f)
        // A page whose print starts low reaches up as far as it must to stay on the page.
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.9f, 1f), ContentBox.steady(floatArrayOf(0.1f, 0.6f, 0.9f, 0.9f), full, null), 1e-5f)
    }

    @Test fun aPageShownWholeNeitherWidensNorIsWidened() {
        val own = floatArrayOf(0.3f, 0.1f, 0.7f, 0.9f)
        assertArrayEquals(own, ContentBox.steady(own, ContentBox.whole(), ContentBox.whole()), 1e-5f)
        assertTrue(ContentBox.isWhole(ContentBox.steady(ContentBox.whole(), own, own)))
        assertFalse(ContentBox.isWhole(own))
    }

    /** A spread is shown at its final size once its pages and the pages beside each are measured, within the book. */
    @Test fun aSpreadIsSettledOnceItsPagesAndTheirNeighborsAreMeasured() {
        fun settled(pages: IntArray, count: Int, measured: Set<Int>) = ContentBox.settled(pages, count) { it in measured }
        // A page in the middle: itself and both sides.
        assertTrue(settled(intArrayOf(3), 10, setOf(2, 3, 4)))
        assertFalse("its own print alone", settled(intArrayOf(3), 10, setOf(3)))
        assertFalse("the page after missing", settled(intArrayOf(3), 10, setOf(2, 3)))
        // Two pages side by side: four prints.
        assertTrue(settled(intArrayOf(3, 4), 10, setOf(2, 3, 4, 5)))
        assertFalse(settled(intArrayOf(3, 4), 10, setOf(2, 3, 4)))
        // At the book's ends a missing side is no wait; a book of one page waits for that page.
        assertTrue(settled(intArrayOf(0), 10, setOf(0, 1)))
        assertTrue(settled(intArrayOf(9), 10, setOf(8, 9)))
        assertTrue(settled(intArrayOf(0), 1, setOf(0)))
        assertFalse(settled(intArrayOf(0), 1, emptySet()))
    }
}
