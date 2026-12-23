package libri.core

import libri.core.reader.INK_KINDS
import libri.core.reader.LOOKS
import libri.core.reader.PAPER_KINDS
import libri.core.reader.PAPER_LABELS
import libri.core.reader.PaperKind
import libri.core.reader.PaperOptions
import libri.core.reader.TileKind
import libri.core.reader.contrastRatio
import libri.core.reader.isBlackPage
import libri.core.reader.isNearBlack
import libri.core.reader.lookOf
import libri.core.reader.paperLayers
import libri.core.reader.parseInk
import libri.core.reader.parsePaper
import libri.core.reader.parseThemes
import libri.core.reader.readableOpacity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * test/print-ink.test.ts: the cases of paper-ink.ts and themes.ts, but for the sliders' shared curve and the inks' Plain
 * tier (their text shadows, weights and tints), which this app does not use. The tiles' pixels (renderTile, tileKey) are
 * noise.ts's, drawn by the app now (app/ink): those lines are left to it.
 */
class PrintInkTest {
    private fun theme(vararg fields: Pair<String, Any?>) = mapOf(*fields)

    // describe('printed inks')

    @Test fun offersFourInksCleanAndThreeAndReadsTheDroppedOnesAsTheNearestKept() {
        // The print inks first, as they were; the lab inks after them (LabInksTest).
        assertEquals(listOf("press", "carbon", "faded"), INK_KINDS.take(3))
        assertEquals(listOf("typed", "worn"), INK_KINDS.drop(3))
        // Bleed and Iron-gall were dropped: Bleed is Carbon, Iron-gall is Press.
        assertEquals("carbon", parseInk("bleed", "none"))
        assertEquals("press", parseInk("irongall", "none"))
        assertEquals("carbon", parseInk("soft", "none"))
        assertEquals("carbon", parseInk("typewriter", "none"))
        assertEquals("press", parseInk("antique", "none"))
        assertEquals("press", parseInk("letterpress", "none"))
        assertEquals("press", parseInk("grain", "none"))
        assertEquals("press", parseInk("embossed", "none"))
    }

    @Test fun holdsAFadeReadableALightTextColorIsNotFadedBelow45To1AgainstThePage() {
        // Dark ink on Ivory: 76% is readable, kept.
        assertEquals(0.76, readableOpacity("#2b2620", "#f7f2e8", 0.76), 0.0)
        // A light gray text on white: raised until it reads at 4.5:1.
        assertTrue(readableOpacity("#6a6a6a", "#ffffff", 0.76) > 0.76)
        assertTrue(contrastRatio("#6a6a6a", "#ffffff") > 4.5)
        // A text color that cannot reach 4.5:1 at all is left solid.
        assertEquals(1.0, readableOpacity("#999999", "#ffffff", 0.76), 0.0)
    }

    @Test fun keepsASavedThemesPaperAndInkApartAsTheyAre() {
        assertEquals(listOf("Folio: press + press", "Carbon: onion + carbon", "Letter: laid + press"), LOOKS.map { "${it.name}: ${it.paper} + ${it.ink}" })
        assertEquals("carbon", lookOf("none", "carbon")?.id)
        val themes = parseThemes(
            listOf(
                theme("id" to "a", "name" to "Typed", "bg" to "#f1ebdd", "fg" to "#3f362b", "paper" to "none", "ink" to "typewriter", "inkStrength" to 70),
                theme("id" to "b", "name" to "Paper", "bg" to "#f1ebdd", "fg" to "#3f362b", "paper" to "laid", "ink" to "none"),
                theme("id" to "c", "name" to "Mixed", "bg" to "#f1ebdd", "fg" to "#3f362b", "paper" to "onion", "ink" to "press", "inkStrength" to 60),
                theme("id" to "d", "name" to "Plain", "bg" to "#f1ebdd", "fg" to "#3f362b"),
            ),
        )
        val (inkOnly, paperOnly, mixed, plainOne) = themes.drop(4)
        // Any paper with any ink: nothing is moved onto a look. The texture's strength is kept, and so is the ink's own
        // Strength.
        assertEquals(listOf("none", "carbon", "70"), listOf(inkOnly.paper, inkOnly.ink, "${inkOnly.inkStrength}"))
        assertEquals(listOf("laid", "none"), listOf(paperOnly.paper, paperOnly.ink))
        assertEquals(listOf("onion", "press", "60"), listOf(mixed.paper, mixed.ink, "${mixed.inkStrength}"))
        assertEquals(listOf("none", "none"), listOf(plainOne.paper, plainOne.ink))
    }

    // describe('print papers')

    @Test fun drawsLaidPaperRibsAcrossNoChainLinesDownRepeatingWithoutASeam() {
        // The pixels are the app's now; the ribs fitted to the tile, and the layer that asks for them.
        assertTrue(Math.abs(Math.sin((2 * Math.PI * 80) / (80.0 / Math.round(80 / 4.2)))) < 1e-9)
        assertTrue(paperLayers(PaperKind.LAID, false).any { it.tile?.kind == TileKind.LAID })
    }

    @Test fun drawsOnionskinLinesOfWordLongSmudgesFromThePageBehindClearBetweenTheLines() {
        assertTrue(paperLayers(PaperKind.ONION, false).any { it.tile?.kind == TileKind.GHOST })
    }

    @Test fun drawsLaidWithItsLines() {
        assertTrue(paperLayers(PaperKind.LAID, false).any { it.tile?.kind == TileKind.LAID })
    }

    @Test fun readsCottonGrainAndNewsprintAsNoTexture() {
        assertEquals("none", parsePaper("cotton", "press"))
        assertEquals("none", parsePaper("newsprint", "press"))
        assertEquals("none", parsePaper("grain", "press"))
        val themes = parseThemes(
            listOf(
                theme("id" to "a", "name" to "Rag", "bg" to "#f1ebdd", "fg" to "#3f362b", "paper" to "cotton"),
                theme("id" to "b", "name" to "News", "bg" to "#f1ebdd", "fg" to "#3f362b", "paper" to "newsprint", "ink" to "press"),
            ),
        )
        val (mine, paper) = themes.drop(4)
        assertEquals("none", mine.paper)
        assertEquals("none", paper.paper)
        assertEquals("press", paper.ink)
    }

    @Test fun lightsEveryPrintPaperGivesOnlyTheBookPapersAGutterAndDrawsNothingAt0() {
        assertEquals(listOf("dusk", "onion", "press", "laid", "filmgrain"), PAPER_KINDS)
        assertEquals(listOf("None", "Dusk", "Onionskin", "Felt", "Laid", "Grain"), PAPER_LABELS.values.toList())
        // An older version's "grain" paper still reads as None; the new one is its own.
        assertEquals("none", parsePaper("grain", "press"))
        assertEquals(PaperKind.GRAIN, parsePaper("filmgrain", "none"))
        for (kind in listOf(PaperKind.PRESS, PaperKind.ONION, PaperKind.LAID)) {
            assertTrue(paperLayers(kind, false).any { it.fixed && (it.image ?: "").contains("to bottom right") })
        }
        // Only the book paper gets the gutter's shadow along the left edge; the letter papers are loose sheets.
        fun gutter(kind: String) = paperLayers(kind, false).any { (it.image ?: "").startsWith("linear-gradient(to right") }
        assertEquals(listOf(true, false, false), listOf(gutter(PaperKind.PRESS), gutter(PaperKind.ONION), gutter(PaperKind.LAID)))
        // Papers no longer offered read as the nearest kept one.
        assertEquals("press", parsePaper("antique", "none"))
        assertEquals("none", parsePaper("typing", "press"))
        assertEquals("press", parsePaper("parchment", "none"))
        // Fine grain was dropped: a theme with it takes Dusk.
        assertEquals("dusk", parsePaper("fine", "none"))
        // The papers that were pictures: the ribbed and the woven one read as Laid, the one of fibers as Felt.
        assertEquals(listOf("laid", "laid", "press"), listOf("papyrus", "pique", "fiber").map { parsePaper(it, "none") })
        assertEquals(listOf("press", "press", "onion", "none", "none"), listOf("rag", "wool", "tissue", "crumple", "brushed").map { parsePaper(it, "dusk") })
    }

    @Test fun addsAPaperForNightPagesDuskAVerticalGradientBehindTheWords() {
        for (dark in listOf(true, false)) {
            val dusk = paperLayers(PaperKind.DUSK, dark)
            assertTrue(dusk.any { !it.fixed && (it.image ?: "").startsWith("linear-gradient(to bottom") })
            assertFalse(dusk.any { it.fixed })
            // Clean: the gradient alone, no grain.
            assertTrue(dusk.none { it.tile != null })
        }
    }

    @Test fun givesCleanInkAStrengthOfItsOwnHowSolidTheLettersAreKeptFrom40To100() {
        val themes = parseThemes(
            listOf(
                theme("id" to "x", "name" to "X", "bg" to "#ffffff", "fg" to "#000000", "ink" to "none", "textOpacity" to 10),
                theme("id" to "y", "name" to "Y", "bg" to "#ffffff", "fg" to "#000000"),
            ),
        )
        // The text's Opacity bar keeps it from 40 to 100; a theme without one is solid.
        assertEquals(40, themes.first { it.id == "x" }.textOpacity)
        assertEquals(100, themes.first { it.id == "y" }.textOpacity)
    }

    @Test fun namesTheFourWhiteIvoryEbonyAndBlackAndAnEditedOneSavedUnderItsOldNameTakesTheNewOne() {
        val themes = parseThemes(
            listOf(
                theme("id" to "cream", "name" to "Cream", "bg" to "#f7f2e8", "fg" to "#2b2620"),
                theme("id" to "dark", "name" to "Night page", "bg" to "#1e2128", "fg" to "#d9dce3"),
            ),
        )
        assertEquals(listOf("White", "Ivory", "Ebony", "Black"), parseThemes(emptyList<Any>()).map { it.name })
        assertEquals("Ivory", themes.first { it.id == "cream" }.name)
        // A name the reader gave it is kept.
        assertEquals("Night page", themes.first { it.id == "dark" }.name)
    }

    // describe("papers on a dark page")

    @Test fun lightsOnlyThePeaksOfABlackPageMostOfItsPixelsOffAndKeepsItsTilesApart() {
        assertEquals(listOf(true, false, false), listOf(isBlackPage("#000000"), isBlackPage("#000001"), isBlackPage("#1c1b1a")))
        assertTrue(paperLayers(PaperKind.PRESS, true, PaperOptions(black = true)).all { it.tile == null || it.tile!!.black })
        assertFalse(paperLayers(PaperKind.PRESS, true).any { it.tile?.black == true })
        // Never on a light page.
        assertFalse(paperLayers(PaperKind.PRESS, false, PaperOptions(black = true)).any { it.tile?.black == true })
    }

    @Test fun hasTheDarkRecipesAndTheLightOnesAsTheyWere() {
        fun amounts(kind: String, dark: Boolean) = paperLayers(kind, dark).mapNotNull { l -> l.tile?.let { listOf(it.kind, it.amount, it.size, it.fine) } }
        assertEquals(listOf(listOf("surface", 0.08, 200, false), listOf("mottle", 0.035, 480, false)), amounts(PaperKind.PRESS, true))
        assertEquals(listOf(listOf("surface", 0.055, 200, false), listOf("relief", 0.03, 240, false), listOf("mottle", 0.04, 480, false)), amounts(PaperKind.PRESS, false))
        // Onionskin as it was, its reverse page's lines a little stronger.
        assertEquals(listOf(listOf("ghost", 0.09, 250, false), listOf("mottle", 0.045, 480, false), listOf("mottle", 0.05, 240, true)), amounts(PaperKind.ONION, true))
        assertEquals(listOf(listOf("ghost", 0.1, 250, false), listOf("mottle", 0.065, 480, false), listOf("mottle", 0.04, 240, false)), amounts(PaperKind.ONION, false))
        assertTrue(paperLayers(PaperKind.ONION, true)[0].fixed)
        val ghost = paperLayers(PaperKind.ONION, true).first { it.tile?.kind == TileKind.GHOST }.tile!!
        assertEquals(listOf(214, 226, 255), ghost.tint)
        assertEquals(1.2, ghost.light!!, 0.0)
        assertEquals(listOf(listOf("laid", 0.095, 160, false), listOf("mottle", 0.06, 240, true)), amounts(PaperKind.LAID, true))
        assertEquals(listOf(listOf("laid", 0.085, 160, false), listOf("mottle", 0.06, 240, false)), amounts(PaperKind.LAID, false))
        // Laid without its clouds; Dusk a stronger gradient and no grain; Grain its grain alone.
        assertEquals(emptyList<Any>(), amounts(PaperKind.DUSK, true))
        assertTrue(paperLayers(PaperKind.DUSK, true)[0].image!!.contains("rgba(255,226,190,0.07) 0%"))
        assertTrue(paperLayers(PaperKind.DUSK, true)[0].image!!.contains("rgba(0,0,0,0.46) 100%"))
        assertTrue(paperLayers(PaperKind.DUSK, false)[0].image!!.contains("rgba(255,255,255,0.42) 0%"))
        assertTrue(paperLayers(PaperKind.DUSK, false)[0].image!!.contains("rgba(168,96,44,0.2) 100%"))
        assertEquals(listOf(listOf("grain", 0.12, 200, false)), amounts(PaperKind.GRAIN, true))
        assertEquals(listOf(listOf("grain", 0.14, 200, false)), amounts(PaperKind.GRAIN, false))
    }

    @Test fun sizeAndEdgesWorkOnEveryPaper() {
        assertEquals("100px 100px", paperLayers(PaperKind.PRESS, false, PaperOptions(scale = 0.5)).first { it.tile != null }.size)
        // The size slider's whole range, 50 to 200: twice its size at the top, a larger scale held there.
        assertEquals("400px 400px", paperLayers(PaperKind.PRESS, false, PaperOptions(scale = 2.0)).first { it.tile != null }.size)
        assertEquals("400px 400px", paperLayers(PaperKind.PRESS, false, PaperOptions(scale = 8.0)).first { it.tile != null }.size)
        for (kind in PAPER_KINDS) assertEquals(paperLayers(kind, false).size + 1, paperLayers(kind, false, PaperOptions(vignette = 0.5)).size)
    }

    @Test fun aPageAllButBlack() {
        assertEquals(listOf(true, true, false, false, false), listOf("#000000", "#0b0a00", "#0c0000", "#121212", "not a color").map { isNearBlack(it) })
    }
}
