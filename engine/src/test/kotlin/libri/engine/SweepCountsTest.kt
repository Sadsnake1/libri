package libri.engine

import libri.engine.book.TextBooks
import libri.engine.book.chapterTree
import libri.engine.book.noteMarks
import libri.engine.css.CssParser
import libri.engine.css.CssTally
import libri.engine.css.StyleSheet
import libri.engine.io.ArraySource
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the engine hands `desk sweep` to count: what a sheet drops, the try that set each paragraph, the note marks. */
class SweepCountsTest {
    private val sheet = "p{color:red;text-shadow:1px 1px red;font-size:calc(1em + 2px);margin:1px 2px 3px 4px 5px} a:hover{color:red} " +
        "p::first-line{color:red} p:first-child{color:red} @page{margin:0} @media print{p{color:red}}"

    @Test fun aSheetsParserCountsWhatItDropsByName() {
        val names = Name.interner()
        val tally = CssTally()
        val parser = CssParser(names).also { it.tally = tally }
        val counted = StyleSheet(StyleSheet.BOOK)
        parser.parse(sheet, "", counted)
        assertEquals(mapOf("text-shadow" to 1), tally.unknown)
        assertEquals(mapOf("font-size" to 1, "margin" to 1), tally.unread)
        assertEquals("a pseudo-class and an at-rule; a @media that does not apply is no drop", mapOf(":hover" to 1, "::first-line" to 1, "@page" to 1), tally.selectors)
        // Counting changes nothing parsed.
        val plain = StyleSheet(StyleSheet.BOOK)
        CssParser(names).parse(sheet, "", plain)
        assertEquals(plain.rules.size, counted.rules.size)
    }

    @Test fun eachParagraphTotalFitSetIsCountedByItsTry() {
        // A justified paragraph of many lines and two of one line each, in a page 236 px wide (FakeText: 8 px a letter).
        val s = Books.session(Books.epub(listOf("<p>${"bb ".repeat(22)}llllllllllll bb bb</p><p>a</p><p>b</p>"), "p{margin:0;text-align:justify}"), FakeText())
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(236f, 400f, 16f, "serif", "p{line-height:20px}", "en"), l)
        val tries = s.timing.tries
        assertTrue("a try or first fit for each paragraph at most: ${tries.toList()}", tries.sum() + s.timing.firstFit <= l.paragraphs)
        assertTrue("the long one set by total fit: ${tries.toList()}", tries.sum() >= 1)
        s.firstFitOnly = true
        s.layout(0, LayoutSpec(236f, 400f, 16f, "serif", "p{line-height:20px}", "en"), l)
        assertEquals("first fit alone tries nothing", 0, s.timing.tries.sum())
    }

    @Test fun theNoteMarksOfATreeAreTheReadersAndSayWhereTheyLead() {
        val body = "<p>Text<a href=\"#n1\"><sup>1</sup></a>, a plain mark<a href=\"c1.xhtml#n2\">2</a>, a link<a href=\"c1.xhtml\">on</a>," +
            " a web page<a href=\"https://example.org/#x\"><sup>3</sup></a>.</p><p id=\"n1\">1. A note.</p>"
        val names = Name.interner()
        val book = TextBooks.open(ArraySource(Books.epub(listOf(body, "<p id=\"n2\">2. Another.</p>"))), names)
        val marks = book.noteMarks(0, book.chapterTree(0, names))
        assertEquals(listOf(0 to "n1", 1 to "n2"), marks.map { it.chapter to it.id })
    }
}
