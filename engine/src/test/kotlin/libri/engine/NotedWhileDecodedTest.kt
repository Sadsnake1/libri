package libri.engine

import libri.engine.book.spacesOpened
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.xml.Dom
import libri.engine.xml.HtmlParser
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parsers note a chapter's no-break spaces and right-to-left letters as they decode its text, so a chapter with none
 * skips the later passes that would look for them. Each is noted however it is written (as itself, as a number, by name,
 * past U+FFFF, in CDATA), in XHTML and in tag soup.
 */
class NotedWhileDecodedTest {
    private fun xml(body: String): Dom {
        val text = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>$body</body></html>"
        val parser = XmlParser(Name.interner())
        val dom = parser.parse(text.toCharArray(), text.length)
        assertTrue("well formed: ${parser.error}", parser.wellFormed)
        return dom
    }

    private fun soup(body: String): Dom {
        val text = "<html><body>$body</body></html>"
        return HtmlParser(Name.interner()).parse(text.toCharArray(), text.length)
    }

    private fun noBreaksIn(d: Dom): Int = (1 until d.size).filter { d.isText(it) }.sumOf { n -> (d.a0[n] until d.a1[n]).count { d.chars[it] == '\u00A0' } }

    @Test fun aChapterWithNeitherIsNotedSo() {
        val body = "<p title=\"plain\">Plain words, caf\u00E9 and na\u00EFve, \u00AB quoted \u00BB.</p>"
        for (dom in listOf(xml(body), soup(body))) {
            assertEquals(0, dom.noBreaks)
            assertFalse(dom.mayHoldRtl)
        }
    }

    @Test fun everyNoBreakSpaceAndRightToLeftLetterIsNotedHoweverItIsWritten() {
        val spaces = "<p>a\u00A0b&#160;c&nbsp;d</p>"
        for (dom in listOf(xml(spaces), soup(spaces))) {
            assertEquals(3, dom.noBreaks)
            assertFalse(dom.mayHoldRtl)
        }
        for (body in listOf("<p>a \u05D0 b</p>", "<p>a &#x5D0; b</p>", "<p>a &#x10900; b</p>")) {
            assertTrue(body, xml(body).mayHoldRtl)
            assertTrue(body, soup(body).mayHoldRtl)
        }
        assertTrue("in CDATA", xml("<p><![CDATA[a \u05D0 b]]></p>").mayHoldRtl)
    }

    @Test fun noBreakSpacesWrittenAsNumbersAreStillOpened() {
        val words = (1..60).joinToString("&#160;") { "word" }
        assertEquals(59, noBreaksIn(xml("<p>$words</p>")))
        assertEquals(0, noBreaksIn(spacesOpened(xml("<p>$words</p>"))))
    }

    @Test fun aRightToLeftWordWrittenAsNumbersIsStillSetRightToLeft() {
        fun rowsBothWays(body: String): Int {
            val s = Books.session(Books.epub(listOf(body)), FakeText())
            val l = ChapterLayout()
            s.layout(0, LayoutSpec(400f, 200f, 16f, "serif", "", ""), l)
            return (0 until l.rowCount).count { l.rowFlags[it] and ChapterLayout.BIDI != 0 }
        }
        assertEquals(1, rowsBothWays("<p>abc &#x5E9;&#x5DC;&#x5D5;&#x5DD; def</p>"))
        assertEquals(0, rowsBothWays("<p>abc def</p>"))
    }
}
