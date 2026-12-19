package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.render.DisplayList
import libri.engine.text.Hyphenator
import libri.engine.util.IntList
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the reader's sheet leaves of a book's paragraphs. The reader's sheet sets every paragraph's top margin to 0 and
 * its indent to the reader's, as ReaderCss does; a book's scene break, centered line, hanging indent and "no indent"
 * must keep their shape. With [FakeText] every letter is 8 px at 16 px.
 */
class ParagraphShapeTest {
    /** As ReaderCss writes it: no top margin, a 2 em indent, both important. */
    private val reader = "p { margin-top: 0 !important; margin-bottom: 0 !important; text-indent: 2em !important; line-height: 20px !important; }"

    private fun layout(body: String, css: String, extra: String = ""): Pair<ChapterLayout, BookSession> {
        val s = Books.session(Books.epub(listOf(body), css), FakeText())
        val l = ChapterLayout()
        s.layout(0, LayoutSpec(400f, 1000f, 16f, "serif", reader + extra, "en"), l)
        return l to s
    }

    /** The first row of each paragraph with words, in order (a rule's row has none). */
    private fun firstRows(l: ChapterLayout): List<Int> = (0 until l.rowCount).filter { r ->
        (r == 0 || l.rowParagraph[r] != l.rowParagraph[r - 1]) && (l.rowSeg0[r] until l.rowSeg1[r]).any { l.segWord[it] >= 0 }
    }

    @Test fun aBooksSceneBreakCenteredLineHangingIndentAndNoIndentSurvive() {
        val css = "p.break { margin-top: 1.5em } p.center { text-align: center } p.hang { text-indent: -1.5em; margin-left: 1.5em } p.flush { text-indent: 0 }"
        val (l, _) = layout(
            "<p>One.</p><p class=\"break\">Two.</p><p class=\"center\">* * *</p><p class=\"hang\">Three.</p><p class=\"flush\">Four.</p><p>Five.</p>",
            css,
        )
        val rows = firstRows(l)
        assertEquals(6, rows.size)
        // A plain paragraph takes the reader's indent.
        assertEquals(32f, l.rowX[rows[0]], 0.5f)
        // The scene break keeps its 1.5 em (24 px) above it: the gap from One's row to Two's is a line and the margin.
        assertEquals(20f + 24f, l.rowY[rows[1]] - l.rowY[rows[0]], 0.5f)
        // The centered stars stand in the middle, no indent pushing them right.
        assertEquals((400f - l.rowWidth[rows[2]]) / 2f, l.rowX[rows[2]], 0.5f)
        // The hanging indent hangs: its first line 1.5 em left of its 1.5 em margin.
        assertEquals(0f, l.rowX[rows[3]], 0.5f)
        // The book's own "no indent" stays.
        assertEquals(0f, l.rowX[rows[4]], 0.5f)
        assertEquals(32f, l.rowX[rows[5]], 0.5f)
    }

    @Test fun noIndentAfterAHeadingOrABreakForABookThatSaysNothing() {
        // The reader's sheet's line for it (ReaderCss), after its p rule.
        val (l, _) = layout("<h2>Chapter</h2><p>After the heading.</p><p>And on.</p><hr/><p>After the break.</p>", "",
            " h1 + p, h2 + p, h3 + p, h4 + p, h5 + p, h6 + p, hr + p { text-indent: 0 !important; }")
        val rows = firstRows(l).drop(1)
        assertEquals(listOf(0f, 32f, 0f), rows.map { l.rowX[it] })
    }

    /** Every word of the chapter as drawn, in order. */
    private fun words(l: ChapterLayout, s: BookSession): List<String> = (0 until l.rowCount).flatMap { r ->
        (l.rowSeg0[r] until l.rowSeg1[r]).mapNotNull { seg ->
            val w = l.segWord[seg]
            if (w < 0) null else String(CharArray(s.words.g1[w] - s.words.g0[w]) { s.words.glyphId[s.words.g0[w] + it].toChar() })
        }
    }

    @Test fun aBlockShownAsATableKeepsItsText() {
        // display: table on a div (a centering trick) keeps the text: the table code would find no cells in it.
        val (l, s) = layout("<div class=\"t\"><p>Kept words here.</p></div><p>After.</p>", "div.t { display: table; margin: 0 auto }")
        assertEquals(listOf("Kept", "words", "here.", "After."), words(l, s))
    }

    /** Each row's words joined, rows with words only. */
    private fun lines(l: ChapterLayout, s: BookSession): List<String> = (0 until l.rowCount).map { r ->
        (l.rowSeg0[r] until l.rowSeg1[r]).mapNotNull { seg ->
            val w = l.segWord[seg]
            if (w < 0) null else String(CharArray(s.words.g1[w] - s.words.g0[w]) { s.words.glyphId[s.words.g0[w] + it].toChar() })
        }.joinToString(" ")
    }.filter { it.isNotEmpty() }

    @Test fun aBlockInsideAnInlineElementIsABlock() {
        // Paragraphs inside a b, a heading inside a link, are each a block, not one run of text; so is hgroup.
        val (l, s) = layout("<b><p>One para.</p><p>Two para.</p></b><a href=\"#x\"><h2>Title</h2></a><hgroup><p>Part</p><p>Name</p></hgroup>", "")
        assertEquals(listOf("One para.", "Two para.", "Title", "Part", "Name"), lines(l, s))
    }

    @Test fun theEngineSheetHidesWhatBrowsersHideAndSetsCodeApart() {
        // [hidden] (a nav file's page list) is not shown, nor MathML's annotation with its TeX. (Ruby's parentheses are
        // hidden too: rp.)
        val (l, s) = layout(
            "<p>Seen <span hidden=\"\">hidden</span>words.</p>" +
                "<p><math><semantics><mi>x</mi><annotation encoding=\"TeX\">TEXSRC</annotation></semantics></math> after</p>",
            "",
        )
        val all = lines(l, s).joinToString(" | ")
        assertEquals("Seen words. | x after", all)
    }

    @Test fun codeIsSetInAMonospacedFace() {
        val text = FakeText()
        val st = Books.session(Books.epub(listOf("<p>plain <code>code</code></p>"), ""), text)
        val l = ChapterLayout()
        st.layout(0, LayoutSpec(400f, 1000f, 16f, "serif", reader, "en"), l)
        val faces = (l.rowSeg0[0] until l.rowSeg1[0]).filter { l.segWord[it] >= 0 }.map { text.faceName(l.segFace[it]) }
        assertEquals(true, faces.last().startsWith("monospace"))
    }

    @Test fun selectorsRealSheetsLeanOn() {
        // Each rule hides what it matches, so the words left show which matched.
        fun shown(body: String, css: String): String { val (l, s) = layout(body, css); return lines(l, s).joinToString(" | ") }
        // epub|type, as CSS writes a namespaced attribute.
        assertEquals("Text", shown("<p>Text</p><aside epub:type=\"footnote\"><p>Note</p></aside>", "aside[epub|type~=\"footnote\"] { display: none }"))
        // :link is a link with an address, not every element.
        assertEquals("Kept and", shown("<p>Kept <a href=\"#x\">link</a> and</p>", ":link { display: none }"))
        // @media not amzn-mobi, written for readers like this one, applies; not screen does not.
        assertEquals("Shown", shown("<p class=\"k\">Kindle</p><p>Shown</p>", "@media not amzn-mobi { .k { display: none } }"))
        assertEquals("Kindle | Shown", shown("<p class=\"k\">Kindle</p><p>Shown</p>", "@media not screen { .k { display: none } }"))
        // :not() of a simple selector, :nth-child(), :first-of-type.
        assertEquals("Keep", shown("<p class=\"keep\">Keep</p><p>Drop</p>", "p:not(.keep) { display: none }"))
        assertEquals("one | three", shown("<ul><li>one</li><li>two</li><li>three</li></ul>", "li:nth-child(2) { display: none }"))
        assertEquals("two", shown("<ul><li>one</li><li>two</li><li>three</li></ul>", "li:nth-child(odd) { display: none }"))
        assertEquals("Second", shown("<div><h2>T</h2><p>First</p><p>Second</p></div>", "h2, p:first-of-type { display: none }"))
    }

    @Test fun letterSpacingLeavesWordsWithMarksAndRightToLeftWordsWhole() {
        // Spacing after every glyph would move a combining mark off its letter (Thai, Hebrew points) and part Arabic
        // letters. A word with marks, or right to left, takes none; the others take the book's letter spacing.
        val (l, s) = layout("<p>plain café كتب</p>", "p { letter-spacing: 2px }")
        val bySeg = (l.rowSeg0[0] until l.rowSeg1[0]).filter { l.segWord[it] >= 0 }.associate { seg ->
            val w = l.segWord[seg]
            String(CharArray(s.words.g1[w] - s.words.g0[w]) { s.words.glyphId[s.words.g0[w] + it].toChar() }) to l.segSpacing[seg]
        }
        assertEquals(2f, bySeg.getValue("plain"), 0.001f)
        assertEquals(0f, bySeg.getValue("café"), 0.001f)
        assertEquals(0f, bySeg.getValue("كتب"), 0.001f)
    }

    @Test fun aNumberInArabicIndicDigitsIsNotShapedBackwards() {
        // The Arabic-Indic digits lie inside the right-to-left letters' range, yet a number written in them is not shaped
        // backwards. Digits run left to right in any script; the letters stay right to left.
        val (l, s) = layout("<p>١٢٣ ۴۵ كتب</p>", "")
        val rtlOf = (l.rowSeg0[0] until l.rowSeg1[0]).filter { l.segWord[it] >= 0 }.map { s.words.rtl[l.segWord[it]].toInt() }
        assertEquals(listOf(0, 0, 1), rtlOf)
    }

    @Test fun aHeadingGoesOverWithTheTextAfterIt() {
        // A heading is never a page's last line, its text on the next page. Pages of five 20 px rows: four lines, then
        // the heading would be the fifth.
        val st = Books.session(Books.epub(listOf("<p>a</p><p>b</p><p>c</p><p>d</p><h2>Head</h2><p>after</p><p>more</p>"), "p, h2 { margin: 0; font-size: 1em; line-height: 20px }"), FakeText())
        val l = ChapterLayout()
        st.layout(0, LayoutSpec(400f, 100f, 16f, "serif", reader, "en"), l)
        val head = (0 until l.rowCount).first { r -> (l.rowSeg0[r] until l.rowSeg1[r]).any { l.segWord[it] >= 0 && st.words.g1[l.segWord[it]] - st.words.g0[l.segWord[it]] == 4 } }
        assertEquals("the heading opens page 2", head, l.pageRow[1])
    }

    @Test fun aPictureGoesOverWithItsCaption() {
        // Three 20 px lines, a 30 px picture that fits under them, its caption that does not: the picture goes too.
        val png = OtherBooks.png(40, 30)
        val st = Books.session(Books.epub(
            listOf("<p>a</p><p>b</p><p>c</p><figure><img src=\"../images/a.png\" alt=\"\"/><figcaption>Caption</figcaption></figure>"),
            "p, figcaption { margin: 0; line-height: 20px } figure { margin: 0 } img { width: 40px; height: 30px }",
            mapOf("OEBPS/images/a.png" to png), "<item id=\"a\" href=\"images/a.png\" media-type=\"image/png\"/>",
        ), FakeText())
        val l = ChapterLayout()
        st.layout(0, LayoutSpec(400f, 100f, 16f, "serif", reader, "en"), l)
        val picture = (0 until l.rowCount).first { l.rowFlags[it] and ChapterLayout.BOX != 0 }
        assertEquals("the picture opens page 2", picture, l.pageRow[1])
    }

    /** Remembers the language each word was asked in. */
    private class Heard : Hyphenator {
        val asked = HashMap<String, String>()
        override fun points(text: CharArray, start: Int, end: Int, language: String, into: IntList) {
            asked[String(text, start, end - start)] = language
        }
    }

    private fun hyphenated(body: String, language: String): Heard {
        val heard = Heard()
        val st = Books.session(Books.epub(listOf(body), "p { margin: 0; hyphens: auto; text-align: justify }"), FakeText(), heard)
        // Narrow, so the long words are asked about.
        st.layout(0, LayoutSpec(72f, 1000f, 16f, "serif", "", language), ChapterLayout())
        return heard
    }

    @Test fun aPassageIsHyphenatedInItsOwnLanguageAndABookWithNoneNotAtAll() {
        // A French passage in an English book breaks by French rules; a book naming no language is not broken at all, not
        // by the phone's language.
        val heard = hyphenated("<p>wonderfully remarkable</p><p lang=\"fr\">extraordinairement merveilleusement</p>", "en")
        assertEquals("en", heard.asked["wonderfully"])
        assertEquals("fr", heard.asked["extraordinairement"])
        assertEquals(emptyMap<String, String>(), hyphenated("<p>wonderfully remarkable afterwards</p>", "").asked)
        // The same word met again in another language is asked in that one, not given the first one's points.
        assertEquals("fr", hyphenated("<p>wonderfully remarkable</p><p lang=\"fr\">wonderfully remarkable</p>", "en").asked["wonderfully"])
    }

    @Test fun aPictureThatCannotBeShownLeavesItsAltText() {
        // A missing picture (or one the phone cannot read) leaves its alt text in its place, centered and in italic, not
        // only for TalkBack; a picture with an empty alt (one that only decorates) leaves nothing.
        val (l, s) = layout(
            "<p>Before.</p><img src=\"missing.png\" alt=\" A map of the island \"/><p>After <img src=\"gone.png\" alt=\"\"/>it.</p>", "",
        )
        assertEquals(listOf("Before.", "A map of the island", "After it."), lines(l, s))
        val row = rowOf(l, s, "map")
        assertEquals((400f - l.rowWidth[row]) / 2f, l.rowX[row], 0.5f)
        assertEquals("in italic", s.fonts.face(s.fonts.defaultFamily, 400, true), l.segFace[l.rowSeg0[row]])
    }

    /** The row that holds `word`. */
    private fun rowOf(l: ChapterLayout, s: BookSession, word: String): Int = (0 until l.rowCount).first { r ->
        (l.rowSeg0[r] until l.rowSeg1[r]).any { seg ->
            val w = l.segWord[seg]
            w >= 0 && String(CharArray(s.words.g1[w] - s.words.g0[w]) { s.words.glyphId[s.words.g0[w] + it].toChar() }) == word
        }
    }

    @Test fun aBlocksWidthAndAutoMarginsAreKept() {
        // A 60%-wide centered epigraph keeps its width: width is read on blocks, and auto in the margin shorthand.
        val css = ".epi { width: 60%; margin: 0 auto } .right { width: 100px; margin-left: auto } .wide { width: 900px } p { text-indent: 0 }"
        val (l, _) = layout(
            "<div class=\"epi\"><p>Words of the epigraph that run on long enough to fill more than one line here.</p></div>" +
                "<div class=\"right\"><p>Signed</p></div><div class=\"wide\"><p>Wider than the page</p></div><p>Then the chapter.</p>",
            css,
        )
        val rows = firstRows(l)
        // 60% of 400 is 240, centered: 80 px either side, every line within it.
        val epi = (0 until l.rowCount).filter { l.rowParagraph[it] == l.rowParagraph[rows[0]] }
        assertEquals(80f, l.rowX[rows[0]], 0.5f)
        for (r in epi) assertEquals(true, l.rowX[r] >= 79.5f && l.rowX[r] + l.rowWidth[r] <= 320.5f)
        // 100 px pushed to the right by its auto left margin.
        assertEquals(300f, l.rowX[rows[1]], 0.5f)
        // A width wider than the page is held to it; the chapter after is full width again.
        assertEquals(0f, l.rowX[rows[2]], 0.5f)
        assertEquals(0f, l.rowX[rows[3]], 0.5f)
    }

    @Test fun aSmallPictureInASentenceStandsOnItsLine() {
        // A picture no taller than about a line and a half (a letter, a symbol, an icon) does not break its sentence into
        // three rows: it is set in the line, on the baseline, as wide as it is; the page draws it there. A large one keeps
        // its row.
        val st = Books.session(Books.epub(
            listOf("<p>Press <img src=\"../images/i.png\" alt=\"the key\"/> to go on.</p><p>Big <img src=\"../images/b.png\" alt=\"\"/> one.</p>"),
            "p { margin: 0; line-height: 20px }",
            mapOf("OEBPS/images/i.png" to OtherBooks.png(16, 16), "OEBPS/images/b.png" to OtherBooks.png(120, 90)),
            "<item id=\"i\" href=\"images/i.png\" media-type=\"image/png\"/><item id=\"b\" href=\"images/b.png\" media-type=\"image/png\"/>",
        ), FakeText())
        val l = ChapterLayout()
        st.layout(0, LayoutSpec(400f, 1000f, 16f, "serif", reader, "en"), l)
        val first = l.rowParagraph[0]
        assertEquals("one row for the first sentence", 1, (0 until l.rowCount).count { l.rowParagraph[it] == first })
        val icon = (l.rowSeg0[0] until l.rowSeg1[0]).single { l.segPicture[it] > 0f }
        assertEquals(16f, l.segPicture[icon])
        // "Press " is 5 letters of 8 px and a space of 4 (the indent 32 px before): the icon starts at 32 + 44. The line grows
        // so the icon stands under its top.
        val list = DisplayList()
        st.page(l, 0, 0f, 0f, list)
        assertEquals("the icon, then the big picture", 2, list.pictureCount)
        val rect = list.pictureRect
        assertEquals(listOf(76f, l.rowBase[0] - 16f, 92f, l.rowBase[0]), listOf(rect[0], rect[1], rect[2], rect[3]))
        assertEquals(true, rect[1] >= l.rowY[0] - 0.01f)
        // The big picture still stands on a row of its own between the words.
        assertEquals(1, (0 until l.rowCount).count { l.rowFlags[it] and ChapterLayout.BOX != 0 })
    }
}
