package libri.core

import libri.core.model.Bookmark
import libri.core.platform.MemoryStorage
import libri.core.reader.Annotations
import libri.core.reader.ExportedHighlight
import libri.core.reader.HighlightColor
import libri.core.reader.HighlightLine
import libri.core.reader.HighlightPick
import libri.core.reader.annotationId
import libri.core.reader.bookmarkOnPage
import libri.core.reader.exportFileName
import libri.core.reader.highlightLine
import libri.core.reader.highlightsMarkdown
import libri.core.reader.openPick
import libri.core.reader.parseBookmark
import libri.core.reader.parseHighlight
import libri.core.reader.tapColor
import libri.core.reader.tapHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** test/annotations.test.ts. */
class AnnotationsTest {
    @Test fun keepsBookmarksPerBookSortedByPositionAndRemovesThem() {
        val storage = MemoryStorage()
        val a = Annotations(storage, "book1")
        val other = Annotations(storage, "book2")
        a.addBookmark(cfi = "epubcfi(/6/8)", fraction = 0.5, chapter = "Two", excerpt = "It was", created = 2)
        val first = a.addBookmark(cfi = "epubcfi(/6/4)", fraction = 0.1, chapter = "One", excerpt = "Call me", created = 3)
        other.addBookmark(cfi = "epubcfi(/6/2)", fraction = 0.0, chapter = "", excerpt = "", created = 1)
        assertEquals(listOf("One", "Two"), a.bookmarks().map { it.chapter })
        assertEquals(annotationId("epubcfi(/6/4)"), first.id)
        a.removeBookmark(first.id)
        assertEquals(listOf("Two"), a.bookmarks().map { it.chapter })
        assertEquals(1, other.bookmarks().size)
    }

    @Test fun savesRecolorsAndAnnotatesHighlightsInPlace() {
        val a = Annotations(MemoryStorage(), "b")
        val h = a.saveHighlight(cfi = "epubcfi(/6/4!/4/2,/1:0,/1:5)", text = "Hello", color = "yellow", chapter = "One", fraction = 0.2, created = 1)
        a.saveHighlight(h.cfi, h.text, "green", h.chapter, h.fraction, h.created, id = h.id)
        val all = a.highlights()
        assertEquals(1, all.size)
        assertEquals("green", all[0].color)
        assertEquals("Hello", all[0].text)
        a.removeHighlight(h.id)
        assertEquals(emptyList<Any>(), a.highlights())
    }

    @Test fun parsesStoredRecordsDefensively() {
        assertNull(parseBookmark(mapOf("cfi" to "x")))
        assertEquals("yellow", parseHighlight(mapOf("id" to "i", "cfi" to "c", "color" to "purple"))?.color)
        assertEquals("green", parseHighlight(mapOf("id" to "i", "cfi" to "c", "color" to "green"))?.color)
        assertNull(parseHighlight(null))
    }

    @Test fun findsTheBookmarkOnTheCurrentPage() {
        val marks = listOf(Bookmark("a", "x", 0.1, "", "", 0), Bookmark("b", "y", 0.3, "", "", 0))
        assertEquals("b", bookmarkOnPage(marks, 0.29, 0.31)?.id)
        assertNull(bookmarkOnPage(marks, 0.11, 0.2))
        assertEquals("a", bookmarkOnPage(marks, 0.1, 0.1)?.id)
    }

    @Test fun eachColorHasItsOwnLineOnAGrayScreen() {
        assertEquals(HighlightLine.SOLID, highlightLine(HighlightColor.YELLOW))
        assertEquals(HighlightLine.DASHED, highlightLine(HighlightColor.PINK))
        assertEquals(HighlightLine.DOTTED, highlightLine(HighlightColor.GREEN))
        // A color not offered is drawn yellow (ReaderLook's highlightColor), and so gets yellow's line.
        assertEquals(HighlightLine.SOLID, highlightLine("purple"))
        assertEquals(HighlightLine.SOLID, highlightLine(""))
    }
}

/** test/selection-popup.test.ts, "the highlight button and its colors" (the popup itself is the app's). */
class HighlightPickTest {
    @Test fun turnsTheButtonsToColorsAndBack() {
        val closed = openPick(null)
        assertEquals(HighlightPick(colors = false, current = null), closed)
        assertTrue(tapHighlight(closed).colors)
        assertEquals(false, tapHighlight(tapHighlight(closed)).colors)
    }

    @Test fun highlightsANewSelectionInTheColorTapped() {
        assertEquals("add", tapColor(tapHighlight(openPick(null)), "pink"))
    }

    @Test fun opensOnTheColorsOverAHighlightMadeBeforeAnotherChangesItItsOwnRemovesIt() {
        val p = openPick("yellow")
        assertEquals(HighlightPick(colors = true, current = "yellow"), p)
        assertEquals("change", tapColor(p, "green"))
        assertEquals("remove", tapColor(p, "yellow"))
        // The highlight button shows the three buttons for its words, and the colors again keep its ring.
        assertEquals(HighlightPick(colors = false, current = "yellow"), tapHighlight(p))
    }
}

/** test/highlights-export.test.ts. */
class HighlightsExportTest {
    private val zone = TimeZone.getDefault()
    private fun day(d: Int): Long = Calendar.getInstance(zone).run {
        clear()
        set(2026, Calendar.NOVEMBER, d, 12, 0, 0)
        timeInMillis
    }

    @Test fun writesHighlightsAsMarkdownInReadingOrderUnderTheirChaptersEachWithItsDay() {
        val md = highlightsMarkdown(
            "The Salt Road", "M. Ardelean",
            listOf(
                ExportedHighlight(text = "Second, in chapter two.", chapter = "Two", fraction = 0.5, created = day(3)),
                ExportedHighlight(text = "First line\nsecond line", chapter = "One", fraction = 0.1, created = day(2)),
                ExportedHighlight(text = "Also in one.", chapter = "One", fraction = 0.2, created = day(2)),
            ),
            day(18), zone,
        )
        val expected = listOf(
            "# The Salt Road",
            "",
            "M. Ardelean",
            "",
            "3 highlights, from Libri on 18 Nov 2026.",
            "",
            "## One",
            "",
            "> First line",
            "> second line",
            "",
            "_2 Nov 2026_",
            "",
            "> Also in one.",
            "",
            "_2 Nov 2026_",
            "",
            "## Two",
            "",
            "> Second, in chapter two.",
            "",
            "_3 Nov 2026_",
            "",
        ).joinToString("\n")
        assertEquals(expected, md)
    }

    @Test fun makesAFileNameAPhoneTakes() {
        assertEquals("A B C highlights.md", exportFileName("A/B: \"C\"?", "highlights"))
        assertEquals("Book bookmarks.md", exportFileName("  ", "bookmarks"))
    }
}
