package libri.engine.book

import libri.engine.io.Paths
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** Links in a chapter's tree: which one holds a node, and where one leads. */
internal object Links {
    /** The link (an `<a>` with an `href`) that holds a node: the node itself or an element around it; -1 when none does. */
    fun linkOf(dom: Dom, node: Int): Int {
        var n = node
        while (n > 0 && n < dom.size) {
            if (dom.isElement(n) && dom.tag[n] == Name.A && dom.attr(n, Name.HREF) >= 0) return n
            n = dom.parent[n]
        }
        return -1
    }

    /** Whether a link leaves the book: it names a scheme (`https:`, `mailto:`…). Everything else is a path inside the book. */
    fun leavesBook(href: String): Boolean {
        val t = href.trim()
        if (t.isEmpty() || !t[0].isLetter()) return false
        for (i in 1 until t.length) {
            val c = t[i]
            if (c == ':') return true
            if (!(c.isLetterOrDigit() || c == '+' || c == '-' || c == '.')) return false
        }
        return false
    }

    /** Where a link inside the book leads from `chapter`: a chapter (-1 when none of the book's) and the id after its `#`, or null. */
    fun target(book: TextBook, chapter: Int, href: String): Target {
        val t = href.trim()
        val hash = t.indexOf('#')
        val path = if (hash >= 0) t.substring(0, hash) else t
        val fragment = if (hash >= 0) Paths.percentDecode(t.substring(hash + 1)).ifEmpty { null } else null
        val to = if (path.isEmpty()) chapter else book.chapterOf(Paths.resolve(book.chapterPath(chapter), path))
        return Target(to, fragment)
    }

    class Target(@JvmField val chapter: Int, @JvmField val fragment: String?)
}
