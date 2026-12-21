package libri.app.screens.library

import android.content.Context
import android.view.View
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.shell.Sheet
import libri.core.library.dayWords
import libri.core.library.extOf
import libri.core.library.itemBytes
import libri.core.library.kindTag
import libri.core.library.sizeLabel
import libri.core.model.BookRecord

/** A book's facts, from the shelf's selection or a long press in search. What can be done with it is the selection's bar. */
class BookSheet(private val book: BookRecord) : Sheet() {
    override fun create(context: Context): View {
        val panel = SheetPanel(context, book.title, host.bottomInset())
        panel.facts(book.author, listOfNotNull(
            kindTag(extOf(book.file.name).ifEmpty { book.format }).text,
            itemBytes(book)?.let { sizeLabel(it) },
            Strings.Common.added(dayWords(book.added)),
        ))
        return panel
    }
}
