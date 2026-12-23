package libri.app.audio

import libri.app.shell.App
import libri.core.model.BookRecord
import libri.core.sync.SyncCancelled
import libri.core.sync.beads.BeadText
import libri.core.sync.beads.Letters

/**
 * A book's text for a pairing by the sound: its beads by its language's letters, and how many sentences and characters each
 * section has. `page`: the sentence the page last read begins in, -1 when none was.
 */
class BookText(val language: String, val beads: BeadText, val counts: List<Int>, val chars: List<Int>, val page: Int = -1) {
    companion object {
        /** Null when the book cannot be read. */
        fun read(app: App, book: BookRecord, stop: () -> Boolean): BookText? = SyncBook.open(app, book)?.use { t ->
            val language = languageOf(t.language.ifEmpty { book.language })
            val sections = (0 until t.sections).map { if (stop()) throw SyncCancelled(); t.section(it) }
            val beads = BeadText(sections.flatMap { it.sentences }, Letters.of(language))
            val counts = sections.map { it.sentences.size }
            val page = app.sync.stored { app.library.savedPosition(book.id) }?.let { t.placeOf(it.cfi) }?.let { p ->
                val k = sections[p.chapter].starts.indexOfLast { it <= p }
                (counts.take(p.chapter).sum() + maxOf(0, k)).takeIf { it < beads.starts.size - 1 }
            }
            BookText(language, beads, counts, sections.map { it.chars }, page ?: -1)
        }
    }
}
