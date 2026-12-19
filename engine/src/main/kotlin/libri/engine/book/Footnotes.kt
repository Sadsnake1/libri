package libri.engine.book

import libri.engine.place.TreeText
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** Notes a link's mark points to (footnotes, endnotes, glossary and bibliography entries), told apart from other links. */
internal object Footnotes {
    private val REF_TYPES = setOf("noteref", "biblioref", "glossref")
    private val REF_ROLES = setOf("doc-noteref", "doc-biblioref", "doc-glossref")

    /** A note's mark written plainly: 1, 12a, [3], (4), *, †, ‡, §, iv (books that do not raise their marks). */
    private val MARK = Regex("^\\s*[\\[(]?\\s*(?:\\d{1,4}[a-z]?|[*†‡§¶#]{1,3}|[ivxlc]{1,6})\\s*[\\])]?\\s*$", RegexOption.IGNORE_CASE)

    /** A link back to the text, written as an arrow. */
    private val BACK = Regex("^\\s*[↩↑^][︎️]?\\s*$")

    /** The most of a note a card is given. */
    private const val LIMIT = 10_000

    /**
     * Whether link `a` is a note's mark: marked as one (EPUB 3 type or ARIA role), else, unless a link back, raised
     * (`raised`: set above the line; or in or around a `<sup>`), else a plain mark ([MARK]) pointing to a spot in the book.
     */
    fun isNoteRef(dom: Dom, a: Int, raised: Boolean): Boolean {
        val role = dom.names.find("role")
        if (hasToken(dom, a, Name.EPUB_TYPE, REF_TYPES) || hasToken(dom, a, role, REF_ROLES)) return true
        if (isBacklink(dom, a, role)) return false
        if (raised || dom.tag[dom.parent[a]] == Name.SUP) return true
        var only = -1
        var elements = 0
        var c = dom.first[a]
        while (c != 0) { if (dom.isElement(c)) { elements++; only = c }; c = dom.next[c] }
        if (elements == 1 && dom.tag[only] == Name.SUP) return true
        val href = dom.attrText(a, Name.HREF) ?: return false
        return href.contains('#') && MARK.matches(dom.textOf(a))
    }

    /**
     * The note the element with a note's id stands in: the block around it, or the block after it when that holds only the
     * note's number. -1 when it is not a note: a heading, or nothing to read.
     */
    fun noteOf(dom: Dom, target: Int): Int {
        // An empty anchor before its note: the block after it, even inside a block of many notes.
        if (isInline(dom.tag[target]) && dom.textOf(target).isBlank()) return wordsAfter(dom, target)
        val note = around(dom, target)
        if (note <= 0) return -1
        if (MARK.matches(dom.textOf(note))) return wordsAfter(dom, note)
        return note
    }

    /** The block after `node` among its siblings, when it has more than a number and is no heading; else -1. */
    private fun wordsAfter(dom: Dom, node: Int): Int {
        var next = dom.next[node]
        while (next != 0 && !dom.isElement(next)) next = dom.next[next]
        if (next == 0 || isInline(dom.tag[next]) || dom.tag[next] in Name.H1..Name.H6) return -1
        val words = dom.textOf(next)
        return if (words.isBlank() || MARK.matches(words)) -1 else next
    }

    /** The block around a note's target; -1 when it is no note. */
    private fun around(dom: Dom, target: Int): Int {
        var node = target
        while (isInline(dom.tag[node]) && dom.parent[node] > 0 && dom.tag[dom.parent[node]] != Name.BODY) node = dom.parent[node]
        val note = if (dom.tag[node] == Name.BODY || isInline(dom.tag[node])) {
            var next = dom.next[target]
            while (next != 0 && !dom.isElement(next)) next = dom.next[next]
            if (next != 0 && !isInline(dom.tag[next])) next else -1
        } else node
        if (note <= 0 || dom.tag[note] in Name.H1..Name.H6) return -1
        return note
    }

    /** A note's words as plain text, a line for each of its paragraphs; links back to the text are left out. */
    fun text(dom: Dom, note: Int): String {
        val role = dom.names.find("role")
        return TreeText.of(dom, note, LIMIT) { it != note && dom.tag[it] == Name.A && (isBacklink(dom, it, role) || BACK.matches(dom.textOf(it))) }
    }

    private fun isBacklink(dom: Dom, a: Int, role: Int): Boolean =
        hasToken(dom, a, Name.EPUB_TYPE, setOf("backlink")) || hasToken(dom, a, role, setOf("doc-backlink"))

    private fun isInline(tag: Int): Boolean =
        tag == Name.A || tag == Name.SPAN || tag == Name.SUP || tag == Name.SUB || tag == Name.EM || tag == Name.STRONG ||
            tag == Name.I || tag == Name.B || tag == Name.SMALL || tag == Name.BIG

    /** Whether attribute `name` of an element holds one of `tokens` among its words (any case). */
    internal fun hasToken(dom: Dom, node: Int, name: Int, tokens: Set<String>): Boolean {
        if (name < 0) return false
        val i = dom.attr(node, name)
        if (i < 0) return false
        var k = dom.attrV0[i]
        val end = dom.attrV1[i]
        while (k < end) {
            while (k < end && dom.chars[k] <= ' ') k++
            val from = k
            while (k < end && dom.chars[k] > ' ') k++
            if (k > from && String(dom.chars, from, k - from).lowercase() in tokens) return true
        }
        return false
    }
}

/** A link the reader takes for a note's mark, and where it leads: a chapter (-1 for none of the book's) and the id after its `#`. */
class NoteMark(@JvmField val node: Int, @JvmField val chapter: Int, @JvmField val id: String?)

/**
 * The note marks of chapter `chapter`'s tree, by the reader's own rule ([Footnotes.isNoteRef]), for `desk sweep`: a mark
 * set above the line by its style alone is not seen here, as a tree holds no styles.
 */
fun TextBook.noteMarks(chapter: Int, dom: Dom): List<NoteMark> {
    val out = ArrayList<NoteMark>()
    for (a in 1 until dom.size) {
        if (!dom.isElement(a) || dom.tag[a] != Name.A) continue
        val href = dom.attrText(a, Name.HREF) ?: continue
        if (Links.leavesBook(href) || !Footnotes.isNoteRef(dom, a, false)) continue
        val to = Links.target(this, chapter, href)
        out.add(NoteMark(a, to.chapter, to.fragment))
    }
    return out
}
