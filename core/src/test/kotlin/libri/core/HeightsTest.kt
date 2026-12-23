package libri.core

import libri.core.reader.Heights
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the ink reads of a paper's height. */
class HeightsTest {
    @Test fun aHeightsGrainIsHowWideItsRidgesAndValleysAre() {
        // Ribs 16 px apart are ridges and valleys 8 px wide, whichever way they run.
        val side = 64
        val across = IntArray(side * side) { i -> Math.round(128 + 100 * Math.sin(2 * Math.PI * (i % side) / 16.0)).toInt() }
        val down = IntArray(side * side) { i -> Math.round(128 + 60 * Math.sin(2 * Math.PI * (i / side) / 16.0)).toInt() }
        assertEquals(8.0, Heights.grain(side, side) { across[it] }, 0.5)
        assertEquals(8.0, Heights.grain(side, side) { down[it] }, 0.5)
        // A finer weave, a finer grain; a flat tile has none.
        val fine = IntArray(side * side) { i -> Math.round(128 + 100 * Math.sin(2 * Math.PI * (i % side) / 4.0)).toInt() }
        assertEquals(2.0, Heights.grain(side, side) { fine[it] }, 0.4)
        assertEquals(0.0, Heights.grain(side, side) { 128 }, 0.0)
    }
}
