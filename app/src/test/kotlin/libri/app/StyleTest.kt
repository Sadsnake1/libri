package libri.app

import libri.app.kit.Palette
import libri.app.kit.Style
import libri.app.kit.Tokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The look's two halves (kit/Style): Style.of picks the day's or the night's, the night lights no pixel an OLED screen
 * keeps off, the day with E-ink on casts no shadow and is pure black on pure white, a half with no shadow shows a part
 * that is on by its box, and switching halves moves nothing.
 */
class StyleTest {
    /** Runs `check` with the E-ink switch at `on`, as App sets it, and puts it back. */
    private fun withStill(on: Boolean, check: () -> Unit) {
        val was = Tokens.still
        Tokens.still = on
        try { check() } finally { Tokens.still = was }
    }

    @Test fun ofDarkGivesTheNightsHalfAndOtherwiseTheDays() = withStill(false) {
        assertSame(Style.night, Style.of(true))
        assertSame(Style.day, Style.of(false))
        assertNotEquals(Style.day, Style.night)
    }

    @Test fun byNightTheSurfaceIsBlackWithNoGrainAndNoShadow() {
        val night = Style.night
        assertEquals(0xFF000000.toInt(), night.nightSurface)
        assertEquals(0xFF000000.toInt(), Palette.styled(Palette.NIGHT, night).surface)
        assertEquals(0f, night.grain)
        assertTrue("a shadow by night", night.distance == 0f || night.shade == 0f)
    }

    @Test fun byDayWithEInkOnNothingCastsAShadowAndAPartThatIsOnShowsItsBox() {
        withStill(true) {
            val day = Style.of(false)
            assertSame(Style.stillDay, day)
            assertEquals(0f, day.distance)
            assertEquals(0f, day.shade)
            assertTrue(day.boxOn)
            // Only the shadow goes: the rest is the day's.
            assertEquals(Style.day.copy(distance = 0f, shade = 0f), day)
            // The night is the night's, E-ink or not.
            assertSame(Style.night, Style.of(true))
        }
        // E-ink off gives the day's shadow back.
        withStill(false) {
            assertSame(Style.day, Style.of(false))
            assertTrue("no shadow by day", Style.day.distance > 0f && Style.day.shade > 0f)
        }
    }

    @Test fun byDayWithEInkOnTheLookIsPureBlackOnPureWhiteAndTheNightKeepsItsColors() = withStill(true) {
        // As App.pick makes it: the look's colors, then the e-ink palette's.
        val day = Palette.styled(Palette.of(false), Style.of(false)).still
        assertEquals(0xFFFFFFFF.toInt(), day.surface)
        for (c in listOf(day.ink, day.muted, day.accent)) assertEquals(0xFF000000.toInt(), c)
        val night = Palette.styled(Palette.of(true), Style.of(true)).still
        assertEquals(Style.night.nightSurface, night.surface)
        assertEquals(Style.night.nightInk, night.ink)
    }

    @Test fun aHalfThatCastsNoShadowBoxesAPartThatIsOn() {
        // With no shadow and no well, a part pressed in because it is on would look like one that is off.
        for ((name, s) in listOf("day" to Style.day, "night" to Style.night, "day with E-ink" to Style.stillDay)) {
            val shadow = s.distance > 0f && s.shade > 0f
            val sinks = s.wells > 0f && shadow
            if (!sinks) assertTrue("$name: no shadow, no box", s.boxOn)
        }
    }

    @Test fun switchingHalvesMovesNothing() {
        // Day and night are one look, and so is the day with E-ink: where the bars, boxes and the dictionary card stand,
        // and their shapes, are the same. A part's room is its lift's (Surface.margin), whatever its shadow.
        for ((name, other) in listOf("night" to Style.night, "day with E-ink" to Style.stillDay)) {
            val day = Style.day
            assertEquals(name, day.corners, other.corners)
            assertEquals(name, day.round, other.round)
            assertEquals(name, day.outline, other.outline)
            assertEquals(name, day.flatKeys, other.flatKeys)
            assertEquals(name, day.separators, other.separators)
            assertEquals(name, day.boxedTop, other.boxedTop)
            assertEquals(name, day.floatingBars, other.floatingBars)
            assertEquals(name, day.dictionaryAtFoot, other.dictionaryAtFoot)
            assertEquals(name, day.pageBoxes, other.pageBoxes)
            assertEquals(name, day.coverOutline, other.coverOutline)
        }
    }
}
