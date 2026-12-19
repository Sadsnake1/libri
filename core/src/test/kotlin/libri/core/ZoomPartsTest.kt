package libri.core

import libri.core.reader.ZoomParts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E-ink: a zoomed page by parts (core/reader/ZoomParts), on an upright page that fills a 1000 by 1400 view at 1×. */
class ZoomPartsTest {
    private fun parts(zoom: Float, rightToLeft: Boolean = false) = ZoomParts.of(1000f, 1400f, 1000f, 1400f, zoom, rightToLeft)

    @Test fun atOneTimesThePageIsOnePart() {
        assertArrayEquals(floatArrayOf(0f, 0f), parts(1f), 0f)
        // A page narrower than the view is one part too, centered.
        assertArrayEquals(floatArrayOf(-150f, -200f), ZoomParts.of(700f, 1000f, 1000f, 1400f, 1f, false), 0.01f)
    }

    @Test fun atTwoTimesThreeAcrossAndThreeDownReadAcrossFirst() {
        // Half a view each way: two halves would only meet, so three, each overlapping the next by half.
        assertArrayEquals(floatArrayOf(
            0f, 0f, 250f, 0f, 500f, 0f,
            0f, 350f, 250f, 350f, 500f, 350f,
            0f, 700f, 250f, 700f, 500f, 700f,
        ), parts(2f), 0.01f)
    }

    @Test fun atThreeTimesFourEachWay() {
        val p = parts(3f)
        assertEquals(16, p.size / 2)
        // The first row, across: a third of the page is seen, and the four stops reach its right edge.
        assertArrayEquals(floatArrayOf(0f, 0f, 222.22f, 0f, 444.44f, 0f, 666.67f, 0f), p.copyOfRange(0, 8), 0.01f)
        // The last part shows the page's foot at its right.
        assertArrayEquals(floatArrayOf(666.67f, 933.33f), p.copyOfRange(30, 32), 0.01f)
    }

    @Test fun neighborsOverlapByATenthOrMore() {
        for (zoom in listOf(1.3f, 2f, 2.5f, 3f, 4f, 6f)) {
            val p = parts(zoom)
            val seenW = 1000f / zoom
            for (i in 1 until p.size / 2) {
                if (p[i * 2 + 1] != p[i * 2 - 1]) continue
                assertTrue("zoom $zoom, part $i", p[i * 2] - p[i * 2 - 2] <= seenW * 0.9f + 0.01f)
            }
        }
    }

    @Test fun aRightToLeftBookReadsEachRowFromTheRight() {
        assertArrayEquals(floatArrayOf(
            500f, 0f, 250f, 0f, 0f, 0f,
            500f, 350f, 250f, 350f, 0f, 350f,
            500f, 700f, 250f, 700f, 0f, 700f,
        ), parts(2f, rightToLeft = true), 0.01f)
    }

    @Test fun theStepPastTheLastPartGoesToTheNextPageAtItsFirst() {
        assertEquals(4, ZoomParts.next(3, 9, true))
        assertEquals(2, ZoomParts.next(3, 9, false))
        assertNull(ZoomParts.next(8, 9, true))
        assertEquals(0, ZoomParts.landing(9, true))
        // Back past the first part: the page before, at its last.
        assertNull(ZoomParts.next(0, 9, false))
        assertEquals(8, ZoomParts.landing(9, false))
        // A page shown whole is one part: a step turns at once.
        assertNull(ZoomParts.next(0, 1, true))
    }

    @Test fun theViewIsOnThePartNearestItsCorner() {
        val p = parts(2f)
        assertEquals(0, ZoomParts.nearest(p, 10f, -5f))
        assertEquals(4, ZoomParts.nearest(p, 240f, 360f))
        assertEquals(8, ZoomParts.nearest(p, 900f, 900f))
    }
}
