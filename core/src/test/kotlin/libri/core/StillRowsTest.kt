package libri.core

import libri.core.paging.StillPages
import libri.core.paging.StillRows
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A long list with E-ink on. Settings › Fonts with a folder of 38 fonts came up half blank with rows cut through: the
 * whole list was taken for one row, and a page partway down it drew only its lower half.
 */
class StillRowsTest {
    private fun drawn(tops: IntArray, bottoms: IntArray, top: Int, room: Int) = IntArray(2).also { StillRows.drawn(tops, bottoms, tops.size, top, room, it) }

    @Test fun groupsWhoseShadowsReachOverOneAnotherStandOneUnderTheNext() {
        // As measured: a heading, its box 29 px up over it for its shadow, the next heading 42 px under the box's edge.
        assertTrue(StillRows.stacked(intArrayOf(0, 31, 502, 533), intArrayOf(60, 489, 562, 5759), 4))
        // Joined rows, each 6 px into the next.
        assertTrue(StillRows.stacked(intArrayOf(0, 137, 274), intArrayOf(149, 286, 423), 3))
        assertTrue("one thing alone", StillRows.stacked(intArrayOf(5), intArrayOf(80), 1))
    }

    @Test fun cellsSideBySideDoNot() {
        assertFalse(StillRows.stacked(intArrayOf(0, 0, 200, 200), intArrayOf(190, 190, 390, 390), 4))
        assertFalse("a short cell in a tall one's middle", StillRows.stacked(intArrayOf(0, 70), intArrayOf(200, 130), 2))
        assertFalse(StillRows.stacked(IntArray(0), IntArray(0), 0))
    }

    @Test fun aPageDrawsItsWholeRowsAndNoOther() {
        // Rows 137 px apart that share 12 px: from halfway into the row above to halfway into the one after.
        val tops = IntArray(38) { it * 137 }
        val bottoms = IntArray(38) { it * 137 + 149 }
        val pages = StillPages.of(tops, bottoms, 38, room = 1700, overlap = 60)
        for (k in 1 until pages.count - 1) {
            val top = pages.top(k)
            val (from, to) = drawn(tops, bottoms, top, 1700)
            assertTrue("page $k starts on its first row: $from for $top", from in top..top + 12)
            val shown = tops.indices.count { tops[it] >= top && bottoms[it] <= top + 1700 }
            assertTrue("page $k is full: $shown rows", shown >= 11)
            assertTrue("page $k ends on its last row", to <= top + shown * 137 + 12 && to >= top + shown * 137)
        }
    }

    @Test fun aPagePartwayDownATallRowIsDrawnFromItsTop() {
        // One row three pages high: its second page was drawn from its middle, the half over it blank.
        val tops = intArrayOf(0, 100)
        val bottoms = intArrayOf(100, 3100)
        assertArrayEquals(intArrayOf(1040, 2040), drawn(tops, bottoms, 1040, 1000))
        assertArrayEquals(intArrayOf(100, 1100), drawn(tops, bottoms, 100, 1000))
    }
}
