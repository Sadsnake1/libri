package libri.core

import libri.core.reader.PageFit
import libri.core.reader.PageMove
import libri.core.reader.PictureLayout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picture pages' layout (a PDF, a comic), as numbers: spreads, rows, what a screen shows, picture sizes, the place kept. */
class PictureLayoutTest {
    /** Upright pages 3 by 4, and page 3 a double page (wider than tall). */
    private val shapes: (Int) -> Float = { if (it == 3) 0.5f else 4f / 3f }

    @Test fun pagesGoTwoByTwoWithTheFirstTheLastAndADoublePageAlone() {
        val s = PictureLayout.spreads(7, true, shapes).map { it.toList() }
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3), listOf(4, 5), listOf(6)), s)
        assertEquals(List(7) { listOf(it) }, PictureLayout.spreads(7, false, shapes).map { it.toList() })
        // A page before a double page stands alone too.
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3)), PictureLayout.spreads(4, true) { if (it == 2) 0.5f else 1.5f }.map { it.toList() })
    }

    @Test fun aSpreadIsFittedAndCenteredAndReadFromItsSide() {
        // Two 3 by 4 pages, fitted to a 1000 by 800 screen's width: 1000 wide, 666.7 tall, centered down.
        val wide = PictureLayout.spread(intArrayOf(1, 2), shapes, PageFit.WIDTH, 1000f, 800f, false)
        assertArrayEquals(intArrayOf(1, 2), wide.pages)
        assertArrayEquals(floatArrayOf(0f, 66.67f, 500f, 733.33f, 500f, 66.67f, 1000f, 733.33f), wide.boxes, 0.01f)
        assertEquals(1000f, wide.contentW, 0.01f)
        assertEquals(800f, wide.contentH, 0.01f)
        // Fitted to the height, wider than the screen: the content grows, and right to left the first page is the right one.
        val tall = PictureLayout.spread(intArrayOf(1, 2), shapes, PageFit.HEIGHT, 1000f, 800f, true)
        assertArrayEquals(intArrayOf(2, 1), tall.pages)
        assertEquals(1200f, tall.contentW, 0.01f)
        assertArrayEquals(floatArrayOf(0f, 0f, 600f, 800f, 600f, 0f, 1200f, 800f), tall.boxes, 0.01f)
        assertEquals(200f, PictureLayout.startX(tall.contentW, 1000f, true), 0.01f)
        assertEquals(0f, PictureLayout.startX(tall.contentW, 1000f, false), 0.01f)
    }

    @Test fun aSpreadFittedToItsPrintShowsThePrintWholeAndCentered() {
        // A 3 by 4 page whose print leaves a tenth all round: 0.6 by 0.8 of the page's height, 1000 by 800 at most.
        val print = floatArrayOf(0.1f, 0.1f, 0.9f, 0.9f)
        val one = PictureLayout.spread(intArrayOf(1), shapes, PageFit.CONTENT, 1000f, 800f, false) { print }
        // The print 600 by 800, centered across; the page's white past the screen's top and foot.
        assertArrayEquals(floatArrayOf(125f, -100f, 875f, 900f), one.boxes, 0.01f)
        assertEquals(1000f, one.contentW, 0.01f)
        assertEquals(800f, one.contentH, 0.01f)
        // Not measured yet: the whole page fitted both ways.
        val unmeasured = PictureLayout.spread(intArrayOf(1), shapes, PageFit.CONTENT, 1000f, 800f, false)
        assertArrayEquals(floatArrayOf(200f, 0f, 800f, 800f), unmeasured.boxes, 0.01f)
        // Two pages: the box round both prints (their gutter kept), fitted to the width; right to left, page 2 on the left.
        val two = PictureLayout.spread(intArrayOf(1, 2), shapes, PageFit.CONTENT, 1000f, 800f, true) { print }
        assertArrayEquals(intArrayOf(2, 1), two.pages)
        assertArrayEquals(floatArrayOf(-55.56f, 29.63f, 500f, 770.37f, 500f, 29.63f, 1055.56f, 770.37f), two.boxes, 0.01f)
        assertEquals(1000f, two.contentW, 0.01f)
    }

    @Test fun aRowRunsDownOrAcrossWithItsGaps() {
        val down = PictureLayout.row(3, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        assertArrayEquals(floatArrayOf(0f, 0f, 500f, 1000f, 0f, 1010f, 500f, 2010f, 0f, 2020f, 500f, 3020f), down.boxes, 0.01f)
        assertEquals(3020f, down.contentH, 0.01f)
        // Across, fitted to the height, read right to left: page 0 at the right end.
        val across = PictureLayout.row(2, { 2f }, PageFit.HEIGHT, PageMove.ACROSS, true, 500f, 800f, 10f)
        assertEquals(810f, across.contentW, 0.01f)
        assertArrayEquals(floatArrayOf(410f, 0f, 810f, 800f, 0f, 0f, 400f, 800f), across.boxes, 0.01f)
        // Fitted to the height, going down: a page wider than the screen widens the content, and the narrow ones are centered.
        val mixed = PictureLayout.row(2, { if (it == 0) 0.5f else 2f }, PageFit.HEIGHT, PageMove.DOWN, false, 500f, 800f, 0f)
        assertEquals(1600f, mixed.contentW, 0.01f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1600f, 800f, 600f, 800f, 1000f, 1600f), mixed.boxes, 0.01f)
        // No pages: the content is the screen.
        val none = PictureLayout.row(0, shapes, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        assertEquals(800f, none.contentH, 0.01f)
    }

    @Test fun theScreenStartsAtAPageAndStaysOnTheContent() {
        val down = PictureLayout.row(3, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        assertArrayEquals(floatArrayOf(0f, 1010f), PictureLayout.start(down, 1, PageMove.DOWN, false, 500f, 800f), 0.01f)
        assertNull(PictureLayout.start(down, 3, PageMove.DOWN, false, 500f, 800f))
        val across = PictureLayout.row(2, { 2f }, PageFit.HEIGHT, PageMove.ACROSS, true, 500f, 800f, 10f)
        assertArrayEquals(floatArrayOf(310f, 0f), PictureLayout.start(across, 0, PageMove.ACROSS, true, 500f, 800f), 0.01f)
        assertEquals(0f, PictureLayout.clamp(-40f, 3020f, 800f), 0.01f)
        assertEquals(2220f, PictureLayout.clamp(5000f, 3020f, 800f), 0.01f)
        // Smaller than what is seen: centered.
        assertEquals(-100f, PictureLayout.clamp(30f, 600f, 800f), 0.01f)
    }

    @Test fun aScreenShowsThePagesItTouches() {
        val down = PictureLayout.row(5, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        val v = PictureLayout.visible(down.boxes, 0f, 900f, 500f, 1700f)
        assertEquals(0, PictureLayout.first(v))
        assertEquals(1, PictureLayout.last(v))
        // Edges touching count: from page 1's foot to page 2's head.
        val g = PictureLayout.visible(down.boxes, 0f, 2010f, 500f, 2020f)
        assertEquals(1, PictureLayout.first(g))
        assertEquals(2, PictureLayout.last(g))
        // Wholly in a gap: none.
        assertEquals(-1L, PictureLayout.visible(down.boxes, 0f, 2012f, 500f, 2018f))
        assertEquals(-1L, PictureLayout.visible(down.boxes, 0f, 9000f, 500f, 9800f))
    }

    /**
     * A row is searched by halving: every rectangle and every middle line, down and across, left to right and right to
     * left, with gaps and without, gives what walking every page gives.
     */
    @Test fun aRowSearchedByHalvingAgreesWithWalkingIt() {
        val shapesOf = listOf<(Int) -> Float>({ 1.4f }, { if (it % 3 == 0) 0.6f else 1.5f })
        var checked = 0
        for (shape in shapesOf) for (move in listOf(PageMove.DOWN, PageMove.ACROSS)) for (rtl in listOf(false, true)) for (gap in listOf(0f, 8f)) {
            val r = PictureLayout.row(37, shape, PageFit.HEIGHT, move, rtl, 400f, 700f, gap)
            val along = if (move == PageMove.DOWN) r.contentH else r.contentW
            var v = -50f
            while (v < along + 50f) {
                val (x0, y0, x1, y1) = if (move == PageMove.DOWN) listOf(0f, v, 400f, v + 700f) else listOf(v, 0f, v + 400f, 700f)
                assertEquals("$move rtl=$rtl gap=$gap at $v", PictureLayout.visible(r.boxes, x0, y0, x1, y1), PictureLayout.visibleInRow(r.boxes, move, x0, y0, x1, y1))
                assertEquals("$move rtl=$rtl gap=$gap middle $v", nearestWalked(r.boxes, move, v), PictureLayout.nearestInRow(r.boxes, move, v))
                checked++
                v += 37.3f
            }
            // On an edge where two pages touch, and in the middle of a gap.
            for (i in 0 until 36) {
                val e = if (move == PageMove.DOWN) r.boxes[i * 4 + 3] else r.boxes[i * 4 + 2]
                assertEquals(nearestWalked(r.boxes, move, e), PictureLayout.nearestInRow(r.boxes, move, e))
                assertEquals(nearestWalked(r.boxes, move, e + gap / 2), PictureLayout.nearestInRow(r.boxes, move, e + gap / 2))
            }
        }
        assertTrue(checked > 1000)
        assertEquals(-1, PictureLayout.nearestInRow(FloatArray(0), PageMove.DOWN, 10f))
        assertEquals(-1L, PictureLayout.visibleInRow(FloatArray(0), PageMove.DOWN, 0f, 0f, 10f, 10f))
    }

    /** The page whose span along the row is nearest `c` (on it, or the closest), the first on a tie: the old walk. */
    private fun nearestWalked(boxes: FloatArray, move: String, c: Float): Int {
        val s = if (move == PageMove.DOWN) 1 else 0
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until boxes.size / 4) {
            val a = boxes[i * 4 + s]
            val b = boxes[i * 4 + s + 2]
            val d = if (c < a) a - c else if (c > b) c - b else 0f
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    @Test fun aPictureHoldsAtMostTwoAndAHalfScreens() {
        val fits = PictureLayout.wholeSize(500.4f, 1000.6f, 500f, 800f)
        assertEquals(500, PictureLayout.first(fits))
        assertEquals(1001, PictureLayout.last(fits))
        // A double page fitted to the height: 4000 by 2000 over a 1000 by 1000 screen, cut to 2.5 screens of pixels.
        val big = PictureLayout.wholeSize(4000f, 2000f, 1000f, 1000f)
        assertEquals(2236, PictureLayout.first(big))
        assertEquals(1118, PictureLayout.last(big))
        assertTrue(PictureLayout.first(PictureLayout.wholeSize(0.1f, 0.1f, 500f, 800f)) >= 1)
    }

    @Test fun aPlaceIsKeptAcrossANewLayout() {
        val down = PictureLayout.row(5, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        // The screen's middle at 3/4 down page 2 (it begins at 2020, 1000 tall); nothing to keep across.
        val k = PictureLayout.keep(down, 0f, 2770f - 400f, 500f, 800f, 1f)!!
        assertEquals(2, k.page)
        assertTrue(k.fx.isNaN())
        assertEquals(0.75f, k.fy, 0.001f)
        // Laid out again on a wider screen: page 2 is now 1200 tall from 2*(1200+10).
        val wider = PictureLayout.row(5, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 600f, 800f, 10f)
        val back = PictureLayout.restore(k, wider, 600f, 800f, 6f)!!
        assertEquals(1f, back[0], 0.001f)
        assertTrue(back[1].isNaN())
        assertEquals(2420f + 900f - 400f, back[2], 0.01f)
        // Everything shown at its fit: nothing to keep.
        val one = PictureLayout.spread(intArrayOf(3), shapes, PageFit.WIDTH, 1000f, 800f, false)
        assertNull(PictureLayout.keep(one, 0f, 0f, 1000f, 800f, 1f))
        // Zoomed in on it: kept, both ways, and the zoom held within its limits.
        val z = PictureLayout.keep(one, 400f, 300f, 1000f, 800f, 4f)!!
        assertEquals(0.525f, z.fx, 0.001f)
        assertEquals(0.5f, z.fy, 0.001f)
        assertEquals(3f, PictureLayout.restore(z, one, 1000f, 800f, 3f)!![0], 0.001f)
        // A middle that is no number (an offset gone wrong): the first page, as before, not an error.
        val row = PictureLayout.row(5, { 2f }, PageFit.WIDTH, PageMove.DOWN, false, 500f, 800f, 10f)
        val odd = PictureLayout.keep(PictureLayout.Laid(intArrayOf(5, 6, 7, 8, 9), row.boxes, row.contentW, row.contentH), 0f, Float.NaN, 500f, 800f, 1f)
        assertEquals(5, odd!!.page)
        // A page no longer laid out (another spread): nothing restored.
        assertNull(PictureLayout.restore(z, PictureLayout.spread(intArrayOf(5), shapes, PageFit.WIDTH, 1000f, 800f, false), 1000f, 800f, 6f))
    }
}
