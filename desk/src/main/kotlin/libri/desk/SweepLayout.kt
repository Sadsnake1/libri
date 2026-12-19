package libri.desk

import libri.engine.book.BookSession
import libri.engine.layout.ChapterLayout
import libri.engine.layout.ChapterLayout.Companion.BAND
import libri.engine.layout.ChapterLayout.Companion.BIDI
import libri.engine.layout.ChapterLayout.Companion.BOX
import libri.engine.layout.ChapterLayout.Companion.BREAK_BEFORE
import libri.engine.layout.ChapterLayout.Companion.FIRST
import libri.engine.layout.ChapterLayout.Companion.HYPHEN
import libri.engine.layout.ChapterLayout.Companion.KEEP_WITH_NEXT
import libri.engine.layout.ChapterLayout.Companion.LAST
import libri.engine.layout.ChapterLayout.Companion.RULE
import libri.engine.layout.ChapterLayout.Companion.SCENE
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import libri.engine.place.Cfi
import libri.engine.text.WordCache
import libri.engine.xml.Dom
import libri.engine.xml.Name
import java.lang.Character.UnicodeScript

/**
 * What `desk sweep` counts in a chapter laid out at one page size: pages, lines, the tries that set its paragraphs,
 * page edges, words cut, sizes, Libri's own setting and places. Counts only: no word of the book is kept or printed.
 */
internal object SweepLayout {
    const val PAGES = "Pages"
    const val LINES = "Lines"
    const val TRIES = "Paragraphs, by the try of total fit that set them"
    const val HYPHENS = "Long words (8 letters or more) the hyphenator is never asked about"
    const val EDGES = "Page edges"
    const val TABLES = "Tables"
    const val SIZES = "Sizes"
    const val SETTING = "Libri's setting (with LIBRI_SET=libri only)"
    const val PLACES = "Places (three pages a chapter, at the first size)"
    /** A row whose end, its spaces stretched or closed as set, passes the page's edge: a fault, never a count to weigh. */
    const val WIDE = "rows wider than the page"

    private const val ROW_STARTS = "!?:;\u00BB)]"
    private const val ROW_ENDS = "\u00AB(["
    private const val LONG_WORD = 8
    private const val LONG_PARAGRAPH = 50
    private const val SOFT_HYPHEN = '\u00AD'
    private const val NO_BREAK = '\u00A0'

    fun declare(t: SweepTally) {
        t.declare(PAGES, true, "pages of one or two rows that do not end a chapter", "a row kept with the next as its page's last",
            "pages a third empty before a row that would have fitted")
        t.declare(LINES, true, *(listOf(WIDE, "paragraphs left to first fit", "runs of three hyphened rows",
            "rows ending in one or two letters and an added hyphen", "rows ending in one or two letters and the book's own hyphen") +
            ROW_STARTS.map { "rows starting with " + markName(it) } + ROW_ENDS.map { "rows ending with " + markName(it) }).toTypedArray())
        t.declare(TRIES, true, "the first (no hyphens)", "the second (hyphens)", "the third (looser limits)")
        t.declare(HYPHENS, false, "in pieces (no break beside a piece)", "with a mark inside: apostrophe", "with a mark inside: digit",
            "with a mark inside: period", "with a mark inside: other")
        t.declare(EDGES, true, "pages that open with a blank spacer", "pages that end with a blank spacer",
            "a picture and the short centered line after it on two pages", "a short centered or bold line as a page's last row")
        t.declare(TABLES, true, "words cut inside a table's cell", "words cut outside tables")
        t.declare(SIZES, false, "rows lower than 1.1 times their text", "books whose commonest text size is under 0.9 of the reader's",
            "books whose commonest text size is over 1.1 of the reader's")
        t.declare(SETTING, false, "openings", "title under an opening: a heading", "title under an opening: a number line with a figure",
            "title under an opening: a number line with a capital numeral", "title under an opening: another short line",
            "openings in files with no paragraph of 50 letters", "scene marks right under a title", "scene marks as a chapter's last row")
        t.declare(PLACES, false, "pages sampled", "places that do not come back from their CFI",
            "pages the part laid out from their place does not reach", "pages whose rows differ when laid out from the page's place")
    }

    /**
     * Counts chapter `chapter` laid out as `l` at page size `size`. `first`: the first size, where what does not hang on the
     * page's size is counted (long words, sizes, Libri's setting, places); `sizes` gathers the book's letters by text size.
     */
    fun count(t: SweepTally, book: String, size: String, session: BookSession, chapter: Int, spec: LayoutSpec, l: ChapterLayout, first: Boolean, sizes: HashMap<Int, Long>) {
        val dom = l.dom ?: return
        pages(t, book, size, spec, l)
        lines(t, book, size, spec, l, dom, session.words)
        val tries = session.timing.tries
        t.add(TRIES, "the first (no hyphens)", book, tries[0].toLong(), size)
        t.add(TRIES, "the second (hyphens)", book, tries[1].toLong(), size)
        t.add(TRIES, "the third (looser limits)", book, tries[2].toLong(), size)
        t.add(LINES, "paragraphs left to first fit", book, session.timing.firstFit.toLong(), size)
        edges(t, book, size, spec, l, dom)
        if (!first) return
        longWords(t, book, l, dom)
        textSizes(t, book, l, sizes)
        if (spec.libriSetting) setting(t, book, spec, l, dom)
        places(t, book, session, chapter, spec, l, dom)
    }

    /** A mark as the report names it, in plain ASCII. */
    private fun markName(c: Char): String = when (c) { '\u00BB' -> "a closing guillemet"; '\u00AB' -> "an opening guillemet"; else -> c.toString() }

    /** Whether row `r` draws something: a box, or a word. */
    private fun draws(l: ChapterLayout, r: Int): Boolean {
        if (l.rowFlags[r] and BOX != 0) return true
        for (s in l.rowSeg0[r] until l.rowSeg1[r]) if (l.segWord[s] >= 0) return true
        return false
    }

    /**
     * Where row `r`'s last letter ends, its words placed as the page builder places them (PageBuilder.text): each at its
     * letter spacing as set (justifying closes letters up too, not only spaces), its spaces stretched or closed; the
     * spacing after the last letter is no ink. A left-to-right row only.
     */
    private fun inkEnd(l: ChapterLayout, words: WordCache, r: Int): Float {
        var x = l.rowX[r]
        var end = x
        val stretch = l.rowStretch[r]
        for (s in l.rowSeg0[r] until l.rowSeg1[r]) {
            val word = l.segWord[s]
            if (word >= 0) {
                val glyphs = words.g1[word] - words.g0[word]
                x += words.advance[word] * l.segSize[s] + l.segSpacing[s] * glyphs
                if (glyphs > 0) end = x - l.segSpacing[s]
            }
            if (l.segSpace[s] > 0f) x += l.segSpace[s] + stretch
        }
        return end
    }

    private fun isText(l: ChapterLayout, r: Int) = l.rowFlags[r] and BOX == 0 && l.rowSeg1[r] > l.rowSeg0[r]

    /** Whether segment `s` is a word of a text node of `dom`. */
    private fun isWordText(l: ChapterLayout, dom: Dom, s: Int) = l.segWord[s] >= 0 && isTextIn(dom, l.segNode[s])

    /** The first (`fromStart`) or last char of row `r`'s text that is no space, or null. */
    private fun edgeChar(l: ChapterLayout, dom: Dom, r: Int, fromStart: Boolean): Char? {
        val segs = if (fromStart) l.rowSeg0[r] until l.rowSeg1[r] else (l.rowSeg1[r] - 1) downTo l.rowSeg0[r]
        for (s in segs) {
            if (!isWordText(l, dom, s)) continue
            val node = l.segNode[s]
            val base = dom.a0[node]
            val chars = if (fromStart) (l.segFrom[s] until l.segTo[s]) else (l.segTo[s] - 1) downTo l.segFrom[s]
            for (i in chars) if (base + i < dom.a1[node] && !dom.chars[base + i].isWhitespace()) return dom.chars[base + i]
        }
        return null
    }

    /** Whether text row `r` holds words of nothing but spaces (an empty paragraph written with a no-break space). */
    private fun blankSpacer(l: ChapterLayout, dom: Dom, r: Int): Boolean = isText(l, r) && draws(l, r) && edgeChar(l, dom, r, true) == null

    private fun pages(t: SweepTally, book: String, size: String, spec: LayoutSpec, l: ChapterLayout) {
        for (p in 0 until l.pageCount - 1) {
            val a = l.pageRow[p]
            val b = l.pageRow[p + 1]
            if ((a until b).count { draws(l, it) } in 1..2) t.add(PAGES, "pages of one or two rows that do not end a chapter", book, size = size)
            val last = (b - 1 downTo a).firstOrNull { draws(l, it) } ?: continue
            if (l.rowFlags[last] and KEEP_WITH_NEXT != 0) t.add(PAGES, "a row kept with the next as its page's last", book, size = size)
            var bottom = l.rowY[a]
            for (r in a until b) bottom = maxOf(bottom, l.rowY[r] + l.rowHeight[r])
            val free = spec.height - (bottom - l.rowY[a])
            if (free > spec.height / 3f && l.rowFlags[b] and BREAK_BEFORE == 0 && l.rowHeight[b] <= free) t.add(PAGES, "pages a third empty before a row that would have fitted", book, size = size)
        }
    }

    private fun lines(t: SweepTally, book: String, size: String, spec: LayoutSpec, l: ChapterLayout, dom: Dom, words: WordCache) {
        var hyphened = 0
        for (r in 0 until l.rowCount) {
            val f = l.rowFlags[r]
            if (!isText(l, r)) { hyphened = 0; continue }
            if (f and BIDI == 0 && inkEnd(l, words, r) > spec.width + 1f) t.add(LINES, WIDE, book, size = size)
            if (f and HYPHEN != 0) { if (++hyphened == 3) t.add(LINES, "runs of three hyphened rows", book, size = size) } else hyphened = 0
            edgeChar(l, dom, r, true)?.let { if (it in ROW_STARTS) t.add(LINES, "rows starting with " + markName(it), book, size = size) }
            edgeChar(l, dom, r, false)?.let { if (it in ROW_ENDS) t.add(LINES, "rows ending with " + markName(it), book, size = size) }
            val end = trailingLetters(l, dom, l.rowSeg1[r] - 1, f and HYPHEN == 0)
            if (end in 1..2) t.add(LINES, if (f and HYPHEN != 0) "rows ending in one or two letters and an added hyphen" else "rows ending in one or two letters and the book's own hyphen", book, size = size)
            // A word cut where the line was full: the next row goes on in the same text with no space, hyphen or break.
            if (f and (HYPHEN or LAST) == 0 && r + 1 < l.rowCount && isText(l, r + 1) && l.rowParagraph[r + 1] == l.rowParagraph[r]) {
                val s = l.rowSeg1[r] - 1
                val n = l.rowSeg0[r + 1]
                val node = l.segNode[s]
                if (node == l.segNode[n] && isTextIn(dom, node) && l.segTo[s] == l.segFrom[n] && l.segTo[s] > 0) {
                    val at = dom.a0[node] + l.segTo[s]
                    if (at < dom.a1[node] && cuttable(dom.chars[at - 1]) && cuttable(dom.chars[at])) {
                        t.add(TABLES, if (f and BAND != 0) "words cut inside a table's cell" else "words cut outside tables", book, size = size)
                    }
                }
            }
        }
    }

    /** A letter or digit of a script written with spaces between words: a break inside two of them cuts a word. */
    private fun cuttable(c: Char): Boolean {
        if (!c.isLetterOrDigit()) return false
        return when (UnicodeScript.of(c.code)) {
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL, UnicodeScript.THAI, UnicodeScript.LAO,
            UnicodeScript.KHMER, UnicodeScript.MYANMAR, UnicodeScript.TIBETAN -> false
            else -> true
        }
    }

    /**
     * The letters segment `s` ends in: before the hyphen added after it, or (`own`) before its own last char when that is
     * a hyphen; 0 when `own` and it ends in none.
     */
    private fun trailingLetters(l: ChapterLayout, dom: Dom, s: Int, own: Boolean): Int {
        if (s < 0 || !isWordText(l, dom, s)) return 0
        val node = l.segNode[s]
        val base = dom.a0[node]
        var i = l.segTo[s] - 1
        if (own) {
            if (i < l.segFrom[s] || base + i >= dom.a1[node] || (dom.chars[base + i] != '-' && dom.chars[base + i] != '‐')) return 0
            i--
        }
        var n = 0
        while (i >= l.segFrom[s] && base + i < dom.a1[node] && dom.chars[base + i].isLetter()) { n++; i-- }
        return n
    }

    private fun edges(t: SweepTally, book: String, size: String, spec: LayoutSpec, l: ChapterLayout, dom: Dom) {
        for (p in 0 until l.pageCount) {
            val a = l.pageRow[p]
            val b = l.pageRow[p + 1]
            val first = (a until b).firstOrNull { draws(l, it) } ?: continue
            val last = (b - 1 downTo a).first { draws(l, it) }
            if (blankSpacer(l, dom, first)) t.add(EDGES, "pages that open with a blank spacer", book, size = size)
            if (blankSpacer(l, dom, last)) t.add(EDGES, "pages that end with a blank spacer", book, size = size)
            if (p == l.pageCount - 1) continue
            val next = (b until l.pageRow[p + 2]).firstOrNull { draws(l, it) }
            if (next != null && picture(l, dom, last) && shortCentered(spec, l, next)) t.add(EDGES, "a picture and the short centered line after it on two pages", book, size = size)
            if (isText(l, last) && l.rowFlags[last] and (FIRST or LAST) == (FIRST or LAST) && l.rowWidth[last] < spec.width * 0.6f &&
                (centered(spec, l, last) || bold(l, dom, last))) t.add(EDGES, "a short centered or bold line as a page's last row", book, size = size)
        }
    }

    private fun picture(l: ChapterLayout, dom: Dom, r: Int): Boolean {
        if (l.rowFlags[r] and BOX == 0 || l.rowFlags[r] and RULE != 0) return false
        val node = l.rowNode[r]
        return isElementIn(dom, node) && (dom.tag[node] == Name.IMG || dom.tag[node] == Name.IMAGE || dom.tag[node] == Name.SVG)
    }

    private fun centered(spec: LayoutSpec, l: ChapterLayout, r: Int) = l.rowX[r] > 1f && Math.abs(l.rowX[r] + l.rowWidth[r] / 2f - spec.width / 2f) < 2f

    private fun shortCentered(spec: LayoutSpec, l: ChapterLayout, r: Int) =
        isText(l, r) && l.rowFlags[r] and (FIRST or LAST) == (FIRST or LAST) && l.rowWidth[r] < spec.width * 0.8f && centered(spec, l, r)

    /** Whether row `r`'s first word stands in a `<b>` or `<strong>` inside its block. */
    private fun bold(l: ChapterLayout, dom: Dom, r: Int): Boolean {
        var n = l.segNode[l.rowSeg0[r]]
        val block = l.rowNode[r]
        while (n > 0 && n < dom.size && n != block) {
            if (dom.isElement(n) && (dom.tag[n] == Name.B || dom.tag[n] == Name.STRONG)) return true
            n = dom.parent[n]
        }
        return false
    }

    /** Long words never offered to the hyphenator: in pieces (spans with no break between them), or with a mark inside. */
    private fun longWords(t: SweepTally, book: String, l: ChapterLayout, dom: Dom) {
        var letters = 0
        var pieces = 0
        var mark = ""
        var paragraph = -1
        fun flush() {
            if (letters >= LONG_WORD && pieces > 1) t.add(HYPHENS, "in pieces (no break beside a piece)", book)
            else if (letters >= LONG_WORD && mark.isNotEmpty()) t.add(HYPHENS, "with a mark inside: $mark", book)
            letters = 0; pieces = 0; mark = ""
        }
        for (r in 0 until l.rowCount) {
            if (!isText(l, r)) continue
            if (l.rowParagraph[r] != paragraph) { flush(); paragraph = l.rowParagraph[r] }
            for (s in l.rowSeg0[r] until l.rowSeg1[r]) {
                if (!isWordText(l, dom, s)) { flush(); continue }
                val node = l.segNode[s]
                val base = dom.a0[node]
                var a = base + l.segFrom[s]
                var b = minOf(base + l.segTo[s], dom.a1[node])
                // Its punctuation either side left out, as the paragraph leaves it out before asking.
                if (pieces == 0) while (a < b && !dom.chars[a].isLetter()) a++
                val joined = l.segBreak[s].toInt() == 0 && l.rowFlags[r] and HYPHEN == 0 && !(s == l.rowSeg1[r] - 1 && l.rowFlags[r] and LAST != 0)
                if (!joined) while (b > a && !dom.chars[b - 1].isLetter()) b--
                for (i in a until b) {
                    val c = dom.chars[i]
                    if (c.isLetter()) letters++
                    else if (mark.isEmpty() && c != SOFT_HYPHEN) mark = when {
                        c == '\'' || c == '’' || c == 'ʼ' -> "apostrophe"
                        c.isDigit() -> "digit"
                        c == '.' -> "period"
                        else -> "other"
                    }
                }
                pieces++
                if (!joined) flush()
            }
        }
        flush()
    }

    private fun textSizes(t: SweepTally, book: String, l: ChapterLayout, sizes: HashMap<Int, Long>) {
        for (r in 0 until l.rowCount) {
            if (!isText(l, r)) continue
            var tallest = 0f
            for (s in l.rowSeg0[r] until l.rowSeg1[r]) {
                if (l.segWord[s] < 0) continue
                tallest = maxOf(tallest, l.segSize[s])
                val key = Math.round(l.segSize[s] * 2f)
                sizes[key] = (sizes[key] ?: 0L) + maxOf(1, l.segTo[s] - l.segFrom[s])
            }
            if (tallest > 0f && l.rowHeight[r] < tallest * 1.1f - 0.01f) t.add(SIZES, "rows lower than 1.1 times their text", book)
        }
    }

    private fun setting(t: SweepTally, book: String, spec: LayoutSpec, l: ChapterLayout, dom: Dom) {
        var openings = 0
        for (r in 0 until l.rowCount) {
            val f = l.rowFlags[r]
            if (f and BOX == 0 && l.rowSeg0[r] == l.rowSeg1[r] && f and (FIRST or LAST or KEEP_WITH_NEXT) == (FIRST or LAST or KEEP_WITH_NEXT) &&
                Math.abs(l.rowHeight[r] - spec.height / 6f) < 0.5f) {
                openings++
                t.add(SETTING, "openings", book)
                t.add(SETTING, "title under an opening: " + titleKind(dom, l.rowNode[r]), book)
            }
            if (f and SCENE != 0) {
                val before = (r - 1 downTo 0).firstOrNull { draws(l, it) }
                if (before != null && (l.rowFlags[before] and KEEP_WITH_NEXT != 0 || isHeading(dom, l.rowNode[before]))) t.add(SETTING, "scene marks right under a title", book)
                if ((r + 1 until l.rowCount).none { draws(l, it) && l.rowFlags[it] and SCENE == 0 }) t.add(SETTING, "scene marks as a chapter's last row", book)
            }
        }
        if (openings > 0 && (1 until dom.size).none { dom.isElement(it) && dom.tag[it] == Name.P && letters(dom, it) >= LONG_PARAGRAPH }) {
            t.add(SETTING, "openings in files with no paragraph of 50 letters", book, openings.toLong())
        }
    }

    /** What kind of title stands under an opening: a heading, a number line by its number, or another short line. */
    private fun titleKind(dom: Dom, node: Int): String {
        if (!isElementIn(dom, node)) return "another short line"
        if (isHeading(dom, node)) return "a heading"
        val words = dom.textOf(node).split(' ', NO_BREAK, '.', ':', '-', '–', '—').filter { it.isNotBlank() }
        if (words.any { w -> w.any { it.isDigit() } }) return "a number line with a figure"
        if (words.any { w -> w.length <= 7 && w.all { it in "IVXLCDM" } }) return "a number line with a capital numeral"
        return "another short line"
    }

    /** The letters (not spaces) in element `n`'s text. */
    private fun letters(dom: Dom, n: Int): Int {
        var count = 0
        for (m in n + 1..lastInside(dom, n)) if (dom.isText(m)) for (i in dom.a0[m] until dom.a1[m]) if (dom.chars[i].isLetter()) count++
        return count
    }

    /**
     * The first, middle and last page: whether its place comes back from its CFI, and whether the part laid out from that
     * place, as the reader lays out a page opened alone, gives the page's rows.
     */
    private fun places(t: SweepTally, book: String, session: BookSession, chapter: Int, spec: LayoutSpec, l: ChapterLayout, dom: Dom) {
        if (l.pageCount == 0) return
        val tally = session.cssTally
        session.cssTally = null // the part's styles are the chapter's again: counted once already
        try {
            for (p in setOf(0, l.pageCount / 2, l.pageCount - 1)) {
                t.add(PLACES, "pages sampled", book)
                val place = HitTest.firstPlace(l, chapter, p)
                val cfi = Cfi.fromPlace(place, session.book, dom)
                val back = Cfi.parse(cfi)?.let { path -> if (Cfi.chapterOf(path, session.book) == chapter) Cfi.toPlace(path, chapter, dom) else null }
                if (back == null || back.node != place.node || back.offset != place.offset) t.add(PLACES, "places that do not come back from their CFI", book)
                // As the reader makes a page opened alone (QuickPages.quickAt): from the place's paragraph, three pages, then three past
                // the row it came to.
                val part = ChapterLayout()
                var reach = spec.height * 3
                for (attempt in 0 until 2) {
                    session.layout(chapter, spec, part, stopAtHeight = reach, startNode = place.node, tree = dom)
                    if (part.rowCount == 0) break
                    val row = HitTest.rowOf(part, place)
                    if (part.complete || part.rowY[part.rowCount - 1] - part.rowY[row] >= spec.height) break
                    reach = part.rowY[row] + spec.height * 3
                }
                val a = HitTest.rowOf(l, place)
                val k = if (part.rowCount == 0) -1 else HitTest.rowOf(part, place)
                if (k < 0 || part.rowParagraph[k] != l.rowParagraph[a]) t.add(PLACES, "pages the part laid out from their place does not reach", book)
                else if (!samePage(l, a, l.pageRow[p + 1], part, k)) t.add(PLACES, "pages whose rows differ when laid out from the page's place", book)
            }
        } finally {
            session.cssTally = tally
        }
    }

    /** Whether rows `a` until `b` of `l` stand in `part` row for row from its row `k`. */
    private fun samePage(l: ChapterLayout, a: Int, b: Int, part: ChapterLayout, k: Int): Boolean {
        for (i in 0 until b - a) if (k + i >= part.rowCount || !sameRow(l, a + i, part, k + i)) return false
        return true
    }

    private fun sameRow(l: ChapterLayout, r: Int, m: ChapterLayout, q: Int): Boolean {
        if ((l.rowFlags[r] and (BOX or HYPHEN)) != (m.rowFlags[q] and (BOX or HYPHEN))) return false
        if (l.rowFlags[r] and BOX != 0) return l.rowNode[r] == m.rowNode[q]
        val n = l.rowSeg1[r] - l.rowSeg0[r]
        if (n != m.rowSeg1[q] - m.rowSeg0[q] || Math.abs(l.rowWidth[r] - m.rowWidth[q]) > 0.01f) return false
        for (i in 0 until n) {
            val s = l.rowSeg0[r] + i
            val z = m.rowSeg0[q] + i
            if (l.segNode[s] != m.segNode[z] || l.segFrom[s] != m.segFrom[z] || l.segTo[s] != m.segTo[z]) return false
        }
        return true
    }
}
