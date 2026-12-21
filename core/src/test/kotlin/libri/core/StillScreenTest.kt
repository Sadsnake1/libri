package libri.core

import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.halfTheme
import libri.core.reader.isNightHalf
import libri.core.reader.keepsScreenOn
import libri.core.reader.parseSettings
import libri.core.reader.withHalf
import libri.core.reader.withHalfColors
import libri.core.reader.withHalfLook
import libri.core.reader.withStillScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › General › E-ink, the still screen: one switch. */
class StillScreenTest {
    @Test fun isOffAtFirstAndKeptWhenStored() {
        assertFalse(DEFAULT_SETTINGS.stillScreen)
        val on = withStillScreen(DEFAULT_SETTINGS, true)
        assertTrue(parseSettings(on.toJson()).stillScreen)
        assertFalse(parseSettings(mapOf("stillScreen" to "yes")).stillScreen)
    }

    @Test fun turnedOnTheDayReadsCleanInkInPureBlackOnAPlainPureWhitePageAndTheScreenIsNotKeptOn() {
        // A night page with a paper and an ink, read now, the screen kept on.
        val s = withHalf(withHalfLook(withHalfLook(DEFAULT_SETTINGS, false, paper = "laid", ink = "press"), true, paper = "dusk", ink = "carbon"), night = true)
            .copy(keepScreenOn = true, uiNight = true)
        val on = withStillScreen(s, true)
        val day = halfTheme(on, false)
        assertEquals(listOf("none", "none"), listOf(day.paper, day.ink))
        // Pure white and pure black, not White's near ones: on 16 grays those land a step off.
        assertEquals(listOf("#ffffff", "#000000", "100"), listOf(day.bg, day.fg, "${day.textOpacity}"))
        assertFalse(isNightHalf(on))
        assertEquals(false, on.uiNight)
        assertFalse("the screen is not kept on", keepsScreenOn(on))
        // The night is left as it was, to choose again.
        assertEquals(halfTheme(s, true), halfTheme(on, true))
        // Turned off, the screen is kept on again; the day page stays.
        val off = withStillScreen(on, false)
        assertEquals(on.copy(stillScreen = false), off)
        assertTrue(keepsScreenOn(off))
    }

    /** Keep the screen on is the reader's: E-ink on and then off gives it back as it was, on or off, and only stops it. */
    @Test fun eInkLeavesKeepTheScreenOnAsTheReaderSetIt() {
        for (kept in listOf(true, false)) {
            val s = DEFAULT_SETTINGS.copy(keepScreenOn = kept)
            val on = withStillScreen(s, true)
            assertEquals("set $kept, E-ink on: as set", kept, on.keepScreenOn)
            assertFalse("set $kept, E-ink on: not kept on", keepsScreenOn(on))
            val off = withStillScreen(on, false)
            assertEquals("set $kept, E-ink off again: as set", kept, off.keepScreenOn)
            assertEquals("set $kept, E-ink off again: followed", kept, keepsScreenOn(off))
            assertEquals("off when it was off already", kept, withStillScreen(s, false).keepScreenOn)
        }
    }

    @Test fun aDayPageTheSwitchGaveBeforeIsKeptUntilItIsTurnedOffAndOn() {
        // Turned on by an earlier Libri, which put White's near-white and near-black on the day page.
        val before = withHalfColors(withStillScreen(DEFAULT_SETTINGS, true), false, bg = "#fbfbf8", fg = "#1d1e21")
        val read = parseSettings(before.toJson())
        assertTrue(read.stillScreen)
        assertEquals(listOf("#fbfbf8", "#1d1e21"), halfTheme(read, false).let { listOf(it.bg, it.fg) })
        val again = withStillScreen(withStillScreen(read, false), true)
        assertEquals(listOf("#ffffff", "#000000"), halfTheme(again, false).let { listOf(it.bg, it.fg) })
    }
}
