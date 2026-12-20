package libri.core

import libri.core.paging.StillFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** E-ink pages that fill the screen: a grid's rows sized to the room, and a list's rows grown to it. */
class StillFitTest {
    /** Room, row and gap in px, and the rows a page gets: how many, how tall, how far apart. */
    private fun rows(room: Int, height: Int, gap: Int) = StillFit.grid(room, height, gap).let { listOf(it.count, it.height, it.gap) }

    @Test fun aGridsRowsAreSizedToTheRoom() {
        // A phone's shelf: two rows and a band of 470 px before, three rows a little smaller and none after.
        assertEquals(listOf(3, 466, 31), rows(1460, 480, 30))
        // Three rows fit with 80 px over: they keep their size, the rest between them.
        assertEquals(listOf(3, 440, 70), rows(1460, 440, 30))
        assertEquals(listOf(3, 413, 30), rows(1300, 480, 30))
        // One more row cannot be reached by shrinking under 85%: two rows, the gap grown three times at most.
        assertEquals(listOf(2, 480, 90), rows(1250, 480, 30))
        assertEquals(listOf(8, 112, 0), rows(900, 120, 0))
    }

    @Test fun aGridNeverTakesMoreThanTheRoomNorShrinksARowPastItsShare() {
        for (room in 200..2000 step 37) for (height in 40..900 step 23) for (gap in 0..60 step 7) {
            val r = StillFit.grid(room, height, gap)
            if (height <= room) assertTrue("room $room, rows $height, gap $gap: ${r.used}", r.used <= room)
            assertTrue("room $room, rows $height: a row of ${r.height}", r.height >= minOf(room, (height * StillFit.SMALLEST).toInt()))
            assertTrue("a gap never smaller", r.gap >= gap)
        }
    }

    /**
     * The review of 20 December, 1.1: a list's page spread to its foot drew the next page's first row over its last. A
     * table of rows (height, gap below each) in rooms: on each full page the rows moved never overlap, the last ends by
     * the room's foot, and the first row after starts at or past it.
     */
    @Test fun aSpreadPagesRowsNeverOverlapAndTheNextRowStartsPastItsFoot() {
        for ((height, gap, room) in listOf(Triple(137, 0, 1460), Triple(120, 17, 1460), Triple(96, 12, 1200), Triple(201, 8, 2030), Triple(60, 4, 700))) {
            val tops = IntArray(40) { it * (height + gap) }
            val count = tops.indices.last { tops[it] + height <= room } + 1
            val used = tops[count - 1] + height
            val s = StillFit.shifts(room, used, count)
            if (s.isEmpty()) continue
            for (k in 1 until count) assertTrue("rows $k-1 and $k apart ($height, $gap, $room)", tops[k - 1] + height + s[k - 1] <= tops[k] + s[k])
            assertTrue("the last ends by the foot ($height, $gap, $room)", tops[count - 1] + height + s[count - 1] <= room)
            assertTrue("the next row starts past the foot ($height, $gap, $room)", tops[count] + s[count] >= room)
        }
    }

    @Test fun aListsFullPageGrowsItsRowsAndAShortLastPageStaysAtTheTop() {
        // Ten rows taking 1,370 of 1,460 px: 9 px more each.
        assertEquals(9, StillFit.grow(1460, 1370, 10))
        // A last page of three rows reads as the end: left alone.
        assertEquals(0, StillFit.grow(1460, 411, 3))
        assertEquals(0, StillFit.grow(1460, 1460, 10))
        assertEquals(0, StillFit.grow(1460, 1000, 0))
    }
}
