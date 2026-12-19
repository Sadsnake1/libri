package libri.engine

import libri.engine.book.spacesOpened
import libri.engine.xml.Dom
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** A chapter written with no-break spaces for all its spaces: read with ordinary ones, so lines break between words. */
class SpacesOpenedTest {
    private fun dom(body: String): Dom {
        val xml = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>$body</body></html>"
        return XmlParser(Name.interner()).parse(xml.toCharArray(), xml.length)
    }

    private fun noBreaks(d: Dom): Int = (0 until d.charCount).count { d.chars[it] == '\u00A0' }

    @Test fun aChapterOfNoBreakSpacesIsOpened() {
        val words = (1..60).joinToString("\u00A0") { "word" }
        val d = spacesOpened(dom("<p>$words</p>"))
        assertEquals(0, noBreaks(d))
    }

    @Test fun aFewAmongOrdinarySpacesAreKept() {
        val words = (1..60).joinToString(" ") { "word" } + " p.\u00A012"
        assertEquals(1, noBreaks(spacesOpened(dom("<p>$words</p>"))))
    }

    @Test fun aShortChapterIsLeftAsWritten() {
        assertEquals(3, noBreaks(spacesOpened(dom("<p>a\u00A0b\u00A0c\u00A0d</p>"))))
    }

    /** A poem's lines indented by no-break spaces keep them: they are its shape, not a converter's spaces. */
    @Test fun aPoemIndentedByNoBreakSpacesKeepsItsIndent() {
        val poem = (1..30).joinToString("") { "<p>${"\u00A0".repeat(8)}And one more line of it</p>" }
        assertEquals(30 * 8, noBreaks(spacesOpened(dom(poem))))
    }

    /** Text with no spaces of its own (Chinese) indented by no-break spaces is left as written. */
    @Test fun textWithoutSpacesIndentedByNoBreakSpacesIsLeftAlone() {
        val zh = (1..40).joinToString("") { "<p>${"\u00A0".repeat(4)}\u8FD9\u662F\u4E00\u4E2A\u6CA1\u6709\u7A7A\u683C\u7684\u6BB5\u843D\u3002</p>" }
        assertEquals(40 * 4, noBreaks(spacesOpened(dom(zh))))
    }
}
