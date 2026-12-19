package libri.core

import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.NAV_GROUPS
import libri.core.reader.Navigation
import libri.core.reader.PageDirection
import libri.core.reader.PageFit
import libri.core.reader.PageMove
import libri.core.reader.PageSpread
import libri.core.reader.directionOf
import libri.core.reader.navigationOf
import libri.core.reader.pagesInert
import libri.core.reader.parseSettings
import libri.core.reader.parseThemes
import libri.core.reader.settingsRecord
import libri.core.stats.FINISHED_SORT_LABELS
import libri.core.stats.FinishedDiffers
import libri.core.stats.FinishedInclude
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedSort
import libri.core.stats.finishedDiffers
import libri.core.stats.finishedSortWords
import libri.core.stats.sortFinished
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * The cases of other old test files that read the settings (parseSettings) or the themes: each class names its file. The
 * lines of those cases about another module (the app theme's colors, the shelf's sorts, a review's length) are that
 * module's and are left to its port.
 */

/** test/appearance.test.ts: Ebony's colors, the look setting, the text shadow gone. */
class AppearanceSettingsTest {
    @Test fun carriesAnEbonyEditedBeforeTheNewColorsToThemAndKeepsAColorTheReaderPicked() {
        val old = parseThemes(listOf(mapOf("id" to "dark", "name" to "Dark", "bg" to "#1e2128", "fg" to "#d9dce3", "paper" to "cotton")))[2]
        assertEquals(listOf("Ebony", "#1c1b1a", "#e9e7e4", "none"), listOf(old.name, old.bg, old.fg, old.paper))
        // An older, brownish Ebony goes grayer too.
        val brown = parseThemes(listOf(mapOf("id" to "dark", "name" to "Ebony", "bg" to "#1a1615", "fg" to "#eae4df", "ink" to "press")))[2]
        assertEquals(listOf("#1c1b1a", "#e9e7e4", "press"), listOf(brown.bg, brown.fg, brown.ink))
        val picked = parseThemes(listOf(mapOf("id" to "dark", "bg" to "#101820", "fg" to "#d9dce3")))[2]
        assertEquals(listOf("#101820", "#e9e7e4"), listOf(picked.bg, picked.fg))
        // Only Ebony: a theme of one's own in the old colors keeps them.
        val mine = parseThemes(listOf(mapOf("id" to "mine", "name" to "Mine", "bg" to "#1e2128", "fg" to "#d9dce3"))).first { it.id == "mine" }
        assertEquals(listOf("#1e2128", "#d9dce3"), listOf(mine.bg, mine.fg))
    }

    @Test fun takesAnAppThemesOwnGraysAndMixesAReadingPagesFromItsColors() {
        // The page's own colors read (the grays mixed from them are Appearance.kt's).
        assertTrue(contrast("#e9e7e4", "#1c1b1a") >= 4.5)
    }

    @Test fun hasNoTextShadowButAnInksOwnASavedOneIsIgnored() {
        assertFalse("textShadow" in parseSettings(mapOf("textShadow" to true)).toJson())
    }

    @Test fun turnsTheOldPureBlackLookIntoTheBlackTheme() {
        val s = parseSettings(mapOf("amoled" to true, "ui" to "dark", "theme" to "dark", "nightTheme" to "dark"))
        assertEquals("black", s.theme)
        assertEquals("black", s.nightTheme)
        // The switch is gone: whoever had it on gets the Black theme at night; without it, Dark stays Dark.
        assertEquals("black", parseSettings(mapOf("amoled" to true, "look" to "auto", "nightTheme" to "dark")).nightTheme)
        assertEquals("dark", parseSettings(mapOf("look" to "auto", "nightTheme" to "dark")).nightTheme)
    }
}

/** test/home.test.ts: the shelf's view kept. The theme editor's swatches are left out: this app's editor has none. */
class HomeSettingsTest {
    @Test fun remembersTheGridOrListAndTheFilterAndFallsBackOnBadValues() {
        assertEquals("grid", parseSettings(null).shelfView)
        assertEquals("list", parseSettings(mapOf("shelfView" to "list")).shelfView)
        assertEquals("grid", parseSettings(mapOf("shelfView" to "cards")).shelfView)
    }
}

/** test/library.test.ts: the way pages go, one setting for every book (the book's own record is Library.kt's). */
class LibrarySettingsTest {
    @Test fun letsGoOfTheWayABookOfPicturesWasReadKeptWithItBefore() {
        assertEquals("ltr", parseSettings(null).pageDirection)
        assertEquals("rtl", parseSettings(mapOf("pageDirection" to "rtl")).pageDirection)
        assertEquals("ltr", parseSettings(mapOf("pageDirection" to "up")).pageDirection)
    }
}

/** test/sort-filter.test.ts: a shelf saved with a sort that went, and Reviews' sorts (the sheet is the app's). */
class SortFilterSettingsTest {
    @Test fun leaveOutSeriesAndCollectionAndReadAShelfSavedWithOneAsRecentlyReadItsUsualWayRound() {
        parseSettings(mapOf("bookSort" to "series", "bookSortReverse" to true)).let { assertEquals("recent", it.bookSort); assertFalse(it.bookSortReverse) }
        parseSettings(mapOf("bookSort" to "title", "bookSortReverse" to true)).let { assertEquals("title", it.bookSort); assertTrue(it.bookSortReverse) }
    }

    @Test fun haveTheirOwnUsualStarsMostFirstAndAll() {
        assertEquals(listOf("Date finished", "Stars", "Title", "Author"), FINISHED_SORT_LABELS.values.toList())
        assertEquals(FinishedDiffers(sort = false, filter = false), finishedDiffers(FinishedSort.STARS, false, FinishedInclude.BOTH))
        assertEquals(FinishedDiffers(sort = true, filter = false), finishedDiffers(FinishedSort.STARS, true, FinishedInclude.BOTH))
        assertEquals(FinishedDiffers(sort = true, filter = true), finishedDiffers(FinishedSort.DATE, false, FinishedInclude.AUDIO))
    }

    @Test fun sayTheWayTheyRun() {
        assertEquals(listOf("Date finished, newest first", "Date finished, oldest first"), listOf(false, true).map { finishedSortWords(FinishedSort.DATE, it) })
        assertEquals(listOf("Stars, most first", "Stars, fewest first"), listOf(false, true).map { finishedSortWords(FinishedSort.STARS, it) })
        assertEquals("Title, Z to A", finishedSortWords(FinishedSort.TITLE, true))
    }
}

/** test/rate-share.test.ts: Reviews by author, and the Finished view kept (the stars drawn are the app's). */
class RateShareSettingsTest {
    private fun item(key: String, title: String, author: String, stars: Double = 0.0) =
        FinishedItem(key = key, kind = "book", id = key, title = title, author = author, narrator = "", finishedOn = 0, stars = stars, line = "", hasCover = false)

    @Test fun sortsTheFinishedScreenByAuthorThoseWithoutOneLastThenByTitle() {
        val list = listOf(item("a", "Zed", "Brontë"), item("b", "Alpha", ""), item("c", "Emma", "Austen"), item("d", "Persuasion", "Austen"))
        assertEquals(listOf("c", "d", "a", "b"), sortFinished(list, FinishedSort.AUTHOR).map { it.key })
    }

    @Test fun remembersTheFinishedViewAndOrderAndTheShareShapeAndLookWithDefaultsForBadValues() {
        fun kept(stored: Map<String, Any?>?) = parseSettings(stored).let { listOf(it.finishedView, it.finishedSort, it.shareBoard) }
        assertEquals(listOf("grid", "stars", "wall"), kept(null))
        assertEquals(listOf("list", "author", "year"), kept(mapOf("finishedView" to "list", "finishedSort" to "author", "shareBoard" to "year")))
        assertEquals(listOf("grid", "stars", "wall"), kept(mapOf("finishedView" to "x", "finishedSort" to "x", "shareBoard" to "x")))
    }
}

/** test/share-settings.test.ts (the review line's length is Review.kt's). */
class ShareSettingsStoredTest {
    @Test fun hasNoBiggerFavoritesToKeepTheWallAlwaysHasThem() {
        assertFalse("shareBigFavourites" in parseSettings(mapOf("shareBigFavourites" to false, "shareRatingSize" to "strong")).toJson())
    }

    @Test fun hasOneShapeNowNoShapeIsStoredAndTheBoardUsedLastComesBack() {
        assertFalse("shareSize" in parseSettings(mapOf("shareSize" to "story")).toJson())
        assertEquals("wall", parseSettings(emptyMap<String, Any?>()).shareBoard)
        assertEquals("tiers", parseSettings(mapOf("shareBoard" to "tiers")).shareBoard)
        assertEquals("wall", parseSettings(mapOf("shareBoard" to "podium")).shareBoard)
    }

    // The Tiers board goes by stars alone: the reader's own rows are not kept, and stored ones go at the next save.
    @Test fun theOwnTierListIsNotKeptAndAStoredOneGoesAtTheNextSave() {
        val mine = mapOf("rows" to listOf(mapOf("id" to "dnf", "name" to "DNF", "keys" to listOf("book:1"))))
        val old = DEFAULT_SETTINGS.toJson() + mapOf("ownTiers" to mine, "shareOwnTiers" to true)
        val written = settingsRecord(parseSettings(old), old)
        assertFalse("ownTiers" in written)
        assertFalse("shareOwnTiers" in written)
    }
}

/** The eye fatigue reminder is gone: a stored switch or time is let go. */
class EyeBreakGoneTest {
    @Test fun aStoredReminderIsLetGoAndNeverWritten() {
        val s = parseSettings(mapOf("breakReminder" to true, "breakMinutes" to 45))
        assertFalse("breakReminder" in s.toJson())
        assertFalse("breakMinutes" in s.toJson())
    }
}

/** test/scrolled-text.test.ts: the switch (the layout and the screens counted are the engine's). */
class ScrolledTextSettingsTest {
    @Test fun isASwitchOfItsOwnOnWithEitherWayOfTurningBuild85sScrollTurnIsSidewaysWithItOn() {
        assertFalse(DEFAULT_SETTINGS.scrollText)
        assertTrue(parseSettings(mapOf("pageTurn" to "vertical", "scrollText" to true)).scrollText)
        assertTrue(parseSettings(mapOf("pageTurn" to "scroll")).scrollText)
        assertFalse(parseSettings(mapOf("pageTurn" to "none")).scrollText)
        // Scrolled text is turned by taps too unless Scroll alone was chosen, and a saved choice reads back.
        assertTrue(DEFAULT_SETTINGS.scrollTaps)
        assertFalse(parseSettings(mapOf("scrollText" to true, "scrollTaps" to false)).scrollTaps)
        assertFalse(parseSettings(DEFAULT_SETTINGS.copy(scrollTaps = false).toJson()).scrollTaps)
    }
}

/** test/reader-bars.test.ts ("Navigation"); the sheet itself and foliate's attributes are the app's. */
class NavigationSettingsTest {
    private fun moveAndFit(stored: Map<String, Any?>) = parseSettings(stored).let { listOf(it.pageMove, it.pageFit) }

    @Test fun readsWhatIsStoredFromBeforeScrolledOrNotTheFitAReaderHad() {
        parseSettings(emptyMap<String, Any?>()).let { assertEquals(listOf("down", "width", "auto"), listOf(it.pageMove, it.pageFit, it.pageSpread)) }
        assertEquals(listOf("down", "width"), moveAndFit(mapOf("pageScroll" to true, "pageFit" to "page")))
        // "page" (the whole page on the screen) became the page's height.
        assertEquals(listOf("turn", "height"), moveAndFit(mapOf("pageScroll" to false, "pageFit" to "page")))
        assertEquals(listOf("turn", "width"), moveAndFit(mapOf("pageScroll" to false, "pageFit" to "width")))
        assertEquals(listOf("across", "height"), moveAndFit(mapOf("pageMove" to "across", "pageFit" to "page")))
        assertEquals(listOf("turn", "height"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "height")))
        assertEquals("down", parseSettings(mapOf("pageMove" to "sideways")).pageMove)
    }

    @Test fun aFitStoredBeforeContentCameReadsAsBeforeAndContentIsKept() {
        // Every fit a phone may hold from before reads as it did.
        assertEquals(listOf("turn", "width"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "width")))
        assertEquals(listOf("turn", "height"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "height")))
        assertEquals(listOf("turn", "height"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "page")))
        assertEquals(listOf("turn", "width"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "screen")))
        assertEquals(listOf("turn", "width"), moveAndFit(mapOf("pageMove" to "turn")))
        // Content, chosen, is kept and read back.
        assertEquals(listOf("turn", "content"), moveAndFit(mapOf("pageMove" to "turn", "pageFit" to "content")))
        assertEquals("content", parseSettings(DEFAULT_SETTINGS.copy(pageFit = PageFit.CONTENT).toJson()).pageFit)
        // Scrolled down the pages are as wide as the screen; across, Content is in force (fitted to the height there).
        assertEquals("width", navigationOf(DEFAULT_SETTINGS.copy(pageMove = "down", pageFit = "content"), PageDirection.LTR, false).fit)
        assertEquals("content", navigationOf(DEFAULT_SETTINGS.copy(pageMove = "turn", pageFit = "content"), PageDirection.LTR, false).fit)
    }

    @Test fun showsEachGroupsChoice() {
        val s = DEFAULT_SETTINGS.copy(pageFit = PageFit.HEIGHT, pageMove = PageMove.ACROSS)
        assertEquals(Navigation(fit = "height", pages = "one", move = "across", direction = "rtl"), navigationOf(s, PageDirection.RTL, false))
        assertEquals("two", navigationOf(s, PageDirection.LTR, true).pages)
        assertEquals("one", navigationOf(s.copy(pageSpread = PageSpread.ONE), PageDirection.LTR, true).pages)
        // Scrolled down, the pages are as wide as the screen whatever the fit.
        assertEquals("width", navigationOf(s.copy(pageMove = "down", pageFit = "height"), PageDirection.LTR, false).fit)
        assertEquals("height", navigationOf(s.copy(pageMove = "across", pageFit = "height"), PageDirection.LTR, false).fit)
        assertEquals(
            listOf(
                // The groups' small gray headings as the e-ink board's 18 and 19 word them.
                "Fit page to" to listOf("Width", "Height"),
                "Pages on screen" to listOf("One", "Two"),
                "Page flow" to listOf("Turn", "Down", "Across"),
                "Reading direction" to listOf("Left to right", "Right to left"),
            ),
            NAV_GROUPS.map { g -> g.name to g.cards.map { it.second } },
        )
        assertEquals(listOf(false, true, true), listOf(pagesInert(PageMove.TURN), pagesInert(PageMove.DOWN), pagesInert(PageMove.ACROSS)))
    }

    @Test fun startsFromTheBooksOwnDirectionAndTheOneChosenForItWins() {
        assertEquals("ltr", directionOf(null, null, "ltr"))
        assertEquals("rtl", directionOf("rtl", null, "ltr"))
        assertEquals("rtl", directionOf("ltr", null, "rtl"))
        assertEquals("ltr", directionOf("rtl", "ltr", "rtl"))
        assertEquals("rtl", directionOf("ltr", "rtl", "ltr"))
    }

    // Settings a later version wrote keep what it added, and its version number, when this version saves them (a backup
    // restored into an older Libri, then the newer one again).
    @Test fun keepsALaterVersionsSettingsAndItsNumber() {
        val stored = DEFAULT_SETTINGS.toJson() + mapOf("settingsVersion" to 9, "laterSetting" to "on", "fontSize" to 21)
        val s = parseSettings(stored)
        assertEquals(9, s.settingsVersion)
        val written = settingsRecord(s.copy(fontSize = 22.0), stored)
        assertEquals("on", written["laterSetting"])
        assertEquals(9, written["settingsVersion"])
        assertEquals(22.0, written["fontSize"])
        // A setting this version reads only to bring it over (retired) goes at the write, as it always has.
        val old = DEFAULT_SETTINGS.toJson() + mapOf("amoled" to true)
        assertFalse("amoled" in settingsRecord(parseSettings(old), old))
    }
}
