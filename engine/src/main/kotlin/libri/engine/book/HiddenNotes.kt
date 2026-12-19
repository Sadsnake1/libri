package libri.engine.book

import libri.engine.io.Paths
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** Notes a book's own CSS hides, laid out all the same where they stand apart from their marks. */
object HiddenNotes {
    /** A note, or a block of them, by its EPUB 3 type or its ARIA role. */
    private val NOTE_TYPES = setOf("footnote", "endnote", "rearnote", "note", "footnotes", "endnotes", "rearnotes")
    private val NOTE_ROLES = setOf("doc-footnote", "doc-endnote", "doc-endnotes", "doc-note")

    /**
     * Whether a note the book's own CSS hides (display: none, for readers that show notes only in a popup) is laid out
     * all the same: one kept apart from its mark, in a notes section no link of which points at it, so "Go to the
     * note" lands on its words instead of a page of bare headings. A note hidden beside its mark (a link of its own
     * document points at it: a popup-only footnote) stays hidden. `pointedAt`: [fragments] of its document, read only
     * once `node` is known to be a note.
     */
    fun showHidden(dom: Dom, node: Int, pointedAt: Lazy<Set<String>>): Boolean {
        val role = dom.names.find("role")
        if (!isNote(dom, node, role)) return false
        // A note no link can reach (no id) stays a popup; a block of notes shows when it holds one apart from its mark.
        return apart(dom, node, pointedAt.value, role)
    }

    private fun isNote(dom: Dom, node: Int, role: Int): Boolean =
        Footnotes.hasToken(dom, node, Name.EPUB_TYPE, NOTE_TYPES) || Footnotes.hasToken(dom, node, role, NOTE_ROLES)

    /**
     * Whether `node`, or a note inside it, is a note with an id no link of its document points at. Only notes' ids count:
     * an id on a note's own paragraph or sentence (a back-link's, a Kobo span's) does not set a popup note apart.
     */
    private fun apart(dom: Dom, node: Int, pointedAt: Set<String>, role: Int): Boolean {
        if (isNote(dom, node, role)) dom.attrText(node, Name.ID)?.let { if (it !in pointedAt) return true }
        var c = dom.first[node]
        while (c != 0) {
            if (dom.isElement(c) && apart(dom, c, pointedAt, role)) return true
            c = dom.next[c]
        }
        return false
    }

    /**
     * The fragments (after '#') the links of the document at `path` point at inside it: a link with no file, or naming
     * this one. A back-link to another file whose fragment repeats a note's id does not count.
     */
    fun fragments(dom: Dom, path: String): Set<String> {
        val out = HashSet<String>()
        for (node in 1 until dom.size) {
            if (!dom.isElement(node) || dom.tag[node] != Name.A) continue
            val href = dom.attrText(node, Name.HREF) ?: continue
            val at = href.indexOf('#')
            if (at < 0 || at == href.length - 1) continue
            if (at > 0 && Paths.resolve(path, Paths.percentDecode(href.substring(0, at))) != path) continue
            out += href.substring(at + 1)
        }
        return out
    }
}
