package libri.engine

import libri.engine.book.Footnote
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.book.SearchHit
import libri.engine.book.Selection
import libri.engine.cache.MadeStore
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.LayoutSpec
import libri.engine.place.Search
import libri.engine.xml.Name
import libri.engine.place.Fold
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Selection, highlights, search, links and notes, through the reader as the app uses it. With [FakeText]
 * at 16 px a letter (a mark too) is 8 px wide and a space 4, and rows are 20 px high, so every point is
 * worked out from the text by hand: [x] gives a point 2 px into a char of a one-row paragraph.
 */
class MarksTest {
    private class Seen : ReaderListener {
        lateinit var current: Page
        var next: Page? = null
        var error: BookError? = null
        override fun onPages(previous: Page?, current: Page, next: Page?) { this.current = current; this.next = next }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { this.error = error }
    }

    private object Nothing : MadeStore {
        override fun get(kind: String, key: String): ByteArray? = null
        override fun put(kind: String, key: String, bytes: ByteArray) {}
        override fun drop(bookId: String) {}
    }

    /** The listener of the reader opened last: its pages are the ones the questions are about. */
    private var seen = Seen()

    private fun open(chapters: List<String>, width: Float = 400f, seen: Seen = Seen()): Reader {
        this.seen = seen
        val names = Name.interner()
        val text = FakeText()
        val book = EpubBook(Zip(ArraySource(Books.epub(chapters))), names)
        val r = Reader(book, "b", names, text, text, "serif", Nothing, InlineWork, seen)
        r.open(LayoutSpec(width, 200f, 16f, "serif", "p{line-height:20px}"), null, 0.0)
        assertNull(seen.error)
        return r
    }

    /** The middle of char `i` of `line`, a paragraph's text set in one row from x = 0. */
    private fun x(line: String, i: Int): Float = line.substring(0, i).sumOf { if (it == ' ') 4.0 else 8.0 }.toFloat() + 2f

    private fun word(r: Reader, line: String, word: String, row: Int = 0, nth: Int = 0): Selection? {
        var at = line.indexOf(word)
        repeat(nth) { at = line.indexOf(word, at + 1) }
        var got: Selection? = null
        r.selectWord(seen.current, x(line, at + word.length / 2), row * 20f + 10f, { got = it })
        return got
    }

    @Test fun aLongPressSelectsRomanianWordsWhole() {
        // ș ț in their comma forms, Ş ş Ţ ţ in their cedilla forms, and a ș made of s and a combining comma.
        val line = "Mă duc într-o școală, dă-mi cartea. Ţara şi ţăranii, l-am văzut; don't și -aha- 'cu'"
        val r = open(listOf("<p>$line</p>"), width = 1000f)
        for (w in listOf("Mă", "într-o", "școală", "dă-mi", "cartea", "Ţara", "şi", "ţăranii", "l-am", "văzut", "don't", "și", "aha", "cu")) {
            assertEquals(w, word(r, line, w)?.text)
        }
        assertEquals("the last letter of a word counts", "într-o", run { var got: Selection? = null; r.selectWord(seen.current, x(line, line.indexOf("într-o") + 5), 10f) { got = it }; got?.text })
        val s = word(r, line, "școală")!!
        val start = line.indexOf("școală")
        assertArrayEquals("one rectangle from its first letter to its last", floatArrayOf(x(line, start) - 2f, 0f, x(line, start + 6) - 2f, 20f), s.rects, 0.01f)
        var nothing: Selection? = s
        r.selectWord(seen.current, x(line, line.indexOf(";")) + 4f, 10f) { nothing = it }
        assertNull("a long press on punctuation between words selects nothing", nothing)
        r.selectWord(seen.current, 5f, 150f) { nothing = it }
        assertNull("nor under the text", nothing)
    }

    // A selection is made on the page under the finger, not the one this reader takes to be shown: scrolled text shows the
    // next page under the shown one, and a long press there must find that page's word, not nothing or a word of the page
    // above.
    @Test fun aSelectionIsMadeOnThePageUnderTheFingerNotTheReadersOwn() {
        val r = open(listOf((1..15).joinToString("") { "<p>word$it end</p>" }))
        val first = seen.current
        val below = seen.next!!
        assertEquals(1, below.index)
        var s: Selection? = null
        r.selectWord(below, 10f, 10f) { s = it }
        assertEquals("the next page's first word, the reader still on its first page", "word11", s?.text)
        assertArrayEquals("its rectangle from that page's top", floatArrayOf(0f, 0f, 48f, 20f), s!!.rects, 0.01f)
        r.selectBetween(below, s!!.from, 46f, 30f) { s = it }
        assertEquals("a handle moves on the same page", "word11 end\nword12", s?.text)
        r.selectWord(first, 10f, 10f) { s = it }
        assertEquals("word1", s?.text)
        // A page from a layout no longer in use (a setting changed, its pages not here yet) answers nothing, not a word of
        // the new layout at the same point.
        r.respec(LayoutSpec(400f, 100f, 16f, "serif", "p{line-height:20px}"))
        r.selectWord(below, 10f, 10f) { s = it }
        assertNull(s)
    }

    // A handle in the far half of a space takes the space: the end is not put at the next word's start, with the space
    // neither shown nor taken.
    @Test fun aHandleInASpaceTakesTheSpace() {
        val r = open(listOf("<p>One two three</p>"))
        val two = word(r, "One two three", "two")!!
        var s: Selection? = null
        // "One" 0-24, a space 24-28, "two" 28-52, a space 52-56, "three" from 56: the end handle at 55, in the space's far half.
        r.selectBetween(seen.current, two.from, 55f, 10f) { s = it }
        assertEquals("two ", s?.text)
        assertArrayEquals("its box to the next word", floatArrayOf(28f, 0f, 56f, 20f), s!!.rects, 0.01f)
        // The start handle at 25, in the far half of the space before "two" (nearer "One"'s end): the space before it.
        r.selectBetween(seen.current, two.to, 25f, 10f) { s = it }
        assertEquals(" two", s?.text)
        assertArrayEquals(floatArrayOf(24f, 0f, 52f, 20f), s!!.rects, 0.01f)
        // In the near half: the word alone.
        r.selectBetween(seen.current, two.from, 53f, 10f) { s = it }
        assertEquals("two", s?.text)
    }

    @Test fun aWordBrokenAfterItsHyphenIsOneWordOnTwoRows() {
        // 64 px: "aa într-" fills the first row, the break after the hyphen; "o bb" is the second.
        val r = open(listOf("<p>aa într-o bb</p>"), width = 64f)
        var s: Selection? = null
        r.selectWord(seen.current, 4f, 30f) { s = it }
        assertEquals("într-o", s!!.text)
        assertArrayEquals(floatArrayOf(20f, 0f, 60f, 20f, 0f, 20f, 8f, 40f), s!!.rects, 0.01f)
    }

    @Test fun aHandleMovesAnEndLetterByLetterAcrossParagraphsAndBack() {
        val r = open(listOf("<p>One two three</p><p>Four five</p>"))
        val two = word(r, "One two three", "two")!!
        var s: Selection? = null
        // The end handle to the right half of the 'r' of "Four", on the second row: just past it.
        r.selectBetween(seen.current, two.from, 31f, 30f) { s = it }
        assertEquals("two three\nFour", s!!.text)
        assertEquals(two.from, s!!.from)
        assertEquals(2, s!!.rects.size / 4)
        // The start handle, past the other end: the ends swap.
        r.selectBetween(seen.current, two.to, 3f, 10f) { s = it }
        assertEquals("One two", s!!.text)
        r.selectBetween(seen.current, two.to, x("One two three", 7) - 2f, 10f) { s = it }
        assertNull("nothing between the ends", s)
    }

    @Test fun aHighlightSavedByTheOldAppHasItsRectangles() {
        val seen = Seen()
        val r = open(listOf("<p>One two three</p><p>Four five</p>", "<p>else</p>"), seen = seen)
        var rects = FloatArray(0)
        r.rectsOf("epubcfi(/6/2!/4/2,/1:4,/1:7)", seen.current) { rects = it }
        assertArrayEquals("two", floatArrayOf(28f, 0f, 52f, 20f), rects, 0.01f)
        r.rectsOf("epubcfi(/6/2!/4,/2/1:8,/4/1:4)", seen.current) { rects = it }
        assertArrayEquals("three, then Four", floatArrayOf(56f, 0f, 96f, 20f, 0f, 20f, 32f, 40f), rects, 0.01f)
        r.rectsOf("epubcfi(/6/4!/4/2,/1:0,/1:4)", seen.current) { rects = it }
        assertEquals("not on this page", 0, rects.size)
        // A selection's own CFI comes back to the same rectangles.
        val s = word(r, "Four five", "five", row = 1)!!
        r.rectsOf(s.cfi, seen.current) { rects = it }
        assertArrayEquals(s.rects, rects, 0.01f)
    }

    /** The review's D: a much-marked chapter asked the reading thread once a highlight. */
    @Test fun aPagesHighlightsAreAskedForInOne() {
        val seen = Seen()
        val r = open(listOf("<p>One two three</p><p>Four five</p>", "<p>else</p>"), seen = seen)
        val cfis = listOf("epubcfi(/6/2!/4/2,/1:4,/1:7)", "epubcfi(/6/4!/4/2,/1:0,/1:4)", "epubcfi(", "epubcfi(/6/2!/4,/2/1:8,/4/1:4)")
        val each = cfis.map { cfi -> var one = FloatArray(0); r.rectsOf(cfi, seen.current) { one = it }; one }
        var all = emptyList<FloatArray>()
        r.rectsOfAll(cfis, seen.current) { all = it }
        assertEquals(listOf(4, 0, 0, 8), all.map { it.size })
        for (i in cfis.indices) assertArrayEquals(each[i], all[i], 0f)
    }

    @Test fun otherSpellingsOfAPagesWordsAreNamed() {
        val fold = Fold()
        assertEquals(listOf("Țara", "ţara", "tar\u0103"), fold.spellings("Țara. ţara, tara TARA și tar\u0103 ȚARA", "tara"))
        assertEquals("over a line's end", listOf("mână\r\nstângă"), fold.spellings("cu mână\r\nstângă", "mana stanga"))
        assertEquals("a mark written apart goes with its letter", listOf("cafe\u0301"), fold.spellings("un cafe\u0301.", "cafe"))
        assertEquals(listOf("Straße"), fold.spellings("Straße", "strasse"))
        assertEquals(emptyList<String>(), fold.spellings("ce e aici", " "))
    }

    @Test fun searchFoldsCaseAndAccentsAndCrossesInlineElementsButNotParagraphs() {
        val seen = Seen()
        val r = open(listOf(
            "<p>Mă duc la școală.</p><p>Altă şcoală, cu <i>ca</i>rtea într-o mână.</p>",
            "<p>Nu e școa</p><p>lă aici. Don’t stop.</p>",
        ), seen = seen)
        val hits = ArrayList<SearchHit>()
        var total = -1
        r.search("  SCOALA ", { hits.add(it) }) { total = it }
        assertEquals("comma and cedilla alike; not across two paragraphs", 2, total)
        assertEquals(listOf(0, 0), hits.map { it.chapter })
        val h = hits.last()
        assertEquals("Altă şcoală, cu cartea într-o mână.", h.excerpt)
        assertEquals("şcoală", h.excerpt.substring(h.matchStart, h.matchEnd))
        for (q in listOf("cartea", "intr-o mana", "don't")) {
            total = -1
            r.search(q, {}) { total = it }
            assertEquals(q, 1, total)
        }
        // A hit's CFI goes to its page and outlines its words there.
        r.goToCfi(h.cfi)
        var rects = FloatArray(0)
        r.rectsOf(h.cfi, seen.current) { rects = it }
        assertArrayEquals("\"Altă \" is 36 px", floatArrayOf(36f, 20f, 84f, 40f), rects, 0.01f)
    }

    @Test fun aWholeNovelIsSearchedInUnderASecond() {
        // About a megabyte of text in 40 chapters, as a long novel has; a name in two of them, written with a cedilla.
        val vocabulary = "și de la în cu pe nu o un se că a mai din care era ca dar fost după când el ea noi voi lor timp casă drum apă munte pădure inimă".split(' ')
        var seed = 7L
        val chapters = (0 until 40).map { c ->
            val text = StringBuilder()
            var named = c != 5 && c != 30
            while (text.length < 25_000) {
                text.append("<p>")
                repeat(60) { seed = seed * 6364136223846793005L + 1442695040888963407L; text.append(vocabulary[((seed ushr 33) % vocabulary.size).toInt()]).append(' ') }
                if (!named && text.length > 12_000) { text.append("Ştefan cel Mare "); named = true }
                text.append("</p>")
            }
            text.toString()
        }
        val names = Name.interner()
        val book = EpubBook(Zip(ArraySource(Books.epub(chapters))), names)
        val size = (0 until book.chapterCount).sumOf { book.chapterBytes(it).size }
        var started = System.nanoTime()
        var hits = 0
        val total = Search(book).find("stefan cel mare", Reader.SEARCH_LIMIT) { hits += it.size; true }
        val rare = (System.nanoTime() - started) / 1e6
        assertEquals(2, total); assertEquals(2, hits)
        started = System.nanoTime()
        hits = 0
        val many = Search(book).find("de", Reader.SEARCH_LIMIT) { hits += it.size; true }
        val common = (System.nanoTime() - started) / 1e6
        assertEquals("at most the limit become hits", Reader.SEARCH_LIMIT, hits)
        assertTrue(many > Reader.SEARCH_LIMIT)
        println("Search of a %.1f MB book of 40 chapters: %.0f ms for 2 finds, %.0f ms for %d finds".format(size / 1e6, rare, common, many))
        assertTrue("$rare ms", rare < 1000.0)
        assertTrue("$common ms", common < 1000.0)
    }

    // A note whose number stands alone (its own paragraph, a term, a cell) gives the note's words, not only the number;
    // empty anchors in one notes block give each its own note, not the whole block from the first note on.
    @Test fun aNoteWithItsNumberApartGivesTheNotesWords() {
        val line = "a1 b2 c3 e4."
        val r = open(listOf(
            "<p>a<a href=\"c1.xhtml#fn1\">1</a> b<a href=\"c1.xhtml#d1\">2</a> c<a href=\"c1.xhtml#t1\">3</a> e<a href=\"c1.xhtml#n2\">4</a>.</p>",
            "<p><a id=\"fn1\">[1]</a></p><p>The first note.</p><dl><dt id=\"d1\">2</dt><dd>The second.</dd></dl>" +
                "<table><tr><td><a id=\"t1\">3</a></td><td>The third.</td></tr></table>" +
                "<div class=\"notes\"><a id=\"n1\"></a><p>Note one.</p><a id=\"n2\"></a><p>Note two.</p></div>",
        ))
        fun note(i: Int): String? { var n: Footnote? = null; r.footnoteAt(seen.current, x(line, i), 10f) { n = it }; return n?.text }
        assertEquals("The first note.", note(line.indexOf('1')))
        assertEquals("The second.", note(line.indexOf('2')))
        assertEquals("The third.", note(line.indexOf('3')))
        assertEquals("Note two.", note(line.indexOf('4')))
    }

    @Test fun aNotesMarkGivesTheNoteAndOtherLinksAreFollowed() {
        val seen = Seen()
        val line = "Text1 see [3] web a2."
        val r = open(listOf(
            "<p id=\"r1\">Text<a epub:type=\"noteref\" href=\"c1.xhtml#n1\">1</a> <a href=\"c1.xhtml#sec\">see</a> <a href=\"#n3\">[3]</a> " +
                "<a href=\"https://example.org/\">web</a> a<sup><a href=\"#n2\">2</a></sup>.</p>" +
                "<p id=\"n2\">Two, in the same chapter.</p><p id=\"n3\">Three.</p>",
            "<aside epub:type=\"footnote\" id=\"n1\"><p><a href=\"c0.xhtml#r1\">↩︎</a> The note's  <i>own</i> words.</p><p>Its second.</p></aside><h2 id=\"sec\">A part</h2><p>after</p>",
        ), seen = seen)
        fun note(i: Int): Footnote? { var n: Footnote? = null; r.footnoteAt(seen.current, x(line, i), 10f) { n = it }; return n }
        fun link(i: Int): String? { var h: String? = null; r.linkAt(seen.current, x(line, i), 10f) { h = it }; return h }
        val one = note(line.indexOf('1'))!!
        assertEquals("c1.xhtml#n1", one.href)
        assertEquals("the link back is left out", "The note's own words.\nIts second.", one.text)
        assertEquals("a raised number is a mark", "Two, in the same chapter.", note(line.indexOf('2'))?.text)
        assertEquals("so is a plain one", "Three.", note(line.indexOf("[3]") + 1)?.text)
        assertNull("a link to a heading is no note", note(line.indexOf("see") + 1))
        var near: String? = null
        r.linkAt(seen.current, x(line, line.indexOf('1')) + 7f, 15f) { near = it }
        assertEquals("a small mark is taken a few px off it", "c1.xhtml#n1", near)
        assertNull("words that are not a link are not", link(line.indexOf("Text") + 1))
        assertEquals("https://example.org/", link(line.indexOf("web")))
        assertFalse("a web page is not followed in the book", r.follow("https://example.org/"))
        assertTrue(r.follow(link(line.indexOf("see") + 1)!!))
        assertEquals(1, seen.current.chapter)
        assertTrue(r.back())
        assertEquals(0, seen.current.chapter)
        assertNotNull(seen.current)
    }

    @Test fun aLinkToAnIdOnAnInlineThatWrapsBlocksLandsOnTheNotesOwnPage() {
        // A bug another reader met (KitePDF 0.7.0, its #4): a note's id on an inline element wrapping the note's paragraph was
        // taken for the block around it, and the link landed at the top of the notes.
        val seen = Seen()
        val filler = (1..40).joinToString("") { "<p>Filler $it.</p>" }
        val r = open(listOf("<p><a href=\"c1.xhtml#n7\">7</a></p>", "<div>$filler<a id=\"n7\"><p>The seventh note.</p></a></div>"), seen = seen)
        assertTrue(r.follow("c1.xhtml#n7"))
        assertEquals(1, seen.current.chapter)
        val list = seen.current.list
        val drawn = String(CharArray(list.glyphCount) { list.glyphIds[it].toChar() })
        assertTrue(drawn, drawn.contains("seventh"))
    }

}
