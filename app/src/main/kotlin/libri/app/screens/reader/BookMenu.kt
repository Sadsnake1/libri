package libri.app.screens.reader

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import libri.app.kit.Icon
import libri.app.kit.Menu
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.screens.settings.SettingsScreen
import libri.app.screens.stats.FinishedParts
import libri.app.screens.stats.ShareScreen
import libri.app.screens.stats.ShareStart
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.core.library.dayWords
import libri.core.library.extOf
import libri.core.library.isFinished
import libri.core.library.itemBytes
import libri.core.library.kindTag
import libri.core.library.sizeLabel
import libri.core.library.sortable
import libri.core.model.BookRecord
import libri.core.stats.FinishedInclude
import libri.core.stats.FinishedPeriod
import libri.core.stats.itemsForKeys
import java.io.File

/**
 * The book's items in the reader's three-dots menu, after the reader's own. The book is read afresh first, so the menu
 * says what is true now. Main thread.
 */
internal object BookMenu {
    /** A menu asked for and not shown yet: a second tap waits for it rather than stacking two. */
    private var asking = false

    /**
     * `own` adds the reader's items first; `flush` saves the place before the book changes;
     * `passedOver` counts the chapters the reader cannot lay out.
     */
    fun show(host: MainActivity, anchor: View, bookId: String, flush: () -> Unit, passedOver: () -> Int = { 0 }, own: (Menu) -> Unit) {
        val app = host.app
        if (asking) return
        asking = true
        app.threads.load({ app.library.book(bookId) }, failed = { asking = false }) { book ->
            asking = false
            // The reader may have been left meanwhile: no menu over another screen.
            if (!anchor.isAttachedToWindow || anchor.windowToken == null) return@load
            val menu = Menu(anchor.context)
            own(menu)
            if (book != null) {
                val finished = isFinished(sortable(book))
                menu.item(Strings.Reader.BOOK_DETAILS, Icon.Info) { host.sheets.show(BookFacts(book, passedOver())) }
                menu.item(if (finished) Strings.Book.NOT_FINISHED else Strings.Book.FINISHED, if (finished) Icon.Undo else Icon.Check) { setFinished(host, book, !finished, flush) }
                menu.item(Strings.Reader.SHARE_COPY, Icon.Share) { shareCopy(host, book) }
                menu.item(Strings.Reader.SHARE_REVIEW, Icon.Star) { shareReview(host, book) }
            }
            menu.item(Strings.Settings.TITLE, Icon.Settings) { host.screens.push(SettingsScreen()) }
            menu.show(anchor)
        }
    }

    /** Finished with no review yet, the Rate sheet comes. */
    private fun setFinished(host: MainActivity, book: BookRecord, on: Boolean, flush: () -> Unit) {
        val app = host.app
        flush()
        app.threads.load({
            app.library.setFinished(book.id, on)
            val fresh = app.library.book(book.id)
            if (on && fresh != null && fresh.review == null) itemsForKeys(listOf(fresh), emptyList(), listOf("book:${book.id}")).firstOrNull() else null
        }) { item ->
            host.toast(if (on) Strings.Reader.MARKED_FINISHED else Strings.Reader.MARKED_UNFINISHED)
            if (item != null) FinishedParts.rate(host, item) {}
        }
    }

    internal fun shareCopy(host: MainActivity, book: BookRecord) {
        val uri = Uri.parse(book.file.uri)
        // A file:// URI cannot leave the app (FileUriExposedException): it goes through the share folder, as a copy.
        if (uri.scheme == "file") {
            val path = uri.path ?: return host.toast(Strings.Reader.NOT_SHARED)
            host.app.platform.files.share(listOf(File(path)), mimeOf(book.format))
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(mimeOf(book.format))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(book.title, uri)
        try {
            host.startActivity(Intent.createChooser(send, null))
        } catch (e: Exception) {
            host.toast(Strings.Reader.NOT_SHARED)
        }
    }

    /** The share screen on this book alone, finished or not. */
    private fun shareReview(host: MainActivity, book: BookRecord) {
        host.screens.push(ShareScreen(ShareStart(
            FinishedPeriod.YEAR, 0, FinishedInclude.BOTH, one = "book:${book.id}")))
    }

    private fun mimeOf(format: String): String = when (format) {
        "epub" -> "application/epub+zip"
        "pdf" -> "application/pdf"
        "fb2" -> "application/x-fictionbook+xml"
        "fbz" -> "application/x-zip-compressed-fb2"
        "cbz" -> "application/vnd.comicbook+zip"
        "mobi", "azw" -> "application/x-mobipocket-ebook"
        else -> "application/octet-stream"
    }

    private class BookFacts(private val book: BookRecord, private val passedOver: Int) : Sheet() {
        override fun create(context: Context): View {
            val panel = SheetPanel(context, book.title, host.bottomInset())
            val read = (book.progress.coerceIn(0.0, 1.0) * 100).toInt()
            panel.facts(book.author, listOfNotNull(
                kindTag(extOf(book.file.name).ifEmpty { book.format }).text,
                itemBytes(book)?.let { sizeLabel(it) },
                Strings.Common.added(dayWords(book.added)),
                Strings.Reader.readPercent(read),
            ), listOfNotNull(book.file.name, if (passedOver > 0) Strings.Reader.passedOver(passedOver) else null))
            return panel
        }
    }
}
