package libri.app.shared

import android.os.SystemClock
import libri.app.shell.App
import libri.app.shell.CrashLog
import libri.core.model.BookRecord
import libri.core.reader.KeptShelf
import libri.engine.book.ContentsEntry
import libri.engine.book.ShapedWords
import libri.engine.book.TextBook
import libri.engine.book.TextBooks
import libri.engine.book.checkedLanguage
import libri.engine.io.ChannelSource
import libri.engine.util.Interner
import libri.engine.xml.Name

/**
 * The books of text last read, kept open a while after their reader closes, so opening one again skips most of an
 * opening's wait; the book read last before the shelf showed is read ahead ([warm]). The rules are core's KeptShelf; all
 * go when the phone is short of memory. Keyed by the file as added (id, size, time), so a changed file opens afresh.
 * Main thread; files are closed on the reading thread, after any work the closed reader left there.
 */
internal object KeptBooks {
    /**
     * A book kept open, with the words its last reader shaped (if it had one) and its language as its text bears it out
     * (null when not checked yet).
     */
    class Kept(val key: String, val source: ChannelSource, val book: TextBook, val contents: List<ContentsEntry>, val names: Interner,
        val words: ShapedWords? = null, val language: String? = null)

    private var shelf: KeptShelf<Kept>? = null
    private var watching = false

    /** Made at first use; timed on the clock that runs on while the phone sleeps. */
    private fun shelf(app: App): KeptShelf<Kept> = shelf
        ?: KeptShelf<Kept>(
            MOST, KEEP_MS, { SystemClock.elapsedRealtime() }, { ms, task -> app.threads.later(ms) { task() } },
            { k -> k.book.heldBytes + (k.words?.bytes ?: 0L) }, MOST_BYTES,
        ) { k -> close(app, k) }
            .also { shelf = it }

    fun keyOf(book: BookRecord): String = book.fileKey

    /** The kept book for `book`, taken out (its reader owns it now); null when none is kept. The book counts as open. */
    fun take(app: App, book: BookRecord): Kept? = shelf(app).take(keyOf(book))

    /** A reader done with its book hands it back; a kept copy of the same book goes, and the oldest past [MOST]. */
    fun keep(app: App, k: Kept) {
        watch(app)
        shelf(app).keep(k.key, k)
    }

    /**
     * A reader's closing begins: its book is handed back now (or let go when `k` is null), not when the closing ends, so
     * the same book tapped again meanwhile finds it kept.
     */
    fun leaving(app: App, book: BookRecord, k: Kept?) {
        if (k != null) watch(app)
        shelf(app).leaving(keyOf(book), k)
    }

    private fun watch(app: App) {
        if (watching) return
        watching = true
        app.whenShortOfMemory { drop(app) }
    }

    /** Reads `book` ahead and keeps it, unless it is kept already or one is being read; one opened meanwhile opens as before. */
    fun warm(app: App, book: BookRecord) {
        if (book.format !in WARMED) return
        val key = keyOf(book)
        val shelf = shelf(app)
        // An FB2 holds at least its file once read (FBZ: unpacked, more); what an EPUB or a MOBI will hold is not known yet
        // (a MOBI's pictures stay in its file: 25 MB of file can be under 1 MB held).
        if (!shelf.mayReadAhead(key, if (book.format == "fb2" || book.format == "fbz") book.file.size else 0L)) return
        shelf.readingAhead(key)
        CrashLog.step("book read ahead")
        app.threads.background {
            val file = runCatching { app.platform.files.open(book.file.uri) }.getOrNull()
            app.threads.main {
                if (file == null) { shelf.readAheadDone(key, null); return@main }
                app.threads.reading {
                    val names = Name.interner()
                    val made = runCatching {
                        val s = ChannelSource(file)
                        val b = TextBooks.open(s, names)
                        // Its language checked here, ahead of the tap, when its record has not kept one yet.
                        val language = book.language.takeIf { book.languageChecked && it.isNotEmpty() } ?: runCatching { b.checkedLanguage() }.getOrNull()
                        Kept(key, s, b, b.contents(), names, language = language)
                    }
                    // Not read ahead: nothing holds its file, so it is closed; a close that fails leaves nothing to do.
                    if (made.isFailure) runCatching { file.close() }
                    app.threads.main {
                        watch(app)
                        shelf.readAheadDone(key, made.getOrNull())
                    }
                }
            }
        }
    }

    /** A kept book its reader could not use after all (the book left the library): closed, and no longer open. */
    fun discard(app: App, k: Kept) = shelf(app).discard(k.key, k)

    /** A kept book whose file changed since: closed; its reader opens the file afresh, so the book stays open. */
    fun stale(app: App, k: Kept) = shelf(app).stale(k)

    /** A kept book a reader took and closed before it was ready: kept again for the next opening. */
    fun putBack(app: App, k: Kept) {
        watch(app)
        shelf(app).putBack(k.key, k)
    }

    fun isEmpty(): Boolean = (shelf?.size ?: 0) == 0

    fun drop(app: App) = shelf(app).drop()

    private fun close(app: App, k: Kept) {
        // Let go for good: a close that fails leaves nothing to do, and must not end the reading thread's task.
        app.threads.reading { runCatching { k.source.close() } }
    }

    private const val MOST = 2
    private const val KEEP_MS = 10 * 60 * 1000L
    /** What the kept books may hold together: two novels read into memory whole. */
    private const val MOST_BYTES = 16L shl 20
    /** The formats read ahead: those the reader of text opens. */
    private val WARMED = setOf("epub", "fb2", "fbz", "mobi")
}
