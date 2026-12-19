package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.render.DisplayList
import libri.engine.text.FontTables
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * A chapter's opening as a printed book sets it: Libri's own drop cap with the reader's Drop caps,
 * the words after it in small capitals, the font's own when it has them; and each size of text in the optical size it
 * calls for. With [FakeText] every letter is 8 px at 16 px.
 */
class ChapterOpeningTest {
    private val long = "the opening words of a paragraph long enough to count as one of the chapter text"

    /** A contents list naming `href` (from the package's folder), and its manifest item. */
    private fun nav(href: String) = mapOf("OEBPS/nav.xhtml" to ("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body>" +
        "<nav epub:type=\"toc\"><ol><li><a href=\"$href\">One</a></li></ol></nav></body></html>").toByteArray())
    private val navItem = "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>"

    /** A one-file book whose own contents name its file at its start: a chapter's start, where the drop cap is set. */
    private fun layout(body: String, text: FakeText = FakeText(), dropCaps: Boolean = true, css: String = "p{margin:0}"): Pair<ChapterLayout, BookSession> {
        val s = Books.session(Books.epub(listOf(body), css, nav("text/c0.xhtml"), navItem), text)
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(400f, 1000f, 16f, "serif", "p{line-height:20px}", "en", dropCaps = dropCaps), l)
        return l to s
    }

    /** Row `row`'s words as drawn: each segment's glyphs, spaces between. */
    private fun words(l: ChapterLayout, s: BookSession, row: Int): List<String> = (l.rowSeg0[row] until l.rowSeg1[row]).mapNotNull { seg ->
        val word = l.segWord[seg]
        if (word < 0) null else String(CharArray(s.words.g1[word] - s.words.g0[word]) { s.words.glyphId[s.words.g0[word] + it].toChar() })
    }

    /** The segment of row `row` that draws `word`. */
    private fun segOf(l: ChapterLayout, s: BookSession, row: Int, word: String): Int = (l.rowSeg0[row] until l.rowSeg1[row]).first { seg ->
        val w = l.segWord[seg]
        w >= 0 && String(CharArray(s.words.g1[w] - s.words.g0[w]) { s.words.glyphId[s.words.g0[w] + it].toChar() }) == word
    }

    private val chapter = "<p>Imagine $long.</p>" + "<p>$long.</p>".repeat(4)

    @Test fun theReadersDropCapOpensTheChapterAndItsFirstWordsAreSmallCapitals() {
        val (l, s) = layout(chapter)
        // The cap: the first letter alone on a row of its own, large (fitted to two 20 px lines), at the left.
        assertEquals(listOf("I"), words(l, s, 0))
        assertTrue("the cap is large", l.segSize[l.rowSeg0[0]] > 16f * 2f)
        // Its paragraph beside it, from the letter after the cap; the first four words made small capitals (capitals at 0.7
        // of the size), the rest as they are.
        val first = words(l, s, 1)
        assertEquals(listOf("MAGINE", "THE", "OPENING", "WORDS", "of"), first.take(5))
        val seg = l.rowSeg0[1]
        assertEquals(16f * 0.7f, l.segSize[seg], 0.001f)
        assertEquals(16f, l.segSize[segOf(l, s, 1, "of")], 0.001f)
        assertTrue("beside the cap", l.rowX[1] > 0f)
        // Nothing of the paragraph lost or doubled.
        val all = (0 until l.rowCount).flatMap { words(l, s, it) }.joinToString(" ")
        assertTrue(all.startsWith("I MAGINE THE OPENING WORDS of a paragraph"))
    }

    @Test fun theFontsOwnSmallCapitalsWhenItHasThem() {
        val text = FakeText().apply { smallCapsFaces = true }
        val (l, s) = layout(chapter, text)
        val seg = l.rowSeg0[1]
        assertEquals(listOf("magine", "the", "opening", "words", "of"), words(l, s, 1).take(5))
        assertTrue(text.faceName(l.segFace[seg]).endsWith("|smcp"))
        assertEquals(16f, l.segSize[seg], 0.001f)
        assertFalse(text.faceName(l.segFace[segOf(l, s, 1, "of")]).endsWith("|smcp"))
    }

    @Test fun noDropCapWhenOffOrForATitlePage() {
        val (off, s) = layout(chapter, dropCaps = false)
        assertEquals("Imagine", words(off, s, 0).first())
        // A title page, its lines short, though the contents name it: none.
        val (title, t) = layout("<p>Imagine a title</p><p>By someone</p>")
        assertEquals("Imagine", words(title, t, 0).first())
        // Front or back matter the book marks as such (an imprint, a colophon) gets none, however long its paragraphs.
        val (imprint, im) = layout("<section epub:type='imprint frontmatter'>" + "<p>Imagine $long.</p>" + "<p>$long.</p>".repeat(4) + "</section>")
        assertEquals("Imagine", words(imprint, im, 0).first())
        // A chapter whose first long paragraph opens with a quote: the quote goes with the letter into the cap.
        val (quoted, q) = layout("<p>“Imagine $long.”</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("“I"), words(quoted, q, 0))
        // A paragraph opening in lower case has its initial already (a picture of the letter): no cap, its first words in
        // small capitals.
        val (pictured, p) = layout("<p>he Bennets $long.</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("HE", "B", "ENNETS", "THE", "OPENING", "words"), words(pictured, p, 0).take(6))
        // Nor one with a picture of its initial before its first letter, in capitals or not.
        val chapter = "<p><img src=\"t.png\"/>HE Bennets $long.</p>" + "<p>$long.</p>".repeat(4)
        val (initial, i) = layout(chapter)
        val rows = (0 until initial.rowCount).map { words(initial, i, it) }.filter { it.isNotEmpty() }
        assertEquals(listOf("HE", "B", "ENNETS", "THE", "OPENING", "words"), rows.first().take(6))
    }

    @Test fun theSpaceUnderAHeadingIsAtMostALineAndAHalf() {
        // A Standard Ebooks chapter ("XX", its h2 with margin-bottom: 3em): under a heading no more than 1.5 of the
        // reader's lines, whatever the book asks.
        val (l, _) = layout("<h2>XX</h2><p>$long.</p>", dropCaps = false, css = "p{margin:0}h2{font-size:1.5em;margin:3em 0}")
        val gap = l.rowY[1] - (l.rowY[0] + l.rowHeight[0])
        assertTrue("gap $gap", gap <= 16f * 1.5f + 0.01f)
        // A smaller space the book asks for stays as it is.
        val (s, _) = layout("<h2>XX</h2><p>$long.</p>", dropCaps = false, css = "p{margin:0}h2{font-size:1.5em;margin:0 0 0.5em}")
        assertEquals(24f * 0.5f, s.rowY[1] - (s.rowY[0] + s.rowHeight[0]), 0.01f)
    }

    @Test fun aQuoteBeforeTheCapStaysInsideTheMargin() {
        // A chapter opening on a quote ("‘My lady,"): a quote that opens a line hangs into the margin, but the cap's row
        // is no line of text; the quote stands at the edge with its letter, not out past the page's left edge.
        val (l, s) = layout("<p>‘Imagine $long.’</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("‘I"), words(l, s, 0))
        assertEquals(0f, l.rowX[0], 0.001f)
        // The lines beside it start after the whole of it, quote and letter.
        assertTrue("beside the cap", l.rowX[1] >= l.rowWidth[0])
    }

    @Test fun theOpeningWordsGoOnPastAnAbbreviationAndStopAtAClause() {
        // "Mr." is no clause's end (a full stop after three letters or fewer); the comma after "earliest" is.
        val (l, s) = layout("<p>Mr. Bennet was among the earliest, $long.</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("M"), words(l, s, 0))
        assertEquals(listOf("R", ".", "B", "ENNET", "WAS", "AMONG", "the"), words(l, s, 1).take(7))
        // A no-break space parts words too ("Mr." and "Bennet" joined by one, as some editions set them).
        val (n, m) = layout("<p>Mr.${Char(0xA0)}Bennet was among the earliest, $long.</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("R", ".${Char(0xA0)}B", "ENNET", "WAS", "AMONG", "the"), words(n, m, 1).take(6))
        val (c, t) = layout("<p>Many of them, said she, $long.</p>" + "<p>$long.</p>".repeat(4))
        assertEquals(listOf("ANY", "OF", "THEM", ",", "said"), words(c, t, 1).take(5))
    }

    @Test fun eachSizeOfTextInItsOpticalSize() {
        val text = FakeText()
        val (l, _) = layout("<h1>Title</h1><p>Body text</p><p class=\"n\">A note</p>", text, dropCaps = false,
            css = "p{margin:0}h1{font-size:2em}.n{font-size:0.75em}")
        val faces = (0 until l.rowCount).map { text.faceName(l.segFace[l.rowSeg0[it]]) }
        assertTrue("the heading in a display cut: ${faces[0]}", faces[0].endsWith("@28"))
        assertFalse("the reader's text in the font's own: ${faces[1]}", faces[1].contains('@'))
        assertTrue("the note in a sturdier cut: ${faces[2]}", faces[2].endsWith("@10"))
    }

    @Test fun aFontsTablesSayWhatItHas() {
        // A font of two tables: GSUB listing liga and smcp, fvar with wght 100..900 (400) and opsz 7..72 (12).
        val gsub = u16(1) + u16(0) + u16(0) + u16(10) + u16(0) + u16(2) + "liga".toByteArray() + u16(0) + "smcp".toByteArray() + u16(0)
        val fvar = u16(1) + u16(0) + u16(16) + u16(2) + u16(2) + u16(20) + u16(0) + u16(0) +
            "wght".toByteArray() + fixed(100f) + fixed(400f) + fixed(900f) + u16(0) + u16(0) +
            "opsz".toByteArray() + fixed(7f) + fixed(12f) + fixed(72f) + u16(0) + u16(0)
        val head = u32(0x00010000) + u16(2) + u16(0) + u16(0) + u16(0)
        val dirSize = 12 + 2 * 16
        val font = head + "GSUB".toByteArray() + u32(0) + u32(dirSize) + u32(gsub.size) +
            "fvar".toByteArray() + u32(0) + u32(dirSize + gsub.size) + u32(fvar.size) + gsub + fvar
        assertTrue(FontTables.hasFeature(font, "smcp"))
        assertFalse(FontTables.hasFeature(font, "onum"))
        assertArrayEquals(floatArrayOf(7f, 12f, 72f), FontTables.axis(font, "opsz"), 0.0001f)
        assertNull(FontTables.axis(font, "wdth"))
        // A file that is not a font, or is cut short, says nothing.
        assertFalse(FontTables.hasFeature(ByteArray(10), "smcp"))
        assertNull(FontTables.axis(font.copyOf(40), "opsz"))
    }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun fixed(v: Float) = u32((v * 65536).toInt())

    // ---- Libri's way of setting a book ----

    /** Laid out 400 x 600 px with lines of 20 px and an indent of 2 em; [LayoutSpec.libriSetting] as asked. */
    private fun setting(body: String, libri: Boolean, dropCaps: Boolean = false, extra: Map<String, ByteArray> = emptyMap()): Pair<ChapterLayout, BookSession> {
        val s = Books.session(Books.epub(listOf(body), "p{margin:0}", extra), FakeText())
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(400f, 600f, 16f, "serif", "p{line-height:20px;text-indent:2em}", "en", dropCaps = dropCaps, libriSetting = libri), l)
        return l to s
    }

    /** The first row that draws `word`. */
    private fun rowOf(l: ChapterLayout, s: BookSession, word: String): Int = (0 until l.rowCount).first { word in words(l, s, it) }

    // 14.1: a chapter that begins with a heading opens a sixth of the page down, two of the text's lines under it, and its
    // first paragraph has no indent; the blank lines and margins the book put round the heading are not used.
    @Test fun libriOpeningSetsTheHeadingASixthDownWithTwoLinesUnderIt() {
        val body = "<p id=\"top\"></p><div><br/><br/><br/></div><h2 style=\"margin-top:4em;margin-bottom:3em\">Chapter One</h2>" + "<p>$long.</p>".repeat(5)
        val (l, s) = setting(body, libri = true)
        // The room above it a row of its own, drawing nothing, so the first page shows it.
        assertEquals("the heading is the first row drawn", 1, rowOf(l, s, "Chapter"))
        assertEquals(0, l.pageRow[0])
        assertEquals(0f, l.rowY[0], 0.01f)
        assertEquals("a sixth of the page down", 100f, l.rowY[1], 0.5f)
        val head = rowOf(l, s, "One")
        val first = rowOf(l, s, "the")
        assertEquals("two lines under it", 40f, l.rowY[first] - (l.rowY[head] + l.rowHeight[head]), 0.5f)
        assertEquals("its first paragraph has no indent", 0f, l.rowX[first], 0.01f)
        // The book's way: the blank lines first, the heading lower by its own margin.
        val (b, bs) = setting(body, libri = false)
        assertTrue("the book's own", rowOf(b, bs, "Chapter") > 0 || b.rowY[0] != 100f)
    }

    // 14.1: a number line and a title line together are the opening: the number a sixth down, the title close under it.
    @Test fun aNumberLineAndATitleLineOpenTogether() {
        val (l, s) = setting("<p>CHAPTER 1</p><h2 style=\"margin-top:3em\">The Title</h2>" + "<p>$long.</p>".repeat(5), libri = true)
        assertEquals(listOf("CHAPTER", "1"), words(l, s, 1))
        assertEquals(100f, l.rowY[1], 0.5f)
        val title = rowOf(l, s, "Title")
        assertTrue("the title close under the number", l.rowY[title] - (l.rowY[1] + l.rowHeight[1]) < 20f)
        assertEquals(40f, l.rowY[rowOf(l, s, "the")] - (l.rowY[title] + l.rowHeight[title]), 0.5f)
    }

    // 14.1: a chapter that does not begin with a heading is left as the book sets it.
    @Test fun aChapterThatDoesNotBeginWithAHeadingIsLeftAlone() {
        // Its heading within 14.2's sizes, so only the opening is looked at.
        val body = "<p>$long.</p><h2 style=\"font-size:1em\">Later</h2>" + "<p>$long.</p>".repeat(4)
        val (l, _) = setting(body, libri = true)
        val (b, _) = setting(body, libri = false)
        assertEquals(0f, l.rowY[0], 0.01f)
        assertEquals(b.rowCount, l.rowCount)
        for (r in 0 until l.rowCount) assertEquals("row $r", b.rowY[r], l.rowY[r], 0.01f)
    }

    // 14.1 with the reader's drop cap: the cap and its paragraph stand two lines under the opening together, the cap beside
    // the paragraph's first lines (not alone on a line of its own above them).
    @Test fun underLibrisOpeningTheDropCapStandsBesideItsLines() {
        val (l, s) = setting("<h2>Chapter One</h2>" + "<p>Imagine $long.</p>" + "<p>$long.</p>".repeat(4), libri = true, dropCaps = true)
        val head = rowOf(l, s, "One")
        val cap = rowOf(l, s, "I")
        val line = rowOf(l, s, "MAGINE")
        assertEquals("two lines under the heading", 40f, l.rowY[cap] - (l.rowY[head] + l.rowHeight[head]), 0.5f)
        assertEquals("the first line beside the cap", l.rowY[cap], l.rowY[line], 0.5f)
        assertTrue("beside it", l.rowX[line] > 0f)
    }

    /** Laid out with the book's own sheet `css` (else as [setting]). */
    private fun settingWith(body: String, css: String, libri: Boolean): Pair<ChapterLayout, BookSession> {
        val s = Books.session(Books.epub(listOf(body), css), FakeText())
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(400f, 600f, 16f, "serif", "p{line-height:20px}", "en", libriSetting = libri), l)
        return l to s
    }

    // 14.2: no heading larger than 1.6 times the text (1.35 and 1.15 for the next two levels), nor anything in it; a
    // book's own smaller size is kept.
    @Test fun headingsSuitAPhone() {
        val css = "h1{font-size:3em}h2{font-size:2em}h3{font-size:1.5em}h4{font-size:.9em}span{font-size:2em}"
        val body = "<h1>Alpha</h1><h2>Beta</h2><h3>Gamma</h3><h4>Delta</h4><h1>Big <span>Epsilon</span></h1>" + "<p>$long.</p>".repeat(4)
        fun sizeOf(l: ChapterLayout, s: BookSession, word: String): Float { val r = rowOf(l, s, word); return l.segSize[segOf(l, s, r, word)] }
        val (l, s) = settingWith(body, css, libri = true)
        assertEquals(16f * 1.6f, sizeOf(l, s, "Alpha"), 0.01f)
        assertEquals(16f * 1.35f, sizeOf(l, s, "Beta"), 0.01f)
        assertEquals(16f * 1.15f, sizeOf(l, s, "Gamma"), 0.01f)
        assertEquals("the book's smaller size kept", 16f * 0.9f, sizeOf(l, s, "Delta"), 0.01f)
        assertEquals("nothing in a heading larger", 16f * 1.6f, sizeOf(l, s, "Epsilon"), 0.01f)
        val (b, bs) = settingWith(body, css, libri = false)
        assertEquals("the book's way", 48f, sizeOf(b, bs, "Alpha"), 0.01f)
    }

    // 14.2: a heading of two lines or more is broken so its lines are near the same length.
    @Test fun aLongHeadingIsBrokenIntoLinesOfNearlyTheSameLength() {
        val body = "<h2>Stubb and Flask kill a Right Whale and Then Have a Talk</h2>" + "<p>$long.</p>".repeat(4)
        fun lengths(l: ChapterLayout, s: BookSession): List<Int> = (0 until l.rowCount).filter { r -> words(l, s, r).any { it in setOf("Stubb", "Talk", "Whale", "Then", "Right", "kill") } }
            .map { r -> words(l, s, r).joinToString(" ").length }
        val libri = lengths(settingWith(body, "", libri = true).first, settingWith(body, "", libri = true).second)
        assertEquals(2, libri.size)
        assertTrue("near the same length: $libri", abs(libri[0] - libri[1]) <= 6)
        val book = settingWith(body, "", libri = false).let { (l, s) -> lengths(l, s) }
        assertTrue("the book's way, first fit: $book", abs(book[0] - book[1]) > 6)
    }

    // 14.3: quotes, figures and lists set in by 1.6 em, not 40 px; and whatever a book asks, a block's indents together
    // never more than a quarter of the text's width. A list four deep at 360 px: its text column before and after.
    @Test fun indentsAreHeldToTheWidthOfThePage() {
        val deep = "<ul><li>one<ul><li>two<ul><li>three<ul><li>$long.</li></ul></li></ul></li></ul></li></ul>"
        fun deepest(libri: Boolean): Float {
            val s = Books.session(Books.epub(listOf(deep + "<blockquote style=\"margin-left:200px\"><p>$long.</p></blockquote>"), "p{margin:0}"), FakeText())
            val l = ChapterLayout()
            s.layout(0, LayoutSpec(360f, 600f, 16f, "serif", "p{line-height:20px}", "en", libriSetting = libri), l)
            val row = (0 until l.rowCount).first { "opening" in words(l, s, it) }
            val quote = (0 until l.rowCount).last { "opening" in words(l, s, it) }
            // The text column, in letters of 8 px: 360 less the list's indents.
            println("a list four deep at 360 px, ${if (libri) "Libri's" else "the book's"}: its text ${((360f - l.rowX[row]) / 8f).toInt()} letters wide, the quote's ${((360f - l.rowX[quote]) / 8f).toInt()}")
            assertTrue("the quote held too: ${l.rowX[quote]}", !libri || l.rowX[quote] <= 90f + 0.5f)
            return l.rowX[row]
        }
        assertEquals("the book's way: 40 px a level", 160f, deepest(false), 0.5f)
        assertEquals("Libri's way: at most a quarter of 360", 90f, deepest(true), 0.5f)
    }

    /** How many of page `page`'s glyphs are asterisks (FakeText draws each letter as its own code). */
    private fun asterisks(l: ChapterLayout, s: BookSession, page: Int): Int {
        val list = DisplayList()
        s.page(l, page, 0f, 0f, list)
        return (0 until list.glyphCount).count { list.glyphIds[it] == '*'.code }
    }

    // 14.4: a rule, and a paragraph of only asterisks, dots or a dinkus, are one thing: Libri's break, a centered dinkus of
    // the font's own asterisks with a line of space each side, the same in every book; the paragraph after it has no indent.
    @Test fun aSceneBreakIsOneMarkTheSameInEveryBook() {
        val body = "<p>$long.</p><hr/><p>$long.</p><p>* * *</p><p>$long.</p><p style=\"text-align:center\">. . .</p><p>$long.</p><p>⁂</p><p>$long.</p>"
        val (l, s) = setting(body, libri = true)
        val breaks = (0 until l.rowCount).filter { l.rowFlags[it] and ChapterLayout.SCENE != 0 }
        assertEquals("four breaks", 4, breaks.size)
        // Each the same: a line high, a line of space above and under it, its mark centered, the next paragraph not set in.
        for (b in breaks) {
            assertEquals(20f, l.rowHeight[b], 0.5f)
            assertEquals("a line above", 20f, l.rowY[b] - (l.rowY[b - 1] + l.rowHeight[b - 1]), 0.5f)
            assertEquals("a line under", 20f, l.rowY[b + 1] - (l.rowY[b] + l.rowHeight[b]), 0.5f)
            assertEquals("no indent after it", 0f, l.rowX[b + 1], 0.01f)
            // A dinkus made of the font's own asterisk: three of it in a line, larger than the text, evenly apart, centered.
            val marks = (0 until l.markCount).filter { l.markRow[it] == b }.sortedBy { l.markX[it] }
            assertEquals(3, marks.size)
            assertEquals("the same mark", 1, marks.map { l.markWord[it] }.toSet().size)
            assertTrue("larger than the text", marks.all { l.markSize[it] > 16f })
            val w = s.words.advance[l.markWord[marks[0]]] * l.markSize[marks[0]]
            assertEquals("centered", 200f, l.markX[marks[1]] + w / 2f, 0.5f)
            assertEquals("evenly apart", l.markX[marks[1]] - l.markX[marks[0]], l.markX[marks[2]] - l.markX[marks[1]], 0.01f)
            assertTrue("apart", l.markX[marks[1]] - l.markX[marks[0]] > w)
        }
        // The book's way: the rule a rule, the asterisks words.
        val (b, _) = setting(body, libri = false)
        assertEquals(0, (0 until b.rowCount).count { b.rowFlags[it] and ChapterLayout.SCENE != 0 })
    }

    // 14.4: a break is never the first or the last thing on a page: at a page's head it is left out, and one that would end
    // a page goes with it (the paragraph after it still has no indent).
    @Test fun aSceneBreakNeverOpensOrEndsAPage() {
        // Pages of several heights, so the break falls at a page's foot or head in some of them.
        val body = "<p>$long $long $long.</p><hr/><p>$long.</p>" + "<p>$long.</p>".repeat(3)
        val s = Books.session(Books.epub(listOf(body), "p{margin:0}"), FakeText())
        for (height in 60..140 step 10) {
            val l = ChapterLayout()
            s.layout(0, LayoutSpec(400f, height.toFloat(), 16f, "serif", "p{line-height:20px;text-indent:2em}", "en", libriSetting = true), l)
            for (p in 0 until l.pageCount) {
                assertTrue("height $height: page $p opens with the break", l.rowFlags[l.pageRow[p]] and ChapterLayout.SCENE == 0)
                // A break at a page's foot is not drawn there.
                val last = l.pageRow[p + 1] - 1
                if (l.rowFlags[last] and ChapterLayout.SCENE != 0) assertEquals("height $height: page $p ends with the break drawn", 0, asterisks(l, s, p))
            }
        }
    }

    // 14.1: a chapter in a file of several, which the book begins on a page of its own, opens as one at a file's start, its
    // drop cap with it (Moby-Dick's chapter 3, in a file with chapters 1 to 7).
    @Test fun aChapterTheBookBeginsOnANewPageOpensToo() {
        val body = "<h2>One</h2>" + "<p>Alpha $long.</p>".repeat(4) +
            "<h2 style=\"page-break-before:always\">Chapter Two</h2>" + "<p>Imagine $long.</p>" + "<p>$long.</p>".repeat(3)
        val (l, s) = setting(body, libri = true, dropCaps = true)
        val head = rowOf(l, s, "Two")
        val room = head - 1
        assertTrue("its room opens the page", l.rowFlags[room] and ChapterLayout.BREAK_BEFORE != 0)
        assertEquals(room, l.pageRow[l.pageOfRow(head)])
        assertEquals("a sixth down", 100f, l.rowY[head] - l.rowY[room], 0.5f)
        val cap = (head + 1 until l.rowCount).first { words(l, s, it) == listOf("I") }
        assertEquals("two lines under it", 40f, l.rowY[cap] - (l.rowY[head] + l.rowHeight[head]), 0.5f)
        assertEquals("its first paragraph's drop cap", "MAGINE", words(l, s, cap + 1).first())
    }

    // A chapter opening as Project Gutenberg sets one: the title, its name in a narrow box floated right, a picture initial
    // floated left in a div of its own, the first paragraph a <div> beside it. The name keeps one line (its box is not set
    // beside anything, so its width would only squeeze it); picture and paragraph stand together two lines under the
    // title; and Libri's own drop cap does not open the next paragraph too.
    @Test fun aPictureInitialOpensTheChapterWithItsParagraph() {
        val extra = mapOf("OEBPS/a.png" to OtherBooks.png(40, 40))
        val body = "<h2>Chapter One</h2><div style=\"float:right;width:20%;text-align:center\"><i>Down the hole</i></div>" +
            "<div style=\"float:left;width:40px\"><img src=\"../a.png\"/></div>" +
            "<div>LICE $long.</div>" + "<p>So $long.</p>".repeat(4)
        val (l, s) = setting(body, libri = true, dropCaps = true, extra = extra)
        assertEquals("the name on one line", rowOf(l, s, "Down"), rowOf(l, s, "hole"))
        val head = rowOf(l, s, "hole")
        val picture = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        val first = rowOf(l, s, "LICE")
        assertEquals("two of its lines under the title", 2 * l.rowHeight[first], l.rowY[picture] - (l.rowY[head] + l.rowHeight[head]), 0.5f)
        assertTrue("its paragraph beside it from its top", l.rowY[first] - l.rowY[picture] < 20f && l.rowX[first] >= 40f)
        assertFalse("no drop cap of Libri's after it", (0 until l.rowCount).any { words(l, s, it) == listOf("S") })
    }

    // 14.1: title lines a book sets as centered paragraphs, not headings ("PROLOGUE" over the prologue's name), open a
    // chapter as a heading does.
    @Test fun centeredTitleLinesOpenAChapter() {
        val body = "<p style=\"text-align:center\">PROLOGUE</p><p style=\"text-align:center\"><i>A Silence of Three Parts</i></p>" +
            "<p>$long.</p>".repeat(5)
        val (l, s) = setting(body, libri = true)
        val title = rowOf(l, s, "PROLOGUE")
        assertEquals("a sixth down", 100f, l.rowY[title], 0.5f)
        val name = rowOf(l, s, "Silence")
        assertTrue("its name close under it", l.rowY[name] - (l.rowY[title] + l.rowHeight[title]) < 20f)
        assertEquals("two lines under them", 40f, l.rowY[rowOf(l, s, "the")] - (l.rowY[name] + l.rowHeight[name]), 0.5f)
    }

    // ---- a chapter starts at a heading or where the contents say ----

    private val forty = (1..40).joinToString(" ") { "word$it" }
    private val capBody = "<p>The $forty</p>" + (2..6).joinToString("") { "<p>$forty</p>" }

    /**
     * The file `body` laid out in Libri's way with the reader's drop caps, standing between a front and a back file as a
     * chapter of a real book does; `extra` and `items` add to the book (a contents list).
     */
    private fun between(body: String, css: String = "p{margin:0}", extra: Map<String, ByteArray> = emptyMap(), items: String = "", dropCaps: Boolean = true): ChapterLayout {
        val s = Books.session(Books.epub(listOf("<p>front</p>", body, "<p>back</p>"), css, extra, items))
        val l = ChapterLayout()
        s.layout(1, LayoutSpec(335f, 748f, 16f, "serif", "p{line-height:24px}", "en", dropCaps = dropCaps, libriSetting = true), l)
        return l
    }

    private fun largest(l: ChapterLayout): Float = (0 until l.segCount).maxOfOrNull { l.segSize[it] } ?: 0f

    /** Guard: under a heading the reader's drop cap is set, as before. */
    @Test fun aChapterUnderItsHeadingHasItsCap() {
        assertTrue("a letter set large", largest(between("<h2>Chapter One</h2>$capBody")) > 16f * 2f)
    }

    /** A file with no heading that the contents do not name (a converter's split of a long chapter) gets no cap. */
    @Test fun aFileThatGoesOnAChapterGetsNoCap() {
        val l = between(capBody)
        assertTrue("no letter larger than the text: ${largest(l)}", largest(l) <= 16f)
    }

    /** A file with no heading that the book's own contents name, at its start or at an id on its top, keeps its cap. */
    @Test fun aFileTheContentsNameAtItsStartKeepsItsCap() {
        val item = navItem
        assertTrue("named at its start", largest(between(capBody, extra = nav("text/c1.xhtml"), items = item)) > 16f * 2f)
        assertTrue("named at an id on its top", largest(between("<div id=\"top\">$capBody</div>", extra = nav("text/c1.xhtml#top"), items = item)) > 16f * 2f)
        // Named in its middle only: the place a contents entry points to is no chapter's start.
        assertTrue("named in its middle", largest(between("$capBody<p id=\"mid\">$forty</p>", extra = nav("text/c1.xhtml#mid"), items = item)) <= 16f)
    }

    /** A page of one long paragraph the contents name (an epigraph with its source, a long dedication) stays plain. */
    @Test fun aPageOfOneLongParagraphGetsNoCap() {
        val item = navItem
        val epigraph = "<blockquote><p>All happy families are alike; each unhappy family is unhappy in its own way.</p><p>A Writer</p></blockquote>"
        assertTrue("an epigraph and its source", largest(between(epigraph, extra = nav("text/c1.xhtml"), items = item)) <= 16f)
        assertTrue("a long dedication alone", largest(between("<p>$forty</p>", extra = nav("text/c1.xhtml"), items = item)) <= 16f)
        assertTrue("a chapter of several, with no heading: its cap as before", largest(between(capBody, extra = nav("text/c1.xhtml"), items = item)) > 16f * 2f)
    }

    /**
     * A spacer on the file's top (a paragraph of a no-break space alone) holds no letter: the cap opens the first
     * paragraph after it, and an id under it is still the file's start.
     */
    @Test fun aSpacerOnTheFilesTopIsNoParagraph() {
        val item = navItem
        val spacer = "<p>&#160;</p>"
        assertTrue("named at its start", largest(between("$spacer$capBody", extra = nav("text/c1.xhtml"), items = item)) > 16f * 2f)
        assertTrue("named at an id under it", largest(between("$spacer<div id=\"top\">$capBody</div>", extra = nav("text/c1.xhtml#top"), items = item)) > 16f * 2f)
    }

    /** The space between a chapter's first paragraph `first`, under its heading, and the paragraph after it. */
    private fun gapUnderFirstParagraph(first: String): Float {
        val l = between("<h2>Chapter Three</h2><p>$first</p><p>$forty</p><p>$forty</p>", "p{margin:0;text-indent:1.5em}", dropCaps = false)
        val heading = (0 until l.rowCount).first { l.rowSeg1[it] > l.rowSeg0[it] }
        val short = (0 until l.rowCount).first { l.rowParagraph[it] == l.rowParagraph[heading] + 1 }
        val next = (0 until l.rowCount).first { l.rowParagraph[it] == l.rowParagraph[short] + 1 }
        return l.rowY[next] - (l.rowY[short] + l.rowHeight[short])
    }

    /** Guard: a true number line under a heading is part of the opening: the text stands two lines below it. */
    @Test fun aNumberLineOpensAChapter() {
        assertEquals(48f, gapUnderFirstParagraph("CHAPTER III."), 0.5f)
        assertEquals(48f, gapUnderFirstParagraph("12"), 0.5f)
    }

    /** A short first sentence is text, in any language: no gap under it. */
    @Test fun aShortFirstSentenceIsNoNumberLine() {
        for (first in listOf("Two days later.", "I ran.", "Il pleut.", "Mi-e frig.", "One morning.", "Did I?", "First light.")) {
            assertEquals("\"$first\" is the chapter's first sentence", 0f, gapUnderFirstParagraph(first), 0.5f)
        }
    }

    private fun sceneRows(l: ChapterLayout): Int = (0 until l.rowCount).count { l.rowFlags[it] and ChapterLayout.SCENE != 0 }

    /** A rule right under a title, or as a chapter's last thing, draws no scene mark. */
    @Test fun aRuleUnderATitleOrEndingAChapterIsNoSceneBreak() {
        assertEquals("under the title", 0, sceneRows(between("<h2>Chapter Three</h2><hr/><p>$forty</p>", dropCaps = false)))
        assertEquals("the chapter's last thing", 0, sceneRows(between("<h2>Chapter Three</h2><p>$forty</p><hr/>", dropCaps = false)))
    }

    /** Guard: a rule between two paragraphs is a scene break. */
    @Test fun aRuleBetweenParagraphsIsASceneBreak() {
        assertEquals(1, sceneRows(between("<h2>Chapter Three</h2><p>$forty</p><hr/><p>$forty</p>", dropCaps = false)))
    }

    /** A page of short centered lines (a title page) keeps the book's own spacing: it is no chapter's opening. */
    @Test fun aTitlePageKeepsTheBooksSpacing() {
        val lines = listOf("The Title", "A Novel", "by", "An Author", "The Publisher").joinToString("") { "<p class=\"c\">$it</p>" }
        val l = between(lines, "p{margin:0}.c{text-align:center;margin:1em 0}", dropCaps = false)
        val tops = (0 until l.rowCount).filter { l.rowSeg1[it] > l.rowSeg0[it] }.map { l.rowY[it] }
        assertEquals(5, tops.size)
        val gaps = tops.zipWithNext { a, b -> b - a }
        assertTrue("the same space between every two lines: $gaps", gaps.all { Math.abs(it - gaps[0]) < 0.5f })
    }
}
