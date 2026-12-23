package libri.core

import libri.core.reader.AppSettings
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.EndMargins
import libri.core.reader.RANGES
import libri.core.reader.RangeKey
import libri.core.reader.endMargins
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The top and bottom margins, and the lines of text that stay between them. */
class EndMarginsTest {
    private fun set(top: Double, bottom: Double, size: Double = 18.0, line: Double = 1.5): AppSettings =
        DEFAULT_SETTINGS.copy(marginTop = top, marginBottom = bottom, fontSize = size, lineHeight = line)

    private fun lines(height: Double, s: AppSettings): Double = endMargins(height, s).let { (height - it.top - it.bottom) / (s.fontSize * s.lineHeight) }

    private fun EndMargins.are(top: Double, bottom: Double) { assertEquals(top, this.top, 1e-9); assertEquals(bottom, this.bottom, 1e-9) }

    @Test fun marginsAreWhatIsSetWhileFiveLinesStay() {
        endMargins(780.0, set(24.0, 12.0)).are(24.0, 12.0)
        endMargins(780.0, set(120.0, 120.0)).are(120.0, 120.0)
        endMargins(1100.0, set(360.0, 360.0)).are(360.0, 360.0)
        // Exactly five lines, 135 px, and nothing more to give.
        val full = endMargins(780.0, set(345.0, 300.0))
        full.are(345.0, 300.0)
        assertEquals(0.0, full.spare, 1e-9)
        assertEquals(1.0, endMargins(780.0, set(344.0, 300.0)).spare, 1e-9)
    }

    @Test fun fiveLinesStayAtTheMostMargins() {
        val most = RANGES.getValue(RangeKey.MARGIN_TOP).max
        assertEquals(360.0, most, 0.0)
        assertEquals(most, RANGES.getValue(RangeKey.MARGIN_BOTTOM).max, 0.0)
        // A phone upright and on its side, a small e-reader, larger letters.
        for ((height, size) in listOf(780.0 to 18.0, 330.0 to 18.0, 600.0 to 22.0, 780.0 to 40.0)) {
            assertEquals(5.0, lines(height, set(most, most, size)), 1e-9)
        }
    }

    @Test fun bothGiveWayByTheirShare() {
        val m = endMargins(330.0, set(224.0, 112.0))
        // 330 less five lines and Libri's own margins leaves 159 for the 300 asked over them.
        m.are(24.0 + 200.0 * 159.0 / 300.0, 12.0 + 100.0 * 159.0 / 300.0)
        assertEquals(0.0, m.spare, 1e-9)
    }

    @Test fun librisOwnMarginsAndSmallerOnesNeverGiveWay() {
        endMargins(330.0, set(24.0, 12.0, 40.0, 2.6)).are(24.0, 12.0)
        endMargins(330.0, set(0.0, 5.0, 40.0, 2.6)).are(0.0, 5.0)
        endMargins(330.0, set(360.0, 0.0, 40.0, 2.6)).are(24.0, 0.0)
        assertTrue(endMargins(0.0, set(360.0, 360.0)).spare == 0.0)
    }
}
