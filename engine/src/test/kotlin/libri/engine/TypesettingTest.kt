package libri.engine

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.text.BreakFinder
import libri.engine.text.Hyphenator
import libri.engine.util.IntList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.BreakIterator

/**
 * Line breaking as a printed book is set (docs/TYPESETTING.md), beside first fit (the engine's fallback, set alone
 * through BookSession.firstFitOnly to compare). With [FakeText] a letter is 8 px wide at 16 px, a space 4 px
 * (it stretches by 2 and shrinks by 4/3 in justified text) and a hyphen 8 px.
 */
class TypesettingTest {
    /** Where BreakFinder lets a line start in `text`, each with its kind. */
    private fun breaks(text: String): List<Pair<Int, Int>> {
        val chars = text.toCharArray()
        val at = IntList()
        val kind = IntList()
        BreakFinder().find(chars, chars.size, at, kind)
        return (0 until at.size).map { at[it] to kind[it] }
    }

    /** Where the platform's line breaker lets a line start in `text` (no soft hyphens in it), as BreakFinder reports them. */
    private fun platformBreaks(text: String): List<Pair<Int, Int>> {
        val it = BreakIterator.getLineInstance()
        it.setText(text)
        val out = ArrayList<Pair<Int, Int>>()
        it.first()
        var b = it.next()
        while (b != BreakIterator.DONE && b < text.length) {
            out.add(b to if (text[b - 1] == '\n') BreakFinder.MUST else BreakFinder.ALLOWED)
            b = it.next()
        }
        return out
    }

    // Text that goes to the platform's breaker (Chinese here) does not break after a soft hyphen, where no hyphen would
    // be drawn.
    @Test fun thePlatformsBreakerDoesNotBreakAfterASoftHyphen() {
        val text = "a \u4E2D\u6587 co\u00ADop"
        val after = text.indexOf('\u00AD') + 1
        assertTrue("no break just after the soft hyphen: ${breaks(text)}", breaks(text).none { it.first == after })
    }

    // One odd character used to send its whole paragraph to the platform's breaker, which breaks where the plain rules do
    // not (not after "and/", for one). A ligature, a numero sign and an arrow now leave the breaks as they are without them.
    @Test fun aLigatureANumeroSignAndAnArrowLeaveAParagraphsBreaksAsTheyWere() {
        val odd = "The \uFB01rst of them, \u2116 5 is well-known and/or so — said she; x \u2192 y."
        val same = "The xrst of them, x 5 is well-known and/or so — said she; x x y."
        assertEquals(breaks(same), breaks(odd))
        assertTrue("a break after \"and/\"", breaks(odd).any { odd.substring(0, it.first).endsWith("and/") })
    }

    // The scripts written without spaces between words still go to the platform's breaker: Chinese breaks between its
    // characters, Thai by the platform's own rules (here, as Latin letters in it, not after a slash between letters).
    @Test fun chineseAndThaiBreakByThePlatformsRules() {
        val chinese = "我们今天去公园散步，天气很好。明天再去。"
        val thai = "ภาษาไทยเป็นภาษาที่สวยงาม A/B ภาษาไทย ดีมาก"
        assertEquals(platformBreaks(chinese), breaks(chinese))
        assertTrue("Chinese breaks between two of its characters", breaks(chinese).any { it.first == 1 })
        assertEquals(platformBreaks(thai), breaks(thai))
        assertTrue("not after the slash, as the plain rules would", breaks(thai).none { thai[it.first - 1] == '/' })
    }

    private val justified = "p{margin:0;text-align:justify}"
    private val hyphenated = "p{margin:0;text-align:justify;hyphens:auto}"

    private fun spec(width: Float) = LayoutSpec(width, 100f, 16f, "serif", "p{line-height:20px}", "en")

    private fun session(body: String, css: String, hyphens: Hyphenator = Hyphenator.None): BookSession =
        Books.session(Books.epub(listOf(body), css), FakeText(), hyphens)

    private fun layout(body: String, width: Float, firstFit: Boolean, css: String = justified, hyphens: Hyphenator = Hyphenator.None): Pair<ChapterLayout, BookSession> {
        val s = session(body, css, hyphens)
        s.firstFitOnly = firstFit
        val l = ChapterLayout()
        s.layout(0, spec(width), l)
        return l to s
    }

    /** How far the spaces of the loosest line but a paragraph's last are stretched, as a part of their stretch. */
    private fun loosest(l: ChapterLayout): Float =
        (0 until l.rowCount).filter { l.rowFlags[it] and ChapterLayout.LAST == 0 }.maxOf { l.rowStretch[it] / 2f }

    /** The text the rows draw, hyphens the engine added left out, spaces as one. */
    private fun drawn(l: ChapterLayout, s: BookSession): String {
        val w = s.words
        val out = StringBuilder()
        for (row in 0 until l.rowCount) for (seg in l.rowSeg0[row] until l.rowSeg1[row]) {
            val word = l.segWord[seg]
            if (word >= 0) {
                var end = w.g1[word]
                if (seg == l.rowSeg1[row] - 1 && l.rowFlags[row] and ChapterLayout.HYPHEN != 0) end-- // the added hyphen
                for (g in w.g0[word] until end) out.append(w.glyphId[g].toChar())
            }
            if (l.segSpace[seg] > 0f) out.append(' ')
        }
        return out.toString().trim()
    }

    @Test fun theLooseLineFirstFitLeavesIsGone() {
        // 22 short words, then one too long to join the second line: first fit fills the first line (12 words, 236 px)
        // and leaves the second with 10 and 40 px to spread over 9 spaces. Total fit sets 11 and 11.
        val body = "<p>${"bb ".repeat(22)}llllllllllll bb bb</p>"
        val (first, _) = layout(body, 236f, firstFit = true)
        val (total, _) = layout(body, 236f, firstFit = false)
        assertEquals(12, first.rowSeg1[0] - first.rowSeg0[0])
        assertTrue("first fit stretches a line's spaces past twice their stretch", loosest(first) > 2f)
        assertEquals(listOf(11, 11), (0..1).map { total.rowSeg1[it] - total.rowSeg0[it] })
        // The letters stretch too, by as large a part of what they may as the spaces: the line's 20 px free shared by its 10
        // spaces' 2 px and its 11 words' 2% of 16 px; the spaces take what the letters leave (the spacing after the last
        // letter is not drawn).
        assertTrue("no line looser than its spaces' stretch", loosest(total) <= 1f)
        val part = 20f / (10 * 2f + 11 * 0.32f)
        assertEquals((20f - part * (11 * 0.32f - 0.16f)) / 10f / 2f, loosest(total), 0.001f)
    }

    /**
     * A mark ending a justified line (a comma, a full stop and a closing quote, a quote alone, a hyphen) stays inside the
     * margin: the line ends at the edge with its mark, none of it hanging past (it hung half its width, and a quote stood
     * out).
     */
    @Test fun aMarkAtALinesEndStaysInsideTheMargin() {
        for (body in listOf("<p>aaaa bbbb, cccc dddd</p>", "<p>aaaa bb.” cccc dddd</p>", "<p>aaaa bbb” cccc dddd</p>", "<p>aaaa bbb- cccc dddd</p>")) {
            for (firstFit in listOf(true, false)) {
                val (l, s) = layout(body, 80f, firstFit = firstFit)
                assertEquals("$body, first fit $firstFit", 80f, inkEnd(l, s, 0), 0.001f)
            }
        }
    }

    /** Where row `row`'s last letter ends: its words with their letter spacing, its spaces stretched, less the spacing after that letter. */
    private fun inkEnd(l: ChapterLayout, s: BookSession, row: Int): Float {
        var x = l.rowX[row]
        var last = 0f
        for (seg in l.rowSeg0[row] until l.rowSeg1[row]) {
            val word = l.segWord[seg]
            if (word >= 0) {
                last = l.segSpacing[seg]
                x += s.words.advance[word] * l.segSize[seg] + last * (s.words.g1[word] - s.words.g0[word])
            }
            if (l.segSpace[seg] > 0f && seg < l.rowSeg1[row] - 1) x += l.segSpace[seg] + l.rowStretch[row]
        }
        return x - last
    }

    // As print does, a line stretches or squeezes its letters by a hair, up to about 2%, on top of its spaces, so lines
    // at large type are tighter.
    @Test fun aLooseLineSpreadsItsLettersAsWellAsItsSpaces() {
        // "aaaa bbbb" is 68 px of 100 and the long word cannot join it: 32 px to spread. Each word may grow by 2% of its
        // 32 px (0.16 px after each of its four letters); the rest goes to the one space. The last letter still ends at 100.
        val (l, s) = layout("<p>aaaa bbbb cccccccccc</p>", 100f, firstFit = false)
        assertEquals(2, l.rowSeg1[0] - l.rowSeg0[0])
        for (seg in l.rowSeg0[0] until l.rowSeg1[0]) assertEquals(0.16f, l.segSpacing[seg], 0.0001f)
        assertEquals(32f - (2 * 0.64f - 0.16f), l.rowStretch[0], 0.001f)
        assertEquals(100f, inkEnd(l, s, 0), 0.001f)
        // The last line keeps its letters as they are.
        val last = l.rowCount - 1
        for (seg in l.rowSeg0[last] until l.rowSeg1[last]) assertEquals(0f, l.segSpacing[seg])
    }

    @Test fun aLineSqueezesItsLettersToTakeOneWordMore() {
        // "aaaa bbbb cccc" is 104 px: its two spaces shrink by 8/3 px, too little for 100; with its letters 2% closer (1.92
        // px more) it fits, and the paragraph is two lines instead of a very loose one and a short one.
        val (l, s) = layout("<p>aaaa bbbb cccc dddd</p>", 100f, firstFit = false)
        assertEquals(3, l.rowSeg1[0] - l.rowSeg0[0])
        for (seg in l.rowSeg0[0] until l.rowSeg1[0]) assertTrue(l.segSpacing[seg] < 0f && l.segSpacing[seg] >= -0.16f - 0.0001f)
        assertEquals(100f, inkEnd(l, s, 0), 0.001f)
        // First fit keeps letters as they are.
        val (f, _) = layout("<p>aaaa bbbb cccc dddd</p>", 100f, firstFit = true)
        assertTrue((0 until f.segCount).all { f.segSpacing[it] == 0f })
    }

    // An opening quote at a line's start stays inside the text: hung whole into a narrow margin it all but touched the
    // screen's edge. Marks ending a justified line still hang a little into the right margin.
    @Test fun anOpeningQuoteAtALinesStartStaysInsideTheMargin() {
        // The second line starts with “cccc: the quote stands at the edge, the c after it.
        val (l, _) = layout("<p>aaaa bbbb “cccc dddd</p>", 100f, firstFit = false)
        assertEquals(2, l.rowCount)
        assertEquals(0f, l.rowX[1])
        // A paragraph's first line too; an indented one keeps its indent.
        val css = "p{margin:0;text-align:justify}.i{text-indent:16px}"
        val (m, _) = layout("<p>“aaaa bbbb</p><p class=\"i\">“aaaa bbbb</p>", 100f, firstFit = false, css = css)
        assertEquals(0f, m.rowX[0])
        assertEquals(16f, m.rowX[1])
        // Ragged text as well; centered text is centered.
        val (r, _) = layout("<p>aaaa bbbb “cccc dddd</p><p style=\"text-align:center\">“aa</p>", 100f, firstFit = false, css = "p{margin:0}")
        assertEquals(0f, r.rowX[1])
        assertEquals((100f - 24f) / 2f, r.rowX[2])
    }

    @Test fun neverMoreThanTwoHyphensInARow() {
        // Long words in a 100 px line (12 letters): one or two fit, so most lines would end in a hyphen.
        val text = "extraordinary circumstances notwithstanding, the committee deliberated interminably ".repeat(5).trim()
        val body = "<p>$text</p>"
        for (firstFit in listOf(false, true)) {
            val (l, s) = layout(body, 100f, firstFit, hyphenated, EveryPoint)
            var run = 0
            var most = 0
            var hyphens = 0
            for (row in 0 until l.rowCount) {
                if (l.rowFlags[row] and ChapterLayout.HYPHEN != 0) {
                    run++; hyphens++
                    val last = l.rowSeg1[row] - 1
                    assertEquals("the word's two parts meet in the book's text", l.segTo[last], l.segFrom[last + 1])
                    assertEquals('-'.code, s.words.glyphId[s.words.g1[l.segWord[last]] - 1])
                } else run = 0
                most = maxOf(most, run)
            }
            assertTrue("first fit $firstFit hyphenates", hyphens > 10)
            assertTrue("first fit $firstFit: $most hyphens in a row", most <= 2)
            assertEquals("nothing lost or doubled", text, drawn(l, s))
        }
    }

    @Test fun aWordWiderThanTheLineIsCutWhereTheLineIsFull() {
        val long = "x".repeat(30) // 240 px in an 80 px line
        val body = "<p>aa $long bb</p>"
        for (firstFit in listOf(false, true)) {
            val (l, s) = layout(body, 80f, firstFit)
            // Cut with no hyphen into lines that fit, so it stays on the page; set alone on a line, it would run past the edge.
            assertEquals(5, l.rowCount)
            assertTrue((0 until l.rowCount).all { l.rowWidth[it] <= 80.5f })
            assertEquals("aa $long bb", drawn(l, s))
        }
        // With hyphenation it is cut into parts that fit, a hyphen's half hanging at most.
        val (l, s) = layout(body, 80f, false, hyphenated, EveryPoint)
        assertTrue((0 until l.rowCount).all { l.rowWidth[it] <= 84f })
        assertEquals("aa $long bb", drawn(l, s))
    }

    @Test fun aParagraphOfFiveThousandWordsIsSetByFirstFit() {
        val group = "${"bb ".repeat(22)}llllllllllll bb bb " // 25 words that total fit and first fit set differently
        // Where the lines break (how they are spread differs: a book's spreads letters as well).
        fun rows(words: Int, firstFit: Boolean): List<Int> {
            val (l, _) = layout("<p>${group.repeat(words / 25).trim()}</p>", 236f, firstFit)
            return (0 until l.rowCount).map { l.rowSeg0[it] }
        }
        assertNotEquals(rows(1000, true), rows(1000, false))
        assertEquals(rows(5000, true), rows(5000, false))
    }

    @Test fun theSameTextBreaksTheSameEveryTime() {
        val text = "The quick brown foxes, jumping over thirteen lazy dogs, said: “nothing whatsoever.” ".repeat(12).trim()
        val body = "<p>$text</p><p>$text</p>"
        val spec = spec(150f)
        fun rows(l: ChapterLayout, from: Int = 0): List<List<Any>> = (from until l.rowCount).map { r ->
            listOf(l.rowX[r], l.rowStretch[r], l.rowFlags[r] and ChapterLayout.HYPHEN) + (l.rowSeg0[r] until l.rowSeg1[r]).map { l.segWord[it] }
        }
        val s = session(body, hyphenated, EveryPoint)
        val first = ChapterLayout().also { s.layout(0, spec, it) }
        assertTrue("hyphenated, so the words split are part of what must repeat", rows(first).any { it[2] != 0 })
        val again = ChapterLayout().also { s.layout(0, spec, it) }
        assertEquals(rows(first), rows(again))
        val fresh = ChapterLayout().also { session(body, hyphenated, EveryPoint).layout(0, spec, it) }
        assertEquals(rows(first), rows(fresh))
        // A page laid out alone from the second paragraph (opening at a saved place) breaks it as the whole chapter does.
        val alone = ChapterLayout().also { s.layout(0, spec, it, startParagraph = 1) }
        assertEquals(rows(first, first.rowCount - alone.rowCount), rows(alone))
    }

    // A justified line's letters are spaced by the words they belong to after a word was split at a hyphen: each split adds
    // a part, and counting by the parts read the flags of the word after (and past the paragraph's last, a crash).
    @Test fun lettersAreSpacedByTheirOwnWordsAfterAHyphen() {
        // 256 words, so the flags' table is full; each word wider than half the line, so most lines end in a split.
        val body = "<p>" + (0 until 256).joinToString(" ") { "abcdefghijkl" } + "</p>"
        val (l, _) = layout(body, 150f, false, hyphenated, EveryPoint)
        assertTrue("laid out", l.rowCount > 100)
        assertTrue("some lines end in a hyphen", (0 until l.rowCount).any { l.rowFlags[it] and ChapterLayout.HYPHEN != 0 })
    }
}
