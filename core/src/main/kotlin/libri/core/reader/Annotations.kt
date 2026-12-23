package libri.core.reader

import libri.core.model.Bookmark
import libri.core.model.Highlight
import libri.core.platform.Storage
import libri.core.util.Hash
import libri.engine.place.Cfi
import java.util.Arrays

/*
 * Bookmarks and highlights of a book, kept in the `bookmarks` and `highlights` stores under `<bookId>:<id>`. Their
 * fields must stay as they are: older libraries and backups store them so.
 */

/** A highlight's color, stored by name. */
object HighlightColor {
    const val YELLOW = "yellow"
    const val PINK = "pink"
    const val GREEN = "green"
}

/** The green is a cool mint, far from the yellow in hue: a yellowish green runs together with the yellow on dark pages. */
val HIGHLIGHT_COLORS: List<String> = listOf(HighlightColor.YELLOW, HighlightColor.PINK, HighlightColor.GREEN)

/** Drawn translucently over the text. */
val HIGHLIGHT_CSS: Map<String, String> = linkedMapOf(
    HighlightColor.YELLOW to "#FFE04A",
    HighlightColor.PINK to "#FF9EC0",
    HighlightColor.GREEN to "#6FD6A8",
)

/** The line under a highlight with E-ink on by day: on a gray panel the three colors are near grays, and it tells them. */
enum class HighlightLine { SOLID, DASHED, DOTTED }

/** Solid for yellow, dashed for pink, dotted for green; a color not offered is drawn as yellow is. */
fun highlightLine(color: String): HighlightLine = when (color) {
    HighlightColor.PINK -> HighlightLine.DASHED
    HighlightColor.GREEN -> HighlightLine.DOTTED
    else -> HighlightLine.SOLID
}

private fun stringOrEmpty(value: Any?): String = value as? String ?: ""

private fun numberOrZero(value: Any?): Double = (value as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0

/** A stored color; one that is not offered reads as the nearest: blue as green, any other as yellow. */
private fun parseColor(value: Any?): String =
    HIGHLIGHT_COLORS.find { it == value } ?: if (value == "blue") HighlightColor.GREEN else HighlightColor.YELLOW

fun parseBookmark(value: Any?): Bookmark? {
    val v = value as? Map<*, *> ?: return null
    val id = v["id"] as? String ?: return null
    val cfi = v["cfi"] as? String ?: return null
    return Bookmark(
        id = id,
        cfi = cfi,
        fraction = numberOrZero(v["fraction"]),
        chapter = stringOrEmpty(v["chapter"]),
        excerpt = stringOrEmpty(v["excerpt"]),
        created = numberOrZero(v["created"]).toLong(),
    )
}

fun parseHighlight(value: Any?): Highlight? {
    val v = value as? Map<*, *> ?: return null
    val id = v["id"] as? String ?: return null
    val cfi = v["cfi"] as? String ?: return null
    return Highlight(
        id = id,
        cfi = cfi,
        text = stringOrEmpty(v["text"]),
        color = parseColor(v["color"]),
        chapter = stringOrEmpty(v["chapter"]),
        fraction = numberOrZero(v["fraction"]),
        created = numberOrZero(v["created"]).toLong(),
    )
}

fun bookmarkFields(b: Bookmark): Map<String, Any?> = linkedMapOf(
    "cfi" to b.cfi, "fraction" to b.fraction, "chapter" to b.chapter, "excerpt" to b.excerpt, "created" to b.created, "id" to b.id,
)

fun highlightFields(h: Highlight): Map<String, Any?> = linkedMapOf(
    "cfi" to h.cfi, "text" to h.text, "color" to h.color, "chapter" to h.chapter, "fraction" to h.fraction, "created" to h.created, "id" to h.id,
)

/** By place in the book, then by when they were made. */
private fun byPosition(aFraction: Double, aCreated: Long, bFraction: Double, bCreated: Long): Int {
    val d = aFraction - bFraction
    return if (d != 0.0) (if (d < 0) -1 else 1) else aCreated.compareTo(bCreated)
}

/**
 * A highlight's place in the order of the text: the steps and offset of its CFI, or a PDF page and where on it the words
 * begin, from the top. Null when it cannot be read.
 */
private fun orderOf(cfi: String): IntArray? {
    val page = PdfMark.pageOf(cfi)
    if (page >= 0) {
        val box = PdfMark.boxesOf(cfi)
        return if (box.isEmpty()) intArrayOf(page) else intArrayOf(page, (box[1] * 10000).toInt(), (box[0] * 10000).toInt())
    }
    val path = Cfi.parse(cfi) ?: return null
    return IntArray(path.spine.size + path.inner.size + 1) { i ->
        if (i < path.spine.size) path.spine[i].index else if (i < path.spine.size + path.inner.size) path.inner[i - path.spine.size].index else maxOf(0, path.offset)
    }
}

/**
 * In the order of the text. The number each is kept with is its page's, the same for all of a page; it orders them only
 * where a place cannot be read.
 */
private fun inOrder(all: List<Highlight>): List<Highlight> {
    val at = HashMap<String, IntArray>()
    for (h in all) at[h.id] = orderOf(h.cfi) ?: return all.sortedWith { a, b -> byPosition(a.fraction, a.created, b.fraction, b.created) }
    return all.sortedWith { a, b -> Arrays.compare(at[a.id], at[b.id]).let { if (it != 0) it else a.created.compareTo(b.created) } }
}

/** The same place always gives the same id. */
fun annotationId(cfi: String): String = Hash.of(cfi)

/** Bookmarks and highlights of one book. Its calls block: make them off the main thread. */
class Annotations(private val storage: Storage, private val bookId: String) {
    private fun key(id: String): String = "$bookId:$id"

    fun bookmarks(): List<Bookmark> =
        storage.all(Storage.BOOKMARKS, key("")).mapNotNull(::parseBookmark)
            .sortedWith { a, b -> byPosition(a.fraction, a.created, b.fraction, b.created) }

    fun highlights(): List<Highlight> =
        inOrder(storage.all(Storage.HIGHLIGHTS, key("")).mapNotNull(::parseHighlight))

    fun addBookmark(cfi: String, fraction: Double, chapter: String, excerpt: String, created: Long): Bookmark {
        val bookmark = Bookmark(annotationId(cfi), cfi, fraction, chapter, excerpt, created)
        storage.put(Storage.BOOKMARKS, key(bookmark.id), bookmarkFields(bookmark))
        return bookmark
    }

    fun removeBookmark(id: String) {
        storage.delete(Storage.BOOKMARKS, key(id))
    }

    /** A new highlight (its id from its place), or, given the id of one made before, that one changed. */
    fun saveHighlight(cfi: String, text: String, color: String, chapter: String, fraction: Double, created: Long, id: String? = null): Highlight {
        val highlight = Highlight(id ?: annotationId(cfi), cfi, text, color, chapter, fraction, created)
        storage.put(Storage.HIGHLIGHTS, key(highlight.id), highlightFields(highlight))
        return highlight
    }

    fun removeHighlight(id: String) {
        storage.delete(Storage.HIGHLIGHTS, key(id))
    }
}

/** The bookmark whose fraction lies in the page's [start, end), give or take rounding. */
fun bookmarkOnPage(bookmarks: List<Bookmark>, start: Double, end: Double): Bookmark? {
    val tolerance = 1e-6
    return bookmarks.find { it.fraction >= start - tolerance && it.fraction < maxOf(end, start + tolerance) }
}
