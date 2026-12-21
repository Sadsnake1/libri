package libri.app

import libri.app.kit.Strings
import libri.app.screens.library.CoverFrame
import libri.app.screens.player.PlayerScreen
import org.junit.Assert.assertEquals
import org.junit.Test

/** The lines Libri composes from counts and names read right at their edges: one, none, both. */
class ComposedLinesTest {
    @Test fun theFormatsGoOnOneLineWithDotsBetween() {
        assertEquals("48 EPUB  ·  9 PDF  ·  2 MOBI", Strings.Common.apart(listOf("48 EPUB", "9 PDF", "2 MOBI")))
        assertEquals("1 EPUB", Strings.Common.apart(listOf("1 EPUB")))
    }

    @Test fun theDrawersSayWhoAndHowFar() {
        assertEquals("Read by J. Hays · 24% heard", Strings.Player.heardSoFar(Strings.Player.readBy("J. Hays"), 24))
        assertEquals("24% heard", Strings.Player.heardSoFar("", 24))
        assertEquals("Lewis Carroll · 7% read", Strings.Reader.readSoFar("Lewis Carroll", 7))
    }

    @Test fun aSpeedShowsOneDecimalOrTwoForAQuarter() {
        assertEquals("1.0×", PlayerScreen.speedLabel(1f))
        assertEquals("1.5×", PlayerScreen.speedLabel(1.5f))
        assertEquals("1.25×", PlayerScreen.speedLabel(1.25f))
    }

    @Test fun aCoverSaysHowFarAndNeverNoneOnceOpened() {
        assertEquals("Not started", CoverFrame.said(0.0, opened = false, audio = false))
        assertEquals("1% read", CoverFrame.said(0.0, opened = true, audio = false))
        assertEquals("37% heard", CoverFrame.said(0.375, opened = true, audio = true))
        assertEquals("Finished", CoverFrame.said(1.0, opened = true, audio = false))
    }
}
