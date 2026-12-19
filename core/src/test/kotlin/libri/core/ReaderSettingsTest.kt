package libri.core

import libri.core.platform.FileRef
import libri.core.reader.BuiltInFont
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.FONT_LABELS
import libri.core.reader.FONT_WHEEL_LABELS
import libri.core.reader.FontName
import libri.core.reader.FontStyle
import libri.core.reader.RangeKey
import libri.core.reader.StatusItem
import libri.core.reader.TapAction
import libri.core.reader.TapZones
import libri.core.reader.formatSetting
import libri.core.reader.groupFontFiles
import libri.core.reader.halfTheme
import libri.core.reader.withHalfReset
import libri.core.reader.isDark
import libri.core.reader.parseColor
import libri.core.reader.parseFontName
import libri.core.reader.parseSettings
import libri.core.reader.parseThemes
import libri.core.reader.snap
import libri.core.reader.tapAction
import libri.core.reader.themeOf
import libri.core.reader.withWheelFont
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings cases of test/reader-core.test.ts: "reader settings", "fonts folder", "status bar, old settings and
 * links", "reading themes" and "the paragraph indent". Their lines about the book's CSS (bookCss) are ReaderCss's, the
 * engine's reader sheet, and are left to it.
 */
class ReaderSettingsTest {
    // The fonts' wheels name the two long ones short; elsewhere (Settings › Fonts) they keep their whole names.
    @Test fun theWheelsNameBaskervilleAndAtkinsonShort() {
        assertEquals("Baskerville", FONT_WHEEL_LABELS[BuiltInFont.BASKERVILLE])
        assertEquals("Atkinson", FONT_WHEEL_LABELS[BuiltInFont.SANS])
        assertEquals("Literata", FONT_WHEEL_LABELS[BuiltInFont.LITERATA])
        assertEquals(FONT_LABELS.keys, FONT_WHEEL_LABELS.keys)
        assertEquals("Libre Baskerville", FONT_LABELS[BuiltInFont.BASKERVILLE])
    }

    // describe('reader settings')

    @Test fun defaultsEverythingForMissingOrBadInput() {
        assertEquals(DEFAULT_SETTINGS, parseSettings(null))
        assertEquals(DEFAULT_SETTINGS, parseSettings(mapOf("theme" to "purple", "font" to 7, "marginLeft" to "wide", "pageTurn" to "sideways")))
    }

    @Test fun chapterOpeningsAreNoLongerAChoice() {
        // Libri's openings for every book, with no switch: a choice saved before reads as nothing.
        for (saved in listOf("book", "libri")) assertEquals(DEFAULT_SETTINGS, parseSettings(mapOf("chapterOpenings" to saved)))
        assertEquals(DEFAULT_SETTINGS, parseSettings(mapOf("libriOpenings" to false)))
        assertFalse(DEFAULT_SETTINGS.toJson().containsKey("chapterOpenings"))
    }

    @Test fun volumeDownGoesForwardUntilTheReaderSaysUp() {
        // Which volume key turns forward; down at first, as before.
        assertFalse(DEFAULT_SETTINGS.volumeUpForward)
        assertTrue(parseSettings(DEFAULT_SETTINGS.copy(volumeUpForward = true).toJson()).volumeUpForward)
        assertFalse(parseSettings(mapOf("volumeUpForward" to 1)).volumeUpForward)
    }

    @Test fun eInkIsNotOfferedAgainOnceAskedAndSettingsFromBeforeReadAsNotAsked() {
        assertFalse(DEFAULT_SETTINGS.stillScreenAsked)
        // Stored by a version before the offer: no such field, so not asked, and the rest read as stored.
        val before = DEFAULT_SETTINGS.copy(theme = "cream", stillScreen = false).toJson() - "stillScreenAsked"
        assertFalse(parseSettings(before).stillScreenAsked)
        assertEquals("cream", parseSettings(before).theme)
        assertFalse(parseSettings(mapOf("stillScreenAsked" to "yes")).stillScreenAsked)
        // Asked, it stays asked.
        assertTrue(parseSettings(DEFAULT_SETTINGS.copy(stillScreenAsked = true).toJson()).stillScreenAsked)
    }

    @Test fun scansAreAlwaysDrawnAsTheyAre() {
        // More contrast for scans is gone: a choice saved by an older version is let go at the next save.
        assertFalse(parseSettings(mapOf("scanContrast" to true)).toJson().containsKey("scanContrast"))
    }

    @Test fun keepsValidValuesSnappingSlidersToTheirStepsAndBounds() {
        val s = parseSettings(mapOf("theme" to "cream", "font" to "sans", "fontSize" to 500, "lineHeight" to 1.234, "marginLeft" to 33.4, "paragraphIndent" to 1.26, "justify" to false))
        assertEquals(listOf("cream", "sans"), listOf(s.theme, s.font))
        assertEquals(listOf(40.0, 1.25, 33.0, 1.3), listOf(s.fontSize, s.lineHeight, s.marginLeft, s.paragraphIndent))
        assertFalse(s.justify)
        // One way to turn pages always stays on.
        parseSettings(mapOf("tapToTurn" to false, "swipeToTurn" to false)).let { assertEquals(listOf(true, false), listOf(it.tapToTurn, it.swipeToTurn)) }
        parseSettings(mapOf("tapToTurn" to false)).let { assertEquals(listOf(false, true), listOf(it.tapToTurn, it.swipeToTurn)) }
        // Settings that are gone (paragraph size) and tap zones of an older name are left behind.
        assertEquals(DEFAULT_SETTINGS, parseSettings(mapOf("tapZones" to "forward", "paragraphSize" to 160)))
        // Tap zones and keeping the screen on are settings: read back.
        parseSettings(mapOf("tapZones" to "topbottom", "keepScreenOn" to false)).let {
            assertEquals("topbottom", it.tapZones)
            assertFalse(it.keepScreenOn)
        }
        // The way pages go is the book's (the reader's ⋮ menu), not a setting; the slide button's setting is gone too.
        assertEquals(DEFAULT_SETTINGS, parseSettings(mapOf("comicDirection" to "rtl", "slideMode" to false)))
        // The clock, the battery and the switch for the phone's status bar are settings: kept.
        assertEquals(
            DEFAULT_SETTINGS.copy(statusMiddle = StatusItem.CLOCK, statusRight = StatusItem.BATTERY, statusBarWhileReading = false),
            parseSettings(mapOf("statusMiddle" to "clock", "statusRight" to "battery", "statusBarWhileReading" to false)),
        )
        assertEquals(-5.0, snap(RangeKey.LETTER_SPACING, -99.0), 0.0)
        assertEquals(1.5, snap(RangeKey.LINE_HEIGHT, 1.4999999), 0.0)
    }

    /** Not an old case: toJson is the Kotlin side's own (JSON.stringify wrote the record before). */
    @Test fun readsTheStoredFormBackAsItWas() {
        val changed = parseSettings(
            mapOf(
                "theme" to "cream", "fontSize" to 18.3, "brightness" to 0.4, "dictLanguages" to listOf("ro"), "wheelFonts" to listOf("custom:Lora"),
                "themes" to listOf(mapOf("id" to "mine", "name" to "Mine", "bg" to "#101820", "fg" to "#c9b98f", "paperSwatches" to listOf("#111111", "#222222", "#333333"))),
                "engines" to mapOf("pdf" to "foliate"), "shareHidden" to listOf("book:2"), "nightStart" to 1200,
            ),
        )
        for (s in listOf(DEFAULT_SETTINGS, changed)) assertEquals(s, parseSettings(libri.core.util.Json.parse(libri.core.util.Json.write(s.toJson()))))
    }

    @Test fun ignoresTheOldThreeStepMarginSetting() {
        assertEquals(DEFAULT_SETTINGS.marginLeft, parseSettings(mapOf("margin" to 2)).marginLeft, 0.0)
    }

    @Test fun buildsBookCssWithThemeColorsSpacingIndentAndOnlyTheNeededFontFaces() {
        // The sheet itself is ReaderCss's; what the settings say of it:
        // The space between paragraphs in px, not in percent.
        assertEquals("6", formatSetting(RangeKey.PARAGRAPH_SPACING, 6.0))
        // Kept from before version 6 (a percent of the size): 30 % at 19 px is 6 px; from version 6 on, as it is.
        assertEquals(6.0, parseSettings(mapOf("paragraphSpacing" to 30, "fontSize" to 19, "settingsVersion" to 5)).paragraphSpacing, 0.0)
        assertEquals(0.0, parseSettings(mapOf("paragraphSpacing" to 0, "settingsVersion" to 5)).paragraphSpacing, 0.0)
        assertEquals(30.0, parseSettings(mapOf("paragraphSpacing" to 30, "fontSize" to 19, "settingsVersion" to 6)).paragraphSpacing, 0.0)
        // The book's own font is not offered: a stored choice of it reads as Literata.
        assertEquals("literata", parseSettings(mapOf("font" to "publisher")).font)
        assertEquals(60.0, parseSettings(mapOf("wordSpacing" to 200)).wordSpacing, 0.0)
        assertEquals(0.0, DEFAULT_SETTINGS.wordSpacing, 0.0)
    }

    @Test fun formatsSliderValuesForDisplay() {
        assertEquals("18", formatSetting(RangeKey.FONT_SIZE, 18.0))
        // A size saved as a percent of 16 px reads as the same size in px.
        assertEquals(20.0, parseSettings(mapOf("fontSize" to 125)).fontSize, 0.0)
        assertEquals(18.0, parseSettings(mapOf("fontSize" to 18)).fontSize, 0.0)
        assertEquals("1.5", formatSetting(RangeKey.LINE_HEIGHT, 1.5))
        assertEquals("1.55", formatSetting(RangeKey.LINE_HEIGHT, 1.55))
        assertEquals("2.0", formatSetting(RangeKey.PARAGRAPH_INDENT, 2.0))
        assertEquals("24", formatSetting(RangeKey.MARGIN_TOP, 24.0))
    }

    // describe('fonts folder')

    @Test fun readsFamilyWeightAndStyleFromFileNames() {
        assertEquals(FontName("Merriweather", "700", FontStyle.ITALIC), parseFontName("Merriweather-BoldItalic.ttf"))
        assertEquals(FontName("EBGaramond", "400", FontStyle.NORMAL), parseFontName("EBGaramond_Regular.otf"))
        assertEquals(FontName("Crimson Pro", "600", FontStyle.NORMAL), parseFontName("Crimson Pro SemiBold.woff"))
        assertNull(parseFontName("Crimson Pro SemiBold.woff2")) // WOFF2 is not read
        assertEquals(FontName("Lora", "200", FontStyle.NORMAL), parseFontName("Lora-ExtraLight.woff"))
        assertEquals(FontName("Literata", "100 900", FontStyle.NORMAL), parseFontName("Literata[opsz,wght].ttf"))
        assertEquals(FontName("Literata", "100 900", FontStyle.ITALIC), parseFontName("Literata-Italic-VariableFont_opsz,wght.ttf"))
        assertEquals(FontName("Bookerly", "400", FontStyle.NORMAL), parseFontName("Bookerly.ttf"))
        assertEquals(FontName("Open-Sans", "400", FontStyle.NORMAL), parseFontName("Open-Sans.ttf"))
        assertNull(parseFontName("readme.txt"))
    }

    @Test fun groupsFilesIntoFamiliesOneFacePerWeightAndStyle() {
        fun ref(name: String) = FileRef(name, "c://$name", name, 1, "", 0)
        val families = groupFontFiles(listOf("Lora-Bold.ttf", "Lora-Regular.ttf", "Lora-Italic.ttf", "Lora-Regular.otf", "Bookerly.ttf", "notes.txt").map { ref(it) })
        assertEquals(
            listOf("Bookerly" to listOf("400"), "Lora" to listOf("400", "400i", "700")),
            families.map { f -> f.family to f.faces.map { "${it.weight}${if (it.style == FontStyle.ITALIC) "i" else ""}" } },
        )
    }

    @Test fun putsALoadedFolderFontFirstInTheBookCssLiterataUntilThen() {
        // The sheet is ReaderCss's; the choices the settings keep:
        // Caslon and Fell are gone too: they read as Literata.
        assertEquals("literata", parseSettings(mapOf("font" to "caslon")).font)
        assertEquals("literata", parseSettings(mapOf("font" to "fell")).font)
        // Special Elite is gone: a stored typewriter font reads as the default.
        assertEquals("literata", parseSettings(mapOf("font" to "typewriter")).font)
        assertEquals("custom:Lora", parseSettings(mapOf("font" to "custom:Lora")).font)
        assertEquals("literata", parseSettings(mapOf("font" to "custom:")).font)
    }

    @Test fun startsWithNoInkNoPaperAndNoEdgesByDayAndByNight() {
        // A fresh install, and Ink & Paper's Reset, give plain pages, day and night.
        for (night in listOf(false, true)) {
            for (s in listOf(DEFAULT_SETTINGS, withHalfReset(DEFAULT_SETTINGS, night))) {
                val t = halfTheme(s, night)
                assertEquals("none", t.ink)
                assertEquals("none", t.paper)
                assertEquals(0, t.vignette)
            }
        }
    }

    @Test fun setsTheShippedFontsInTheirOwnFacesOnlyTheOneInUse() {
        for (font in listOf("baskerville", "merriweather", "readerly")) assertEquals(font, parseSettings(mapOf("font" to font)).font)
        // Gelasio, TeX Gyre Pagella, Heros, Tinos and Libron are not bundled: a stored one reads as the default.
        for (font in listOf("gelasio", "pagella", "heros", "tinos", "libron")) assertEquals("literata", parseSettings(mapOf("font" to font)).font)
        // Off the wheel too, the rest kept.
        assertEquals(listOf("literata", "readerly"), parseSettings(mapOf("wheelFonts" to listOf("literata", "libron", "readerly"))).wheelFonts)
    }

    @Test fun readsTheFourFontsGoneOn20261125AsTheDefaultInBooksTheStatusBarAndTheReadingList() {
        // Lexend, the fourth, is shipped again: a stored one is Lexend.
        assertEquals("lexend", parseSettings(mapOf("font" to "lexend")).font)
        assertEquals("lexend", parseSettings(mapOf("statusFont" to "lexend", "settingsVersion" to 6)).statusFont)
        val gone = listOf("dyslexic", "garamond", "robotomono")
        for (font in gone) {
            assertEquals("literata", parseSettings(mapOf("font" to font)).font)
            assertEquals(DEFAULT_SETTINGS.statusFont, parseSettings(mapOf("statusFont" to font, "settingsVersion" to 6)).statusFont)
        }
        assertEquals(listOf("literata", "custom:EB Garamond"), parseSettings(mapOf("wheelFonts" to listOf("literata") + gone + "custom:EB Garamond")).wheelFonts)
        // Only those on it: the list as it comes.
        assertEquals(DEFAULT_SETTINGS.wheelFonts, parseSettings(mapOf("wheelFonts" to gone)).wheelFonts)
    }

    @Test fun putsAFontOnTheReadingListAndTakesItOffTheLastOneStaying() {
        assertEquals(listOf("literata", "custom:Lora"), withWheelFont(listOf("literata"), "custom:Lora"))
        assertEquals(listOf("custom:Lora"), withWheelFont(listOf("literata", "custom:Lora"), "literata"))
        val one = listOf("custom:Lora")
        assertSame(one, withWheelFont(one, "custom:Lora"))
    }

    @Test fun tellsABooksAlphabetAndWhichFontsHaveIt() {
        assertEquals(libri.core.reader.Script.CYRILLIC, libri.core.reader.scriptOf("ru"))
        assertEquals(libri.core.reader.Script.CYRILLIC, libri.core.reader.scriptOf("uk-UA"))
        assertEquals(libri.core.reader.Script.CYRILLIC, libri.core.reader.scriptOf("sr"))
        assertNull("Serbian in Latin letters", libri.core.reader.scriptOf("sr-Latn"))
        assertEquals(libri.core.reader.Script.GREEK, libri.core.reader.scriptOf("el"))
        assertNull(libri.core.reader.scriptOf("ro"))
        assertNull(libri.core.reader.scriptOf(""))
        assertTrue(libri.core.reader.fontHas("literata"))
        assertTrue(libri.core.reader.fontHas("phone"))
        assertTrue("a fonts-folder one is not looked into", libri.core.reader.fontHas("custom:Lora"))
        assertFalse(libri.core.reader.fontHas("merriweather"))
        assertFalse(libri.core.reader.fontHas("sans"))
    }

    // describe('status bar, old settings and links')

    @Test fun movesAStatusLineSetOverThePageToTheLineOverTheText() {
        parseSettings(mapOf("statusTop" to true, "statusLeft" to StatusItem.CLOCK, "statusMiddle" to StatusItem.NONE, "statusRight" to StatusItem.BATTERY)).let {
            assertEquals(listOf(StatusItem.CLOCK, StatusItem.NONE, StatusItem.BATTERY), listOf(it.statusTopLeft, it.statusTopMiddle, it.statusTopRight))
            assertEquals(listOf(StatusItem.NONE, StatusItem.NONE, StatusItem.NONE), listOf(it.statusLeft, it.statusMiddle, it.statusRight))
        }
        // Saved again, the two lines are read as they are.
        val both = parseSettings(DEFAULT_SETTINGS.copy(statusTopMiddle = StatusItem.CLOCK).toJson())
        assertEquals(StatusItem.CLOCK, both.statusTopMiddle)
        assertEquals(DEFAULT_SETTINGS.statusLeft, both.statusLeft)
        assertEquals(StatusItem.NONE, DEFAULT_SETTINGS.statusTopLeft)
    }

    @Test fun movesTheOldSans13PxStatusBarToThePhoneFontAndKeepsARealChoice() {
        parseSettings(mapOf("statusFont" to "sans", "statusSize" to 13)).let { assertEquals("system", it.statusFont); assertEquals(11.0, it.statusSize, 0.0) }
        parseSettings(mapOf("statusFont" to "sans", "statusSize" to 15)).let { assertEquals("system", it.statusFont); assertEquals(15.0, it.statusSize, 0.0) }
        parseSettings(mapOf("statusFont" to "ui", "statusSize" to 13)).let { assertEquals("ui", it.statusFont); assertEquals(13.0, it.statusSize, 0.0) }
        assertEquals("literata", parseSettings(mapOf("statusFont" to "serif")).statusFont)
        assertEquals("literata", parseSettings(mapOf("font" to "serif")).font)
        assertEquals("literata", parseSettings(mapOf("statusFont" to "georgia")).statusFont)
        assertEquals("custom:EB Garamond", parseSettings(mapOf("statusFont" to "custom:EB Garamond")).statusFont)
        assertEquals("system", parseSettings(mapOf("statusFont" to "custom:")).statusFont)
        // From version 5 the status bar's wheel offers the reading fonts: 'sans' is Atkinson then.
        assertEquals("sans", parseSettings(mapOf("statusFont" to "sans", "settingsVersion" to 5)).statusFont)
        assertEquals("merriweather", parseSettings(mapOf("statusFont" to "merriweather")).statusFont)
        assertEquals("system", parseSettings(mapOf("statusFont" to "comic")).statusFont)
        // Paragraph mode is gone: a saved one is dropped.
        assertFalse("paragraphMode" in parseSettings(mapOf("paragraphMode" to true)).toJson())
    }

    @Test fun givesBooksBlueLinks() {
        // The links' colors are ReaderCss's; the sliders' words:
        // The texture's size reads 0 to 100 %, ten at a time, the scale under it 50 to 200: from half the paper's own size
        // to twice it (at eight times most papers were far too coarse; the old 10 %, 1.25 times, now stands at 50 %).
        assertEquals(listOf("0%", "10%", "50%", "100%"), listOf("50", "65", "125", "200").map { formatSetting(RangeKey.PAPER_SCALE, it.toDouble()) })
        val r = libri.core.reader.RANGES.getValue(RangeKey.PAPER_SCALE)
        assertEquals(listOf(50.0, 200.0, 15.0), listOf(r.min, r.max, r.step))
    }

    // describe('reading themes')

    @Test fun keepsTheBuiltInThemesAddsYourOwnAndMovesOldPaperAndInkOntoTheThemeInUse() {
        val themes = parseThemes(
            listOf(
                // Sepia and Dusk are gone: a saved one is dropped, edits and all.
                mapOf("id" to "sepia", "bg" to "#eee8d5", "paper" to "cotton"),
                mapOf("id" to "dusk", "name" to "Dusk", "bg" to "#26221d", "fg" to "#ddd3c2"),
                mapOf("id" to "mine", "name" to "Night owl", "bg" to "#101820", "fg" to "#c9b98f", "ink" to "bleed", "paper" to "velvet"),
                mapOf("id" to 7),
                // A Dark kept as one's own (with a paper) is the built-in, as edited; its old name is the new one, Ebony.
                mapOf("id" to "dark", "name" to "Dark", "bg" to "#1e2128", "fg" to "#d9dce3", "paper" to "cotton"),
            ),
        )
        assertEquals(listOf("light", "cream", "dark", "black", "mine"), themes.map { it.id })
        themes[2].let { assertEquals(listOf("Ebony", "none", "true"), listOf(it.name, it.paper, "${it.builtIn}")) }
        // A paper the app does not know is none; the ink stays as it is (paper and ink are apart).
        themes[4].let { assertEquals(listOf("Night owl", "carbon", "none", "false"), listOf(it.name, it.ink, it.paper, "${it.builtIn}")) }
        assertEquals(true, isDark(themes[4]))
        // Two light built-ins, then two dark.
        assertEquals(listOf(false, false, true, true), themes.take(4).map { isDark(it) })
        assertEquals(false, isDark(themes[0].copy(bg = "#f1ebdd")))
        assertEquals(21.0, contrast("#000000", "#ffffff"), 0.005)
        assertEquals("#aabbcc", parseColor("#ABC", "#000"))
        assertEquals("#000", parseColor("red", "#000"))
        val migrated = parseSettings(mapOf("theme" to "cream", "paper" to "parchment", "ink" to "letterpress"))
        // Inks and papers dropped read as the nearest kept, on one of the four looks (Aged paper with an old ink is Folio).
        migrated.themes.first { it.id == "cream" }.let { assertEquals(listOf("press", "press"), listOf(it.paper, it.ink)) }
        parseSettings(mapOf("theme" to "cream", "paper" to "aged", "ink" to "carbon")).themes.first { it.id == "cream" }.let {
            assertEquals(listOf("press", "press"), listOf(it.paper, it.ink))
        }
        assertEquals("none", migrated.themes.first { it.id == "dark" }.paper)
        // The old E-ink setting is gone: a stored one is let go.
        assertFalse("eInk" in parseSettings(mapOf("eInk" to true)).toJson())
        themeOf(parseSettings(mapOf("theme" to "dark"))).let { assertEquals("#1c1b1a", it.theme.bg); assertEquals(true, it.dark) }
        // A day or night pick of Sepia or Dusk reads as Cream or Dark.
        parseSettings(mapOf("theme" to "dusk", "dayTheme" to "sepia", "nightTheme" to "dusk")).let {
            assertEquals(listOf("dark", "cream", "dark"), listOf(it.theme, it.dayTheme, it.nightTheme))
        }
        // Cream and Dark are themes again.
        parseSettings(mapOf("theme" to "cream", "dayTheme" to "cream", "nightTheme" to "dark")).let {
            assertEquals(listOf("cream", "cream", "dark"), listOf(it.theme, it.dayTheme, it.nightTheme))
        }
    }

    @Test fun turnsTapsIntoPageTurnsLeftBackRightForwardTheMiddleTheMenus() {
        assertEquals(TapAction.PREV, tapAction(true, 10.0, 400.0, 800.0))
        assertEquals(TapAction.NEXT, tapAction(true, 390.0, 400.0, 800.0))
        assertEquals(TapAction.MENU, tapAction(true, 200.0, 400.0, 800.0))
        assertEquals(TapAction.MENU, tapAction(false, 10.0, 400.0, 800.0))
    }

    @Test fun turnsTapsTheOtherWaysTooBothSidesForwardOrTheTopBackAndTheBottomForward() {
        assertEquals(TapAction.NEXT, tapAction(true, 10.0, 400.0, 800.0, TapZones.BOTH))
        assertEquals(TapAction.NEXT, tapAction(true, 390.0, 400.0, 800.0, TapZones.BOTH))
        assertEquals(TapAction.MENU, tapAction(true, 200.0, 400.0, 800.0, TapZones.BOTH))
        assertEquals(TapAction.PREV, tapAction(true, 10.0, 400.0, 800.0, TapZones.TOPBOTTOM, 100.0))
        assertEquals(TapAction.NEXT, tapAction(true, 390.0, 400.0, 800.0, TapZones.TOPBOTTOM, 700.0))
        assertEquals(TapAction.MENU, tapAction(true, 10.0, 400.0, 800.0, TapZones.TOPBOTTOM, 400.0))
    }

    // describe('the paragraph indent')

    @Test fun is2ByDefaultAnUntouched15FromBeforeMovesToItOneSetSinceStays() {
        assertEquals(2.0, DEFAULT_SETTINGS.paragraphIndent, 0.0)
        assertEquals(2.0, parseSettings(mapOf("paragraphIndent" to 1.5, "settingsVersion" to 3)).paragraphIndent, 0.0)
        assertEquals(1.5, parseSettings(mapOf("paragraphIndent" to 1.5, "settingsVersion" to 4)).paragraphIndent, 0.0)
        assertEquals(1.2, parseSettings(mapOf("paragraphIndent" to 1.2, "settingsVersion" to 3)).paragraphIndent, 0.0)
    }
}
