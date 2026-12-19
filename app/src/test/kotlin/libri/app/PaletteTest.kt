package libri.app

import libri.app.kit.Palette
import libri.app.kit.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import kotlin.math.pow

/**
 * The themes' colors (kit/Palette): every palette the app can show keeps its words readable on its ground by the WCAG
 * contrast ratio, the derived palettes change only what they say they change, and an old app's theme id finds its half.
 */
class PaletteTest {
    /** WCAG 2's relative luminance of an opaque 0xAARRGGBB color. */
    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** WCAG 2's contrast ratio of two opaque colors, 1 to 21. */
    private fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** What App.pick paints with, by day and by night, on a phone screen and on an e-ink one (Style.of with E-ink on). */
    private val shown: List<Palette> = listOf(false, true).flatMap { night ->
        val phone = Palette.styled(Palette.of(night), if (night) Style.night else Style.day)
        val eink = Palette.styled(Palette.of(night), if (night) Style.night else Style.stillDay).still
        listOf(phone, eink)
    }

    /** The two themes as written, and every palette made from them that the app shows. */
    private val all: List<Palette> = listOf(Palette.DAY, Palette.NIGHT) + shown + shown.map { it.overPage }

    /** Every color field of a palette by name, read from the class so a field added later is checked too. */
    private fun colors(p: Palette): Map<String, Int> = Palette::class.java.declaredFields
        .filter { it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers) }
        .associate { f -> f.isAccessible = true; f.name to f.getInt(p) }

    @Test fun theColorsWordsAreDrawnOnAreOpaque() {
        // A contrast ratio means nothing for a see-through color: what shows depends on what is under it.
        for (p in all) for ((name, c) in listOf("surface" to p.surface, "ink" to p.ink, "muted" to p.muted, "accent" to p.accent,
            "paper" to p.paper, "text" to p.text)) {
            assertEquals("${p.id} $name", 0xFF, (c ushr 24))
        }
    }

    @Test fun inkAndTextMeetSevenToOneOnTheirGround() {
        // WCAG AAA for body text. The book's boxes are filled with the page's paper (Style.pageBoxes), so the ink is
        // drawn on the paper too.
        for (p in all) {
            assertTrue("${p.id} ink on surface: ${contrast(p.ink, p.surface)}", contrast(p.ink, p.surface) >= 7.0)
            assertTrue("${p.id} ink on paper: ${contrast(p.ink, p.paper)}", contrast(p.ink, p.paper) >= 7.0)
            assertTrue("${p.id} text on paper: ${contrast(p.text, p.paper)}", contrast(p.text, p.paper) >= 7.0)
        }
    }

    @Test fun quieterTextMeetsFourAndAHalfToOneOnItsGround() {
        // WCAG AA for text: quieter, but still to be read.
        for (p in all) {
            assertTrue("${p.id} muted on surface: ${contrast(p.muted, p.surface)}", contrast(p.muted, p.surface) >= 4.5)
            assertTrue("${p.id} muted on paper: ${contrast(p.muted, p.paper)}", contrast(p.muted, p.paper) >= 4.5)
        }
    }

    @Test fun theAccentStandsOutFromTheSurfaceAsAPartMust() {
        // WCAG's three to one for the parts of a screen that are not text: a slider's fill, a lit lamp, the open tab.
        for (p in all) assertTrue("${p.id} accent on surface: ${contrast(p.accent, p.surface)}", contrast(p.accent, p.surface) >= 3.0)
    }

    @Test fun aDarkPaletteHasLightWordsOnADarkGroundAndALightOneTheOpposite() {
        for (p in all) {
            assertEquals("${p.id} ink and surface", p.dark, luminance(p.ink) > luminance(p.surface))
            assertEquals("${p.id} text and paper", p.dark, luminance(p.text) > luminance(p.paper))
        }
    }

    @Test fun theWashIsTheAccentFaint() {
        for (p in all) {
            assertEquals(p.id, p.accent and 0xFFFFFF, p.wash and 0xFFFFFF)
            val alpha = p.wash ushr 24
            assertTrue("${p.id} wash alpha $alpha", alpha in 1..0x7F)
        }
        // A selection on the page takes the same two (SelectionLayer).
        assertEquals(Palette.ACCENT_DAY, Palette.DAY.accent)
        assertEquals(Palette.ACCENT_NIGHT, Palette.NIGHT.accent)
    }

    @Test fun overThePageOnlyTheLightShadowGoes() {
        for (p in shown + listOf(Palette.DAY, Palette.NIGHT)) {
            val over = p.overPage
            assertEquals(p.id + "-page", over.id)
            assertEquals(p.dark, over.dark)
            assertEquals(0, over.shadowLight)
            assertEquals(colors(p) - "shadowLight", colors(over) - "shadowLight")
        }
    }

    @Test fun onAnEInkScreenTheDayIsPureBlackOnWhiteWithTheAccentInTheInkAndNothingDims() {
        val day = Palette.styled(Palette.DAY, Style.stillDay)
        val night = Palette.styled(Palette.NIGHT, Style.night)
        for (p in listOf(day, night, Palette.DAY, Palette.NIGHT)) {
            val still = p.still
            assertEquals(p.id + ":still", still.id)
            // Quieter text in the ink, as 16 grays lose it, and no dim, by day and by night.
            assertEquals(still.ink, still.muted)
            assertEquals(0, still.dim)
            if (p.dark) {
                // The night keeps its colors.
                assertEquals(p.ink, still.ink)
                val changed = setOf("muted", "dim")
                assertEquals(p.id, colors(p) - changed, colors(still) - changed)
            } else {
                assertEquals(0xFFFFFFFF.toInt(), still.surface)
                assertEquals(0xFF000000.toInt(), still.ink)
                // The accent in the ink: what it marks is told by its weight, a box or a line, not by a color.
                assertEquals(still.ink, still.accent)
                assertEquals(0xFF767676.toInt(), still.second)
                val changed = setOf("surface", "ink", "muted", "accent", "second", "wash", "dim")
                assertEquals(p.id, colors(p) - changed, colors(still) - changed)
            }
        }
        // Its id differs, so turning E-ink on or off paints the app again.
        assertNotEquals(day.id, day.still.id)
    }

    @Test fun onAnEInkScreenByDayWhatIsOffKeepsInAPanelsBlackAndWhite() {
        // A panel's fast modes draw a pixel black or white by which side of the middle it is: what is off falls on the
        // black side, and is still lighter than the ink.
        for (base in listOf(Palette.DAY, Palette.styled(Palette.DAY, Style.stillDay))) {
            val still = base.still
            for (shift in listOf(16, 8, 0)) assertTrue("${still.id} second, channel $shift", ((still.second shr shift) and 0xFF) < 0x80)
            assertTrue(luminance(still.second) > luminance(still.ink))
        }
    }

    @Test fun aStyledPaletteTakesTheLooksSurfaceAndTextAndItsAccentIsTheText() {
        val look = Style(daySurface = 0xFF101010.toInt(), dayInk = 0xFFEEEEEE.toInt(), nightSurface = 0xFF202020.toInt(),
            nightInk = 0xFFDDDDDD.toInt())
        for (base in listOf(Palette.DAY, Palette.NIGHT)) {
            val p = Palette.styled(base, look)
            assertEquals(base.id + ":eink", p.id)
            assertEquals(base.dark, p.dark)
            assertEquals(if (base.dark) 0xFF202020.toInt() else 0xFF101010.toInt(), p.surface)
            assertEquals(if (base.dark) 0xFFDDDDDD.toInt() else 0xFFEEEEEE.toInt(), p.ink)
            assertEquals(p.ink, p.accent)
            assertEquals(base.wash ushr 24, p.wash ushr 24)
            val changed = setOf("surface", "ink", "accent", "wash")
            assertEquals(base.id, colors(base) - changed, colors(p) - changed)
        }
    }

    @Test fun aLookWithNoColorsOfItsOwnKeepsThePalettes() {
        for (base in listOf(Palette.DAY, Palette.NIGHT)) {
            val p = Palette.styled(base, Style())
            assertEquals(base.surface, p.surface)
            assertEquals(base.ink, p.ink)
            assertEquals(base.ink, p.accent)
        }
    }

    @Test fun anOldAppsThemeIdFindsItsHalf() {
        for (id in listOf("night", "black", "pepper", "ebony", "dusk", "espresso", "dark", "Night", "EBONY")) {
            assertSame(id, Palette.NIGHT, Palette.of(id))
        }
        for (id in listOf("day", "white", "salt", "ivory", "dawn", "sepia", "", "nightfall")) assertSame(id, Palette.DAY, Palette.of(id))
        assertSame(Palette.NIGHT, Palette.of(true))
        assertSame(Palette.DAY, Palette.of(false))
        assertTrue(Palette.NIGHT.dark)
        assertFalse(Palette.DAY.dark)
    }
}
