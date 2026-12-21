package libri.engine

import libri.engine.render.DisplayList
import libri.engine.render.PageLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lines and the drop caps the inks read of a page. */
class PageLinesTest {
    private fun line(list: DisplayList, base: Float, size: Float, glyphs: Int) {
        list.run(1, size, 0)
        for (i in 0 until glyphs) list.glyph(i, i * 8f, base)
    }

    @Test fun aDropCapDoesNotGiveItsLineItsSize() {
        // Three lines 24 px apart at 16 px, a three-line cap of 85 px standing on the third line's baseline: the third line
        // keeps its own size, not the cap's, so its x-height stays below the line before and it does not join the second.
        val list = DisplayList()
        line(list, 40f, 16f, 30)
        line(list, 64f, 16f, 30)
        line(list, 88f, 16f, 30)
        list.run(2, 85f, 0)
        list.glyph(99, 0f, 88f)
        val lines = PageLines.of(list, 0f, 1f)!!
        assertEquals(listOf(32f, 40f, 56f, 64f, 80f, 88f), lines.toList())
        // A superscript still joins its line.
        val sup = DisplayList()
        line(sup, 40f, 16f, 30)
        line(sup, 34f, 10f, 2)
        assertEquals(listOf(32f, 40f), PageLines.of(sup, 0f, 1f)!!.toList())
    }

    /**
     * The ink's lengths were the text's on every letter: on a drop cap its rim was a hairline and its grain a dust. The
     * cap is told with its size, and boxed clear of the words beside it, which keep the text's.
     */
    @Test fun aDropCapIsBoxedWithItsSizeClearOfTheWordsRoundIt() {
        // A heading over the text, a cap of 80 px on the third line's baseline, the first three lines beside it from 60
        // on (the gap a quarter of the text's size), the fourth under it from the left edge.
        val list = DisplayList()
        fun words(base: Float, from: Float) { list.run(1, 16f, 0); for (i in 0 until 30) list.glyph(i, from + i * 8f, base) }
        list.run(3, 32f, 0)
        list.glyph(5, 0f, 10f)
        list.glyph(6, 20f, 10f)
        list.run(2, 80f, 0)
        list.glyph(99, 4f, 88f)
        words(40f, 60f); words(64f, 60f); words(88f, 60f); words(112f, 0f)
        val cap = PageLines.caps(list, 10f, 0f, 1f)!!
        assertEquals(PageLines.CAP_NUMBERS, cap.size)
        val (left, top, right, bottom, size) = cap
        assertEquals("half the gap to its left", 12f, left, 0.01f)
        assertEquals("half the gap short of the words beside it", 68f, right, 0.01f)
        assertTrue("$top: over the capital's top, under the heading", top <= 88f - 0.7f * 80f && top >= 10f)
        assertTrue("$bottom: from its baseline to the next line's tall letters", bottom >= 88f && bottom <= 112f - 0.75f * 16f)
        assertEquals("five times the text's size", 5f, size, 0.01f)
        // Placed and scaled as the page is.
        val large = PageLines.caps(list, 10f, 7f, 2f)!!
        assertEquals(listOf(10f + 2 * (left - 10f), 7f + 2 * top, 10f + 2 * (right - 10f), 7f + 2 * bottom, 5f), large.toList())
    }

    @Test fun twoCapsOnAPageAreBoxedApart() {
        // One box round both would hold the text between them.
        val list = DisplayList()
        for (at in listOf(0f, 200f)) {
            list.run(2, 48f, 0)
            list.glyph(9, 0f, at + 64f)
            for (l in 0 until 6) { list.run(1, 16f, 0); for (i in 0 until 30) list.glyph(i, (if (l < 2) 40f else 0f) + i * 8f, at + 40f + l * 24f) }
        }
        val caps = PageLines.caps(list, 0f, 0f, 1f)!!
        assertEquals(2 * PageLines.CAP_NUMBERS, caps.size)
        assertTrue("the first ends before the second begins", caps[3] < caps[PageLines.CAP_NUMBERS + 1])
        assertTrue("each about as tall as its cap", caps[3] - caps[1] < 60f)
    }

    @Test fun headingsAndPlainLinesAreNoCaps() {
        val plain = DisplayList()
        line(plain, 40f, 16f, 30)
        line(plain, 80f, 32f, 5)
        assertEquals(null, PageLines.caps(plain, 0f, 0f, 1f))
        assertEquals(null, PageLines.caps(DisplayList(), 0f, 0f, 1f))
    }
}
