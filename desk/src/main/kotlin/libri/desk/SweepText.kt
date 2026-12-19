package libri.desk

import libri.engine.book.TextBook
import libri.engine.book.noteMarks
import libri.engine.book.spacesOpened
import libri.engine.io.Decode
import libri.engine.layout.ChapterLayout
import libri.engine.xml.Dom
import libri.engine.xml.HtmlParser
import libri.engine.xml.Name
import libri.engine.xml.XmlParser

/**
 * What `desk sweep` counts in one book's files and trees: their text as decoded, the work done twice, note marks and the
 * contents' entries against the ids they name, and the pictures the layouts asked about. Counts only: no word of the book.
 */
internal class SweepText(private val book: TextBook, private val name: String, private val t: SweepTally) {
    /**
     * An element with an id: whether it draws anything at the first size, whether it looks like a chapter, not a note, and
     * whether the page it starts on draws no word.
     */
    private class Target(val node: Int, val drawn: Boolean, val chapterLike: Boolean, val wordless: Boolean)

    private class Mark(val chapter: Int, val node: Int, val to: Int, val id: String?)

    private val targets = HashMap<Int, HashMap<String, Target>>()
    private val marks = ArrayList<Mark>()
    private val marksIn = HashMap<Int, Int>()
    private var noBreaks = 0L
    private var spaces = 0L

    /** Chapter `chapter`'s file decoded and parsed again as the engine does, before its no-break spaces are opened. */
    fun file(chapter: Int) {
        val text = Decode.text(book.chapterBytes(chapter))
        val names = Name.interner()
        var parsed: Dom? = null
        if (!book.chapterIsHtml(chapter)) {
            val xml = XmlParser(names)
            val d = xml.parse(text.chars, text.length)
            if (xml.wellFormed) parsed = d else t.add(TWICE, "chapters read as XML and then again as HTML", name)
        }
        val dom = parsed ?: HtmlParser(names).parse(text.chars, text.length)
        var replaced = 0L
        var misread = 0L
        var straight = 0L
        var opened = 0L
        var paragraphs = false
        var pre = false
        for (n in 1 until dom.size) {
            if (dom.isElement(n)) {
                when (dom.tag[n]) {
                    Name.P -> paragraphs = true
                    Name.PRE -> if (dom.textOf(n).contains("  ")) pre = true
                    Name.SVG -> t.add(PICTURES, "inline SVG", name)
                }
                continue
            }
            var blank = true
            for (i in dom.a0[n] until dom.a1[n]) {
                val c = dom.chars[i]
                when {
                    c == NO_BREAK -> { opened++; noBreaks++ }
                    c == ' ' -> spaces++
                    c == REPLACEMENT -> replaced++
                }
                if (!c.isWhitespace()) blank = false
                // UTF-8 read as one byte a char: Ã or Â before a char of the second half of Latin-1, â before the euro sign.
                if (i + 1 < dom.a1[n] && (((c == 'Ã' || c == 'Â') && dom.chars[i + 1] in '\u0080'..'\u00BF') || (c == 'â' && dom.chars[i + 1] == '€'))) misread++
            }
            val up = dom.parent[n]
            if (!blank && dom.isElement(up) && (dom.tag[up] == Name.DIV || dom.tag[up] == Name.BODY)) straight++
        }
        if (replaced > 0) { t.add(TEXT, "U+FFFD", name, replaced); t.add(TEXT, "chapters with U+FFFD", name) }
        if (misread > 0) { t.add(TEXT, "pairs mis-decoded (UTF-8 read as Latin-1)", name, misread); t.add(TEXT, "chapters with them", name) }
        if (!paragraphs) t.add(TEXT, "chapters with no <p>", name)
        if (straight > 0) { t.add(TEXT, "chapters with text straight in <div> or <body>", name); t.add(TEXT, "runs of text straight in <div> or <body>", name, straight) }
        if (pre) t.add(TEXT, "chapters with a <pre> holding two spaces together", name)
        if (opened > 0) {
            spacesOpened(dom)
            var left = 0L
            for (n in 1 until dom.size) if (dom.isText(n)) for (i in dom.a0[n] until dom.a1[n]) if (dom.chars[i] == NO_BREAK) left++
            if (left < opened) { t.add(TEXT, "chapters whose no-break spaces were opened", name); t.add(TEXT, "no-break spaces opened", name, opened - left) }
        }
    }

    /** Chapter `chapter`'s tree as laid out at the first size (`l`): its ids, what of it is drawn, and its note marks. */
    fun tree(chapter: Int, l: ChapterLayout) {
        val dom = l.dom ?: return
        // An element draws when a node inside it does: node numbers rise in document order, so its nodes are n until its end.
        val drawnBefore = IntArray(dom.size + 1)
        val drawn = BooleanArray(dom.size)
        for (s in 0 until l.segCount) if (l.segWord[s] >= 0 && l.segNode[s] in 1 until dom.size) drawn[l.segNode[s]] = true
        for (r in 0 until l.rowCount) if (l.rowFlags[r] and ChapterLayout.BOX != 0 && l.rowNode[r] in 1 until dom.size) drawn[l.rowNode[r]] = true
        val charsBefore = LongArray(dom.size + 1)
        for (n in 0 until dom.size) {
            drawnBefore[n + 1] = drawnBefore[n] + if (drawn[n]) 1 else 0
            charsBefore[n + 1] = charsBefore[n] + if (dom.isText(n)) dom.a1[n] - dom.a0[n] else 0
        }
        // Each drawn node's first row, the first drawn node from each node on, and the pages that draw a word.
        val firstRow = IntArray(dom.size) { -1 }
        val words = BooleanArray(l.pageCount)
        for (r in 0 until l.rowCount) {
            if (l.rowFlags[r] and ChapterLayout.BOX != 0) { if (l.rowNode[r] in 1 until dom.size && firstRow[l.rowNode[r]] < 0) firstRow[l.rowNode[r]] = r; continue }
            for (s in l.rowSeg0[r] until l.rowSeg1[r]) {
                if (l.segWord[s] < 0 || l.segNode[s] !in 1 until dom.size) continue
                if (firstRow[l.segNode[s]] < 0) firstRow[l.segNode[s]] = r
                if (l.pageCount > 0) words[l.pageOfRow(r)] = true
            }
        }
        val nextDrawn = IntArray(dom.size + 1) { -1 }
        for (n in dom.size - 1 downTo 0) nextDrawn[n] = if (drawn[n] && firstRow[n] >= 0) n else nextDrawn[n + 1]
        val html = dom.child(0, Name.HTML)
        val body = if (html > 0) dom.child(html, Name.BODY) else -1
        val firstBlock = if (body > 0) firstElement(dom, body) else 0
        val ids = HashMap<String, Target>()
        for (n in 1 until dom.size) {
            if (!dom.isElement(n) || dom.idOf[n] < 0) continue
            val end = lastInside(dom, n)
            // Not a note: a heading, a block that opens with one, the body or its first block, or more than Kobo's 5,000 chars.
            val chapterLike = isHeading(dom, n) || isHeading(dom, firstElement(dom, n)) || n == body || n == firstBlock ||
                charsBefore[end + 1] - charsBefore[n] > NOTE_MOST
            val at = nextDrawn[n]
            val wordless = at in n..end && l.pageCount > 0 && !words[l.pageOfRow(firstRow[at])]
            ids.putIfAbsent(dom.names.text(dom.idOf[n]), Target(n, drawnBefore[end + 1] - drawnBefore[n] > 0, chapterLike, wordless))
        }
        targets[chapter] = ids
        notesBlocks(dom, drawnBefore)
        val found = book.noteMarks(chapter, dom)
        marksIn[chapter] = found.size
        for (m in found) marks.add(Mark(chapter, m.node, m.chapter, m.id))
    }

    /**
     * A block typed as notes on itself alone (`epub:type` footnotes, endnotes or rearnotes), with no id of its own, whose
     * items are elements with ids and no note's type; such a block is drawn only when the book shows it.
     */
    private fun notesBlocks(dom: Dom, drawnBefore: IntArray) {
        for (n in 1 until dom.size) {
            if (!dom.isElement(n) || dom.idOf[n] >= 0) continue
            val type = dom.attrText(n, Name.EPUB_TYPE)?.lowercase()?.split(' ') ?: continue
            if (type.none { it in BLOCK_TYPES }) continue
            var items = 0
            var plain = true
            var c = dom.first[n]
            while (c != 0) {
                if (dom.isElement(c)) {
                    if (dom.idOf[c] < 0 || dom.attr(c, Name.EPUB_TYPE) >= 0) plain = false
                    items++
                }
                c = dom.next[c]
            }
            if (!plain || items == 0) continue
            t.add(NOTES, "blocks of notes typed on the block alone, their items plain", name)
            val end = lastInside(dom, n)
            if (drawnBefore[end + 1] - drawnBefore[n] == 0) t.add(NOTES, "of them, not drawn", name)
        }
    }

    /** At the book's end: the note marks and the contents against the ids found, and the pictures the layouts asked about. */
    fun finish(pictureSizes: Map<String, Long>) {
        for (m in marks) {
            t.add(NOTES, "note marks", name)
            if (m.to < 0) { t.add(NOTES, "note marks whose target is missing", name); continue }
            val ids = targets[m.to] ?: continue
            val target = if (m.id == null) null else ids[m.id]
            if (m.id != null && target == null) { t.add(NOTES, "note marks whose target is missing", name); continue }
            if (target != null && !target.drawn) t.add(NOTES, "note marks whose target is not drawn (hidden)", name)
            if (target != null && target.wordless) t.add(NOTES, "note marks whose target is on a page with no words", name)
            if (target == null || target.chapterLike) t.add(NOTES, "note marks whose target looks like a chapter, not a note", name)
            if (m.to < m.chapter || (m.to == m.chapter && target != null && target.node < m.node)) t.add(NOTES, "note marks pointing back (to before themselves)", name)
        }
        for (n in marksIn.values) if (n >= MANY_MARKS) {
            t.add(NOTES, "chapters with 100 note marks or more (an index?)", name)
            t.add(NOTES, "note marks in those chapters", name, n.toLong())
        }
        for (e in book.contents()) {
            if (e.chapter < 0 || e.chapter >= book.chapterCount) t.add(NOTES, "contents entries that find no chapter", name)
            else if (e.fragment != null && targets[e.chapter]?.containsKey(e.fragment) == false) t.add(NOTES, "contents entries that find no anchor", name)
        }
        if (spaces + noBreaks > 0 && noBreaks * 10 >= spaces + noBreaks) t.add(TEXT, "books whose no-break spaces are a tenth of their spaces or more", name)
        t.add(TEXT, "no-break spaces", name, noBreaks)
        t.add(TEXT, "ordinary spaces", name, spaces)
        for ((path, packed) in pictureSizes) {
            t.add(PICTURES, "pictures the layouts asked about", name)
            val bytes = book.resource(path)
            if (bytes == null) { t.add(PICTURES, "missing", name); continue }
            t.add(PICTURES, "bytes inflated for their sizes alone", name, bytes.size.toLong())
            if (packed < 0) t.add(PICTURES, "no size found", name)
            if (path.endsWith(".svg", ignoreCase = true)) t.add(PICTURES, "SVG files", name)
            if (orientation(bytes) > 1) t.add(PICTURES, "turned by their mark (a JPEG's orientation)", name)
        }
    }

    /** A JPEG's EXIF orientation: 1 upright, 2 to 8 turned or mirrored; 0 when it says none or is no JPEG. */
    private fun orientation(b: ByteArray): Int {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        if (b.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return 0
        var i = 2
        while (i + 4 <= b.size && u8(i) == 0xFF) {
            val marker = u8(i + 1)
            if (marker == 0xDA) break
            val length = (u8(i + 2) shl 8) or u8(i + 3)
            if (marker == 0xE1 && i + 18 <= b.size && b[i + 4] == 'E'.code.toByte() && b[i + 5] == 'x'.code.toByte()) {
                val tiff = i + 10
                val little = u8(tiff) == 'I'.code
                fun u16(k: Int) = if (little) u8(k) or (u8(k + 1) shl 8) else (u8(k) shl 8) or u8(k + 1)
                fun u32(k: Int) = if (little) u16(k) or (u16(k + 2) shl 16) else (u16(k) shl 16) or u16(k + 2)
                val ifd = tiff + u32(tiff + 4)
                if (ifd < tiff || ifd + 2 > b.size) return 0
                for (e in 0 until u16(ifd)) {
                    val at = ifd + 2 + e * 12
                    if (at + 12 > b.size) break
                    if (u16(at) == 0x0112) return u16(at + 8)
                }
                return 0
            }
            i += 2 + length
        }
        return 0
    }

    companion object {
        const val TEXT = "Text"
        const val TWICE = "Work done twice"
        const val NOTES = "Notes and links"
        const val PICTURES = "Pictures"

        private const val NO_BREAK = '\u00A0'
        private const val REPLACEMENT = '\uFFFD'
        /** Kobo's most for a note's target, in chars: more is a chapter. */
        private const val NOTE_MOST = 5_000
        private const val MANY_MARKS = 100
        /** A block's own types that make it a block of notes. */
        private val BLOCK_TYPES = setOf("footnotes", "endnotes", "rearnotes")

        fun declare(t: SweepTally) {
            t.declare(TEXT, false, "U+FFFD", "chapters with U+FFFD", "pairs mis-decoded (UTF-8 read as Latin-1)", "chapters with them",
                "no-break spaces", "ordinary spaces", "books whose no-break spaces are a tenth of their spaces or more",
                "chapters whose no-break spaces were opened", "no-break spaces opened", "chapters with no <p>",
                "chapters with text straight in <div> or <body>", "runs of text straight in <div> or <body>",
                "chapters with a <pre> holding two spaces together")
            t.declare(TWICE, false, "chapters read as XML and then again as HTML", "books whose contents are made from their chapters",
                "ms making those contents")
            t.declare(NOTES, false, "note marks", "note marks whose target is missing", "note marks whose target is not drawn (hidden)",
                "note marks whose target is on a page with no words", "note marks whose target looks like a chapter, not a note",
                "note marks pointing back (to before themselves)",
                "chapters with 100 note marks or more (an index?)", "note marks in those chapters", "contents entries that find no chapter",
                "contents entries that find no anchor",
                "blocks of notes typed on the block alone, their items plain", "of them, not drawn")
            t.declare(PICTURES, false, "pictures the layouts asked about", "missing", "no size found", "SVG files", "inline SVG",
                "turned by their mark (a JPEG's orientation)", "bytes inflated for their sizes alone")
        }
    }
}
