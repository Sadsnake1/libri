package libri.engine.book

import libri.engine.io.BookError
import libri.engine.io.Paths
import libri.engine.xml.Dom
import libri.engine.xml.Name

/** A picture in a book: its chapter and element (a node a display list names), its file inside the book and its alt text. */
class BookPicture(@JvmField val chapter: Int, @JvmField val node: Int, @JvmField val path: String, @JvmField val alt: String)

/**
 * The book's pictures in reading order: every `img` and SVG `image`, less glyphs (under [TINY] both ways) and ornaments
 * (a file used more than [ORNAMENT_USES] times). It reads the chapters with names of its own, so it may run beside the
 * reading thread.
 */
object BookPictures {
    const val MAX_PICTURES = 300
    const val ORNAMENT_USES = 3
    /** Width and height, in the book's own attributes, under which a picture is a glyph or a bullet. */
    const val TINY = 40f

    fun find(book: TextBook, limit: Int = MAX_PICTURES): List<BookPicture> {
        val names = Name.interner()
        val found = ArrayList<BookPicture>()
        val uses = HashMap<String, Int>()
        for (c in 0 until book.chapterCount) {
            val dom = try { book.chapterTree(c, names) } catch (e: BookError) { continue } catch (e: RuntimeException) { continue }
            val chapterPath = book.chapterPath(c)
            for (node in 1 until dom.size) {
                if (!dom.isElement(node)) continue
                val tag = dom.tag[node]
                if (tag != Name.IMG && tag != Name.IMAGE) continue
                if (tiny(dom, node)) continue
                val href = dom.attrText(node, Name.SRC) ?: dom.attrText(node, Name.XLINK_HREF) ?: dom.attrText(node, Name.HREF) ?: continue
                if (href.startsWith("data:")) continue
                val path = Paths.resolve(chapterPath, href)
                uses[path] = (uses[path] ?: 0) + 1
                found += BookPicture(c, node, path, (dom.attrText(node, Name.ALT) ?: "").trim())
            }
        }
        return found.filter { (uses[it.path] ?: 0) <= ORNAMENT_USES }.take(limit)
    }

    private fun tiny(dom: Dom, node: Int): Boolean {
        val w = dom.attrText(node, Name.WIDTH)?.trim()?.removeSuffix("px")?.toFloatOrNull() ?: return false
        val h = dom.attrText(node, Name.HEIGHT)?.trim()?.removeSuffix("px")?.toFloatOrNull() ?: return false
        return w < TINY && h < TINY
    }
}
