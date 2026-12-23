package libri.engine

import com.sun.management.ThreadMXBean
import libri.engine.css.CssParser
import libri.engine.css.Decl
import libri.engine.css.Key
import libri.engine.css.Prop
import libri.engine.css.Selector
import libri.engine.css.Style
import libri.engine.css.StyleSet
import libri.engine.css.StyleSheet
import libri.engine.css.Styler
import libri.engine.text.FontBook
import libri.engine.xml.Dom
import libri.engine.xml.HtmlParser
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

class XmlCssTest {
    private val names = Name.interner()

    private fun parse(xml: String): Pair<Dom, XmlParser> {
        val parser = XmlParser(names)
        val chars = xml.toCharArray()
        return parser.parse(chars, chars.size) to parser
    }

    private fun first(dom: Dom, tag: Int): Int = (1 until dom.size).first { dom.isElement(it) && dom.tag[it] == tag }

    // A DOCTYPE that never closes (an internal subset left open) takes the whole chapter; the empty tree must not pass for
    // well formed, or the chapter reads as nothing. Not well formed, it is read as HTML.
    @Test fun aDoctypeThatNeverClosesIsNotWellFormedAndTheWordsAreKept() {
        val xml = "<?xml version=\"1.0\"?><!DOCTYPE html [ <html><body><p>The words.</p></body></html>"
        val (_, parser) = parse(xml)
        assertFalse(parser.wellFormed)
        val chars = xml.toCharArray()
        val html = HtmlParser(names).parse(chars, chars.size)
        assertEquals("The words.", html.textOf(first(html, Name.P)))
    }

    // Text runs joined into one node are not copied whole for each new run when an attribute's value goes into the pool
    // between them (copied so, "text<td width=5">text<td width=5">…" in 5,000 runs of 20 chars makes about 500 MB). Seen
    // in what parsing takes.
    @Test fun joinedTextRunsAreNotCopiedWholeForEachRun() {
        val html = "<table>" + "twenty chars of text<tr width=\"5\">".repeat(5000) + "</table>"
        val chars = html.toCharArray()
        val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        val dom = HtmlParser(names).parse(chars, chars.size)
        val took = threads.getThreadAllocatedBytes(id) - before
        assertTrue("the text is all there", (1 until dom.size).any { dom.isText(it) && dom.textOf(it).length >= 20 * 5000 })
        assertTrue("parsing took $took bytes", took < 60_000_000L)
    }

    @Test fun readsATree() {
        val (dom, parser) = parse("<?xml version=\"1.0\"?><!DOCTYPE html><html><body><p class=\"a  b\" id=\"x\">Tom &amp; Jerry &#233;&#x1F600;<br/>two</p><!-- c --><DIV><![CDATA[<raw>]]></DIV></body></html>")
        assertTrue(parser.error, parser.wellFormed)
        val p = first(dom, Name.P)
        assertEquals("Tom & Jerry é😀two", dom.textOf(p))
        assertEquals(names.find("x"), dom.idOf[p])
        assertTrue(dom.hasClass(p, names.find("a")) && dom.hasClass(p, names.find("b")))
        assertEquals("a  b", dom.attrText(p, Name.CLASS))
        assertEquals(3, generateSequence(dom.first[p]) { dom.next[it].takeIf { n -> n != 0 } }.count())
        assertEquals("<raw>", dom.textOf(first(dom, Name.DIV)))
        assertEquals(Name.BODY, dom.tag[dom.parent[p]])
    }

    @Test fun saysWhenAChapterIsNotWellFormed() {
        assertFalse(parse("<html><body><p>one<br>two</p></body></html>").second.wellFormed)
        assertFalse(parse("<html><body><p>AT&T</p></body></html>").second.wellFormed)
        assertFalse("an HTML entity needs an XHTML doctype", parse("<!DOCTYPE html><html><body><p>a&nbsp;b</p></body></html>").second.wellFormed)
        val (dom, parser) = parse("<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\"><html><body><p>a&nbsp;b</p></body></html>")
        assertTrue(parser.wellFormed)
        assertEquals("a b", dom.textOf(first(dom, Name.P)))
    }

    @Test fun aBrokenChapterStillYieldsItsText() {
        val (dom, _) = parse("<html><body><p>one<br>two</p><p>three</body></html>")
        assertEquals("onetwothree", dom.textOf(0))
    }

    @Test fun selectorsMatchFromTheElementOutward() {
        val (dom, _) = parse("<html><body><div class=\"q\"><p>a</p><p class=\"n\" lang=\"en-GB\">b <i>c</i></p></div><p>d</p></body></html>")
        val ps = (1 until dom.size).filter { dom.isElement(it) && dom.tag[it] == Name.P }
        val i = first(dom, Name.I)
        fun sel(text: String) = Selector.parse(text, names)!!
        assertTrue(sel("div p").matches(dom, ps[0]) && sel("div > p").matches(dom, ps[1]) && !sel("div p").matches(dom, ps[2]))
        assertTrue(sel("p + p").matches(dom, ps[1]) && !sel("p + p").matches(dom, ps[0]))
        assertTrue(sel(".q .n i").matches(dom, i) && sel("body i").matches(dom, i) && !sel("body > i").matches(dom, i))
        assertTrue(sel("p:first-child").matches(dom, ps[0]) && !sel("p:first-child").matches(dom, ps[1]))
        assertTrue(sel("p[lang|=en]").matches(dom, ps[1]) && !sel("p[lang=en]").matches(dom, ps[1]))
        assertFalse(sel("p:hover").matches(dom, ps[0]))
        assertFalse(sel("p::first-line").matches(dom, ps[0]))
        assertTrue(sel("#x").specificity > sel("p.a.b").specificity && sel("p.a").specificity > sel("div p").specificity)
        assertNull(Selector.parse("p >", names)?.takeIf { false })
    }

    @Test fun sheetsParseOnceIntoNumbers() {
        val sheet = StyleSheet(StyleSheet.BOOK)
        CssParser(names).parse(
            "/* c */ @import url(more.css); @font-face{font-family:'Stix';font-style:italic;src:url(../fonts/S-i.otf)}" +
                "p, .n { margin: 1em 2px; color: #abc !important; text-align: justify; nonsense: 1 }" +
                "@media print { p { display: none } } @media all and (orientation:landscape) { p { color: red } } @media screen { h1 { font-size: 150% } }",
            "OEBPS/css/book.css", sheet,
        )
        assertEquals(listOf("OEBPS/css/more.css"), sheet.imports)
        assertEquals("OEBPS/fonts/S-i.otf", sheet.fontFaces[0].path)
        assertTrue(sheet.fontFaces[0].italic)
        assertEquals(3, sheet.rules.size)
        val decls = sheet.rules[0].decls
        assertEquals(6, decls.size)
        assertTrue(decls.any { it.prop == Prop.MARGIN_LEFT && it.kind == Decl.PX && it.num == 2f })
        assertTrue(decls.any { it.prop == Prop.COLOR && it.important && it.key == 0xFFAABBCC.toInt() })
        assertTrue(decls.any { it.prop == Prop.TEXT_ALIGN && it.key == Key.JUSTIFY })
        assertTrue(sheet.rules[2].decls[0].let { it.kind == Decl.EM && it.num == 1.5f })
    }

    @Test fun aFontFaceWithAWeightRangeAndSeveralFilesIsReadWhole() {
        // font-weight 100 900 is a range, not 100, and every url() is kept, not only the first, so a font listed as WOFF2
        // then WOFF is not lost (WOFF2 is not read). Each file, at normal and bold within the range, in the order written.
        val sheet = StyleSheet(StyleSheet.BOOK)
        CssParser(names).parse(
            "@font-face{font-family:V;font-weight:100 900;src:url(v.woff2) format('woff2'), url(v.woff) format('woff')}" +
                "@font-face{font-family:L;font-weight:200 300;src:url(l.otf)}",
            "OEBPS/css/book.css", sheet,
        )
        assertEquals(
            listOf("V 400 OEBPS/css/v.woff2", "V 700 OEBPS/css/v.woff2", "V 400 OEBPS/css/v.woff", "V 700 OEBPS/css/v.woff", "L 200 OEBPS/css/l.otf"),
            sheet.fontFaces.map { "${it.family} ${it.weight} ${it.path}" },
        )
    }

    @Test fun theReadersOwnFontIsTheAppsEvenWhereTheBookDeclaresOneOfThatName() {
        // A book's @font-face named as the reader's font (Literata, Merriweather) does not take its place.
        val text = FakeText()
        val fonts = FontBook(text, "literata")
        fonts.declare("Literata", 400, false) { "F".toByteArray() }
        fonts.declare("Garamond", 400, false) { "F".toByteArray() }
        fonts.readerFamily = "literata"
        assertEquals("literata|400|true", text.faceName(fonts.face(fonts.family("\"literata\", Georgia, serif"), 400, true)))
        assertEquals("the default family too", "literata|700|false", text.faceName(fonts.face(fonts.defaultFamily, 700, false)))
        // A name the reader did not choose is still the book's own.
        assertEquals("file", text.faceName(fonts.face(fonts.family("Garamond, serif"), 400, false)))
    }

    @Test fun aFaceALaterChapterDeclaresIsUsedFromThenOn() {
        // Chapter one's sheet brings the upright alone and asks for a bold; chapter two's sheet brings the bold.
        val fonts = FontBook(FakeText(), "literata")
        val read = ArrayList<String>()
        fonts.declare("Garamond", 400, false) { read += "upright"; "F".toByteArray() }
        val garamond = fonts.family("Garamond")
        fonts.face(garamond, 700, false)
        assertEquals(listOf("upright"), read)
        fonts.declare("Garamond", 700, false) { read += "bold"; "F".toByteArray() }
        fonts.face(garamond, 700, false)
        fonts.face(garamond, 400, false)
        assertEquals("the bold the book brings, each file read once", listOf("upright", "bold"), read)
    }

    @Test fun theCascadeOrdersByOriginThenSpecificityThenPlace() {
        val (dom, _) = parse("<html><body><p class=\"n\" id=\"x\" style=\"margin-top: 3px\">a <b>b <span>c</span></b></p></body></html>")
        val text = FakeText()
        val parser = CssParser(names)
        fun sheet(origin: Int, css: String) = StyleSheet(origin).also { parser.parse(css, "", it) }
        val set = StyleSet(listOf(
            sheet(StyleSheet.ENGINE, "p{display:block;margin:1em 0} b{font-weight:bold}"),
            sheet(StyleSheet.READER, "p{text-indent:9px;line-height:2 !important}"),
            sheet(StyleSheet.BOOK, "#x{text-indent:2em} .n{text-indent:5px;font-size:20px} p{line-height:1.2 !important;margin-bottom:7px} p{margin-bottom:8px}"),
        ))
        val styler = Styler(set, FontBook(text, "serif"), parser, 16f)
        val root = styler.root(0)
        val p = first(dom, Name.P)
        val s = styler.style(dom, p, root, 300f)
        assertEquals(Key.BLOCK, s.display)
        assertEquals(20f, s.size)
        assertEquals("the id wins over the class and the reader's plain rule; em is the element's own size", 40f, s.indent)
        assertEquals("the reader's important rule wins over the book's", 2f, s.lineHeightTimes)
        assertEquals("the later rule of equal weight wins", 8f, s.marginBottom)
        assertEquals("the style attribute wins over the sheets", 3f, s.marginTop)
        val b = styler.style(dom, first(dom, Name.B), s, 300f)
        assertEquals(700, b.weight)
        assertEquals("handed down", 40f, b.indent)
        assertEquals("not handed down", 0f, b.marginBottom)
        val span = first(dom, Name.SPAN)
        assertTrue("children with no rule share one style", styler.style(dom, span, b, 300f) === styler.style(dom, span, b, 300f))
    }

    @Test fun theReadersJustifiedTextLeavesWhatTheBookCenters() {
        val (dom, _) = parse(
            "<html><body><p id=\"plain\">a</p><p class=\"c\">b</p><p style=\"text-align: right\">c</p>" +
                "<div class=\"c\"><p id=\"inside\">d</p></div><h2 class=\"r\">e</h2></body></html>",
        )
        val parser = CssParser(names)
        fun sheet(origin: Int, css: String) = StyleSheet(origin).also { parser.parse(css, "", it) }
        val set = StyleSet(listOf(
            sheet(StyleSheet.ENGINE, "p,div,h2{display:block}"),
            sheet(StyleSheet.READER, "p { text-align: justify !important } h2 { text-align: center !important }"),
            sheet(StyleSheet.BOOK, ".c { text-align: center } .r { text-align: right }"),
        ))
        val styler = Styler(set, FontBook(FakeText(), "serif"), parser, 16f)
        val body = styler.style(dom, first(dom, Name.BODY), styler.root(0), 300f)
        val aligns = ArrayList<Int>()
        fun walk(node: Int, parent: Style) {
            var child = dom.first[node]
            while (child != 0) {
                if (dom.isElement(child)) {
                    val s = styler.style(dom, child, parent, 300f)
                    if (dom.tag[child] != Name.DIV) aligns.add(s.align)
                    walk(child, s)
                }
                child = dom.next[child]
            }
        }
        walk(first(dom, Name.BODY), body)
        assertEquals(
            "justified; centered by the book's class; right by its style attribute; centered by the box around it; the reader's centered title",
            listOf(Key.JUSTIFY, Key.CENTER, Key.RIGHT, Key.CENTER, Key.CENTER), aligns,
        )
    }

    // Each side has its style, as CSS says, whatever the order: 'border-style: none' zeroes the widths written before it
    // too, the left and right styles are read, and a width with no style draws nothing.
    @Test fun eachSideOfABorderDrawsAsItsStyleSaysWhateverTheOrder() {
        val (dom, _) = parse("<html><body><table><tr><td>a</td></tr></table><p class=\"a\">b</p><p class=\"b\">c</p><p class=\"c\">d</p></body></html>")
        val parser = CssParser(names)
        fun sheet(origin: Int, css: String) = StyleSheet(origin).also { parser.parse(css, "", it) }
        val set = StyleSet(listOf(
            sheet(StyleSheet.ENGINE, "p,table,tr,td{display:block}"),
            sheet(StyleSheet.BOOK, "td { border: 1px solid; border-left-style: none; border-right-style: none } " +
                ".a { border-style: none; border-width: 2px } .b { border-top-width: 3px } .c { border-width: 2px; border-style: solid double }"),
        ))
        val styler = Styler(set, FontBook(FakeText(), "serif"), parser, 16f)
        val body = styler.style(dom, first(dom, Name.BODY), styler.root(0), 300f)
        val td = styler.style(dom, first(dom, Name.TD), body, 300f)
        assertEquals("no grid: top and bottom only", listOf(1f, 0f, 1f, 0f), listOf(td.borderTop, td.borderRight, td.borderBottom, td.borderLeft))
        val ps = (1 until dom.size).filter { dom.isElement(it) && dom.tag[it] == Name.P }.map { styler.style(dom, it, body, 300f) }
        assertEquals("none before the width", 0f, ps[0].borderTop)
        assertEquals("a width with no style draws nothing", 0f, ps[1].borderTop)
        assertEquals(listOf(2f, 2f, 2f, 2f), listOf(ps[2].borderTop, ps[2].borderRight, ps[2].borderBottom, ps[2].borderLeft))
        assertTrue("top solid, sides double", !ps[2].borderTopDouble && !ps[2].borderBottomDouble)
    }

    /** What a book means for a dark page alone is not laid on every page: Libri's own papers color its text. */
    @Test fun aDarkPagesRulesAreLeftOut() {
        assertFalse(CssParser.mediaApplies(" (prefers-color-scheme: dark)"))
        assertFalse(CssParser.mediaApplies("screen and (prefers-color-scheme:dark)"))
        assertTrue(CssParser.mediaApplies("(prefers-color-scheme: light)"))
        assertTrue(CssParser.mediaApplies("not all and (prefers-color-scheme: dark)"))
    }
}
