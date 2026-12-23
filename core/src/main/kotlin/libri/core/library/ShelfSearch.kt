package libri.core.library

import libri.engine.place.Fold

/**
 * A search of a shelf: every one of its words is in a title or an author, in any order, case and accents not counting
 * ("tara" finds "Țara", "dune herbert" finds both ways round). No words find everything. One thread.
 */
class ShelfSearch(words: String) {
    private val fold = Fold()
    private val parts = String(fold.query(words)).split(' ').filter { it.isNotEmpty() }

    fun finds(title: String, author: String): Boolean {
        val text = String(fold.query("$title $author"))
        return parts.all { it in text }
    }
}
