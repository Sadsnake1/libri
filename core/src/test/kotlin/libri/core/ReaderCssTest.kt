package libri.core

import libri.core.reader.BookFont
import libri.core.reader.BookFonts
import libri.core.reader.BuiltInFont
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.bookCss
import libri.engine.css.CssParser
import libri.engine.css.Prop
import libri.engine.css.Selector
import libri.engine.util.Interner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every bundled font for the book CSS tests: each a family named by its key, but those `given` (test/helpers/book-fonts.ts). */
private fun bookFonts(given: Map<String, BookFont> = emptyMap()): BookFonts =
    listOf(BuiltInFont.LITERATA, BuiltInFont.SANS, BuiltInFont.BASKERVILLE, BuiltInFont.MERRIWEATHER, BuiltInFont.READERLY)
        .associateWith { BookFont(it) } + given

/**
 * The book CSS cases of test/reader-core.test.ts (its settings cases are ReaderSettingsTest's). The sheet is the engine's
 * CSS now (ReaderCss.kt's header): the lines that asked for @font-face files, CSS variables, ::selection, the picture
 * filters (test/book-tweaks.test.ts) and the bs- marks (test/first-letters.test.ts, book-tweaks' blank lines) are gone
 * with what they asked for, and so are those on the page's colors and columns (test/appearance.test.ts,
 * test/scrolled-text.test.ts, whose settings cases are SettingsCasesTest's and AppearanceTest's): the page view sets them.
 */
class ReaderCssTest {
    private val fonts = bookFonts(mapOf(BuiltInFont.LITERATA to BookFont("Literata Variable"), BuiltInFont.SANS to BookFont("Inter Variable"), BuiltInFont.READERLY to BookFont("Readerly")))

    // test/reader-core.test.ts: describe('reader settings')

    @Test fun buildsBookCssWithThemeColorsSpacingIndentAndOnlyTheNeededFontFaces() {
        val css = bookCss(DEFAULT_SETTINGS.copy(theme = "cream", fontSize = 19.0, paragraphSpacing = 6.0, paragraphIndent = 2.0, letterSpacing = 3.0, wordSpacing = 12.0, fontWeight = 450.0), fonts)
        // The page has no color of its own here (the page view paints its color and paper); the text takes the page's ink.
        // The colors are the page view's, the sheet the same by day and by night.
        assertTrue(css.contains("html, body { color: inherit !important; }"))
        assertEquals(bookCss(DEFAULT_SETTINGS.copy(theme = "dark"), fonts), bookCss(DEFAULT_SETTINGS.copy(theme = "cream"), fonts))
        assertTrue(css.contains("font-size: 19px"))
        // The space between paragraphs in px, not in percent.
        assertTrue(css.contains("margin-bottom: 6px"))
        assertTrue(css.contains("text-indent: 2em"))
        assertTrue(css.contains("letter-spacing: 0.03em"))
        assertTrue(css.contains("word-spacing: 0.12em"))
        // The weight as the reader set it: the engine reads no calc().
        assertTrue(css.contains("font-weight: 450;"))
        // Only the font in use.
        assertTrue(css.contains("\"Literata Variable\""))
        assertFalse(css.contains("Inter Variable"))
    }

    @Test fun noIndentAfterAHeadingOrABreak() {
        // A paragraph right after a heading or a break starts flush, for books that say nothing themselves.
        val css = bookCss(DEFAULT_SETTINGS, fonts)
        assertTrue(css.contains("h1 + p, h2 + p, h3 + p, h4 + p, h5 + p, h6 + p, hr + p { text-indent: 0 !important; }"))
    }

    @Test fun leavesMarginsToTheReader() {
        // A book's own margins on its body give way to the reader's, so every book has the same margins.
        assertTrue(bookCss(DEFAULT_SETTINGS, fonts).contains("html, body { margin-top: 0 !important; margin-right: 0 !important; margin-bottom: 0 !important; margin-left: 0 !important; padding-top: 0 !important; padding-right: 0 !important; padding-bottom: 0 !important; padding-left: 0 !important; }"))
    }

    @Test fun givesBooksBlueLinks() {
        // Underlined by the sheet; their blue is the page view's.
        assertTrue(bookCss(DEFAULT_SETTINGS, fonts).contains("a, a:link, a:visited { text-decoration: underline !important; }"))
        assertFalse(bookCss(DEFAULT_SETTINGS, fonts).contains("bs-focus"))
        // Justify wins over the book's own CSS, but not over what the book aligns by an attribute.
        val css = bookCss(DEFAULT_SETTINGS, fonts)
        assertTrue(css.contains("p, li, blockquote, dd { text-align: justify !important; }"))
        assertTrue(css.contains("p[align=\"center\"], li[align=\"center\"], blockquote[align=\"center\"], dd[align=\"center\"] { text-align: center !important; }"))
    }

    // test/reader-core.test.ts: describe('fonts folder')

    @Test fun putsALoadedFolderFontFirstInTheBookCssLiterataUntilThen() {
        val s = DEFAULT_SETTINGS.copy(font = "custom:Lora")
        assertTrue(bookCss(s, fonts, BookFont("BookSmith Lora")).contains("font-family: \"BookSmith Lora\", \"Literata Variable\""))
        assertTrue(bookCss(s, fonts).contains("font-family: \"Literata Variable\", Georgia, serif"))
    }

    @Test fun setsTheShippedFontsInTheirOwnFacesOnlyTheOneInUse() {
        // A font in a regular and a bold (Readerly): only its family, and the body keeps the reader's own weight.
        val readerly = bookCss(DEFAULT_SETTINGS.copy(font = BuiltInFont.READERLY), bookFonts(mapOf(BuiltInFont.READERLY to BookFont("Readerly"))))
        assertTrue(readerly.contains("font-family: \"Readerly\", Georgia, serif !important"))
        assertFalse(readerly.contains("literata"))
        assertTrue(readerly.contains("body { font-weight: ${DEFAULT_SETTINGS.fontWeight.toInt()}; }"))
    }

    @Test fun theReadersFontTakesEveryElementButCode() {
        // A family the book set on em, i, b, a, cite, sup, th, figcaption or section must not stay the book's. Every
        // element takes the reader's font; code keeps monospace, written after it.
        val css = bookCss(DEFAULT_SETTINGS, fonts)
        val every = css.indexOf("body, body * { font-family: \"Literata Variable\", Georgia, serif !important; }")
        val code = css.indexOf("pre, code, kbd, samp, tt, pre *, code *, kbd *, samp *, tt * { font-family: monospace !important; }")
        assertTrue(every >= 0)
        assertTrue(code > every)
    }

    // The sheet is the engine's: every selector one it reads, every property one it knows, no value it cannot.

    @Test fun isCssTheEngineReadsInEveryRule() {
        val names = Interner()
        for (s in listOf(DEFAULT_SETTINGS, DEFAULT_SETTINGS.copy(justify = false, hyphenate = false, dropCaps = true, font = "custom:Lora"))) {
            val css = CssParser.stripComments(bookCss(s, fonts, BookFont("BookSmith Lora")))
            for (rule in css.split('}').filter { it.isNotBlank() }) {
                val (head, body) = rule.split('{')
                for (one in head.split(',')) assertNotNull(one, Selector.parse(one, names)?.takeIf { sel -> sel.parts.none { it.never } || one.contains(":visited") })
                for (decl in body.split(';').filter { it.isNotBlank() }) {
                    assertTrue(decl, Prop.of(decl.substringBefore(':').trim()) >= 0)
                    assertFalse(decl, Regex("var\\(|calc\\(|color-mix\\(").containsMatchIn(decl))
                }
            }
        }
    }
}
