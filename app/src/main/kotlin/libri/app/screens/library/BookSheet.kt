package libri.app.screens.library

import android.content.Context
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.screens.stats.FinishedParts
import libri.app.shell.App
import libri.app.shell.Sheet
import libri.core.library.dayWords
import libri.core.library.extOf
import libri.core.library.isFinished
import libri.core.library.itemBytes
import libri.core.library.kindTag
import libri.core.library.sizeLabel
import libri.core.library.sortable
import libri.core.model.BookRecord
import libri.core.stats.itemsForKeys

/** A long press on a book: its facts, marking it finished or not, and taking it off the shelf (its file stays). */
class BookSheet(private val screen: LibraryScreen, private val book: BookRecord) : Sheet() {
    override fun create(context: Context): View {
        val app = context.applicationContext as App
        val panel = SheetPanel(context, book.title, host.bottomInset())
        panel.facts(book.author, listOfNotNull(
            kindTag(extOf(book.file.name).ifEmpty { book.format }).text,
            itemBytes(book)?.let { sizeLabel(it) },
            Strings.Common.added(dayWords(book.added)),
        ))
        val finished = isFinished(sortable(book))
        panel.action(if (finished) Strings.Book.NOT_FINISHED else Strings.Book.FINISHED, Icon.Done) {
            host.sheets.close()
            app.threads.load({
                app.library.setFinished(book.id, !finished)
                // Finished with no review yet: the Rate sheet comes.
                val fresh = app.library.book(book.id)
                if (!finished && fresh != null && fresh.review == null) itemsForKeys(listOf(fresh), emptyList(), listOf("book:${book.id}")).firstOrNull() else null
            }) { item ->
                screen.shelf.reload()
                if (item != null) FinishedParts.rate(host, item) { screen.shelf.reload() }
            }
        }
        panel.action(Strings.Book.REMOVE, Icon.Trash) {
            host.sheets.close()
            screen.removeLater(listOf(book), emptyList())
        }
        return panel
    }
}
