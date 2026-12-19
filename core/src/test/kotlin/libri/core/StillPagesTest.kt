package libri.core

import libri.core.paging.StillPages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a list's pages begin when it turns a page at a time (core/paging/StillPages): no row cut. */
class StillPagesTest {
    private fun topsOf(p: StillPages) = IntArray(p.count) { p.top(it) }

    @Test fun evenRowsBeginEachPageOnARow() {
        // Rows 100 high, 10 apart; 350 to a page shows three whole (0-100, 110-210, 220-320), the fourth begins a page.
        val p = StillPages.even(first = 0, height = 100, gap = 10, rows = 10, room = 350, overlap = 24)
        assertArrayEquals(intArrayOf(0, 330, 660, 990), topsOf(p))
    }

    @Test fun unevenRowsAreNeverCut() {
        val tops = intArrayOf(0, 40, 200, 230, 500, 520)
        val bottoms = intArrayOf(40, 200, 230, 500, 520, 600)
        val p = StillPages.of(tops, bottoms, tops.size, room = 300, overlap = 24)
        // The page from 230 shows the rows ending at 500 and 520 whole; the next begins at the row it cuts.
        assertArrayEquals(intArrayOf(0, 230, 520), topsOf(p))
        for (k in 0 until p.count) for (i in tops.indices) {
            val inside = tops[i] >= p.top(k) && tops[i] < p.top(k) + 300
            if (inside && i < tops.size - 1) {
                // A row that begins on a page either ends on it or begins the next page.
                assert(bottoms[i] <= p.top(k) + 300 || (k + 1 < p.count && p.top(k + 1) == tops[i])) { "row $i cut on page $k" }
            }
        }
    }

    @Test fun aRowTallerThanAPageGetsPagesOfItsOwn() {
        // A 700-high row between two short ones; 300 to a page, 20 seen again.
        val tops = intArrayOf(0, 100, 800)
        val bottoms = intArrayOf(100, 800, 850)
        val p = StillPages.of(tops, bottoms, 3, room = 300, overlap = 20)
        // The tall row from its top, then 280 further each time until its foot shows, with the short row after it whole.
        assertArrayEquals(intArrayOf(0, 100, 380, 660), topsOf(p))
    }

    @Test fun aListShorterThanAPageIsOnePage() {
        val p = StillPages.even(first = 16, height = 50, gap = 0, rows = 3, room = 400, overlap = 24)
        assertEquals(1, p.count)
        assertEquals(0, p.next(0))
        assertEquals(0, p.back(0))
    }

    @Test fun theLastPageBeginsOnARowAndNoPageComesAfterIt() {
        val p = StillPages.even(first = 0, height = 100, gap = 0, rows = 7, room = 300, overlap = 24)
        assertArrayEquals(intArrayOf(0, 300, 600), topsOf(p))
        assertEquals("on from the last page stays there", 600, p.next(600))
    }

    @Test fun onThenBackLandsWhereItBegan() {
        val p = StillPages.even(first = 0, height = 90, gap = 6, rows = 40, room = 500, overlap = 24)
        for (k in 0 until p.count - 1) assertEquals(p.top(k), p.back(p.next(p.top(k))))
        // Partway down a page, back goes to that page's top first.
        assertEquals(p.top(2), p.back(p.top(2) + 37))
        assertEquals(2, p.pageAt(p.top(2) + 37))
    }

    @Test fun noRowsOrNoRoomIsOnePageAtTheTop() {
        assertEquals(1, StillPages.of(IntArray(0), IntArray(0), 0, room = 300, overlap = 24).count)
        assertEquals(1, StillPages.even(first = 0, height = 10, gap = 0, rows = 5, room = 0, overlap = 24).count)
    }
}
