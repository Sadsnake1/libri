package libri.app.screens.reader

import android.content.ActivityNotFoundException
import android.content.Intent
import libri.app.kit.Strings
import libri.app.platform.ShareProvider
import libri.app.shell.MainActivity
import libri.core.model.BookRecord
import libri.core.model.Highlight
import libri.core.reader.ExportedHighlight
import libri.core.reader.exportFileName
import libri.core.reader.highlightsMarkdown
import java.io.File

/** A book's highlights shared all at once as Markdown: its words, or a file where they are too many for one message. */
internal object HighlightsShare {
    /** Android refuses about 1 MB of everything on its way between apps, two bytes a letter, and closes the app that sends it. */
    private const val MOST_LETTERS = 100_000

    fun open(host: MainActivity, book: BookRecord, highlights: List<Highlight>) {
        val list = highlights.map { ExportedHighlight(it.text, it.chapter, it.fraction, it.created) }
        if (list.isEmpty()) return
        val markdown = highlightsMarkdown(book.title, book.author, list, System.currentTimeMillis())
        if (markdown.length > MOST_LETTERS) {
            val file = File(ShareProvider.folder(host), exportFileName(book.title, "highlights").trimStart('.'))
            host.app.threads.importing({ runCatching { file.parentFile?.mkdirs(); file.writeText(markdown) } }) { written ->
                if (written.isSuccess) host.app.platform.files.share(listOf(file), ShareProvider.typeOf(file.name)) else host.toast(Strings.Marks.NO_SHARE)
            }
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, exportFileName(book.title, "highlights").removeSuffix(".md"))
            .putExtra(Intent.EXTRA_TEXT, markdown)
        try {
            host.startActivity(Intent.createChooser(send, null))
        } catch (e: ActivityNotFoundException) {
            host.toast(Strings.Marks.NO_SHARE)
        }
    }
}
