package libri.engine

import libri.engine.book.BookSession
import libri.engine.io.BookError
import libri.engine.layout.ChapterLayout
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import libri.engine.place.Place
import libri.engine.render.DisplayList
import libri.engine.render.Pen
import libri.engine.util.FloatList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** With [FakeText] a letter is 8 px wide at 16 px and a space 4 px, so every number here can be checked by hand. */
class LayoutTest {
    private fun spec(width: Float, height: Float = 100f) = LayoutSpec(width, height, 16f, "serif", "p{line-height:20px}")

    private fun layout(body: String, width: Float, css: String = "p{margin:0}", height: Float = 100f): Triple<ChapterLayout, BookSession, FakeText> {
        val text = FakeText()
        val session = Books.session(Books.epub(listOf(body), css), text)
        val l = ChapterLayout()
        session.layout(0, spec(width, height), l)
        return Triple(l, session, text)
    }

    // A table taller than a page inside a one-cell wrapper table keeps its rows' band marks: without them the pager cuts
    // inside a band and draws the band's other rows above the page.
    @Test fun aTableInsideAOneCellTableKeepsItsRowsOnThePage() {
        // Cells of several lines side by side: a page's foot falls inside a row of the inner table.
        val rows = (0 until 30).joinToString("") { "<tr><td>aa$it bb cc dd ee ff gg hh ii jj kk ll mm nn oo pp</td><td>b$it c d e f g h i j k l m</td></tr>" }
        val (l, session, _) = layout("<table><tr><td><table>$rows</table></td></tr></table>", 200f, height = 90f)
        val list = DisplayList()
        assertTrue(l.pageCount > 1)
        for (p in 0 until l.pageCount) {
            session.page(l, p, 0f, 0f, list)
            for (g in 0 until list.glyphCount) assertTrue("page $p: a glyph above the page", list.glyphPositions[g * 2 + 1] >= 0f)
        }
    }

    // A table's rows are one paragraph, yet a cell's last word does not run on into the next cell's first: a long press
    // on "Name" takes "Name", not "NameAge", and copied text has a break between cells.
    @Test fun aCellsLastWordIsNotJoinedToTheNextCells() {
        val (l, _, _) = layout("<table><tr><td>Name</td><td>Age</td></tr></table>", 300f)
        var name = -1
        var age = -1
        for (s in 0 until l.segCount) {
            val dom = l.dom!!
            val word = String(dom.chars, dom.a0[l.segNode[s]] + l.segFrom[s], l.segTo[s] - l.segFrom[s])
            if (word == "Name") name = s
            if (word == "Age") age = s
        }
        assertTrue(name >= 0 && age >= 0)
        val start = Place(0, l.segNode[name], l.segFrom[name])
        val word = HitTest.wordAt(l, start)!!
        assertEquals("Name", HitTest.text(l, word.first, word.second))
        val all = HitTest.text(l, start, Place(0, l.segNode[age], l.segTo[age]))
        assertTrue("a break between the cells: $all", all.startsWith("Name") && all.endsWith("Age") && all.length > 7)
    }

    // A voice reading the page: the text read ends at the word's end; the rest of its row and all under it is to come.
    @Test fun aPageReadToAWordIsParted() {
        val text = (0 until 60).joinToString(" ") { "word$it" }
        for (rtl in listOf(false, true)) {
            val (l, session, _) = layout(if (rtl) "<div dir=\"rtl\"><p>${(0 until 60).joinToString(" ") { "\u05D0\u05D1\u05D2\u05D3" }}</p></div>" else "<p>$text</p>", 200f, height = 90f)
            assertTrue(l.pageCount > 2)
            val first = l.pageRow[1]
            val row = first + 1
            val s = l.rowSeg0[row] + 1
            val end = Place(0, l.segNode[s], l.segTo[s])
            val e = HitTest.edge(l, session.words, 0, 1, end)!!
            val before = FloatList(4)
            HitTest.rects(l, session.words, 1, Place(0, l.segNode[l.rowSeg0[row]], l.segFrom[l.rowSeg0[row]]), end, before)
            assertEquals(rtl, e.left)
            assertEquals(if (rtl) before.data[0] else before.data[2], e.x, 0.01f)
            assertEquals((l.rowY[row] + l.rowY[row - 1] + l.rowHeight[row - 1]) / 2 - l.rowY[first], e.top, 0.01f)
            assertEquals((l.rowY[row + 1] + l.rowY[row] + l.rowHeight[row]) / 2 - l.rowY[first], e.foot, 0.01f)
            // The page before is read, the page after is not; at a page's first word none of it is.
            assertNull(HitTest.edge(l, session.words, 0, 0, end))
            for (at in listOf(end, HitTest.firstPlace(l, 0, 2))) HitTest.edge(l, session.words, 0, 2, at)!!.let { assertEquals(0f, it.top, 0f); assertEquals(0f, it.foot, 0f) }
            assertNull(HitTest.edge(l, session.words, 0, 1, Place(1, 0, 0)))
        }
    }

    // An inline element's padding and margin at its sides take room in the line, as in a browser: a book that sets a
    // verse's line number 6em after its words with an empty span of padding gets the gap, not the number against the
    // last word. A block's own padding is not given again to the inline elements inside it.
    @Test fun anInlineElementsPaddingAndMarginTakeRoomInTheLine() {
        fun row(body: String, css: String): Float = widestTextRow(layout(body, 600f, "p{margin:0}$css").first)
        val plain = row("<p>had already<span class=\"g\"></span><span>two</span></p>", ".g{}")
        val size = layout("<p>a</p>", 600f).first.segSize[0]
        assertEquals("padding-left 6em", plain + 6 * size, row("<p>had already<span class=\"g\"></span><span>two</span></p>", ".g{padding-left:6em}"), 0.01f)
        assertEquals("margin on both sides", plain + 2 * size, row("<p>had already<span class=\"g\">two</span></p>", ".g{margin-left:0.5em;margin-right:0.5em;padding-left:1em}") , 0.01f)
        assertEquals("a negative margin takes nothing back", plain, row("<p>had already<span class=\"g\"></span><span>two</span></p>", ".g{margin-left:-2em}"), 0.01f)
        val inBlock = row("<p class=\"b\">aa <b>bb</b> cc</p>", ".b{padding-left:2em;padding-right:2em}")
        assertEquals("a block's padding is not given to its inline elements", row("<p>aa <b>bb</b> cc</p>", ""), inBlock, 0.01f)
    }

    // A verse's line number after a gap at its paragraph's end (an empty span of padding, then "250") stands at the
    // line's end, as in the margin of a printed poem; it keeps to the verse's last line while a space and it still fit,
    // and only a number does so (a heading's "1." and its title keep their gap).
    @Test fun aVersesLineNumberStandsAtTheLinesEnd() {
        val css = "p{margin:0}.g{padding-left:6em}"
        val (l, _, _) = layout("<p>had already<span class=\"g\"></span><span>250</span></p>", 600f, css)
        assertEquals("one row", 1, l.rowCount)
        assertEquals("the number ends at the line's end", 600f, l.rowWidth[0], 0.01f)
        // Words that fill the line but for a space and the number: the number still on the verse's last row.
        val size = layout("<p>a</p>", 600f).first.segSize[0]
        val words = (0 until 40).joinToString(" ") { "w" }
        val (full, _, _) = layout("<p>$words<span class=\"g\"></span><span>250</span></p>", 600f, css)
        val lastRow = full.rowCount - 1
        assertTrue("the number not alone on a row: ${segmentTexts(full)}", full.rowSeg1[lastRow] - full.rowSeg0[lastRow] > 2)
        assertEquals(600f, full.rowWidth[lastRow], 0.01f)
        val (heading, _, _) = layout("<p>1.<span class=\"g\"></span>ILIADOS A</p>", 600f, css)
        assertTrue("a heading keeps its gap, not pushed to the end", heading.rowWidth[0] < 600f - size)
    }

    /** The text of each segment laid out, in order. */
    private fun segmentTexts(l: ChapterLayout): List<String> {
        val dom = l.dom!!
        return (0 until l.segCount).map { s -> String(dom.chars, dom.a0[l.segNode[s]] + l.segFrom[s], l.segTo[s] - l.segFrom[s]) }
    }

    // A chapter's heading with a small ornament either side of its word, the word inside spans and a line's white space
    // between them (a book made from a MOBI: <img/> <span><span>ONE</span></span> <img/>): the ornaments stand on the
    // heading's line, beside the word, not the first one on a row of its own above it.
    @Test fun smallPicturesBesideAWordInsideSpansStayOnItsLine() {
        val img = "<img src=\"../images/o.png\" class=\"o\"/>"
        val epub = Books.epub(listOf("<p class=\"h\">$img\n<span><span class=\"b\"> ONE </span></span>\n$img</p>"),
            "p{margin:0}.h{text-align:center}.o{width:17px;height:12px;vertical-align:baseline}.b{font-weight:bold}",
            extra = mapOf("OEBPS/images/o.png" to OtherBooks.png(17, 12)))
        val l = ChapterLayout()
        Books.session(epub, FakeText()).layout(0, spec(300f, 1000f), l)
        val boxes = (0 until l.rowCount).count { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertEquals("no picture on a row of its own", 0, boxes)
        assertEquals("one line: picture, word, picture", 1, l.rowCount)
    }

    // A <br> a book styles display:block (as books converted from MOBI do on every line of a copyright page) still breaks
    // the line and nothing more, as a browser does: no new paragraph, so no paragraph's indent or space at the next line.
    @Test fun aBreakStyledAsABlockOnlyBreaksTheLine() {
        val (l, _, _) = layout("<p class=\"c\">aa bb<br class=\"k\"/>cc dd</p>", 300f, "p{margin:0}.c{text-indent:2em}.k{display:block}")
        assertEquals("two lines", 2, l.rowCount)
        assertEquals("one paragraph", l.rowParagraph[0], l.rowParagraph[1])
        assertTrue("the second line takes no first line's indent: ${l.rowX[0]} then ${l.rowX[1]}", l.rowX[1] < l.rowX[0])
    }

    /** The widest row of text laid out, in px. */
    private fun widestTextRow(l: ChapterLayout): Float {
        var widest = 0f
        for (r in 0 until l.rowCount) if (l.rowFlags[r] and ChapterLayout.BOX == 0) widest = maxOf(widest, l.rowWidth[r])
        return widest
    }

    // Some books set the cover and chapter one in one file, the cover first: it is the cover, alone on the book's first
    // page, as large as the page takes; chapter one starts on the next page. The same picture in a later
    // file is any picture: the words after it share its page.
    @Test fun aPictureOpeningTheBooksFirstFileIsTheCoverAloneOnItsPage() {
        val body = "<div><img src=\"../images/c.png\"/></div><h2>One</h2><p>aaaa bbbb</p>"
        // 200 x 300: half the page tall as it is, so its size on the page shows the cover made as large as the page takes.
        val epub = Books.epub(listOf(body, body), extra = mapOf("OEBPS/images/c.png" to OtherBooks.png(200, 300)))
        val session = Books.session(epub, FakeText())
        val l = ChapterLayout()
        session.layout(0, spec(300f, 600f), l)
        assertEquals("the cover, then chapter one", 2, l.pageCount)
        assertEquals("the cover as wide as the page", 300f, l.rowWidth[0], 0.01f)
        session.layout(1, spec(300f, 600f), l)
        assertEquals("a later file's picture shares its page", 1, l.pageCount)
        assertEquals("and keeps its own size", 200f, l.rowWidth[0], 0.01f)
    }

    // Only a picture before anything else in the book's first file is the cover. A large one further in (a frontispiece
    // after a title) is any picture, laid out whole or from its own paragraph alike (a page opened alone must be the
    // chapter's own); and a wide, low one first (a banner over the title) is no cover either.
    @Test fun aPictureAfterTheFirstFilesStartIsNoCoverWholeOrInPart() {
        val epub = Books.epub(listOf("<p>aaaa</p><div><img src=\"../images/c.png\"/></div><p>bbbb</p>"),
            extra = mapOf("OEBPS/images/c.png" to OtherBooks.png(200, 300)))
        val session = Books.session(epub, FakeText())
        val whole = ChapterLayout()
        session.layout(0, spec(300f, 600f), whole)
        val part = ChapterLayout()
        session.layout(0, spec(300f, 600f), part, startParagraph = 1)
        assertEquals(200f, whole.rowWidth[1], 0.01f)
        assertEquals("the same picture from its own paragraph", whole.rowWidth[1], part.rowWidth[0], 0.01f)
        assertEquals(whole.pageCount, 1)
        val banner = Books.epub(listOf("<div><img src=\"../images/b.png\"/></div><h2>One</h2><p>aaaa bbbb</p>"),
            extra = mapOf("OEBPS/images/b.png" to OtherBooks.png(600, 60)))
        val b = ChapterLayout()
        Books.session(banner, FakeText()).layout(0, spec(300f, 600f), b)
        assertEquals("a banner shares its page with the title", 1, b.pageCount)
    }

    // A caption with a hanging indent (a list of plates: text-indent -3em, margin-left 3em) beside a column of long text:
    // its lines after the first stand 3em in, and its column leaves them room for their longest word, not a letter a line.
    @Test fun aHangingIndentInACellLeavesItsLinesRoomForTheirWords() {
        val long = (0 until 40).joinToString(" ") { "cccc" }
        val (l, _, _) = layout("<table><tr><td><div class=\"h\">aaaa bbbb</div></td><td>$long</td></tr></table>", 300f, "p{margin:0}.h{text-indent:-3em;margin-left:3em}", height = 1000f)
        val texts = segmentTexts(l)
        assertTrue("the second line's word is whole: $texts", "bbbb" in texts)
    }

    // A cell set to the right or centered (the page numbers beside a list of plates), or a table of right-to-left text,
    // asks for its text's width, not for the great width it is measured at: the column of long text beside it gets the
    // rest of the line.
    @Test fun aCellSetToTheRightAsksOnlyForItsTextsWidth() {
        val long = (0 until 40).joinToString(" ") { "cccc" }
        val kinds = listOf(
            "right" to ".n{text-align:right}", "centered" to ".n{text-align:center}", "right to left" to "table{direction:rtl}",
            "right to left in a block of its own width" to "table{direction:rtl}.n div{width:40px}",
        )
        val widest = kinds.map { (kind, css) ->
            val (l, _, _) = layout("<table><tr><td>$long</td><td class=\"n\"><div>22</div></td></tr></table>", 300f, "p{margin:0}$css", height = 1000f)
            kind to widestTextRow(l)
        }
        // 300 px less the number's 16 and the cells' padding: seven words a line, 248 px.
        assertEquals("the long text's widest line", kinds.map { it.first to 248f }, widest)
    }

    // A picture in a cell, centered as every picture is, asks for its own width, and so does a block of its own width
    // centered by its margins: the text beside it gets the rest of the line.
    @Test fun aPictureInACellAsksOnlyForItsOwnWidth() {
        val long = (0 until 40).joinToString(" ") { "cccc" }
        val epub = Books.epub(listOf("<table><tr><td><img src=\"../images/a.png\"/></td><td>$long</td></tr></table>"), extra = mapOf("OEBPS/images/a.png" to OtherBooks.png(40, 30)))
        val session = Books.session(epub, FakeText())
        val l = ChapterLayout()
        session.layout(0, spec(300f, 1000f), l)
        var picture = -1
        for (r in 0 until l.rowCount) if (l.rowFlags[r] and ChapterLayout.BOX != 0) picture = r
        assertTrue("the picture is laid out", picture >= 0)
        assertEquals("the picture's width", 40f, l.rowWidth[picture], 0.01f)
        val (block, _, _) = layout("<table><tr><td><div class=\"b\">aaaa</div></td><td>$long</td></tr></table>", 300f, "p{margin:0}.b{width:40px;margin:0 auto}", height = 1000f)
        // 300 px less the picture's (or the block's) 40 and the cells' padding: seven words a line, 248 px.
        assertEquals("the text's widest line", listOf("picture" to 248f, "block" to 248f), listOf("picture" to widestTextRow(l), "block" to widestTextRow(block)))
    }

    // A word too wide for the line is cut to stay on the page, whatever spans it is made of (an address partly in bold).
    @Test fun aWordOfSeveralSpansTooWideForTheLineIsCutToStayOnThePage() {
        val (l, session, _) = layout("<p>a <b>abcdefgh</b>ijklmnopqrst</p>", 80f)
        val list = DisplayList()
        for (p in 0 until l.pageCount) {
            session.page(l, p, 0f, 0f, list)
            for (g in 0 until list.glyphCount) assertTrue("a letter past the line's end", list.glyphPositions[g * 2] + 8f <= 80f + 0.01f)
        }
    }

    // A table of many columns stays inside the page's right edge: no cell is laid out wider than its column, however
    // narrow (a floor of 20 px a cell sends a table of more than about 15 columns past the edge).
    @Test fun aTableOfManyColumnsStaysOnThePage() {
        val cells = (0 until 25).joinToString("") { "<td>ab</td>" }
        val (l, _, _) = layout("<table><tr>$cells</tr></table>", 300f)
        var right = 0f
        for (r in 0 until l.rowCount) if (l.rowFlags[r] and ChapterLayout.BOX == 0) right = maxOf(right, l.rowX[r] + l.rowWidth[r])
        assertTrue("the last column's text ends at $right", right <= 300.01f)
        // Columns narrower than a letter: still laid out, a letter a line, in good time.
        val many = (0 until 300).joinToString("") { "<td>abc def</td>" }
        val started = System.nanoTime()
        val (wide, _, _) = layout("<table><tr>$many</tr></table>", 300f)
        assertTrue(wide.rowCount > 0)
        assertTrue("laid out in ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 5_000_000_000L)
    }

    // <pre> keeps its line breaks, and so does the reader's own white-space: pre-wrap.
    @Test fun preformattedTextKeepsItsLineBreaks() {
        val (l, _, _) = layout("<pre>ab\ncd\nef</pre><p class=\"w\">gh\nij</p>", 300f, "p{margin:0} pre{display:block;white-space:pre;margin:0} .w{white-space:pre-wrap}")
        assertEquals("three lines, then two", 5, l.rowCount)
    }

    @Test fun breaksLinesFirstFit() {
        // "aaaa bbbb cccc dddd": each word 32 px, a space 4. In 80 px two words fit (68), a third does not (104).
        val (l, _, _) = layout("<p>aaaa bbbb  cccc\n dddd</p>", 80f)
        assertEquals(2, l.rowCount)
        assertEquals(2, l.rowSeg1[0] - l.rowSeg0[0])
        assertEquals(68f, l.rowWidth[0])
        assertEquals(0f, l.rowY[0]); assertEquals(20f, l.rowY[1]); assertEquals(40f, l.height)
        assertEquals("the baseline sits the font's ascent below the row's half-leading", 2f + 12.8f, l.rowBase[0], 0.001f)
        assertEquals(ChapterLayout.FIRST, l.rowFlags[0]); assertEquals(ChapterLayout.LAST, l.rowFlags[1])
    }

    @Test fun justifiesAllButTheLastLine() {
        val (l, _, _) = layout("<p>aaaa bbbb cccc dddd</p>", 80f, "p{margin:0;text-align:justify}")
        // 12 px free: each word's letters spread by 2% of its 32 px (the spacing after the line's last letter not counted),
        // the rest over the one space.
        assertEquals("12 px free, 1.12 of it between letters", 12f - (2 * 0.64f - 0.16f), l.rowStretch[0], 0.001f)
        assertEquals(0f, l.rowStretch[1])
    }

    /** Where row r's last letter ends, its words placed as PageBuilder places them (letter spacing, spaces stretched). */
    private fun inkEnd(l: ChapterLayout, session: BookSession, r: Int): Float {
        val words = session.words
        var x = l.rowX[r]
        var end = x
        for (s in l.rowSeg0[r] until l.rowSeg1[r]) {
            val word = l.segWord[s]
            if (word >= 0) {
                val glyphs = words.g1[word] - words.g0[word]
                x += words.advance[word] * l.segSize[s] + l.segSpacing[s] * glyphs
                if (glyphs > 0) end = x - l.segSpacing[s]
            }
            if (l.segSpace[s] > 0f) x += l.segSpace[s] + l.rowStretch[r]
        }
        return end
    }

    @Test fun closesUpALastLineTheFitClosedUp() {
        // "aaaa bbbb cccc" is 104 px: in 102 it is one line, its spaces and letters closed up as an inner line's would
        // be, so its last word ends at the edge and does not run past it.
        val (l, session, _) = layout("<p>aaaa bbbb cccc</p>", 102f, "p{margin:0;text-align:justify}")
        assertEquals(1, l.rowCount)
        assertTrue(l.rowStretch[0] < 0f)
        assertEquals(102f, inkEnd(l, session, 0), 0.01f)
        // Ragged text never closes up: the same words take two lines.
        assertEquals(2, layout("<p>aaaa bbbb cccc</p>", 102f).first.rowCount)
    }

    @Test fun closesUpTheLastLineOfTextWithNoSpacesByItsLetters() {
        // Forty-one Chinese letters, a break allowed between any two and no space: at every width no row's last letter
        // ends past the edge, the paragraph's last row closed up by its letters when the fit closed it up.
        val text = "\u4e2d".repeat(41)
        for (width in 90..140) {
            val (l, session, _) = layout("<p>$text</p>", width.toFloat(), "p{margin:0;text-align:justify}")
            for (r in 0 until l.rowCount) assertTrue("width $width, row $r", inkEnd(l, session, r) <= width + 0.01f)
        }
    }

    @Test fun endsALineInsideARunOfOneLetterPiecesWithNoBreakRatherThanPastTheEdge() {
        // Twenty one-letter pieces, in turn bold and italic, with no break between them: one word of 160 px in 80. No
        // piece can be cut inside, so the line ends after the last piece that fits whole.
        val body = (0 until 20).joinToString("") { if (it % 2 == 0) "<b>a</b>" else "<i>b</i>" }
        val (l, _, _) = layout("<p>$body</p>", 80f)
        assertEquals(2, l.rowCount)
        for (r in 0 until l.rowCount) assertEquals("row $r", 80f, l.rowX[r] + l.rowWidth[r], 0.01f)
    }

    @Test fun indentsCentersAndBreaksAtBr() {
        val (l, _, _) = layout("<p class=\"i\">aaaa bbbb cccc</p><p class=\"c\">aa<br/>bb</p>", 80f, "p{margin:0}.i{text-indent:16px}.c{text-align:center}")
        assertEquals("with a 16 px indent only one word fits the first line", 1, l.rowSeg1[0] - l.rowSeg0[0])
        assertEquals(16f, l.rowX[0]); assertEquals(0f, l.rowX[1])
        assertEquals(4, l.rowCount)
        assertEquals("a 16 px word centered in 80", 32f, l.rowX[2])
        assertEquals(1, l.rowParagraph[3])
    }

    @Test fun marginsBetweenBlocksCollapseToTheLarger() {
        val (l, _, _) = layout("<p class=\"a\">aa</p><p class=\"b\">bb</p>", 80f, "p{margin:0}.a{margin-bottom:10px}.b{margin-top:30px}")
        assertEquals(20f + 30f, l.rowY[1])
    }

    @Test fun aWordIsShapedOnceForEverySize() {
        val text = FakeText()
        val session = Books.session(Books.epub(listOf("<p>aaaa bbbb aaaa bbbb aaaa</p>")), text)
        val l = ChapterLayout()
        session.layout(0, spec(80f), l)
        val shaped = text.shapedRuns
        assertEquals("two words and the space", 3, shaped)
        session.layout(0, LayoutSpec(80f, 100f, 24f, "serif"), l)
        assertEquals("a new type size shapes nothing", shaped, text.shapedRuns)
        assertEquals("at 24 px a word is 48 wide: one to a line", 5, l.rowCount)
    }

    @Test fun cutsPagesWithoutWidowsOrOrphans() {
        // Six 20 px lines in the first paragraph, three in the second; pages of 100 px hold five.
        val six = "aaaa bbbb ".repeat(6).trim()
        val (l, _, _) = layout("<p>$six</p><p>${"cccc dddd ".repeat(3).trim()}</p>", 80f, "p{margin:0}", 100f)
        assertEquals(9, l.rowCount)
        assertEquals("the sixth line would stand alone on page 2, so the fifth goes with it", 4, l.pageRow[1])
        assertEquals(2, l.pageCount)
        assertEquals(1, l.pageOfRow(4)); assertEquals(0, l.pageOfRow(3))
    }

    @Test fun obeysAForcedBreakAndStartsAtALaterParagraph() {
        val body = "<p>aa</p><p class=\"n\">bb</p><p>cc</p>"
        val (l, session, _) = layout(body, 80f, "p{margin:0}.n{page-break-before:always}")
        assertEquals(2, l.pageCount); assertEquals(1, l.pageRow[1])
        val part = ChapterLayout()
        session.layout(0, spec(80f), part, startParagraph = 2)
        assertEquals(1, part.rowCount); assertEquals(0f, part.rowY[0]); assertEquals(2, part.rowParagraph[0])
        session.layout(0, spec(80f), part, stopAtHeight = 10f)
        assertTrue(!part.complete && part.rowCount == 1)
    }

    // A forced break after a page that draws nothing yet is not taken: no blank page. Project Gutenberg's files can open
    // with a spacer of empty lines before a heading that starts a new page, and a spacer can spill onto a page of its own
    // after a full one; either way the heading follows the empty lines on that page.
    @Test fun aForcedBreakAfterNothingDrawnMakesNoBlankPage() {
        val css = "p{margin:0}h2{margin:0;page-break-before:always}"
        val spacer = "<p><a id=\"x\"> </a></p><div><br/><br/></div>"
        val (opens, _, _) = layout("$spacer<h2>aa</h2><p>bb</p>", 80f, css)
        assertEquals("one page, the heading on it", 1, opens.pageCount)
        // A full page, the spacer spilling over, then the heading: the heading's page holds the spacer's lines, no blank one.
        val full = "<p>${"aaaa bbbb ".repeat(5).trim()}</p>"
        val (spills, _, _) = layout("$full$spacer<h2>cc</h2><p>dd</p>", 80f, css)
        assertEquals(2, spills.pageCount)
        val words = (0 until spills.rowCount).filter { r -> (spills.rowSeg0[r] until spills.rowSeg1[r]).any { spills.segWord[it] >= 0 } }
        assertEquals("every page draws words", setOf(0, 1), words.map { spills.pageOfRow(it) }.toSet())
        // A page with words before the heading still breaks.
        val (breaks, _, _) = layout("<p>aa</p>$spacer<h2>bb</h2>", 80f, css)
        assertEquals(2, breaks.pageCount)
    }

    // Empty lines enough to fill a page alone (a spacer on a short screen, a phone on its side) make no blank page: the
    // page begins where something is drawn, the empty lines left with the page before, or with none at the start.
    @Test fun emptyLinesThatFillAPageMakeNoBlankPage() {
        val css = "p{margin:0}"
        // Pages of 100 px hold five 20 px lines.
        val (opens, _, _) = layout("<div>${"<br/>".repeat(7)}</div><p>aa</p>", 80f, css)
        assertEquals("one page, its words on it", 1, opens.pageCount)
        val (middle, _, _) = layout("<p>aa</p><div>${"<br/>".repeat(12)}</div><p>bb</p>", 80f, css)
        val words = (0 until middle.rowCount).filter { r -> (middle.rowSeg0[r] until middle.rowSeg1[r]).any { middle.segWord[it] >= 0 } }
        assertEquals("every page draws words", (0 until middle.pageCount).toSet(), words.map { middle.pageOfRow(it) }.toSet())
    }

    // A saved place's page is laid out from the paragraph that holds the place, found by its node with nothing laid out
    // before it; a jump's part reaches as far past an anchor however far down the chapter the anchor is.
    @Test fun aPartStartsAtThePlacesParagraphAndReachesPastAnAnchor() {
        val body = (0 until 12).joinToString("") { "<p>aaaa bbbb cccc dddd eeee</p>" }
        val (l, session, _) = layout(body, 80f)
        val dom = l.dom!!
        val first = (0 until l.rowCount).first { l.rowParagraph[it] == 7 }
        val node = l.segNode[l.rowSeg0[first]]
        val part = ChapterLayout()
        for (start in listOf(node, dom.parent[node])) { // its text, or its <p>
            session.layout(0, spec(80f), part, stopAtHeight = 30f, startNode = start)
            assertEquals("the part starts at the paragraph's first line", 7, part.rowParagraph[0])
            assertEquals(0f, part.rowY[0])
            assertEquals("and stops after it", 7, part.rowParagraph[part.rowCount - 1])
            for (r in 0 until part.rowCount) {
                assertEquals("the chapter's own lines", l.segFrom[l.rowSeg0[first + r]], part.segFrom[part.rowSeg0[r]])
                assertEquals(l.rowSeg1[first + r] - l.rowSeg0[first + r], part.rowSeg1[r] - part.rowSeg0[r])
                assertEquals(l.rowY[first + r] - l.rowY[first], part.rowY[r], 0.001f)
            }
        }
        session.layout(0, spec(80f), part, startNode = dom.size)
        assertEquals("a place past every paragraph: nothing", 0, part.rowCount)
        // From the start, to 30 px past the anchor's paragraph's top: through that paragraph, and no further.
        session.layout(0, spec(80f), part, stopAtHeight = 30f, stopNode = node)
        assertTrue(!part.complete)
        assertEquals(0, part.rowParagraph[0])
        assertEquals(7, part.rowParagraph[part.rowCount - 1])
        assertEquals(l.rowY[first], part.rowY[first], 0.001f)
    }

    // A part that stops inside a block with a bottom border is cut short there: no border under the paragraphs laid out (the
    // block goes on past them), so its rows are the chapter's first rows, and it is not taken for the whole chapter. A part
    // that stops at the chapter's last paragraph goes on to its end, the border under it, and is the whole chapter.
    @Test fun aPartStoppedInsideABorderedBlockIsNotTheWholeChapter() {
        val body = "<div class=\"b\"><p>aa</p><p>bb</p><p>cc</p></div>\n"
        val (l, session, _) = layout(body, 80f, "p{margin:0}.b{border-bottom:2px solid}")
        val part = ChapterLayout()
        session.layout(0, spec(80f), part, stopAtHeight = 10f)
        assertTrue("stopped after the first paragraph, two to come", !part.complete)
        for (r in 0 until part.rowCount) assertEquals("the chapter's own row $r", l.rowNode[r], part.rowNode[r])
        session.layout(0, spec(80f), part, stopAtHeight = 50f)
        assertTrue("stopped after the last paragraph", part.complete)
        assertEquals("the border under it", l.rowCount, part.rowCount)
    }

    @Test fun aCharacterTheFaceLacksIsDrawnFromTheFallbackFace() {
        val (l, session, _) = layout("<p>aΩb</p>", 80f)
        val list = DisplayList()
        session.page(l, 0, 0f, 0f, list)
        assertEquals(3, list.glyphCount); assertEquals("the word splits into three runs", 3, list.runCount)
        assertEquals(FakeText.FALLBACK, list.runFace[1]); assertEquals(1, list.runLength[1])
        assertEquals(list.runFace[0], list.runFace[2])
    }

    @Test fun aWordsLettersAddUpToItsWidth() {
        val (l, session, _) = layout("<p>abc de</p>", 80f)
        val words = session.words
        val word = l.segWord[l.rowSeg0[0]]
        assertEquals(3, words.c0[word + 1] - words.c0[word])
        var sum = 0f
        for (c in words.c0[word] until words.c0[word + 1]) sum += words.charAdvance[c]
        assertEquals(words.advance[word], sum, 0.0001f)
    }

    @Test fun aPageIsGlyphsAtPositions() {
        val (l, session, _) = layout("<p>ab cd</p>", 80f)
        val list = DisplayList()
        session.page(l, 0, 10f, 5f, list)
        assertEquals(4, list.glyphCount); assertEquals(1, list.runCount)
        assertEquals('a'.code, list.glyphIds[0])
        assertEquals(10f, list.glyphPositions[0]); assertEquals(5f + 14.8f, list.glyphPositions[1], 0.001f)
        assertEquals("c starts after two letters and a space", 10f + 8f + 8f + 4f, list.glyphPositions[4])
        var drawn = 0
        list.draw(object : Pen {
            override fun glyphs(face: Int, size: Float, color: Int, ids: IntArray, positions: FloatArray, start: Int, count: Int) { drawn += count; assertEquals(0, color) }
            override fun picture(node: Int, left: Float, top: Float, right: Float, bottom: Float) {}
        })
        assertEquals(4, drawn)
    }

    @Test fun remembersWhereEachWordCameFrom() {
        val (l, _, _) = layout("<p>one <i>two</i> three</p>", 300f)
        assertEquals("three words, and the lone space that opens the last text node", 4, l.segCount)
        assertEquals(0, l.segFrom[0]); assertEquals(3, l.segTo[0])
        assertTrue("the middle word is in the <i>'s own text node", l.segNode[1] != l.segNode[0] && l.segNode[2] != l.segNode[1])
        assertEquals(-1, l.segWord[2]); assertEquals(4f, l.segSpace[2])
        assertEquals("'three' starts at char 1 of its node", 1, l.segFrom[3]); assertEquals(6, l.segTo[3])
        assertEquals("one line: 3 words of 3, 3 and 5 letters and two spaces", 3 * 8f + 4f + 3 * 8f + 4f + 5 * 8f, l.rowWidth[0])
    }

    @Test fun raisesSuperscriptsAndDrawsUnderlinesRulesAndSpacedLetters() {
        val (l, session, _) = layout("<p>a<sup>2</sup> <u>bb cc</u></p><hr/><p class=\"w\">dd</p>", 300f, "p{margin:0}hr{width:50%}.w{letter-spacing:2px}")
        val list = DisplayList()
        session.page(l, 0, 0f, 0f, list)
        assertEquals("the 2 is raised a third of the text's size", list.glyphPositions[1] - 0.35f * 16f, list.glyphPositions[3], 0.001f)
        assertEquals(2, list.ruleCount)
        // The underline runs from "bb" (after a, a smaller 2 and a space) to the end of "cc", over the space between them.
        val bb = 8f + 0.5f * 16f * 0.833f + 4f
        assertEquals(bb, list.ruleRect[0], 0.01f); assertEquals(bb + 36f, list.ruleRect[2], 0.01f)
        assertEquals("just under the baseline", l.rowBase[0] + 16f * 0.12f, list.ruleRect[1], 0.001f)
        assertEquals(ChapterLayout.BOX or ChapterLayout.RULE, l.rowFlags[1] and (ChapterLayout.BOX or ChapterLayout.RULE))
        assertEquals("half the width, centered, after half an em", 75f, list.ruleRect[4]); assertEquals(225f, list.ruleRect[6]); assertEquals(28f, list.ruleRect[5])
        assertEquals("two letters and 2 px after each", 20f, l.rowWidth[2])
        assertEquals(10f, list.glyphPositions[list.glyphCount * 2 - 2])
    }

    @Test fun marksListItemsAndMakesSmallCaps() {
        val (l, session, _) = layout(
            "<ol start=\"3\"><li>aa</li><li>bb</li></ol><ol style=\"list-style-type:lower-roman\"><li value=\"4\">cc</li></ol>" +
                "<ul><li>dd</li></ul><ul style=\"list-style:none\"><li>ee</li></ul><p class=\"sc\">Hello</p>",
            300f, "p{margin:0}.sc{font-variant:small-caps}",
        )
        val w = session.words
        fun text(word: Int) = String(CharArray(w.g1[word] - w.g0[word]) { w.glyphId[w.g0[word] + it].toChar() })
        assertEquals(listOf("3.", "4.", "iv.", "•"), (0 until l.markCount).map { text(l.markWord[it]) })
        assertEquals("the item's text is moved in by the list's padding", 40f, l.rowX[l.markRow[0]])
        assertEquals("and its marker hangs a space short of it", 40f - 4f - 16f, l.markX[0])
        val last = l.rowCount - 1
        val segs = (l.rowSeg0[last] until l.rowSeg1[last]).map { text(l.segWord[it]) to l.segSize[it] }
        assertEquals("small capitals made from capitals set smaller", listOf("H" to 16f, "ELLO" to 16f * 0.7f), segs)
    }

    @Test fun aFontWithSmallCapitalsOfItsOwnSetsThemFromThem() {
        // The font's own small capitals (Fonts.smallCaps) answer font-variant; the text keeps its letters
        // and its size, and all-small-caps lowers the capitals first.
        val text = FakeText().apply { smallCapsFaces = true }
        val session = Books.session(Books.epub(listOf("<p class=\"sc\">Hello</p><p class=\"all\">NASA</p>"), "p{margin:0}.sc{font-variant:small-caps}.all{font-variant:all-small-caps}"), text)
        val l = ChapterLayout()
        session.layout(0, spec(300f, 100f), l)
        val w = session.words
        fun word(seg: Int) = String(CharArray(w.g1[l.segWord[seg]] - w.g0[l.segWord[seg]]) { w.glyphId[w.g0[l.segWord[seg]] + it].toChar() })
        val segs = (0 until l.rowCount).flatMap { r -> (l.rowSeg0[r] until l.rowSeg1[r]).map { Triple(word(it), l.segSize[it], text.faceName(l.segFace[it]).endsWith("|smcp")) } }
        assertEquals(listOf(Triple("Hello", 16f, true), Triple("nasa", 16f, true)), segs)
    }

    @Test fun readsTheBooksDetailsAndRefusesAProtectedOne() {
        val session = Books.session(Books.epub(listOf("<p>a</p>", "<p>b</p>")))
        assertEquals("A Test Book", session.book.details.title)
        assertEquals(listOf("Nobody"), session.book.details.authors)
        assertEquals(2, session.book.chapterCount)
        assertEquals(1, session.book.chapterOf("OEBPS/text/c1.xhtml"))
        try {
            Books.session(Books.epub(listOf("<p>a</p>"), extra = mapOf("META-INF/rights.xml" to "<rights/>".toByteArray(),
                "META-INF/encryption.xml" to "<e><EncryptionMethod Algorithm=\"http://www.w3.org/2001/04/xmlenc#aes128-cbc\"/></e>".toByteArray())))
            fail("opened a protected book")
        } catch (e: BookError) {
            assertEquals(BookError.Kind.Protected, e.kind)
        }
        Books.session(Books.epub(listOf("<p>a</p>"), extra = mapOf("META-INF/encryption.xml" to "<e><EncryptionMethod Algorithm=\"http://www.idpf.org/2008/embedding\"/></e>".toByteArray())))
    }

    /** What a key was once needed for and no longer is: nothing in it is locked. */
    @Test fun aLeftoverRightsFileLocksNothing() {
        assertEquals(1, Books.session(Books.epub(listOf("<p>a</p>"), extra = mapOf("META-INF/rights.xml" to "<rights/>".toByteArray()))).book.chapterCount)
    }

    // ---- keeps in the pager ----

    private fun rowsOnPages(l: ChapterLayout): List<Int> = (0 until l.pageCount).map { l.pageRow[it + 1] - l.pageRow[it] }

    /** Paragraphs that all ask to stay with the next (a converter's "keep with next" on body text) still fill their pages. */
    @Test fun aRunOfKeptParagraphsFillsItsPages() {
        val para = "<p class=\"k\">" + (1..12).joinToString(" ") { "word$it" } + "</p>"
        val kept = layout(para.repeat(40), 200f, "p{margin:0}.k{page-break-after:avoid}", 200f).first
        val plain = layout(para.repeat(40), 200f, height = 200f).first
        val rows = rowsOnPages(kept)
        assertTrue("no page of one row before the last: $rows", rows.dropLast(1).none { it == 1 })
        assertTrue("about as many pages as without the rule (${plain.pageCount}): ${kept.pageCount}", kept.pageCount <= plain.pageCount + 2)
    }

    /** A heading of two lines at a page's top, before a picture too tall for the rest of it, stays whole on its page. */
    @Test fun aTwoLineHeadingAtAPagesTopStaysWholeBeforeATallPicture() {
        val body = "<h2>A heading long enough to take two lines here</h2><p><img src=\"../img/a.png\" alt=\"\"/></p><p>after words</p>"
        val s = Books.session(Books.epub(listOf(body), "p{margin:0}h2{margin:0;font-size:1em}", mapOf("OEBPS/img/a.png" to OtherBooks.png(180, 400)), "<item id=\"i\" href=\"img/a.png\" media-type=\"image/png\"/>"))
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(200f, 300f, 16f, "serif", "p{line-height:20px}h2{line-height:20px}"), l)
        val heading = (0 until l.rowCount).filter { l.rowFlags[it] and ChapterLayout.KEEP_WITH_NEXT != 0 }
        assertEquals("the heading's lines", 2, heading.size)
        assertEquals("the heading on one page", 1, heading.map { l.pageOfRow(it) }.distinct().size)
        assertEquals("pages: the heading, the picture, the words after: ${rowsOnPages(l)}", 3, l.pageCount)
    }

    /** Paragraphs of several lines that each ask to stay with the next leave no line alone at a page's top or foot. */
    @Test fun keptParagraphsOfSeveralLinesLeaveNoLineAloneOnAPage() {
        val rnd = java.util.Random(7)
        val body = (1..120).joinToString("") { "<p class=\"k\">" + (1..(12 + rnd.nextInt(40))).joinToString(" ") { "w$it" } + "</p>" }
        val l = ChapterLayout()
        Books.session(Books.epub(listOf(body), "p{margin:0}.k{page-break-after:avoid}")).layout(0, LayoutSpec(335f, 748f, 16f, "serif", "p{line-height:24px}"), l)
        assertTrue("pages: ${l.pageCount}", l.pageCount > 5)
        for (p in 1 until l.pageCount) {
            val top = l.rowFlags[l.pageRow[p]]
            val foot = l.rowFlags[l.pageRow[p] - 1]
            assertTrue("page $p opens on a paragraph's last line alone", top and ChapterLayout.LAST == 0 || top and ChapterLayout.FIRST != 0)
            assertTrue("page ${p - 1} ends on a paragraph's first line alone", foot and ChapterLayout.FIRST == 0 || foot and ChapterLayout.LAST != 0)
        }
    }

    /** A float early in a chapter reaches only as far down as it is tall: a part asked from far after it starts there. */
    @Test fun aPartAskedFarAfterAnEarlyFloatStartsWhereItWasAsked() {
        val long = "the opening words of a paragraph long enough to count as one of the chapter text"
        val paras = (1..120).joinToString("") { "<p>$long number $it.</p>" }
        val spec = LayoutSpec(335f, 748f, 16f, "serif", "p{line-height:1.5 !important}", "en")
        val cap = Books.session(Books.epub(listOf("<p><span class=\"cap\">T</span>he first paragraph with a cap the book floats, $long.</p>$paras"), "p{margin:0}.cap{float:left;font-size:3em}"))
        val picture = Books.session(Books.epub(listOf("<p>first</p><div class=\"f\"><img src=\"../img/a.png\" alt=\"\"/></div>$paras"), "p{margin:0}.f{float:left;width:60px}",
            mapOf("OEBPS/img/a.png" to OtherBooks.png(60, 58)), "<item id=\"i\" href=\"img/a.png\" media-type=\"image/png\"/>"))
        for ((name, s) in listOf("a floated cap" to cap, "a floated picture" to picture)) {
            val part = ChapterLayout()
            s.layout(0, spec, part, startParagraph = 80, stopAtHeight = 748f * 3)
            assertEquals("$name: the part's first paragraph", 80, part.rowParagraph[0])
        }
        // Beside the cap's own paragraph it still stands: the part is laid out from the cap.
        val near = ChapterLayout()
        cap.layout(0, spec, near, startParagraph = 1, stopAtHeight = 748f)
        assertEquals("the part beside the cap starts at it", 0, near.rowParagraph[0])
    }

    /** A subheading goes over with the picture after it, whatever the page's height. */
    @Test fun aSubheadingIsNotLeftUnderItsPageWhenAPictureFollows() {
        val filler = "<p>" + (1..40).joinToString(" ") { "w$it" } + "</p>"
        val body = filler + "<h3>Heading</h3><p><img src=\"../img/a.png\" alt=\"\"/></p><p>after</p>"
        val s = Books.session(Books.epub(listOf(body), "p{margin:0}h3{margin:0;font-size:1em}", mapOf("OEBPS/img/a.png" to OtherBooks.png(180, 150)), "<item id=\"i\" href=\"img/a.png\" media-type=\"image/png\"/>"))
        for (height in listOf(200f, 220f, 240f, 260f, 280f, 300f)) {
            val l = ChapterLayout()
            s.layout(0, LayoutSpec(200f, height, 16f, "serif", "p{line-height:20px}h3{line-height:20px}"), l)
            val heading = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.KEEP_WITH_NEXT != 0 }
            val page = l.pageOfRow(heading)
            assertTrue("page height $height: the heading is its page's last row", l.pageRow[page + 1] - 1 != heading)
        }
    }

    // ---- no line lower than its text ----

    private val long = (1..40).joinToString(" ") { "word$it" }

    /** A chapter laid out at the reader's `size` under the reader's sheet `reader`. */
    private fun layAt(body: String, css: String, reader: String, size: Float): ChapterLayout {
        val l = ChapterLayout()
        Books.session(Books.epub(listOf(body), css)).layout(0, LayoutSpec(335f, 748f, size, "serif", reader, "en"), l)
        return l
    }


    /** A book's line height in points, on text the reader's sheet does not reach, grows with the reader's size. */
    @Test fun aBooksFixedLineHeightIsNeverLowerThanItsText() {
        for (size in listOf(16, 20, 26)) {
            // The reader's sheet as the app writes it: the size on html, the line height on paragraphs only.
            val reader = "html{font-size:${size}px !important}p,li,blockquote,dd{line-height:1.5 !important}"
            val l = layAt("<div class=\"para\">$long $long</div>", ".para{font-size:12pt;line-height:14pt}", reader, size.toFloat())
            val row = (0 until l.rowCount).first { l.rowSeg1[it] > l.rowSeg0[it] }
            val text = l.segSize[l.rowSeg0[row]]
            assertTrue("at the reader's $size: text of $text px on lines ${l.rowHeight[row]} px apart", l.rowHeight[row] >= text * 1.15f - 0.01f)
        }
    }

    /** Guard: the reader's Line is a multiple, which no floor touches: 1.0 stays 1.0. */
    @Test fun theReadersLineOfOneStaysAsSet() {
        val l = layAt("<p>$long $long</p>", "p{margin:0}", "html{font-size:20px !important}p{line-height:1 !important}", 20f)
        val row = (0 until l.rowCount).first { l.rowSeg1[it] > l.rowSeg0[it] }
        assertEquals(20f, l.rowHeight[row], 0.01f)
    }

    /** A book's bare line height under 1 (a large heading's 0.8) is lifted to 1: its rows are no lower than its text. */
    @Test fun aBooksBareLineHeightUnderOneSetsNoRowLowerThanItsText() {
        val l = layAt("<h1>" + (1..14).joinToString(" ") { "word$it" } + "</h1><p>$long</p>", "h1{font-size:2em;line-height:0.8}p{margin:0}", "p{line-height:1.5 !important}", 16f)
        val heading = (0 until l.rowCount).filter { l.rowParagraph[it] == 0 }
        assertTrue("the heading wraps: ${heading.size} rows", heading.size > 1)
        for (r in heading) assertTrue("row $r: text of ${l.segSize[l.rowSeg0[r]]} px on a row of ${l.rowHeight[r]} px", l.rowHeight[r] >= l.segSize[l.rowSeg0[r]] - 0.01f)
    }

    // ---- words moved off the page ----

    private fun wordsIn(l: ChapterLayout): Int = (0 until l.segCount).count { l.segWord[it] >= 0 }

    /** Words taken out of the flow by ems are measured at 16 px: set at every reader's size, not hidden once it grows. */
    @Test fun wordsMovedByEmsStayOrGoAlikeAtEveryTypeSize() {
        val body = "<p>before</p><div class=\"n\">a note</div><p>after</p>"
        for (size in listOf(16f, 26f)) assertEquals("left -15em at the reader's $size px: the note set", 4, wordsIn(layAt(body, "p{margin:0}.n{position:absolute;left:-15em}", "", size)))
        assertEquals("left -9999px: the note left out", 2, wordsIn(layAt(body, "p{margin:0}.n{position:absolute;left:-9999px}", "", 26f)))
    }

    /** A chapter laid out as the reader's sheet of the tests sets it, with files and manifest items of its own. */
    private fun layWith(body: String, css: String, extra: Map<String, ByteArray> = emptyMap(), items: String = ""): ChapterLayout {
        val l = ChapterLayout()
        Books.session(Books.epub(listOf(body), css, extra, items)).layout(0, LayoutSpec(335f, 748f, 16f, "serif", "p{line-height:24px}", "en"), l)
        return l
    }

    private val picture = mapOf("OEBPS/img/a.png" to OtherBooks.png(600, 800))
    private val pictureItem = "<item id=\"i\" href=\"img/a.png\" media-type=\"image/png\"/>"

    /** A title set as a picture, its words moved far off the page for screen readers: only the picture is set. */
    @Test fun wordsMovedOffThePageAreNotDrawn() {
        val l = layWith("<section><h1 class=\"t\">Aaaa Bbbb</h1><p class=\"t\">Cc Dddd Eeeee</p><img src=\"../img/a.png\" alt=\"\"/></section>", ".t{position:absolute;left:-999em}", picture, pictureItem)
        assertEquals(0, wordsIn(l))
    }

    /** Guard: a mark raised with `position: relative` is still drawn. */
    @Test fun aMarkRaisedByItsPositionIsStillDrawn() {
        val l = layWith("<p>word<span class=\"up\">1</span> more</p>", ".up{position:relative;top:-0.4em;font-size:0.7em}")
        assertEquals(3, wordsIn(l))
    }

    /** Guard: words placed by `position: absolute` within the page are set as before. */
    @Test fun wordsPlacedOnThePageAreStillSet() {
        assertEquals(2, wordsIn(layWith("<p class=\"t\">Aaaa Bbbb</p>", ".t{position:absolute;left:20px;top:-10px}")))
    }

    /** Moved up, words are off the page a page's height up, not its width (the page here is 335 by 748). */
    @Test fun wordsMovedUpAreOffThePageByItsHeight() {
        assertEquals("less than a page up", 2, wordsIn(layWith("<p class=\"t\">Aaaa Bbbb</p>", ".t{position:absolute;top:-500px}")))
        assertEquals("a page up", 0, wordsIn(layWith("<p class=\"t\">Aaaa Bbbb</p>", ".t{position:absolute;top:-800px}")))
    }
}
