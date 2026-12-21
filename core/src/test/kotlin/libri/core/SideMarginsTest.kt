package libri.core

import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.RANGES
import libri.core.reader.RangeKey
import libri.core.reader.sideMargins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The room beside the text. On a wide screen the text kept one column whatever Sides said until the margins outgrew the
 * blank beside it, which on a phone held sideways they never could: the setting did nothing there.
 */
class SideMarginsTest {
    private fun at(width: Double, margin: Double, fontSize: Double = 18.0) =
        sideMargins(width, DEFAULT_SETTINGS.copy(marginLeft = margin, marginRight = margin, fontSize = fontSize))

    private fun text(width: Double, margin: Double, fontSize: Double = 18.0) = at(width, margin, fontSize).let { width - it.left - it.right }

    @Test fun onAPhoneAMarginIsWhatTheSettingSays() {
        for (m in listOf(0.0, 5.0, 20.0, 60.0, 96.0)) {
            assertEquals(m, at(411.0, m).left, 1e-9)
            assertEquals(m, at(411.0, m).right, 1e-9)
        }
    }

    @Test fun libriSMarginsKeepOneReadableColumnOnAWideScreen() {
        // 36 ems of 18 px, centered: a phone on its side, a tablet.
        for (w in listOf(915.0, 1280.0)) {
            assertEquals(648.0, text(w, DEFAULT_SETTINGS.marginLeft), 1e-9)
            assertEquals(at(w, 20.0).left, at(w, 20.0).right, 1e-9)
        }
    }

    @Test fun everyStepOfSidesMovesTheTextOnEveryScreen() {
        val range = RANGES.getValue(RangeKey.MARGIN_LEFT)
        for (w in listOf(360.0, 411.0, 600.0, 800.0, 915.0, 1280.0)) for (size in listOf(10.0, 18.0, 30.0)) {
            var m = range.min
            while (m < range.max) {
                val less = at(w, m, size).left
                val more = at(w, m + range.step, size).left
                assertTrue("$w wide, $size px, from $m: $less to $more", more >= less + range.step - 1e-9)
                m += range.step
            }
        }
    }

    @Test fun atNoMarginTheTextFillsTheScreen() {
        assertEquals(1280.0, text(1280.0, 0.0), 1e-9)
        assertEquals(915.0, text(915.0, 0.0, 10.0), 1e-9)
    }

    @Test fun theWidestMarginsLeaveAColumnToRead() {
        val most = RANGES.getValue(RangeKey.MARGIN_LEFT).max
        for (w in listOf(360.0, 411.0, 915.0, 1280.0)) assertTrue("$w wide: ${text(w, most, 10.0)}", text(w, most, 10.0) >= 160.0)
    }

    @Test fun aSideSetApartKeepsItsOwn() {
        val s = sideMargins(1280.0, DEFAULT_SETTINGS.copy(marginLeft = 0.0, marginRight = 20.0))
        assertEquals(0.0, s.left, 1e-9)
        assertEquals(20.0 + (1280.0 - 40.0 - 648.0) / 2, s.right, 1e-9)
    }
}
