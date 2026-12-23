package libri.engine.place

import libri.engine.book.ContentsEntry
import libri.engine.book.SearchHit
import libri.engine.book.TextBook
import libri.engine.book.chapterTree
import libri.engine.book.entryAt
import libri.engine.book.entryStarts
import libri.engine.io.BookError
import libri.engine.util.grown
import libri.engine.xml.Dom
import libri.engine.xml.Name

/**
 * Search through a book's text straight from the parsed trees, case and accents not counting ("sa" finds "Să"), across
 * inline elements but not blocks. Its own names let it run beside the reading thread. One search at a time per instance.
 * Each find names the entry of `entries` it is in: the reader's contents (which can have a row before the book's own),
 * else the book's.
 */
class Search(private val book: TextBook, private val entries: List<ContentsEntry>? = null) {
    private val names = Name.interner()
    private val progress = Progress(book)
    private val fold = Fold()

    // The chapter's text as read: white space folded to one space, '\n' between blocks; each char's node and offset there.
    private var text = CharArray(1 shl 16)
    private var textNode = IntArray(1 shl 16)
    private var textOffset = IntArray(1 shl 16)
    private var n = 0

    // The same text folded for matching (case and accents gone), each char's index in the text. Blocks are kept apart by a char no query has.
    private var hay = CharArray(1 shl 16)
    private var hayText = IntArray(1 shl 16)
    private var m = 0

    // The book's contents, and where its entries start in the chapter searched (worked out at its first find).
    private var contents: List<ContentsEntry> = emptyList()
    private var starts: IntArray? = null

    /**
     * Finds `query` chapter by chapter; returns how many finds in the chapters searched. `onChapter` gets each chapter's
     * hits (the book's first `limit` only) and stops the search by returning false.
     */
    fun find(query: String, limit: Int, onChapter: (List<SearchHit>) -> Boolean): Int {
        val needle = fold.query(query)
        if (needle.isEmpty()) return 0
        contents = entries ?: book.contents()
        var total = 0
        for (c in 0 until book.chapterCount) {
            val hits = ArrayList<SearchHit>()
            try {
                val dom = book.chapterTree(c, names)
                read(dom)
                starts = null
                var i = indexOf(needle, 0)
                while (i >= 0) {
                    total++
                    if (total <= limit) hits.add(hit(c, dom, i, needle.size))
                    i = indexOf(needle, i + needle.size)
                }
            } catch (e: OutOfMemoryError) {
                // A chapter too large is passed over, the buffers it grew made small again.
                text = CharArray(1 shl 16); textNode = IntArray(1 shl 16); textOffset = IntArray(1 shl 16)
                hay = CharArray(1 shl 16); hayText = IntArray(1 shl 16)
            } catch (e: Throwable) {
                // Nothing to find in a chapter that cannot be read: on to the next.
                BookError.from(e) ?: throw e
            }
            if (!onChapter(hits)) break
        }
        return total
    }

    /** Reads the body's text into [text] and [hay]. */
    private fun read(dom: Dom) {
        n = 0
        m = 0
        val html = dom.child(0, Name.HTML)
        val body = if (html > 0) dom.child(html, Name.BODY) else -1
        if (body <= 0 || dom.first[body] == 0) return
        var node = dom.first[body]
        while (true) {
            if (dom.isText(node)) {
                addText(dom, node)
            } else {
                val tag = dom.tag[node]
                if (tag == Name.BR) { if (dom.attr(node, Name.CLOSES_BR) < 0) space(node, 0) }
                else if (!TreeText.isUnread(tag)) {
                    val block = TreeText.isBlock(tag)
                    if (block) edge()
                    if (dom.first[node] != 0) { node = dom.first[node]; continue }
                    if (block) edge()
                }
            }
            // On to the next node: a sibling, else up, leaving each block on the way.
            while (node != body && dom.next[node] == 0) {
                node = dom.parent[node]
                if (node != body && TreeText.isBlock(dom.tag[node])) edge()
            }
            if (node == body) return
            node = dom.next[node]
        }
    }

    private fun addText(dom: Dom, node: Int) {
        val a0 = dom.a0[node]
        for (i in a0 until dom.a1[node]) {
            val c = dom.chars[i]
            if (TreeText.isSpace(c)) { space(node, i - a0); continue }
            val f = fold.of(c)
            when {
                f == Fold.DROP -> if (Fold.isMark(c)) addChar(c, node, i - a0) // a mark is shown with its letter, and matched as nothing
                f == Fold.MANY -> { addChar(c, node, i - a0); for (k in fold.many(c)) addHay(k) }
                f == ' ' -> space(node, i - a0)
                else -> { addChar(c, node, i - a0); addHay(f) }
            }
        }
    }

    private fun space(node: Int, offset: Int) {
        if (n == 0 || text[n - 1] == ' ' || text[n - 1] == '\n') return
        addChar(' ', node, offset)
        addHay(' ')
    }

    /** A block starts or ends here. */
    private fun edge() {
        if (n == 0 || text[n - 1] == '\n') return
        if (text[n - 1] == ' ') { text[n - 1] = '\n'; hay[m - 1] = Fold.APART; return }
        addChar('\n', -1, 0)
        addHay(Fold.APART)
    }

    private fun addChar(c: Char, node: Int, offset: Int) {
        if (n == text.size) { text = text.grown(n + 1); textNode = textNode.grown(n + 1); textOffset = textOffset.grown(n + 1) }
        text[n] = c
        textNode[n] = node
        textOffset[n] = offset
        n++
    }

    private fun addHay(c: Char) {
        if (m == hay.size) { hay = hay.grown(m + 1); hayText = hayText.grown(m + 1) }
        hay[m] = c
        hayText[m] = n - 1
        m++
    }

    private fun indexOf(needle: CharArray, from: Int): Int {
        val first = needle[0]
        val last = m - needle.size
        var i = from
        while (i <= last) {
            if (hay[i] == first) {
                var k = 1
                while (k < needle.size && hay[i + k] == needle[k]) k++
                if (k == needle.size) return i
            }
            i++
        }
        return -1
    }

    private fun hit(chapter: Int, dom: Dom, at: Int, length: Int): SearchHit {
        val t0 = hayText[at]
        var t1 = hayText[at + length - 1] + 1
        while (t1 < n && Fold.isMark(text[t1])) t1++ // the marks on the last letter go with it
        val from = Place(chapter, textNode[t0], textOffset[t0])
        val to = Place(chapter, textNode[t1 - 1], textOffset[t1 - 1] + 1)
        // The words around, within the paragraph, cut at a space when one is near.
        var a = t0
        while (a > 0 && a > t0 - CONTEXT && text[a - 1] != '\n') a--
        val cutBefore = a > 0 && text[a - 1] != '\n'
        if (cutBefore) { var s = a; while (s < t0 && s < a + 16 && text[s] != ' ') s++; if (s < t0 && text[s] == ' ') a = s }
        while (a < t0 && text[a] == ' ') a++
        var b = t1
        while (b < n && b < t1 + CONTEXT && text[b] != '\n') b++
        val cutAfter = b < n && text[b] != '\n'
        if (cutAfter) { var s = b; while (s > t1 && s > b - 16 && text[s - 1] != ' ') s--; if (s > t1 && text[s - 1] == ' ') b = s }
        while (b > t1 && text[b - 1] == ' ') b--
        val out = StringBuilder(b - a + 2)
        if (cutBefore) out.append('…')
        out.append(text, a, t0 - a)
        val matchStart = out.length
        out.append(text, t0, t1 - t0)
        val matchEnd = out.length
        out.append(text, t1, b - t1)
        if (cutAfter) out.append('…')
        val fraction = progress.fraction(chapter, if (n > 0) t0.toDouble() / n else 0.0)
        val entryStarts = starts ?: entryStarts(contents, dom, chapter).also { starts = it }
        val entry = entryAt(contents, entryStarts, chapter, textNode[t0])
        return SearchHit(Cfi.range(from, to, book, dom), chapter, out.toString(), matchStart, matchEnd, fraction, entry)
    }

    private companion object {
        /** How many chars of the paragraph an excerpt shows on each side of a find, at most. */
        const val CONTEXT = 50
    }
}
