package libri.engine

import libri.engine.book.BookSession
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.TextBook
import libri.engine.book.TextBooks
import libri.engine.book.Work
import libri.engine.book.chapterTree
import libri.engine.cache.MadeStore
import libri.engine.css.Selector
import libri.engine.epub.EpubBook
import libri.engine.epub.FontKeys
import libri.engine.fb2.Fb2Book
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.ChapterLayout
import libri.engine.layout.Halt
import libri.engine.layout.LayoutSpec
import libri.engine.layout.LayoutStopped
import libri.engine.mobi.MobiBook
import libri.engine.place.Cfi
import libri.engine.place.Place
import libri.engine.text.GlyphBuffer
import libri.engine.text.Shaper
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.HtmlParser
import libri.engine.xml.Name
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** FB2 and FBZ, MOBI and AZW, tag soup, and focus mode's paragraphs. Every book is made in code. */
class HardBooksTest {
    private fun open(bytes: ByteArray, names: Interner = Name.interner()): TextBook = TextBooks.open(ArraySource(bytes), names)

    private fun textNode(dom: Dom, containing: String): Int =
        (1 until dom.size).first { dom.isText(it) && String(dom.chars, dom.a0[it], dom.a1[it] - dom.a0[it]).contains(containing) }

    /** A tree as text: `tag(children)`, text in quotes; for comparing with what a browser builds. */
    private fun shape(dom: Dom, node: Int = 0): String {
        if (dom.isText(node)) return "\"" + String(dom.chars, dom.a0[node], dom.a1[node] - dom.a0[node]) + "\""
        val kids = ArrayList<String>()
        var c = dom.first[node]
        while (c != 0) { kids.add(shape(dom, c)); c = dom.next[c] }
        val inner = kids.joinToString(",")
        return if (node == 0) inner else dom.names.text(dom.tag[node]) + if (kids.isEmpty()) "" else "($inner)"
    }

    private fun html(text: String): Dom = HtmlParser(Name.interner()).parse(text.toCharArray(), text.length)

    private val fb2Bodies =
        "<body><title><p>Война и мир</p></title>" +
            "<section id=\"s1\"><title><p>Глава первая</p></title><p>Первый абзац<a l:href=\"#n1\" type=\"note\">1</a>.</p>\n<p>Второй <emphasis>абзац</emphasis>.</p>" +
            "<section><title><p>Часть</p></title><p>Внутри.</p><poem><title><p>Стих</p></title><stanza><v>Строка один</v>\n<v>Строка два</v></stanza></poem></section></section>" +
            "<section><p>Без названия.</p><empty-line/><image l:href=\"#cover.png\"/></section></body>" +
            "<body name=\"notes\"><section id=\"n1\"><title><p>1</p></title><p>Примечание.</p></section></body>"

    // The pictures are set aside in the file's bytes before the text is decoded: in UTF-8 with an id that is
    // not ASCII, and in UTF-16, where they are set aside in the chars, the book reads the same and finds its cover.
    @Test fun anFb2FindsItsPicturesInUtf8AndInUtf16() {
        val png = OtherBooks.png(30, 40)
        val base64 = Base64.getMimeEncoder().encodeToString(png)
        fun xml(encoding: String) = "<?xml version=\"1.0\" encoding=\"$encoding\"?>\n<FictionBook xmlns:l=\"http://www.w3.org/1999/xlink\">" +
            "<description><title-info><book-title>Обложка</book-title><coverpage><image l:href=\"#обложка.png\"/></coverpage></title-info></description>" +
            "<body><section><title><p>Глава</p></title><p>Текст главы.</p><image l:href=\"#обложка.png\"/></section></body>" +
            "<binary id=\"обложка.png\" content-type=\"image/png\">\n$base64\n</binary></FictionBook>"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml("UTF-16").toByteArray(Charsets.UTF_16LE)
        for (bytes in listOf(xml("UTF-8").toByteArray(Charsets.UTF_8), utf16)) {
            val names = Name.interner()
            val book = open(bytes, names)
            assertEquals("Обложка", book.details.title)
            assertArrayEquals(png, book.resource(book.details.coverPath!!))
            assertEquals(1, book.chapterCount)
        }
    }

    // In an FB2, a tag a context does not list keeps its words ("bold" of "a <b>bold</b> word"), a verse line keeps its
    // note's link, and a self-closed <binary/> takes nothing of the next picture's data.
    @Test fun anFb2KeepsTheWordsOfTagsItDoesNotKnowAVersesLinksAndThePictureAfterAnEmptyBinary() {
        val names = Name.interner()
        val png = OtherBooks.png(20, 30)
        val base64 = Base64.getMimeEncoder().encodeToString(png)
        val bodies = "<body><section><p>a <b>bold</b> word</p><poem><stanza><v>A line<a l:href=\"#n1\" type=\"note\">1</a></v></stanza></poem>" +
            "<image l:href=\"#pic.png\"/></section></body><body name=\"notes\"><section id=\"n1\"><p>The note.</p></section></body>" +
            "<binary id=\"empty.png\" content-type=\"image/png\"/><binary id=\"pic.png\" content-type=\"image/png\">$base64</binary>"
        val book = open(OtherBooks.fb2(bodies), names)
        val c = (0 until book.chapterCount).first { i -> book.chapterTree(i, names).let { d -> (1 until d.size).any { d.isText(it) && d.textOf(it).contains("word") } } }
        val dom = book.chapterTree(c, names)
        assertEquals("the <b> passed through, its word kept", "a bold word", dom.textOf(textNode(dom, "bold")).trim())
        val stanza = (1 until dom.size).first { dom.isElement(it) && dom.attrText(it, Name.CLASS) == "stanza" }
        val link = (stanza + 1 until dom.size).firstOrNull { dom.isElement(it) && dom.tag[it] == Name.A }
        assertEquals("the verse's note mark is a link", "noteref", link?.let { dom.attrText(it, Name.EPUB_TYPE) })
        val s = BookSession(book, names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(c, LayoutSpec(300f, 2000f, 16f, "serif"), l)
        val box = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertArrayEquals(png, s.pictureBytes(c, l.rowNode[box]))
    }

    @Test fun anFb2ReadsAsTheOldAppsChaptersDid() {
        val names = Name.interner()
        val book = open(OtherBooks.fb2(fb2Bodies), names)
        assertTrue(book is Fb2Book)
        val d = book.details
        assertEquals("Книга", d.title)
        assertEquals(listOf("Лев Толстой"), d.authors)
        assertEquals("ru", d.language)
        assertArrayEquals("the cover is the binary, decoded", OtherBooks.png(300, 400), book.resource(d.coverPath!!))
        // The body's title, two sections, then the notes outside the reading order.
        assertEquals(4, book.chapterCount)
        assertEquals(listOf(true, true, true, false), (0 until 4).map { book.chapterIsLinear(it) })
        assertEquals(
            listOf("0 Война и мир 0 null", "0 Глава первая 1 null", "1 Часть 1 libri-toc-1", "0 Без названия. 2 null", "0 Notes 3 null"),
            book.contents().map { "${it.depth} ${it.title} ${it.chapter} ${it.fragment}" },
        )
        // Documents shaped as the old app's, so saved places count the same nodes: the chapter's element alone in the body,
        // FB2's tags as HTML ones, the text as it stands.
        val dom = book.chapterTree(1, names)
        assertEquals("Первый абзац", dom.textOf(textNode(dom, "Первый")))
        assertEquals(Place(1, textNode(dom, "Второй"), 3), Cfi.toPlace(Cfi.parse("epubcfi(/6/4!/4/2[s1]/6/1:3)")!!, 1, dom))
        val a = (1 until dom.size).first { dom.isElement(it) && dom.tag[it] == Name.A }
        assertEquals("c3.xhtml#n1", dom.attrText(a, Name.HREF))
        assertEquals("noteref", dom.attrText(a, Name.EPUB_TYPE))
        val stanza = (1 until dom.size).first { dom.isElement(it) && dom.attrText(it, Name.CLASS) == "stanza" }
        assertEquals("a stanza's lines are text and line breaks, as the old app wrote them", "\nСтрока одинСтрока два", dom.textOf(stanza))
        assertEquals(2, (stanza + 1 until dom.size).count { dom.isElement(it) && dom.tag[it] == Name.BR && dom.parent[it] == stanza })
        // It lays out, the picture with it.
        val s = BookSession(book, names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(2, LayoutSpec(300f, 500f, 16f, "serif"), l)
        val box = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertArrayEquals(OtherBooks.png(300, 400), s.pictureBytes(2, l.rowNode[box]))
    }

    @Test fun booksOpenByTheirBytesAndAnFbzIsAnFb2InAZip() {
        assertTrue(open(Books.zip(mapOf("book.fb2" to OtherBooks.fb2(fb2Bodies)))) is Fb2Book)
        assertTrue(open(Books.epub(listOf("<p>x</p>"))) is EpubBook)
        assertTrue(open(OtherBooks.mobi("<p>x</p>")) is MobiBook)
        val e = try { open("plain words".toByteArray()); null } catch (e: BookError) { e }
        assertEquals(BookError.Kind.Unsupported, e?.kind)
    }

    /** A MOBI's text with its filepos numbers worked out: `{name}` marks a link to where `<!--name-->` stands, ten digits wide. */
    private fun mobiText(): String {
        var t = "<html><head><guide><reference type=\"toc\" title=\"Contents\" filepos={toc} /></guide></head><body>" +
            "<p width=\"2em\" height=\"0\">Front matter, <a filepos={two}>a link</a>.</p><img recindex=\"00001\">" +
            "<mbp:pagebreak/><!--toc--><p>Contents</p><p><a filepos={two}>Chapter Two</a></p>" +
            "<blockquote><p><a filepos={part}>A part</a></p></blockquote><p><a filepos={three}>Chapter Three</a></p>" +
            "<mbp:pagebreak/><!--two--><h2>Chapter Two</h2><!--part--><p>Words of two, café.</p>" +
            "<mbp:pagebreak/><!--three--><h2>Chapter Three</h2><p>Words of three.</p></body></html>"
        val names = listOf("toc", "two", "part", "three")
        for (name in names) t = t.replace("{$name}", name.padEnd(10, '#'))
        for (name in names) t = t.replace(name.padEnd(10, '#'), "%010d".format(t.indexOf("<!--$name-->")))
        return t
    }

    @Test fun aMobiIsCutAtItsPageBreaksWithItsLinksAndContents() {
        val names = Name.interner()
        val png = OtherBooks.png(120, 80)
        val book = open(OtherBooks.mobi(mobiText(), listOf(png), recordSize = 64), names)
        val d = book.details
        assertEquals("A Mobi", d.title)
        assertEquals(listOf("Somebody"), d.authors)
        assertArrayEquals(png, book.resource(d.coverPath!!))
        assertEquals(4, book.chapterCount)
        assertEquals(
            "the guide's table of contents, set in as its page sets it in",
            listOf("0 Chapter Two 2", "1 A part 2", "0 Chapter Three 3"),
            book.contents().map { "${it.depth} ${it.title} ${it.chapter}" },
        )
        val two = book.chapterTree(2, names)
        assertTrue("the page break is gone and 'é' came through windows-1252", shape(two).contains("body(a,h2(\"Chapter Two\"),a,p(\"Words of two, café.\"))"))
        val front = book.chapterTree(0, names)
        val link = (1 until front.size).first { front.isElement(it) && front.tag[it] == Name.A && front.attr(it, Name.HREF) >= 0 }
        val target = front.attrText(link, Name.HREF)!!
        assertTrue(target, target.startsWith("part2.html#filepos"))
        assertEquals("the anchor the link names is in chapter 2", 1, (1 until two.size).count { two.isElement(it) && two.attrText(it, Name.ID) == target.substringAfter('#') })
        val p = (1 until front.size).first { front.isElement(it) && front.tag[it] == Name.P }
        assertEquals("text-indent:2em;margin-top:0px;", front.attrText(p, Name.STYLE))
        val s = BookSession(book, names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
        val box = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertArrayEquals("recindex names the picture", png, s.pictureBytes(0, l.rowNode[box]))
    }

    @Test fun aBrClosedAtOnceIsOneLineBreakAndTheTreeStaysTheBrowsers() {
        // An illustrated MOBI whose chapters open "<img> <br></br> <br></br> CHAPTER XXII.": the standard makes "</br>" a
        // <br> of its own, which would leave four lines empty under the picture where the book means one. The tree stays
        // the standard's (old places count its nodes); a "</br>" closing the <br> just before it breaks no line. One
        // standing alone still does.
        val text = "<p>one<br></br>two<br><br>three</br>four</p>"
        val dom = html(text)
        assertEquals(5, (1 until dom.size).count { dom.isElement(it) && dom.tag[it] == Name.BR })
        fun rows(markup: String): List<Float> {
            val names = Name.interner()
            val s = BookSession(open(OtherBooks.mobi(markup), names), names, FakeText(), FakeText(), "serif")
            val l = ChapterLayout()
            s.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
            return (0 until l.rowCount).map { l.rowY[it] }
        }
        assertEquals(rows("<p>one<br>two<br><br>three<br>four</p>"), rows(text))
        // The book's own line: a picture as wide as the page, then "<br> <br>" and the heading. As a browser sets it the
        // first <br> ends the picture's line and the second leaves one empty: the picture, one empty line, the words.
        val names = Name.interner()
        val chapter = "<p align=\"center\"><img recindex=\"00001\"> <br></br> <br></br> CHAPTER XXII.</p>"
        val s = BookSession(open(OtherBooks.mobi(chapter, listOf(OtherBooks.png(600, 400))), names), names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
        val picture = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        val words = (0 until l.rowCount).first { it > picture && (l.rowSeg0[it] until l.rowSeg1[it]).any { k -> l.segWord[k] >= 0 } }
        val gap = l.rowY[words] - (l.rowY[picture] + l.rowHeight[picture])
        assertEquals("one empty line between: $gap", 16f, gap, 0.5f)
    }

    @Test fun huffmanTextAndUtf8AreRead() {
        val names = Name.interner()
        val book = open(OtherBooks.mobi("<p>abc, abd: ab — ăîșț</p>", huff = true, utf8 = true), names)
        assertEquals("abc, abd: ab — ăîșț", book.chapterTree(0, names).let { it.textOf(textNode(it, "abc")) })
    }

    // A MOBI whose header names code page 1251 is read in 1251, not 1252.
    @Test fun aMobiInItsOwnCodePageIsReadInIt() {
        val names = Name.interner()
        val book = open(OtherBooks.mobi("<p>Война и мир</p>", codePage = 1251), names)
        assertEquals("Война и мир", book.chapterTree(0, names).let { it.textOf(textNode(it, "Война")) })
    }

    // One bad picture record leaves a readable MOBI readable: resource() answers null, as it promises, so the import and
    // the first chapter (its cover page) still open.
    @Test fun aBadPictureRecordCostsThePictureNotTheBook() {
        val names = Name.interner()
        val bytes = OtherBooks.mobi("<div><br/><mbp:pagebreak/><p>Words.</p></div>", listOf(OtherBooks.png(120, 80), OtherBooks.png(60, 40)))
        // The two pictures are the last records. The second's start moved before the first's: the first (the cover) then
        // ends before it begins, and only it is damaged.
        val count = ((bytes[76].toInt() and 0xFF) shl 8) or (bytes[77].toInt() and 0xFF)
        fun offset(i: Int): Int { val at = 78 + i * 8; return ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF) }
        val moved = offset(count - 2) - 1
        byteArrayOf((moved shr 24).toByte(), (moved shr 16).toByte(), (moved shr 8).toByte(), moved.toByte()).copyInto(bytes, 78 + (count - 1) * 8)
        val book = open(bytes, names)
        assertNull("the damaged picture is none", book.resource("rec/1"))
        assertNotNull("the other is still read", book.resource("rec/2"))
        val s = BookSession(book, names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
        assertTrue("the words are read", l.segCount > 0)
    }

    // In a MOBI's text, a "<" that opens no tag ("if i<p and p<q") stays a letter: read as a tag up to the next ">", it
    // would keep the link or picture there from being rewritten (and with no ">" left, everything after it).
    @Test fun aMobiLessThanSignThatOpensNoTagLeavesTheLinksAfterItAlone() {
        val names = Name.interner()
        val book = open(OtherBooks.mobi("<p>if i<p and p<q <a filepos=0000000003>then</a> <img recindex=\"00001\"> and i<img</p>", listOf(OtherBooks.png(10, 10))), names)
        val dom = book.chapterTree(0, names)
        val a = (1 until dom.size).firstOrNull { dom.isElement(it) && dom.tag[it] == Name.A && dom.attrText(it, Name.HREF) != null }
        assertEquals("part0.html#filepos0000000003", a?.let { dom.attrText(it, Name.HREF) })
        val img = (1 until dom.size).firstOrNull { dom.isElement(it) && dom.tag[it] == Name.IMG }
        assertEquals("rec/1", img?.let { dom.attrText(it, Name.SRC) })
        assertTrue("the letters stay letters", dom.textOf(textNode(dom, "if i")).contains("if i<p and p<q"))
    }

    @Test fun aKf8OnlyBookAndALockedOneAreRefused() {
        fun kind(bytes: ByteArray): BookError.Kind? = try { open(bytes); null } catch (e: BookError) { e.kind }
        assertEquals(BookError.Kind.Unsupported, kind(OtherBooks.mobi("<p>x</p>", version = 8)))
        assertEquals(BookError.Kind.Protected, kind(OtherBooks.mobi("<p>x</p>", encryption = 2)))
    }

    @Test fun aScrambledFontIsUnscrambled() {
        val font = ByteArray(2000) { (it * 7).toByte() }.also { it[0] = 'F'.code.toByte() }
        val encryption = "<encryption xmlns:enc=\"http://www.w3.org/2001/04/xmlenc#\"><enc:EncryptedData><enc:EncryptionMethod Algorithm=\"http://www.idpf.org/2008/embedding\"/>" +
            "<enc:CipherData><enc:CipherReference URI=\"OEBPS/f.otf\"/></enc:CipherData></enc:EncryptedData></encryption>"
        // The book's identifier is "urn:test"; scrambling is its own undoing.
        val epub = Books.epub(listOf("<p>x</p>"), extra = mapOf("META-INF/encryption.xml" to encryption.toByteArray(), "OEBPS/f.otf" to FontKeys.idpf(font, "urn:test")))
        val book = EpubBook(Zip(ArraySource(epub)), Name.interner())
        assertArrayEquals(font, book.resource("OEBPS/f.otf"))
        val uuid = "urn:uuid:12345678-90ab-cdef-1234-567890abcdef"
        assertArrayEquals("Adobe's, keyed by the UUID", font, FontKeys.adobe(FontKeys.adobe(font, uuid), uuid))
        assertFalse(FontKeys.adobe(font, uuid).contentEquals(font))
    }

    /** Adobe's key is the identifier that is a UUID, whichever the book names as its own. */
    @Test fun anAdobeFontIsUnscrambledWhereTheBooksOwnIdentifierIsItsIsbn() {
        val font = ByteArray(2000) { (it * 7).toByte() }
        val uuid = "urn:uuid:12345678-90ab-cdef-1234-567890abcdef"
        val encryption = "<encryption><EncryptedData><EncryptionMethod Algorithm=\"http://ns.adobe.com/pdf/enc#RC\"/><CipherData><CipherReference URI=\"OEBPS/f.otf\"/></CipherData></EncryptedData></encryption>"
        val opf = "<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\" unique-identifier=\"isbn\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">" +
            "<dc:title>T</dc:title><dc:identifier id=\"isbn\">9780000000002</dc:identifier><dc:identifier>$uuid</dc:identifier></metadata>" +
            "<manifest><item id=\"c0\" href=\"text/c0.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"c0\"/></spine></package>"
        val epub = Books.epub(listOf("<p>x</p>"), extra = mapOf("OEBPS/content.opf" to opf.toByteArray(), "META-INF/encryption.xml" to encryption.toByteArray(), "OEBPS/f.otf" to FontKeys.adobe(font, uuid)))
        assertArrayEquals(font, EpubBook(Zip(ArraySource(epub)), Name.interner()).resource("OEBPS/f.otf"))
    }

    @Test fun anFb2CoverNamedWithoutItsNumberSignIsFound() {
        val fb2 = String(OtherBooks.fb2("<body><section><p>a</p></section></body>"), charset("windows-1251"))
        for (file in listOf(fb2, fb2.replace("href=\"#cover.png\"", "href=\"cover.png\""))) {
            val book = open(file.toByteArray(charset("windows-1251")))
            assertTrue(book.details.coverPath?.let { book.resource(it) } != null)
        }
    }

    @Test fun tagSoupBuildsTheTreeABrowserBuilds() {
        assertEquals("html(head,body(p(\"One\"),div(\"Two\"),\"Three\"))", shape(html("<p>One<div>Two</div>Three")))
        assertEquals("a formatting element closed out of order", "html(head,body(b(\"1\",i(\"2\")),i(\"3\"),\"4\"))", shape(html("<b>1<i>2</b>3</i>4")))
        assertEquals("and opened again in the next paragraph", "html(head,body(p(b(\"x\")),p(b(\"y\"))))", shape(html("<p><b>x<p>y")))
        assertEquals("text in a table goes before it", "html(head,body(\"b\",table(tbody(tr(td(\"a\"))))))", shape(html("<table><tr><td>a</td></tr>b</table>")))
        assertEquals("<a/> opens an a", "html(head,body(a(\"text\")))", shape(html("<a id=\"x\"/>text")))
        assertEquals("html(head,body(ul(li(\"one\"),li(\"two\"))))", shape(html("<ul><li>one<li>two</ul>")))
        assertEquals(
            "a MOBI's guide in its head goes to the body",
            "html(head,body(guide(reference),p(\"x\")))",
            shape(html("<html><head><guide><reference type=\"toc\" filepos=12 /></guide></head><body><p>x</p></body></html>")),
        )
        assertEquals("html(head,body(\"a&b ©2 ¬it; A\"))", shape(html("a&amp;b &copy2 &notit; &#x41;")))
    }

    @Test fun aBrokenChapterIsReadAsHtmlAndItsOldPlacesStillCount() {
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(Books.epub(listOf("<p>One<p>Two &nbsp;three")))), names)
        val dom = book.chapterTree(0, names)
        assertEquals(Place(0, textNode(dom, "Two"), 5), Cfi.toPlace(Cfi.parse("epubcfi(/6/2!/4/4/1:5)")!!, 0, dom))
    }

    private class Quiet : ReaderListener {
        lateinit var current: Page
        override fun onPages(previous: Page?, current: Page, next: Page?) { this.current = current }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { throw error }
    }

    private object Nowhere : MadeStore {
        override fun get(kind: String, key: String): ByteArray? = null
        override fun put(kind: String, key: String, bytes: ByteArray) {}
        override fun drop(bookId: String) {}
    }


    @Test fun aMobiWhoseFirstPartHasNothingToReadOpensOnItsCover() {
        // Most MOBIs start with `<div><br/>` before the first page break: the book opens on its cover, not an empty page.
        val names = Name.interner()
        val png = OtherBooks.png(120, 80)
        val book = open(OtherBooks.mobi("<html><head><guide></guide></head><body><div><br/><mbp:pagebreak/><p>Words.</p></div></body></html>", listOf(png)), names)
        val s = BookSession(book, names, FakeText(), FakeText(), "serif")
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
        assertEquals("the cover, on a page of its own", 1, l.pageCount)
        val box = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertArrayEquals(png, s.pictureBytes(0, l.rowNode[box]))
        // A book that shows its cover itself is left as it is: its empty first part has no page, and the reader passes it.
        val shown = open(OtherBooks.mobi("<div><br/><mbp:pagebreak/><img recindex=\"00001\"><p>Words.</p>", listOf(png)), names)
        val s2 = BookSession(shown, names, FakeText(), FakeText(), "serif")
        s2.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
        assertEquals(0, l.pageCount)
    }

    // ---- broken and hostile books ----

    /** What a reader of a hostile book is told: its pages, errors, chapters passed over and the sizes of those too large. */
    private class Told : ReaderListener {
        val pages = ArrayList<Page>()
        var indexed = 0
        var error: BookError? = null
        val passedOver = ArrayList<Int>()
        val tooLarge = ArrayList<Long>()
        val current: Page get() = pages.last()
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages.add(current) }
        override fun onIndexed(known: Int, total: Int) { indexed = known }
        override fun onError(error: BookError) { this.error = error }
        override fun onPassedOver(count: Int) { passedOver.add(count) }
        override fun onChapterTooLarge(bytes: Long) { tooLarge.add(bytes) }
    }

    private fun paragraphs(n: Int, from: Int) = (0 until n).joinToString("") { p -> "<p>" + (0 until 8).joinToString(" ") { "w${from + p * 8 + it}" } + "</p>" }

    /**
     * Out of memory laying out one chapter costs that chapter, not the book: a made chapter whose word "boom" the
     * shaper cannot shape for want of memory, as when a huge chapter's own large array is refused. The page counter and
     * the reader each meet it: the chapter is passed over and told once, its size given for the crash log; the page count
     * finishes; a turn and a jump go on to the next chapter, and no page of the failed one is ever shown.
     */
    @Test fun outOfMemoryInOneChapterCostsThatChapter() {
        val fake = FakeText()
        var refused = 0
        val shaper = object : Shaper {
            override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
                if (String(text, start, end - start) == "boom") { refused++; throw OutOfMemoryError("made") }
                return fake.shape(face, text, start, end, rtl, out)
            }
        }
        val names = Name.interner()
        val epub = Books.epub(listOf(paragraphs(10, 0), "<p>boom</p>" + paragraphs(10, 100), paragraphs(10, 200)))
        val told = Told()
        val r = Reader(EpubBook(Zip(ArraySource(epub)), names), "book", names, fake, shaper, "serif", Nowhere, InlineWork, told)
        r.open(LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}"), null, 0.0)
        var guard = 0
        while (r.next() && guard++ < 200) { /* turn */ }
        assertNull("the book stays open: ${told.error}", told.error)
        assertTrue("the shaper was refused", refused > 0)
        assertEquals("the next chapter is laid out and reached", 2, told.current.chapter)
        assertTrue("no page of the failed chapter is shown", told.pages.none { it.chapter == 1 })
        assertEquals("passed over, told once", listOf(1), told.passedOver)
        assertEquals(1, r.passedOver)
        assertTrue("its size told for the crash log", told.tooLarge.isNotEmpty() && told.tooLarge.all { it > 0 })
        assertEquals("the page count finishes", 3, told.indexed)
        r.goToChapter(1, null)
        assertNull(told.error)
        assertEquals("a jump into it goes on to the next", 2, told.current.chapter)
    }

    /**
     * A chapter the page count passed over is not laid out again when a turn comes to it: a chapter that took its 20 s,
     * or ran out of memory, would make the reader wait as long again on a page not made yet, or run out again.
     */
    @Test fun aChapterThePageCountPassedOverIsNotLaidOutAgainOnATurn() {
        val fake = FakeText()
        var refused = 0
        val shaper = object : Shaper {
            override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
                if (String(text, start, end - start) == "boom") { refused++; throw OutOfMemoryError("made") }
                return fake.shape(face, text, start, end, rtl, out)
            }
        }
        val names = Name.interner()
        val epub = Books.epub(listOf(paragraphs(10, 0), "<p>boom</p>" + paragraphs(10, 100), paragraphs(10, 200)))
        val told = Told()
        val r = Reader(EpubBook(Zip(ArraySource(epub)), names), "book", names, fake, shaper, "serif", Nowhere, InlineWork, told)
        r.open(LayoutSpec(80f, 100f, 16f, "serif", "p{line-height:20px}"), null, 0.0)
        assertEquals("the page count finishes", 3, told.indexed)
        val counted = refused
        assertEquals("the page count tried it once", 1, counted)
        var guard = 0
        while (r.next() && guard++ < 200) { /* turn */ }
        assertEquals("the next chapter is reached", 2, told.current.chapter)
        assertEquals("the turns did not lay it out again", counted, refused)
        assertEquals("passed over, told once", listOf(1), told.passedOver)
    }

    /**
     * A layout can be stopped: a made chapter of 2,500 words, each shaped in 2 ms (some 5 s in all), laid out on
     * another thread and asked to stop after 200 ms as no longer wanted: it stops where it is and returns within 100 ms,
     * saying it was not wanted. Asked as too long, it says so, and a reader passes such a chapter over.
     */
    @Test fun aLayoutAskedToStopStopsWithin100Ms() {
        val fake = FakeText()
        val slow = object : Shaper {
            override fun shape(face: Int, text: CharArray, start: Int, end: Int, rtl: Boolean, out: GlyphBuffer): Float {
                Thread.sleep(2)
                return fake.shape(face, text, start, end, rtl, out)
            }
        }
        val names = Name.interner()
        val epub = Books.epub(listOf(paragraphs(320, 0)))
        for (asked in listOf(Halt.UNWANTED, Halt.TOO_LONG)) {
            val session = BookSession(EpubBook(Zip(ArraySource(epub)), names), names, fake, slow, "serif")
            val why = AtomicInteger(Halt.GO)
            val stopped = AtomicReference<LayoutStopped?>(null)
            var returned = 0L
            val layout = Thread {
                try { session.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), ChapterLayout(), halt = Halt { why.get() }) } catch (e: LayoutStopped) { stopped.set(e) }
                returned = System.nanoTime()
            }
            layout.start()
            Thread.sleep(200)
            assertTrue("still laying out when asked", layout.isAlive)
            val at = System.nanoTime()
            why.set(asked)
            layout.join(5000)
            assertFalse("it returned", layout.isAlive)
            assertTrue("within 100 ms: ${(returned - at) / 1e6} ms", (returned - at) / 1e6 < 100.0)
            assertEquals("why it stopped", asked == Halt.TOO_LONG, stopped.get()!!.tooLong)
        }
    }

    /**
     * Long runs with no place to break, at sizes that run in a second together: one word of 20,000 letters, 20,000
     * non-breaking spaces, 10,000 soft hyphens in one word, 14,000 Thai letters with no space. Each is laid out in a narrow
     * column in under 5 s, and the word cache keeps fewer than 500,000 characters for it: shaped again at each cut, all
     * that was left of the run would keep n * n / 2 of them, 5.3 million for the 20,000 letters here.
     */
    @Test fun longRunsWithNoPlaceToBreakAreLaidOutInPieces() {
        val thai = "การอ่านหนังสือ"
        val cases = listOf(
            "a word of 20,000 letters" to "<p>" + "a".repeat(20_000) + "</p>",
            "20,000 non-breaking spaces" to "<p>" + "&#160;".repeat(20_000) + "x</p>",
            "10,000 soft hyphens in one word" to "<p>" + "a­".repeat(10_000) + "</p>",
            "14,000 Thai letters" to "<p>" + thai.repeat(1_000) + "</p>",
        )
        for ((what, body) in cases) {
            val session = Books.session(Books.epub(listOf(body)))
            val l = ChapterLayout()
            val t0 = System.nanoTime()
            session.layout(0, LayoutSpec(300f, 500f, 16f, "serif"), l)
            val ms = (System.nanoTime() - t0) / 1e6
            assertTrue("$what: laid out, ${l.pageCount} pages", l.pageCount > 0)
            assertTrue("$what: in $ms ms", ms < 5000.0)
            assertTrue("$what: the word cache keeps ${session.words.charCount} characters", session.words.charCount < 500_000)
        }
    }

    /**
     * Two selectors written to be tried every way, on trees made here: `div div ... p` of 31 names on a tree 26 deep, and
     * `p ~ p ~ ... ~ p` of 200 names over 50 paragraphs. Neither can match. Past 10,000 steps on an element each gives up,
     * every way tried then costing one step, so the count stays under 20,000 where trying every way takes 2^25 and more;
     * all their elements in under a second. A real selector takes a few steps.
     */
    @Test fun aSelectorWrittenToBeTriedEveryWayGivesUp() {
        val names = Name.interner()
        fun tree(html: String) = HtmlParser(names).parse(html.toCharArray(), html.length)
        val p = "<p>words</p>"
        val deep = tree("<html><body>" + "<div>".repeat(26) + p.repeat(20) + "</div>".repeat(26) + "</body></html>")
        val many = tree("<html><body>" + p.repeat(50) + "</body></html>")
        for ((what, dom, text) in listOf(
            Triple("div ... p on a tree 26 deep", deep, List(31) { "div" }.joinToString(" ") + " p"),
            Triple("p ~ ... ~ p over 50 paragraphs", many, List(200) { "p" }.joinToString(" ~ ")),
        )) {
            val sel = Selector.parse(text, names)!!
            val ps = (1 until dom.size).filter { dom.isElement(it) && dom.tag[it] == Name.P }
            val t0 = System.nanoTime()
            for (node in ps) {
                assertFalse("$what: no match", sel.matches(dom, node))
                assertTrue("$what: ${dom.steps} steps", dom.steps < 20_000)
            }
            assertTrue("$what: in under a second", (System.nanoTime() - t0) / 1e9 < 1.0)
        }
        val plain = Selector.parse("div p", names)!!
        val first = (1 until deep.size).first { deep.isElement(it) && deep.tag[it] == Name.P }
        assertTrue(plain.matches(deep, first))
        assertTrue("a real selector takes a few steps: ${deep.steps}", deep.steps <= 4)
    }
}
