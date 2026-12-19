package libri.engine

import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.ReaderListener
import libri.engine.cache.MadeStore
import libri.engine.cache.PageIndex
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.BookError
import libri.engine.io.Zip
import libri.engine.layout.ChapterLayout
import libri.engine.layout.LayoutSpec
import libri.engine.render.DisplayList
import libri.engine.text.Hyphenator
import libri.engine.xml.Name
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/*
 * Chapters made at random from everything the layout reads (blocks in inline elements, tables with spans past their
 * ends, floats, drop caps, lists, pictures of every size, right-to-left words, styles with values no book should have),
 * laid out whole and in part, and held to what the engine promises whatever the book:
 *
 *  - a layout ends, and a page has rows; the pages cover the chapter's rows in order;
 *  - rows stand in their paragraphs' order (a page start is a paragraph and the rows of it before);
 *  - the page index a reader saves is the whole layout's;
 *  - a book opened again shows first a page laid out alone, and that page draws what the chapter's page draws.
 *
 * This finds layout faults no hand-made book thinks of (a table that never ends, a page laid out alone that is not the
 * chapter's page). A few dozen books run with the other tests; `-Dlibri.soup=20000` runs as many as asked,
 * `-Dlibri.soup.seed=N` other books. A failure names its seed and round, which make the same book again.
 */

private val TAGS = listOf("p", "div", "span", "a", "i", "em", "b", "strong", "h1", "h2", "h3", "blockquote", "ul", "ol", "li", "section", "figure", "figcaption", "pre",
    "table", "tbody", "thead", "tr", "td", "th", "dl", "dt", "dd", "sup", "sub", "small", "center", "caption", "col", "colgroup", "font", "u", "s", "ruby", "rt", "svg", "nav", "aside")
private val VOID = listOf("br", "hr", "img", "image")
private val WORDS = listOf("the", "quick", "brown", "fox", "a", "antidisestablishmentarianism", "שלום", "عربي", "x", "—", "don't", "într-o", "Ω", "end.", "(1)", "soft­hyphen", "nb sp", "​", "W", "日本語", "é", "* * *", "⁂")
private val PROPS = listOf(
    "display" to listOf("none", "block", "inline", "inline-block", "list-item", "table", "table-row", "table-cell", "table-caption", "table-column"),
    "float" to listOf("left", "right", "none"), "clear" to listOf("both", "left", "none"),
    "margin" to listOf("0", "1em", "-1em", "50%", "auto", "1000px", "-1000px", "0 auto", "1px 2px 3px 4px"),
    "margin-top" to listOf("0", "5em", "-5em", "200%"), "margin-left" to listOf("0", "10em", "-10em", "90%", "150%"), "margin-right" to listOf("0", "10em", "90%", "150%"),
    "padding" to listOf("0", "1em", "50%", "500px", "-3px"), "padding-left" to listOf("0", "300px", "99%"),
    "font-size" to listOf("0", "1px", "0.01em", "300px", "50%", "larger", "xx-small", "-5px", "1000%"),
    "line-height" to listOf("0", "1", "0.01", "100", "normal", "5px", "-1", "1000px", "300%"),
    "text-indent" to listOf("0", "2em", "-2em", "500px", "-500px", "150%"),
    "text-align" to listOf("left", "right", "center", "justify", "start", "end"),
    "width" to listOf("0", "1px", "50%", "100%", "1000%", "5000px", "auto", "-10px"), "height" to listOf("0", "1px", "50%", "10000px", "auto"),
    "letter-spacing" to listOf("0", "1em", "-1em", "100px", "-100px"), "word-spacing" to listOf("0", "5em", "-5em", "-100px"),
    "vertical-align" to listOf("sub", "super", "top", "middle", "bottom", "10em", "-10em", "500%"),
    "position" to listOf("relative", "absolute"), "top" to listOf("0", "5em", "-5em"),
    "page-break-before" to listOf("always", "avoid", "left"), "page-break-after" to listOf("always", "avoid"), "break-inside" to listOf("avoid"),
    "direction" to listOf("rtl", "ltr"), "hyphens" to listOf("auto", "none", "manual"), "font-variant" to listOf("small-caps", "all-small-caps", "normal"),
    "text-transform" to listOf("uppercase", "lowercase", "capitalize"), "text-decoration" to listOf("underline", "line-through", "none", "underline line-through"),
    "list-style-type" to listOf("disc", "decimal", "lower-roman", "upper-alpha", "lower-greek", "none", "decimal-leading-zero"), "list-style-position" to listOf("inside", "outside"),
    "border" to listOf("1px solid red", "100px solid", "0", "thick double #000"), "border-width" to listOf("0", "50px", "1px 2px"),
    "background-color" to listOf("red", "#123", "rgba(1,2,3,0.5)", "transparent"), "color" to listOf("red", "#12", "rgb(300,-1,2)", "currentColor", "inherit"),
    "font-weight" to listOf("bold", "100", "950", "bolder", "0"), "font-style" to listOf("italic", "oblique"), "font-family" to listOf("serif", "nowhere", "\"A B\", serif", ""),
    "white-space" to listOf("pre", "nowrap", "pre-wrap"), "orphans" to listOf("0", "100"), "widows" to listOf("0", "100"),
)


private fun style(r: Random): String {
    val n = r.nextInt(4)
    val out = StringBuilder()
    repeat(n) { val (p, vs) = PROPS[r.nextInt(PROPS.size)]; out.append(p).append(':').append(vs[r.nextInt(vs.size)]); if (r.nextInt(10) == 0) out.append(" !important"); out.append(';') }
    return out.toString()
}

private fun attrs(r: Random, tag: String): String {
    val out = StringBuilder()
    if (r.nextInt(3) == 0) out.append(" style=\"").append(style(r)).append('"')
    if (r.nextInt(4) == 0) out.append(" class=\"c").append(r.nextInt(6)).append('"')
    if (r.nextInt(6) == 0) out.append(" id=\"i").append(r.nextInt(8)).append('"')
    if (r.nextInt(12) == 0) out.append(" dir=\"").append(if (r.nextBoolean()) "rtl" else "ltr").append('"')
    when (tag) {
        "td", "th" -> { if (r.nextInt(3) == 0) out.append(" colspan=\"").append(listOf("0", "2", "3", "64", "1000", "-1")[r.nextInt(6)]).append('"'); if (r.nextInt(3) == 0) out.append(" rowspan=\"").append(listOf("0", "2", "3", "64", "1000", "-1")[r.nextInt(6)]).append('"'); if (r.nextInt(5) == 0) out.append(" width=\"").append(listOf("50%", "10", "5000", "0")[r.nextInt(4)]).append('"') }
        "table" -> { if (r.nextInt(2) == 0) out.append(" border=\"1\""); if (r.nextInt(4) == 0) out.append(" cellpadding=\"").append(listOf("0", "5", "500")[r.nextInt(3)]).append('"'); if (r.nextInt(4) == 0) out.append(" width=\"").append(listOf("50%", "100%", "5000")[r.nextInt(3)]).append('"') }
        "ol" -> { if (r.nextInt(3) == 0) out.append(" start=\"").append(listOf("-5", "0", "3999", "4000", "2147483647", "x")[r.nextInt(6)]).append('"'); if (r.nextInt(4) == 0) out.append(" reversed=\"\""); if (r.nextInt(4) == 0) out.append(" type=\"").append("1aAiI"[r.nextInt(5)]).append('"') }
        "li" -> if (r.nextInt(5) == 0) out.append(" value=\"").append(listOf("-1", "0", "100000", "2147483647")[r.nextInt(4)]).append('"')
        "a" -> out.append(" href=\"").append(listOf("#i1", "c1.xhtml#i2", "http://x.y", "nowhere.xhtml", "", "%zz", "../../../../x")[r.nextInt(7)]).append('"')
        "img", "image" -> { out.append(if (tag == "img") " src=\"" else " xlink:href=\"").append(listOf("../img/p.png", "../img/big.png", "../img/wide.png", "../img/zero.png", "missing.png", "data:image/png;base64,AAAA", "")[r.nextInt(7)]).append('"'); if (r.nextInt(3) == 0) out.append(" width=\"").append(listOf("0", "10", "50%", "99999")[r.nextInt(4)]).append('"'); if (r.nextInt(3) == 0) out.append(" height=\"").append(listOf("0", "10", "99999")[r.nextInt(3)]).append('"') }
        "font" -> out.append(" size=\"").append(listOf("1", "7", "+9", "-9", "x")[r.nextInt(5)]).append("\" color=\"red\"")
        "col" -> out.append(" span=\"").append(listOf("1", "3", "1000")[r.nextInt(3)]).append("\" width=\"").append(listOf("10", "50%", "9999")[r.nextInt(3)]).append('"')
    }
    return out.toString()
}

private fun gen(r: Random, depth: Int, out: StringBuilder, budget: IntArray) {
    val n = 1 + r.nextInt(if (depth == 0) 14 else 5)
    repeat(n) {
        if (budget[0] <= 0) return
        budget[0]--
        when (r.nextInt(10)) {
            0, 1, 2, 3 -> { val k = 1 + r.nextInt(if (r.nextInt(8) == 0) 120 else 12); repeat(k) { out.append(WORDS[r.nextInt(WORDS.size)]).append(if (r.nextInt(12) == 0) "" else " ") } }
            4 -> { val t = VOID[r.nextInt(VOID.size)]; out.append('<').append(t).append(attrs(r, t)).append("/>") }
            else -> {
                val t = TAGS[r.nextInt(TAGS.size)]
                out.append('<').append(t).append(attrs(r, t)).append('>')
                if (depth < 7) gen(r, depth + 1, out, budget)
                out.append("</").append(t).append('>')
            }
        }
    }
}

private fun sheet(r: Random): String {
    val out = StringBuilder()
    val sels = listOf("p", "div", "td", "li", "span", ".c0", ".c1", ".c2", "#i1", "p + p", "div > p", "li li", "p:first-child", "*", "table", "tr", "h1, h2", "a[href]", "img", "body", "html", "ul ol li")
    repeat(r.nextInt(10)) { out.append(sels[r.nextInt(sels.size)]).append('{').append(style(r)).append("}\n") }
    return out.toString()
}


class SoupTest {
    private class Got : ReaderListener {
        val pages = ArrayList<Page>()
        var error: BookError? = null
        override fun onPages(previous: Page?, current: Page, next: Page?) { pages.add(current) }
        override fun onIndexed(known: Int, total: Int) {}
        override fun onError(error: BookError) { this.error = error }
    }

    private class Kept : MadeStore {
        val files = HashMap<String, ByteArray>()
        override fun get(kind: String, key: String): ByteArray? = files["$kind/$key"]
        override fun put(kind: String, key: String, bytes: ByteArray) { files["$kind/$key"] = bytes }
        override fun drop(bookId: String) { files.clear() }
    }

    /** What a page draws, as text to compare: its glyphs in order, and how many pictures and rules. */
    private fun drawn(d: DisplayList): String = "${d.glyphCount} glyphs ${d.glyphIds.take(d.glyphCount).hashCode()}, ${d.pictureCount} pictures, ${d.ruleCount} rules"

    /** Whether rows `from` until `to` hold a word, a picture, a rule or a list's mark. */
    private fun draws(l: ChapterLayout, from: Int, to: Int): Boolean =
        (from until to).any { r -> l.rowFlags[r] and ChapterLayout.BOX != 0 || (l.rowSeg0[r] until l.rowSeg1[r]).any { l.segWord[it] >= 0 } } ||
            (0 until l.markCount).any { l.markRow[it] in from until to }

    /** One book; null when every promise held, else which did not. */
    private fun fault(r: Random): String? {
        val chapters = (0 until 1 + r.nextInt(3)).map { val sb = StringBuilder(); gen(r, 0, sb, intArrayOf(60 + r.nextInt(200))); sb.toString() }
        val css = sheet(r)
        val extra = mapOf("OEBPS/img/p.png" to OtherBooks.png(300, 400), "OEBPS/img/big.png" to OtherBooks.png(30000, 40000), "OEBPS/img/wide.png" to OtherBooks.png(5000, 3), "OEBPS/img/zero.png" to OtherBooks.png(0, 0))
        val epub = Books.epub(chapters, css, extra)
        val spec = LayoutSpec(listOf(80f, 200f, 335f, 20f)[r.nextInt(4)], listOf(100f, 300f, 748f, 30f)[r.nextInt(4)], listOf(16f, 8f, 40f)[r.nextInt(3)], "serif",
            if (r.nextBoolean()) "p{text-align:justify !important;hyphens:auto}" else "", if (r.nextInt(6) == 0) "ar" else "en",
            // A third of the books in Libri's way of setting them.
            libriSetting = r.nextInt(3) == 0)
        val hyphens = if (r.nextBoolean()) EveryPoint else Hyphenator.None
        // Every chapter laid out whole.
        val session = Books.session(epub, FakeText(), hyphens)
        val whole = ArrayList<IntArray>()
        val pages = ArrayList<List<String>>()
        for (c in chapters.indices) {
            val l = ChapterLayout()
            session.layout(c, spec, l)
            // A chapter whose rows draw nothing (line breaks alone) has no pages, and the reader passes it; one that draws has.
            if (l.pageCount == 0 && draws(l, 0, l.rowCount)) return "chapter $c has something to draw and no pages"
            for (p in 0 until l.pageCount) if (l.pageRow[p] >= l.pageRow[p + 1]) return "chapter $c page $p has no rows"
            // Rows before the first page are only empty lines that would have made a blank page.
            if (l.pageCount > 0 && ((l.pageRow[0] != 0 && draws(l, 0, l.pageRow[0])) || l.pageRow[l.pageCount] != l.rowCount)) return "chapter $c: the pages do not cover the rows"
            for (row in 0 until l.rowCount) {
                if (l.rowY[row].isNaN() || l.rowHeight[row].isNaN() || l.rowX[row].isNaN()) return "chapter $c row $row is nowhere (NaN)"
                if (row > 0 && l.rowParagraph[row] < l.rowParagraph[row - 1]) return "chapter $c row $row is of a paragraph before row ${row - 1}'s"
            }
            pages.add((0 until l.pageCount).map { p -> DisplayList().also { session.page(l, p, 0f, 0f, it) }.let(::drawn) })
            if (l.pageCount > 0 && !draws(l, l.pageRow[l.pageCount - 1], l.rowCount)) return "chapter $c ends on a page with nothing to draw"
            whole.add(PageIndex.startsOf(l))
        }
        // A reader's index is the whole layout's.
        val kept = Kept()
        fun reader(seen: Got): Reader {
            val names = Name.interner()
            val text = FakeText()
            return Reader(EpubBook(Zip(ArraySource(epub)), names), "soup", names, text, text, "serif", kept, InlineWork, seen, hyphens)
        }
        val first = Got()
        val r1 = reader(first)
        r1.open(spec, null, 0.0)
        var turns = 0
        while (r1.next() && turns++ < 400) {}
        r1.close()
        first.error?.let { return "the reader failed: $it (${it.cause})" }
        val saved = kept.files.values.firstOrNull() ?: return null // a book of empty chapters only
        val index = PageIndex.read(saved, chapters.size, spec.key) ?: return "the saved index cannot be read"
        for (c in chapters.indices) {
            if (index.pagesIn(c) != whole[c].size / 2) return "the index has ${index.pagesIn(c)} pages for chapter $c, its layout ${whole[c].size / 2}"
            for (p in 0 until index.pagesIn(c)) if (index.paragraphOf(c, p) != whole[c][p * 2] || index.rowsBefore(c, p) != whole[c][p * 2 + 1]) return "the index's start of chapter $c page $p is not the layout's"
        }
        // Opened again here and there: the page shown first is the page settled on, and the chapter's page.
        for (fraction in doubleArrayOf(0.0, 0.3, 0.55, 0.8, 0.999)) {
            val seen = Got()
            val again = reader(seen)
            again.open(spec, null, fraction)
            again.close()
            seen.error?.let { return "opened at $fraction the reader failed: $it (${it.cause})" }
            val quick = seen.pages.firstOrNull() ?: return "opened at $fraction no page came"
            val settled = seen.pages.last()
            if (quick.chapter != settled.chapter || quick.index != settled.index) return "opened at $fraction: page ${quick.chapter}/${quick.index} was shown first, ${settled.chapter}/${settled.index} settled on"
            if (drawn(quick.list) != drawn(settled.list)) return "opened at $fraction: chapter ${quick.chapter} page ${quick.index} laid out alone draws ${drawn(quick.list)}, the chapter's page ${drawn(settled.list)}"
            val expected = pages[settled.chapter].getOrNull(settled.index)
            if (expected != null && expected != drawn(settled.list)) return "opened at $fraction: the reader's page ${settled.chapter}/${settled.index} is not the session's"
        }
        return null
    }

    @Test(timeout = 600_000) fun chaptersMadeAtRandomKeepTheLayoutsPromises() {
        val rounds = Integer.getInteger("libri.soup", 40)
        val seed = java.lang.Long.getLong("libri.soup.seed", 3L)
        // `-Dlibri.soup.from=N`: the rounds from N on, to make one named in a failure again at once.
        val from = Integer.getInteger("libri.soup.from", 0)
        val faults = ArrayList<String>()
        for (round in from until from + rounds) {
            val found = try { fault(Random(seed * 1_000_003 + round)) } catch (e: Throwable) { "$e at ${e.stackTrace.firstOrNull()}" }
            if (found != null) faults.add("seed $seed round $round: $found")
            if (faults.size >= 5) break
        }
        assertTrue(faults.joinToString("\n"), faults.isEmpty())
    }
}
