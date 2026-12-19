package libri.app

import libri.app.kit.CellMath
import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** The joined rows' cells (kit/JoinedCells): how a row's width is shared among its cells. */
class CellMathTest {
    @Test fun equalCellsShareTheRowAndTheLastTakesTheOddPixels() {
        assertArrayEquals(intArrayOf(500, 500), CellMath.widths(1000, IntArray(2), floatArrayOf(1f, 1f), IntArray(2)))
        assertArrayEquals(intArrayOf(333, 333, 335), CellMath.widths(1001, IntArray(3), floatArrayOf(1f, 1f, 1f), IntArray(3)))
    }

    @Test fun aCellAsWideAsItIsLeavesTheRestToTheOthers() {
        // A folder's row: its name taking the width, its close key 132 px.
        assertArrayEquals(intArrayOf(868, 132), CellMath.widths(1000, intArrayOf(0, 132), floatArrayOf(1f, 0f), IntArray(2)))
        // Last looked, taking the width, and Rescan as wide as it is.
        assertArrayEquals(intArrayOf(700, 300), CellMath.widths(1000, intArrayOf(0, 300), floatArrayOf(1f, 0f), IntArray(2)))
    }

    @Test fun noRoomLeftGivesTheSharedCellsNothingNotLess() {
        assertArrayEquals(intArrayOf(0, 1200), CellMath.widths(1000, intArrayOf(0, 1200), floatArrayOf(1f, 0f), IntArray(2)))
    }

    @Test fun aReusedOutIsWrittenWhole() {
        // The row keeps one array across measures: what the last measure left in it counts for nothing.
        assertArrayEquals(intArrayOf(450, 100, 450), CellMath.widths(1000, intArrayOf(0, 100, 0), floatArrayOf(1f, 0f, 1f), intArrayOf(7, 7, 7)))
    }

    @Test fun cellsAllAsWideAsTheyAreKeepTheirWidths() {
        assertArrayEquals(intArrayOf(200, 300), CellMath.widths(1000, intArrayOf(200, 300), floatArrayOf(0f, 0f), IntArray(2)))
    }
}
