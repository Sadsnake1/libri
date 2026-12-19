package libri.engine.place

import libri.engine.book.TextBook
import libri.engine.xml.Dom

/**
 * A spot in a book while it is open: a chapter, a node of its tree and a char in that node; saved as a [Cfi]. A place
 * on an element means its start; a node at or past the tree's size, the chapter's end.
 */
class Place(@JvmField val chapter: Int, @JvmField val node: Int, @JvmField val offset: Int) {
    /** Order in the book. Both places must be in trees of the same parse (node numbers rise in document order). */
    operator fun compareTo(other: Place): Int = when {
        chapter != other.chapter -> chapter.compareTo(other.chapter)
        node != other.node -> node.compareTo(other.node)
        else -> offset.compareTo(other.offset)
    }

    override fun equals(other: Any?): Boolean = other is Place && chapter == other.chapter && node == other.node && offset == other.offset
    override fun hashCode(): Int = (chapter * 31 + node) * 31 + offset
    override fun toString(): String = "Place($chapter, $node, $offset)"
}

/**
 * EPUB CFI, the text form of a place: `epubcfi(/6/14!/4/2/10/1:42)`, from the EPUB CFI specification's grammar. A tree
 * is counted as a browser's (the old app's CFIs count so): child elements are steps 2, 4, 6…, the runs of text between
 * them 1, 3, 5…; a comment does not split a run; a CR LF counts as one char, though the tree keeps both.
 */
object Cfi {
    /** One step of a path: its number (even for elements, odd for text positions) and the id it asserts, if any. */
    class Step(@JvmField val index: Int, @JvmField val id: String?)

    /** A parsed CFI: the steps to the chapter in the package's reading order, the steps inside the chapter, a char offset (or -1). */
    class Path(@JvmField val spine: List<Step>, @JvmField val inner: List<Step>, @JvmField val offset: Int)

    /** Parses a CFI; a range CFI yields its start. Null when the text is not a CFI. Text assertions, side notes and time offsets are skipped. */
    fun parse(text: String): Path? = ends(text)?.get(0)

    /** The chapter a CFI points into, from its package step alone (no tree needed), or -1. The itemref's id, when the CFI asserts one, wins over its number. */
    fun chapterOf(path: Path, book: TextBook): Int {
        val last = path.spine.lastOrNull() ?: return -1
        if (last.id != null) for (c in 0 until book.chapterCount) if (book.spineStep(c).id == last.id) return c
        for (c in 0 until book.chapterCount) if (book.spineStep(c).index == last.index) return c
        return -1
    }

    /** Resolves a CFI's inner steps against a chapter's tree, as near as still exists; an asserted id wins over a stale number. */
    fun toPlace(path: Path, chapter: Int, dom: Dom): Place {
        var cur = rootOf(dom)
        if (cur <= 0) return Place(chapter, 0, 0)
        val steps = path.inner
        for (k in steps.indices) {
            val step = steps[k]
            val n = step.index
            if (n <= 0) break
            if (n % 2 == 1) return chunkPlace(dom, chapter, cur, n / 2, if (k == steps.size - 1 && path.offset > 0) path.offset else 0)
            val atIndex = childElement(dom, cur, n / 2)
            val wanted = if (step.id != null && (atIndex <= 0 || !hasId(dom, atIndex, step.id))) dom.elementWithId(step.id) else -1
            cur = when {
                wanted > 0 -> wanted
                atIndex > 0 -> atIndex
                else -> return Place(chapter, lastChildElement(dom, cur).let { if (it > 0) it else cur }, 0)
            }
        }
        return Place(chapter, cur, 0)
    }

    /** The CFI of a place, with the ids of the elements on the way as assertions, as the old app wrote them. */
    fun fromPlace(place: Place, book: TextBook, dom: Dom): String {
        val out = StringBuilder(64).append("epubcfi(")
        val steps = stepsOf(place, book, dom)
        write(out, steps, 0, steps.size, offsetOf(place, dom))
        return out.append(')').toString()
    }

    /** A range CFI for a highlight, the parent the path both ends share: `epubcfi(/6/4!/4/10,/3:5,/3:12)`. */
    fun range(from: Place, to: Place, book: TextBook, dom: Dom): String {
        val a = stepsOf(from, book, dom)
        val b = stepsOf(to, book, dom)
        var common = 0
        while (common < a.size - 1 && common < b.size - 1 && a[common].index == b[common].index && a[common].inner == b[common].inner) common++
        val out = StringBuilder(96).append("epubcfi(")
        write(out, a, 0, common, -1)
        out.append(',')
        write(out, a, common, a.size, offsetOf(from, dom), common > 0 && a[common - 1].inner)
        out.append(',')
        write(out, b, common, b.size, offsetOf(to, dom), common > 0 && b[common - 1].inner)
        return out.append(')').toString()
    }

    /** Both ends of a range CFI as places, or null when it is not a range (or its ends lie in two chapters). */
    fun rangeToPlaces(text: String, book: TextBook, dom: Dom): Pair<Place, Place>? {
        val ends = ends(text) ?: return null
        if (ends.size < 2) return null
        val chapter = chapterOf(ends[0], book)
        if (chapter < 0 || chapterOf(ends[1], book) != chapter) return null
        return toPlace(ends[0], chapter, dom) to toPlace(ends[1], chapter, dom)
    }

    /** A page of a PDF or a comic as a CFI: `epubcfi(/6/N)` with N = (page + 1) × 2, as the old app saved them. */
    fun forPage(page: Int): String = "epubcfi(/6/${(page + 1) * 2})"

    /** The page of a PDF or comic CFI, or -1. */
    fun pageOf(text: String): Int {
        val open = text.indexOf("/6/")
        if (!text.startsWith("epubcfi(") || open < 0) return -1
        var i = open + 3
        var n = 0
        while (i < text.length && text[i].isDigit()) { n = n * 10 + (text[i] - '0'); i++ }
        return if (n >= 2 && n % 2 == 0) n / 2 - 1 else -1
    }

    // ---- reading ----

    /** A CFI's start, and its end when it is a range. Null when the text is not a CFI. */
    private fun ends(text: String): Array<Path>? {
        val t = text.trim()
        if (!t.startsWith("epubcfi(")) return null
        val end = t.lastIndexOf(')')
        if (end < 8) return null
        val parent = Half()
        var i = parent.read(t, 8, end)
        if (parent.spine.isEmpty()) return null
        if (i >= end || t[i] != ',') return arrayOf(parent.path())
        val start = parent.copy()
        i = start.read(t, i + 1, end)
        if (i >= end || t[i] != ',') return arrayOf(start.path())
        val last = parent.copy()
        last.read(t, i + 1, end)
        return arrayOf(start.path(), last.path())
    }

    /** A path as it is read: the steps so far on each side of the `!`, and the offset. */
    private class Half {
        val spine = ArrayList<Step>(4)
        val inner = ArrayList<Step>(12)
        var redirected = false
        var offset = -1

        fun copy(): Half = Half().also { it.spine.addAll(spine); it.inner.addAll(inner); it.redirected = redirected }
        fun path(): Path = Path(spine, inner, offset)

        /** Reads steps, a `!` and an offset from `from` up to a `,` or `end`; returns where it stopped. What it cannot read ends the part. */
        fun read(t: String, from: Int, end: Int): Int {
            var i = from
            var done = false // after an offset, a second `!` or anything unreadable: the rest of this part is skipped
            while (i < end && t[i] != ',') {
                if (done) { i = skipAssertion(t, i, end); continue }
                when (t[i]) {
                    '/' -> {
                        val numberEnd = digits(t, i + 1, end)
                        if (numberEnd == i + 1 || offset >= 0) { done = true; continue }
                        val n = number(t, i + 1, numberEnd)
                        var id: String? = null
                        i = numberEnd
                        if (i < end && t[i] == '[') {
                            val close = assertionEnd(t, i + 1, end)
                            id = idOf(t, i + 1, close)
                            i = minOf(close + 1, end)
                        }
                        (if (redirected) inner else spine).add(Step(n, id))
                    }
                    '!' -> if (redirected || offset >= 0) done = true else { redirected = true; i++ }
                    ':' -> {
                        val numberEnd = digits(t, i + 1, end)
                        if (numberEnd == i + 1) { done = true; continue }
                        offset = number(t, i + 1, numberEnd)
                        i = numberEnd
                    }
                    else -> done = true // `~` and `@` (time and spatial offsets), a text assertion, or something that is not a CFI
                }
            }
            return i
        }
    }

    private fun digits(t: String, from: Int, end: Int): Int {
        var i = from
        while (i < end && t[i] in '0'..'9') i++
        return i
    }

    private fun number(t: String, from: Int, to: Int): Int {
        var n = 0L
        for (i in from until to) { n = n * 10 + (t[i] - '0'); if (n > Int.MAX_VALUE) return Int.MAX_VALUE }
        return n.toInt()
    }

    /** Past a bracketed assertion that starts at `i`, or past one char. */
    private fun skipAssertion(t: String, i: Int, end: Int): Int = if (t[i] == '[') minOf(assertionEnd(t, i + 1, end) + 1, end) else i + 1

    /** The index of the `]` that closes an assertion opened just before `from` (a `^` escapes the char after it), or `end`. */
    private fun assertionEnd(t: String, from: Int, end: Int): Int {
        var i = from
        while (i < end) {
            when (t[i]) {
                '^' -> i += 2
                ']' -> return i
                else -> i++
            }
        }
        return end
    }

    /** An id assertion's id: the text up to its first parameter, unescaped. */
    private fun idOf(t: String, from: Int, to: Int): String? {
        val out = StringBuilder(to - from)
        var i = from
        while (i < to) {
            val c = t[i]
            if (c == '^' && i + 1 < to) { out.append(t[i + 1]); i += 2; continue }
            if (c == ';' || c == ',') break
            out.append(c)
            i++
        }
        return if (out.isEmpty()) null else out.toString()
    }

    // ---- the tree ----

    /** The document's root element (`html`), or 0. */
    private fun rootOf(dom: Dom): Int {
        var c = dom.first[0]
        while (c != 0 && !dom.isElement(c)) c = dom.next[c]
        return c
    }

    /** The m-th child element of `parent`, from 1, or -1. */
    private fun childElement(dom: Dom, parent: Int, m: Int): Int {
        var seen = 0
        var c = dom.first[parent]
        while (c != 0) {
            if (dom.isElement(c) && ++seen == m) return c
            c = dom.next[c]
        }
        return -1
    }

    private fun lastChildElement(dom: Dom, parent: Int): Int {
        var c = dom.last[parent]
        while (c != 0 && !dom.isElement(c)) c = dom.prev[c]
        return c
    }

    private fun hasId(dom: Dom, node: Int, id: String): Boolean {
        val i = dom.idOf[node]
        return i >= 0 && dom.names.text(i) == id
    }

    /** The node that follows everything under `node`, in document order; the tree's size when nothing does. */
    private fun after(dom: Dom, node: Int): Int {
        var n = node
        while (n != 0 && dom.next[n] == 0) n = dom.parent[n]
        return if (n == 0) dom.size else dom.next[n]
    }

    /** The place `offset` chars into the run of text after `parent`'s m-th child element (0: before the first). */
    private fun chunkPlace(dom: Dom, chapter: Int, parent: Int, m: Int, offset: Int): Place {
        var c: Int
        if (m == 0) c = dom.first[parent]
        else {
            val element = childElement(dom, parent, m).let { if (it > 0) it else lastChildElement(dom, parent) }
            c = if (element > 0) dom.next[element] else dom.first[parent]
        }
        if (c == 0 || dom.isElement(c)) return Place(chapter, if (c != 0) c else after(dom, parent), 0)
        var left = offset
        while (true) {
            val length = browserLength(dom, c)
            val following = dom.next[c]
            if (left < length || following == 0 || dom.isElement(following)) return Place(chapter, c, treeOffset(dom, c, minOf(left, length)))
            left -= length
            c = following
        }
    }

    // ---- writing ----

    /** One step of a place's path, and whether it lies after the `!`. */
    private class Written(@JvmField val index: Int, @JvmField val id: String?, @JvmField val inner: Boolean)

    /** Every step from the package to the place: the chapter's own, then those inside it. */
    private fun stepsOf(place: Place, book: TextBook, dom: Dom): List<Written> {
        val chapter = book.spineStep(place.chapter)
        val up = ArrayList<Written>(12)
        var node = place.node
        if (node > 0 && node < dom.size) {
            if (dom.isText(node)) {
                var elements = 0
                var c = dom.first[dom.parent[node]]
                while (c != node && c != 0) { if (dom.isElement(c)) elements++; c = dom.next[c] }
                up.add(Written(elements * 2 + 1, null, true))
                node = dom.parent[node]
            }
            while (node > 0 && dom.parent[node] != 0) {
                var elements = 1
                var c = dom.prev[node]
                while (c != 0) { if (dom.isElement(c)) elements++; c = dom.prev[c] }
                up.add(Written(elements * 2, dom.idOf[node].let { if (it >= 0) dom.names.text(it) else null }, true))
                node = dom.parent[node]
            }
        }
        val all = ArrayList<Written>(up.size + 2)
        all.add(Written(6, null, false))
        all.add(Written(chapter.index, chapter.id, false))
        for (i in up.indices.reversed()) all.add(up[i])
        return all
    }

    /** A place's offset into its run of text, as a browser counts it, or -1 for a place on an element. */
    private fun offsetOf(place: Place, dom: Dom): Int {
        val node = place.node
        if (node <= 0 || node >= dom.size || !dom.isText(node)) return -1
        var before = 0
        var c = dom.prev[node]
        while (c != 0 && dom.isText(c)) { before += browserLength(dom, c); c = dom.prev[c] }
        return before + browserOffset(dom, node, place.offset.coerceIn(0, dom.a1[node] - dom.a0[node]))
    }

    /** Writes steps[from, to), the `!` before the first inner one unless `afterInner`, and the offset when `to` is the end. */
    private fun write(out: StringBuilder, steps: List<Written>, from: Int, to: Int, offset: Int, afterInner: Boolean = false) {
        var inner = afterInner
        for (i in from until to) {
            val s = steps[i]
            if (s.inner && !inner) { out.append('!'); inner = true }
            out.append('/').append(s.index)
            if (s.id != null) { out.append('['); escape(s.id, out); out.append(']') }
        }
        if (to == steps.size && offset >= 0) out.append(':').append(offset)
    }

    private fun escape(text: String, out: StringBuilder) {
        for (c in text) {
            if (c == '^' || c == '[' || c == ']' || c == '(' || c == ')' || c == ',' || c == ';' || c == '=') out.append('^')
            out.append(c)
        }
    }

    // ---- counting chars as a browser does ----

    /** Whether the char at `i` of a text node is the CR of a CR LF, which a browser's tree does not have. */
    private fun dropped(dom: Dom, node: Int, i: Int): Boolean = dom.chars[i] == '\r' && i + 1 < dom.a1[node] && dom.chars[i + 1] == '\n'

    private fun browserLength(dom: Dom, node: Int): Int = browserOffset(dom, node, dom.a1[node] - dom.a0[node])

    /** Chars `k` chars into a text node of the tree, as a browser counts them. */
    private fun browserOffset(dom: Dom, node: Int, k: Int): Int {
        val a0 = dom.a0[node]
        var n = k
        for (i in a0 until a0 + k) if (dropped(dom, node, i)) n--
        return n
    }

    /** The inverse: a browser's offset `b` into a text node, as an offset into the tree's chars (before a CR LF, never inside it). */
    private fun treeOffset(dom: Dom, node: Int, b: Int): Int {
        val a0 = dom.a0[node]
        val a1 = dom.a1[node]
        var counted = 0
        var i = a0
        while (i < a1 && counted < b) {
            if (!dropped(dom, node, i)) counted++
            i++
        }
        return i - a0
    }
}
