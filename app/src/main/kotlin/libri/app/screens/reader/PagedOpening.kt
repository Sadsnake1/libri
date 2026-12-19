package libri.app.screens.reader

import android.net.Uri
import android.os.ParcelFileDescriptor
import libri.app.kit.Confirm
import libri.app.kit.Strings
import libri.app.page.ComicPages
import libri.app.page.PdfPages
import libri.app.platform.PdfDoc
import libri.app.shell.said
import libri.core.reader.PageDirection
import libri.engine.book.ContentsEntry
import libri.engine.io.BookError
import libri.engine.io.ChannelSource
import libri.engine.io.Zip
import libri.engine.pages.Comic
import libri.engine.pages.PdfScans
import libri.engine.place.Cfi
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel

// Opening a PDF or a comic off the main thread, at its saved place.

internal fun PagedScreen.open() {
    app.threads.load({
        val r = runCatching { if (visiting) app.library.openVisitor(book) else app.library.open(book.id) }
        // Not opened: whether Android took back the file's permission, to ask for its folder again.
        r to (r.isFailure && !visiting && BookAccess.lost(app, book))
    }) { (result, lost) ->
        if (closed) { result.getOrNull()?.file?.close(); return@load }
        val got = result.getOrElse { e ->
            if (lost) { fail(null); BookAccess.ask(host, book) } else fail(said(e, Strings.Errors.MISSING))
            return@load
        }
        channel = got.file
        saved = got.position
        // Its opened time, for the shelf's order, off the opening's way.
        if (!visiting) { val id = book.id; app.threads.store { app.library.markOpened(id) } }
        if (isPdf) openPdf(got.file) else openComic(got.file)
    }
}

private fun PagedScreen.openComic(file: FileChannel) {
    val t = tiles
    val context = root.context
    app.threads.background {
        val made = runCatching {
            val s = ChannelSource(file)
            source = s
            val c = Comic(s, Zip(s))
            val start = comicStart(c)
            val cp = ComicPages(c, app.pictures, t, app.threads, context, app.made, book.fileKey)
            cp.readSizes(start)
            cp to start
        }
        app.threads.main {
            // Left while it opened: what was opened goes with it.
            if (closed) { made.getOrNull()?.first?.close(); app.threads.reading { try { source?.close() } catch (e: Exception) { /* the screen is gone either way */ } }; return@main }
            made.onSuccess { (cp, start) ->
                comic = cp
                ownDirection = if (cp.comic.rightToLeft) PageDirection.RTL else null
                val sizes = cp.comic.byteSizes()
                val total = sizes.sum().toDouble()
                var upTo = 0L
                shares = DoubleArray(sizes.size) { i -> upTo += sizes[i]; if (total > 0) upTo / total else (i + 1.0) / sizes.size }
                // A comic's contents are its pages, by name.
                contents = List(cp.pageCount) { i -> ContentsEntry(cp.comic.name(i), i, null, 0) }
                ready(cp, start)
            }.onFailure { e -> fail(errorWords(e)) }
        }
    }
}

private fun PagedScreen.openPdf(file: FileChannel) {
    val t = tiles
    val context = root.context
    // The renderer lives on the reading thread: every call to it is made there.
    app.threads.reading {
        val made = runCatching {
            val descriptor = descriptor(book.file.uri) ?: throw IOException(Strings.Errors.MISSING)
            val s = ChannelSource(file)
            source = s
            // Whatever the renderer throws (a locked PDF throws a SecurityException), the descriptor is closed.
            val d = try {
                PdfDoc(descriptor, s)
            } catch (e: Exception) {
                // A failing close must not replace the reason thrown below.
                runCatching { descriptor.close() }
                throw if (e is SecurityException) BookError(BookError.Kind.Locked, "asks for a password") else BookError(BookError.Kind.Damaged, "the renderer cannot read it")
            }
            doc = d
            if (d.locked) throw BookError(BookError.Kind.Locked, "asks for a password")
            val n = d.pageCount
            if (n <= 0) throw BookError(BookError.Kind.Damaged, "no pages")
            val scans = PdfScans(s)
            val start = pdfStart(n)
            val pp = PdfPages(d, scans, s, app.pictures, t, app.threads, context, app.made, book.fileKey, n)
            pp.readSizes(start)
            OpenedPdf(pp, start, d, s)
        }
        app.threads.main {
            // Left while it opened: the renderer and the file are closed by onDestroy's task, queued after this one.
            if (closed) { made.getOrNull()?.pages?.close(); return@main }
            made.onSuccess { o ->
                pdf = o.pages
                finder = PdfSearch(o.doc, app.threads, o.pages.pageCount)
                ready(o.pages, o.start)
                readOutline(o.doc, o.source)
            }.onFailure { e -> fail(errorWords(e)) }
        }
    }
}

private class OpenedPdf(val pages: PdfPages, val start: Int, val doc: PdfDoc, val source: ChannelSource)

/** The PDF's outline, read in the background once the first page is shown. */
private fun PagedScreen.readOutline(d: PdfDoc, s: ChannelSource) {
    app.threads.background {
        val list = try { d.contents(s) } catch (e: Exception) { emptyList() }
        app.threads.main {
            if (closed || list.isEmpty()) return@main
            contents = list.map { if (it.title.isBlank()) ContentsEntry(Strings.Paged.UNTITLED, it.chapter, null, it.depth) else it }
            starts = contents.map { it.chapter }.filter { it in 0 until count }.distinct().sorted().toIntArray()
            if (shown >= 0) onPage(shown)
        }
    }
}

private fun PagedScreen.descriptor(uri: String): ParcelFileDescriptor? = try {
    when {
        uri.startsWith("content:") -> root.context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
        uri.startsWith("file:") || uri.startsWith("/") -> ParcelFileDescriptor.open(File(Uri.parse(uri).path ?: uri), ParcelFileDescriptor.MODE_READ_ONLY)
        uri.startsWith("app://") -> ParcelFileDescriptor.open(File(root.context.filesDir, uri.removePrefix("app://")), ParcelFileDescriptor.MODE_READ_ONLY)
        else -> null
    }
} catch (e: Exception) {
    null
}

/** Where a comic opens: the saved page by its file name, else by its `epubcfi(/6/N)` index, else by its fraction. */
private fun PagedScreen.comicStart(c: Comic): Int {
    val p = saved ?: return 0
    c.indexOfName(p.chapter).takeIf { it >= 0 }?.let { return it }
    val old = Cfi.pageOf(p.cfi)
    if (old >= 0) {
        c.fromOldIndex(old).takeIf { it >= 0 }?.let { return it }
        if (old < c.pages.size) return old
    }
    val sizes = c.byteSizes()
    val total = sizes.sum().toDouble()
    if (total <= 0) return 0
    var sum = 0L
    for (i in sizes.indices) { sum += sizes[i]; if (sum / total >= p.fraction - 1e-9) return i }
    return sizes.size - 1
}

/** Where a PDF opens: the saved page (`epubcfi(/6/N)`), else its fraction, every page counted alike. */
private fun PagedScreen.pdfStart(n: Int): Int {
    val p = saved ?: return 0
    val at = Cfi.pageOf(p.cfi)
    if (at in 0 until n) return at
    return (Math.ceil(p.fraction * n).toInt() - 1).coerceIn(0, n - 1)
}

/** `words` is null when the reader is asked something instead; then back to where it was opened. */
private fun PagedScreen.fail(words: String?) {
    if (closed) return
    if (host.screens.all().lastOrNull() === this) {
        host.sheets.close()
        if (words != null) Confirm.tell(host, words) { if (!closed) host.screens.pop() } else host.screens.pop()
    } else {
        if (words != null) host.toast(words)
        failed = true
    }
}

private fun PagedScreen.errorWords(e: Throwable): String = when ((e as? BookError)?.kind) {
    BookError.Kind.Protected -> Strings.Errors.PROTECTED
    BookError.Kind.Locked -> if (isPdf) Strings.Paged.PASSWORD else Strings.Errors.PROTECTED
    null -> if (e is IOException) Strings.Errors.MISSING else Strings.Errors.DAMAGED
    BookError.Kind.Empty -> if (isPdf) Strings.Errors.DAMAGED else Strings.Paged.NO_PAGES
    else -> Strings.Errors.DAMAGED
}
