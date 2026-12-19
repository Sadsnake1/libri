package libri.core.library

import libri.core.util.JS_SPACE
import libri.core.util.JS_SPACE_RUN
import java.text.Normalizer

/*
 * Another file of a book already on the shelf (another format, another folder). Before adding, only the file name is
 * known: one that is a shelf book's title (alone or with its author) or file name is a likely copy. After adding, the
 * title and author read from the file are matched. The patterns spell out \s and ASCII case so every Java matches alike.
 */

class ShelfBook(val id: String, val title: String, val author: String, val fileName: String)

private val MARKS = Regex("[\\u0300-\\u036f]")
private val LEADING_ARTICLE = Regex("^$JS_SPACE*(the|a|an)$JS_SPACE+")
private val NOT_LETTERS = Regex("[^a-z0-9]+")
private val EXTENSIONS = Regex("(\\.([kK][eE][pP][uU][bB]|[fF][bB]2))?\\.[a-zA-Z0-9]{2,5}\\z")
private val SEPARATORS = Regex("[_.-]+")
private val SUBTITLE = Regex("[:;(\\[]|$JS_SPACE[-–—]$JS_SPACE")

/** Letters and digits only, lower case, accents off, a leading "the", "a" or "an" dropped. */
fun plainWords(text: String): String =
    MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFKD), "")
        .lowercase()
        .replaceFirst(LEADING_ARTICLE, "")
        .replace(NOT_LETTERS, "")

/** A file's name in plain words, without its extension(s) (".kepub.epub", ".fb2.zip"). */
private fun plainFileName(name: String): String = plainWords(name.replaceFirst(EXTENSIONS, "").replace(SEPARATORS, " "))

private fun plainSurname(author: String): String = plainWords(author.trim().split(JS_SPACE_RUN).last())

/** Title before its subtitle and the author's last name, so two files of one book match despite a subtitle or middle name. */
fun bookKey(title: String, author: String): String {
    val mainTitle = plainWords(title.split(SUBTITLE)[0])
    return if (mainTitle.length >= 3) "$mainTitle|${plainSurname(author)}" else ""
}

/** The shelf book a file named `fileName` is likely another copy of, or null. Short titles (under 4) never match. */
fun likelyCopy(fileName: String, shelf: List<ShelfBook>): ShelfBook? {
    val name = plainFileName(fileName)
    if (name.length < 4) return null
    for (book in shelf) {
        if (book.fileName == fileName) continue
        val title = plainWords(book.title)
        if (title.length < 4) continue
        val author = plainWords(book.author)
        val surname = plainSurname(book.author)
        val likelyNames = ArrayList<String>()
        likelyNames.add(title)
        if (author.isNotEmpty()) likelyNames.addAll(listOf(author + title, title + author))
        if (surname.isNotEmpty() && surname != author) likelyNames.addAll(listOf(surname + title, title + surname))
        if (name in likelyNames || plainFileName(book.fileName) == name) return book
    }
    return null
}
