package libri.core.library

import libri.core.AudioFormat
import libri.core.BOOK_EXTENSIONS
import libri.core.SNIFF_BYTES
import libri.core.formatFromName
import libri.core.isBookFormat
import libri.core.isRar
import libri.core.model.BookRecord
import libri.core.model.FolderRecord
import libri.core.model.ReadingPosition
import libri.core.model.Review
import libri.core.platform.FileRef
import libri.core.platform.Files
import libri.core.platform.FolderRef
import libri.core.platform.Storage
import libri.core.reader.parsePosition
import libri.core.reader.positionFields
import libri.core.sniffFormat
import libri.core.stats.parseReview
import libri.core.stats.reviewFields
import libri.core.util.Hash
import libri.core.util.JS_SPACE
import libri.core.util.JS_SPACE_RUN
import libri.core.util.jsTrim
import libri.core.util.keepUnknown
import libri.core.util.keyedQueue
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.text.Collator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/*
 * The library of books: imports, covers, folders and reading progress, stored as libri.core.model's records. Every call
 * blocks: it is made off the main thread (docs/ARCHITECTURE.md, Threads).
 */

data class ImportFailure(val name: String, val reason: String)

data class ImportReport(
    val added: Int,
    val skipped: Int,
    val failed: List<ImportFailure>,
    /** Titles of books just added that were on the shelf already as another file (Copies.kt); null when none. */
    val copies: List<String>? = null,
)

class RefreshReport(
    /** The new book files found, to be picked from. */
    val fresh: List<FolderFile>,
    /** Books marked missing, found again or relinked: the shelf needs reading again only when some were. */
    val changed: Int,
    /** Folders that could not be read; their books stay on the shelf as they are. */
    val unreadable: List<FolderRef> = emptyList(),
    /** Files of books taken off the shelf still in their folders, to be put back. */
    val removedFiles: List<FolderFile> = emptyList(),
)

/** The book files not in the library yet, and how many are in it already. */
class FolderScan(val fresh: List<FileRef>, val known: Int)

/** The caller closes `file`. */
class OpenedBook(val book: BookRecord, val file: FileChannel, val position: ReadingPosition?)

/** The steps of opening a book ([Library.open]), told as each is done: for the opening's timeline. */
enum class OpenStep { RECORD, FILE, PLACE }

typealias ProgressCallback = (done: Int, total: Int, name: String) -> Unit

class BookInfo(val title: String, val author: String, val language: String, val cover: ByteArray?)

/** Reads a book's details from its file in `format` (the engine's BookDetails). Blocks; throws when it cannot. */
typealias InfoReader = (file: FileRef, format: String) -> BookInfo

/** Enough to overlap reading with parsing, few enough for a phone's memory. */
private const val IMPORT_CONCURRENCY = 3

/**
 * Runs `task` over `items`, at most `limit` at once: one on the calling thread, the rest through `start`. Returns when
 * all are done, then throws the first error a task threw (the worker that met it stops).
 */
fun <T> runPool(items: List<T>, limit: Int, start: (Runnable) -> Unit, task: (item: T, index: Int) -> Unit) {
    val workers = minOf(limit, items.size)
    if (workers <= 0) return
    val next = AtomicInteger(0)
    val lock = ReentrantLock()
    val idle = lock.newCondition()
    var running = 0
    var error: Throwable? = null
    val worker = Runnable {
        lock.withLock { running++ }
        try {
            while (true) {
                val index = next.getAndIncrement()
                if (index >= items.size) break
                task(items[index], index)
            }
        } catch (e: Throwable) {
            lock.withLock { if (error == null) error = e }
        } finally {
            lock.withLock {
                running--
                idle.signalAll()
            }
        }
    }
    // A worker that gets a thread only after every item is taken finds nothing to do, so the wait never waits for it.
    repeat(workers - 1) { start(worker) }
    worker.run()
    lock.withLock {
        while (running > 0) idle.await()
        error?.let { throw it }
    }
}

/** A word in either ASCII case (the platform's IGNORE_CASE folds more widely). */
private fun anyCase(word: String): String =
    word.map { if (it in 'a'..'z') "[$it${it.uppercaseChar()}]" else it.toString() }.joinToString("")

private val PARTS = Regex("$JS_SPACE+--$JS_SPACE+")
private val ANNAS_ARCHIVE = Regex("${anyCase("anna")}['’]${anyCase("s")} ${anyCase("archive")}\\z")
private val NOT_LETTERS_OR_DIGITS = Regex("[^\\p{L}\\p{N}]")
private val JUNK_PDF_TITLE = Regex(
    "(${anyCase("untitled")}|${anyCase("document")}$JS_SPACE*[0-9]*|${anyCase("microsoft")} (${anyCase("word")}|${anyCase("powerpoint")}|${anyCase("excel")})" +
        "(?![A-Za-z0-9_])[^\\n\\r\\u2028\\u2029]*|${anyCase("slide")}$JS_SPACE*[0-9]+)",
)
private val EXTENSION = Regex("\\.[a-zA-Z0-9]{2,5}\\z")
private val UNDERSCORES = Regex("_+")

/**
 * A download name in Anna's Archive's pattern ("Title -- Author -- … -- Anna's Archive": three or more parts, or that
 * ending) keeps its first part; any other title stays as it is.
 */
fun tidyTitle(title: String): String {
    val whole = jsTrim(title)
    val parts = whole.split(PARTS)
    val first = if (parts.size >= 3 || ANNAS_ARCHIVE.containsMatchIn(whole)) parts[0] else whole
    return jsTrim(first).ifEmpty { whole }
}

/** A PDF title its making program put there ("Untitled", "Microsoft Word - report.doc"): the file name is used instead. */
fun junkPdfTitle(title: String): Boolean {
    val trimmed = jsTrim(title)
    return trimmed.replace(NOT_LETTERS_OR_DIGITS, "").length < 2 || JUNK_PDF_TITLE.matches(trimmed)
}

/** No extension, underscores as spaces. */
fun fileTitle(name: String): String =
    jsTrim(name.replaceFirst(EXTENSION, "").replace(UNDERSCORES, " ").replace(JS_SPACE_RUN, " ")).ifEmpty { name }

/** One set by hand as typed, the book's own tidied, a PDF's junk one its file's name. */
private fun shownTitle(stored: Any?, edited: Boolean, format: String, fileName: String): String {
    if (edited) return jsTrim(stored as? String ?: "").ifEmpty { fileTitle(fileName) }
    val tidied = tidyTitle(stored as? String ?: fileName)
    return if (format == "pdf" && junkPdfTitle(tidied)) fileTitle(fileName) else tidied
}

private fun longOrNull(m: Map<*, *>, key: String): Long? = (m[key] as? Number)?.toLong()

private fun parseFileRef(v: Any?): FileRef? {
    val f = v as? Map<*, *> ?: return null
    val id = f["id"] as? String ?: return null
    val uri = f["uri"] as? String ?: return null
    val name = f["name"] as? String ?: return null
    return FileRef(
        id = id,
        uri = uri,
        name = name,
        size = longOrNull(f, "size") ?: -1L,
        mime = f["mime"] as? String ?: "",
        modified = longOrNull(f, "modified") ?: 0L,
        path = f["path"] as? String,
    )
}

private fun fileFields(ref: FileRef): LinkedHashMap<String, Any?> {
    val m = linkedMapOf<String, Any?>("id" to ref.id, "uri" to ref.uri, "name" to ref.name, "size" to ref.size, "mime" to ref.mime, "modified" to ref.modified)
    ref.path?.let { m["path"] = it }
    return m
}

/** Null when unusable. */
fun parseBook(v: Any?): BookRecord? {
    val b = v as? Map<*, *> ?: return null
    val file = parseFileRef(b["file"])
    val format = b["format"] as? String ?: ""
    val id = b["id"] as? String
    // A format this version does not read stays on the shelf (docs/DATA.md); an audio format is no book's.
    if (file == null || id == null || format.isEmpty() || format in AudioFormat.VALUES) return null
    val edited = b["edited"] == true
    return BookRecord(
        id = id,
        file = file,
        format = format,
        title = shownTitle(b["title"], edited, format, file.name),
        author = b["author"] as? String ?: "",
        language = b["language"] as? String ?: "",
        added = longOrNull(b, "added") ?: 0L,
        opened = longOrNull(b, "opened"),
        progress = (b["progress"] as? Number)?.let { minOf(1.0, maxOf(0.0, it.toDouble())) } ?: 0.0,
        chapter = b["chapter"] as? String ?: "",
        folderId = b["folderId"] as? String,
        hasCover = b["hasCover"] == true,
        coverSet = longOrNull(b, "coverSet"),
        missing = b["missing"] == true,
        removed = b["removed"] == true,
        finished = b["finished"] == true,
        review = parseReview(b["review"]),
        finishedAt = longOrNull(b, "finishedAt"),
        edited = edited,
        readingDirection = (b["readingDirection"] as? String)?.takeIf { it == "ltr" || it == "rtl" },
        languageChecked = b["languageChecked"] == true,
    )
}

/** The book fields this version writes or drops on purpose; any other a later version wrote is kept (keepUnknown). */
private val BOOK_FIELDS = setOf(
    "id", "file", "format", "title", "author", "language", "added", "opened", "progress", "chapter", "folderId", "hasCover",
    "coverSet", "missing", "removed", "finished", "review", "finishedAt", "edited", "readingDirection", "languageChecked",
    // Retired: older versions' fields, dropped at the next write.
    "direction", "pageDirection", "series", "seriesIndex", "collection",
)

/** A book's record as stored: what a change to it starts from. */
private fun bookFields(book: BookRecord): LinkedHashMap<String, Any?> {
    val m = linkedMapOf<String, Any?>(
        "id" to book.id,
        "file" to fileFields(book.file),
        "format" to book.format,
        "title" to book.title,
        "author" to book.author,
        "language" to book.language,
        "added" to book.added,
        "opened" to book.opened,
        "progress" to book.progress,
        "chapter" to book.chapter,
        "folderId" to book.folderId,
        "hasCover" to book.hasCover,
    )
    book.coverSet?.let { m["coverSet"] = it }
    if (book.missing) m["missing"] = true
    if (book.removed) m["removed"] = true
    if (book.finished) m["finished"] = true
    book.review?.let { m["review"] = reviewFields(it) }
    book.finishedAt?.let { m["finishedAt"] = it }
    if (book.edited) m["edited"] = true
    book.readingDirection?.let { m["readingDirection"] = it }
    if (book.languageChecked) m["languageChecked"] = true
    return m
}

/** `covers/<key>.jpg`; the key is a book's id or "audio:" and an audiobook's id, URI-encoded. */
fun coverFile(files: Files, key: String): File = File(files.appFolder("covers"), uriComponent(key) + ".jpg")

internal fun coverKey(fileName: String): String? =
    if (fileName.endsWith(".jpg")) fromUriComponent(fileName.removeSuffix(".jpg")) else null

/** JavaScript's encodeURIComponent, which names the backup's cover files. */
internal fun uriComponent(text: String): String {
    val out = StringBuilder()
    for (byte in text.toByteArray(Charsets.UTF_8)) {
        val c = byte.toInt() and 0xff
        val ch = c.toChar()
        if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-_.!~*'()") out.append(ch)
        else out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
    }
    return out.toString()
}

/** A % not followed by two hex digits stays as it is. */
internal fun fromUriComponent(text: String): String {
    fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        if (text[i] == '%' && i + 2 < text.length && isHex(text[i + 1]) && isHex(text[i + 2])) {
            bytes.write(text.substring(i + 1, i + 3).toInt(16))
            i += 3
        } else {
            val n = Character.charCount(text.codePointAt(i))
            bytes.write(text.substring(i, i + n).toByteArray(Charsets.UTF_8))
            i += n
        }
    }
    return String(bytes.toByteArray(), Charsets.UTF_8)
}

/* Settings maps of file id to fileStamp: failed imports, files the app stopped on once, books found coverless. */
private const val FAILED_KEY = "importFailed"
private const val STOPPED_KEY = "importStoppedOnce"
private const val COVERLESS_KEY = "coverless"
/**
 * The new files being read now. One still there when an import starts was being read when the app last stopped: it is
 * tried once more (STOPPED_KEY), and the second time it counts as failed, so a rescan does not try it again.
 */
private const val TRYING_KEY = "importTrying"
/** Files this big are read one at a time: a few at once could run a small phone out of memory. */
private const val BIG_FILE_BYTES = 40L * 1024 * 1024
private const val SKIPPED_KEY = "skippedFiles"
private const val LOOKED_KEY = "lastLooked"

private const val NOT_OPENED = "The file could not be opened. It may have been moved or deleted."
private const val NOT_A_BOOK = "This file is not a book Libri can open."
private const val GONE = "This book is no longer in the library."
private const val RAR_COMIC = "This comic is a RAR archive, which Libri can't open. Convert it to CBZ."

/** The id prefix of books read without being added (Library.visitor). */
const val VISITOR = "visit-"

/** The same while the file has not changed. */
private fun fileStamp(ref: FileRef): String = "${ref.size}:${ref.modified}"
/** A renamed or moved file is found by it. */
private fun sizeAndKind(file: FileRef): String = "${file.size}|${formatFromName(file.name)}"
private fun errorText(error: Throwable): String = error.message ?: error.toString()

/** A book file found in a remembered folder, not in the library yet. */
class FolderFile(val ref: FileRef, val folder: FolderRef)

/** Added, skipped (known already, or not a book by its name), or failed for `reason`. */
private class Outcome(val added: Boolean, val reason: String?) {
    companion object {
        val ADDED = Outcome(true, null)
        val SKIPPED = Outcome(false, null)
        fun failed(reason: String) = Outcome(false, reason)
    }
}

/** `background` runs a few imports at once; by default they run one after another on the calling thread. */
class Library(
    private val files: Files,
    private val storage: Storage,
    private val readInfo: InfoReader,
    private val now: () -> Long = System::currentTimeMillis,
    private val background: (Runnable) -> Unit = { it.run() },
) {
    private val queue = keyedQueue()

    /** Changes a book's record inside its queue (KeyedQueue.kt). `change` returns the new record, or null to leave it. */
    private fun updateBook(id: String, change: (book: BookRecord) -> Map<String, Any?>?) {
        queue(id) {
            val stored = storage.get(Storage.BOOKS, id)
            val book = parseBook(stored)
            val next = if (book != null) change(book) else null
            if (next != null) storage.put(Storage.BOOKS, id, keepUnknown(stored, next, BOOK_FIELDS))
        }
    }

    /** A book renamed or moved in its folder got a new id (its reading time follows: Stats.renameItem). */
    @Volatile var onRelink: ((from: BookRecord, to: BookRecord) -> Unit)? = null

    /** A book was taken off the shelf ([purge]): what was made for it can go. */
    @Volatile var onPurge: ((id: String) -> Unit)? = null

    /** Missing and removed ones left out. */
    fun books(): List<BookRecord> = allBooks().filter { !it.missing && !it.removed }

    /** Those taken off or missing too: their reviews and finished days stay. */
    fun booksForReviews(): List<BookRecord> = allBooks()

    /** Reviews' Delete: the review and the finished mark go; place, bookmarks and highlights stay. */
    fun forgetReview(id: String) {
        book(id) ?: return
        setReview(id, null)
        setFinished(id, false)
    }

    /** Unmarked, a book read to its very end shows nearly done until the next page turn saves its place. */
    fun setFinished(id: String, on: Boolean) {
        updateBook(id) { book ->
            val next = bookFields(book)
            if (on) {
                next["finished"] = true
                next["finishedAt"] = now()
            } else {
                next.remove("finished")
                next.remove("finishedAt")
                if (book.progress >= FINISHED) next["progress"] = 0.99
            }
            next
        }
    }

    /** "ltr" or "rtl". */
    fun setDirection(id: String, direction: String) {
        updateBook(id) { book -> if (book.readingDirection == direction) null else bookFields(book).apply { put("readingDirection", direction) } }
    }

    /** The language book `id`'s text bears out, checked at its first opening: kept, and taken as it is from then on. */
    fun setLanguage(id: String, language: String) {
        updateBook(id) { book ->
            if (book.language == language && book.languageChecked) null
            else bookFields(book).apply { put("language", language); put("languageChecked", true) }
        }
    }

    /** Null drops it. */
    fun setReview(id: String, review: Review?) {
        val kept = review?.let { parseReview(reviewFields(it)) }
        updateBook(id) { book ->
            val next = bookFields(book)
            if (kept != null) next["review"] = reviewFields(kept) else next.remove("review")
            next
        }
    }

    /** How many bookmarks and highlights book `id` has, in that order: what [purge] deletes with it. */
    fun marksOf(id: String): Pair<Int, Int> = storage.all(Storage.BOOKMARKS, "$id:").size to storage.all(Storage.HIGHLIGHTS, "$id:").size

    /**
     * Takes a book off the shelf and forgets its place, bookmarks, highlights and progress. A `removed` mark stays, so a
     * rescan leaves it off; added again it starts afresh. Its review and finished mark stay, so Reviews keeps it.
     */
    fun purge(id: String) {
        // A book picked alone gives back its grant: Android drops the oldest silently past its limit (Grants).
        book(id)?.let { b -> if (b.folderId == null) try { files.forget(b.file.uri) } catch (_: Exception) { /* kept: Android drops the oldest grants itself */ } }
        onPurge?.invoke(id)
        storage.delete(Storage.POSITIONS, id)
        storage.deletePrefix(Storage.BOOKMARKS, "$id:")
        storage.deletePrefix(Storage.HIGHLIGHTS, "$id:")
        updateBook(id) { book ->
            val mark = finishedMark(sortable(book))
            val next = bookFields(book)
            next["removed"] = true
            next["progress"] = 0.0
            next["chapter"] = ""
            next["opened"] = null
            if (mark != null) {
                next["finished"] = true
                next["finishedAt"] = mark
            } else {
                next.remove("finished")
                next.remove("finishedAt")
            }
            next
        }
    }

    /** Missing ones too: recently opened first, then recently added. */
    private fun allBooks(): List<BookRecord> {
        val collator = Collator.getInstance()
        return storage.all(Storage.BOOKS)
            .mapNotNull { parseBook(it) }
            .sortedWith(
                compareByDescending<BookRecord> { it.opened ?: 0L }
                    .thenByDescending { it.added }
                    .thenComparator { a, b -> collator.compare(a.title, b.title) },
            )
    }

    /** Whether it changed: checked as the scan found it, then on the record as it is now. */
    private fun setMissing(book: BookRecord, missing: Boolean): Boolean {
        if (book.missing == missing) return false
        updateBook(book.id) { current ->
            if (current.missing == missing) return@updateBook null
            val next = bookFields(current)
            if (missing) next["missing"] = true else next.remove("missing")
            next
        }
        return true
    }

    fun book(id: String): BookRecord? = parseBook(storage.get(Storage.BOOKS, id))

    fun folders(): List<FolderRecord> {
        // A damaged record is skipped rather than left to stop the rescan.
        return storage.all(Storage.FOLDERS).mapNotNull { f ->
            val record = f as? Map<*, *> ?: return@mapNotNull null
            val id = record["id"] as? String ?: return@mapNotNull null
            val folder = record["folder"] as? Map<*, *> ?: return@mapNotNull null
            val uri = folder["uri"] as? String ?: return@mapNotNull null
            FolderRecord(id, FolderRef(folder["id"] as? String ?: "", uri, folder["name"] as? String ?: ""), longOrNull(record, "added") ?: 0L)
        }
    }

    /** Imports picked files a few at a time, in pick order on the shelf. Known, audio and unknown files are skipped. */
    fun add(refs: List<FileRef>, folderId: String?, onProgress: ProgressCallback? = null): ImportReport {
        val failedImports = storedMap(FAILED_KEY)
        var failedChanged = false
        val stoppedOnce = storedMap(STOPPED_KEY)
        var stoppedChanged = false
        // Files being read when the app last stopped (TRYING_KEY): the second stop on the same file fails it.
        val crashed = try { storage.get(Storage.SETTINGS, TRYING_KEY) } catch (_: Exception) { null }
        if (crashed is Map<*, *> && crashed.isNotEmpty()) {
            for ((key, value) in crashed) {
                val id = key.toString()
                if (stoppedOnce[id] == value) {
                    failedImports[id] = value
                    stoppedOnce.remove(id)
                    failedChanged = true
                } else stoppedOnce[id] = value
            }
            stoppedChanged = true
            synchronized(trying) {
                trying.clear()
                try { storage.put(Storage.SETTINGS, TRYING_KEY, emptyMap<String, Any?>()) } catch (_: Exception) { /* not cleared: they are tried once more, as after a crash */ }
            }
        }
        val lock = Any()
        var added = 0
        var skipped = 0
        var done = 0
        val addedIds = ArrayList<String>()
        val failures = arrayOfNulls<ImportFailure>(refs.size)
        val now = now()
        astray = astrayAmong(allBooks())
        onProgress?.invoke(0, refs.size, refs.firstOrNull()?.name ?: "")
        try {
            runPool(refs, IMPORT_CONCURRENCY, background) { ref, i ->
                var failure: ImportFailure? = null
                var wasAdded = false
                try {
                    // The first picked gets the latest time, so the shelf (latest added first) keeps the order.
                    val outcome = importOne(ref, folderId, now + (refs.size - 1 - i))
                    if (outcome.reason != null) failure = ImportFailure(ref.name, outcome.reason) else wasAdded = outcome.added
                } catch (error: Exception) {
                    failure = ImportFailure(ref.name, errorText(error))
                }
                synchronized(lock) {
                    when {
                        failure != null -> failures[i] = failure
                        wasAdded -> {
                            added++
                            addedIds.add(ref.id)
                        }
                        else -> skipped++
                    }
                    val failed = failure != null
                    if (failed != failedImports.containsKey(ref.id)) {
                        if (failed) failedImports[ref.id] = fileStamp(ref) else failedImports.remove(ref.id)
                        failedChanged = true
                    }
                    if (stoppedOnce.remove(ref.id) != null) stoppedChanged = true
                    done++
                    onProgress?.invoke(done, refs.size, ref.name)
                }
            }
        } finally {
            astray = null
        }
        if (failedChanged) try { storage.put(Storage.SETTINGS, FAILED_KEY, failedImports) } catch (_: Exception) { /* not kept: those books are tried again */ }
        if (stoppedChanged) try { storage.put(Storage.SETTINGS, STOPPED_KEY, stoppedOnce) } catch (_: Exception) { /* not kept: such a book is tried once more */ }
        val copies = if (addedIds.isNotEmpty()) copiesAmong(addedIds) else emptyList()
        return ImportReport(added, skipped, failures.filterNotNull(), copies.ifEmpty { null })
    }

    /** The titles of books just added whose title and author another shelf book has (Copies.kt bookKey). */
    private fun copiesAmong(ids: List<String>): List<String> {
        val shelf = books()
        val fresh = ids.toSet()
        val keysBefore = shelf.filter { it.id !in fresh }.map { bookKey(it.title, it.author) }.filter { it.isNotEmpty() }.toSet()
        return shelf.filter { it.id in fresh && bookKey(it.title, it.author) in keysBefore }.map { it.title }
    }

    /** File id to the title of the shelf book it is likely another copy of (Copies.kt). */
    fun likelyCopies(refs: List<FileRef>): Map<String, String> {
        val shelf = books().map { ShelfBook(it.id, it.title, it.author, it.file.name) }
        val titles = LinkedHashMap<String, String>()
        for (ref in refs) {
            val book = likelyCopy(ref.name, shelf)
            if (book != null) titles[ref.id] = book.title
        }
        return titles
    }

    /** A settings map by key, empty when missing or unreadable. */
    private fun storedMap(key: String): LinkedHashMap<String, Any?> {
        val saved = try { storage.get(Storage.SETTINGS, key) } catch (_: Exception) { null }
        val out = LinkedHashMap<String, Any?>()
        if (saved is Map<*, *>) for ((k, value) in saved) out[k.toString()] = value
        return out
    }

    private fun importOne(ref: FileRef, folderId: String?, added: Long): Outcome {
        val byName = formatFromName(ref.name)
        if (byName == null || !isBookFormat(byName)) return Outcome.SKIPPED
        val known = parseBook(storage.get(Storage.BOOKS, ref.id))
        if (known != null && (known.missing || known.removed)) {
            // Its file is back, or it was added again: on the shelf with all it had, in the folder it came from now.
            updateBook(known.id) { book ->
                val next = bookFields(book)
                next["file"] = fileFields(ref)
                if (folderId != null) next["folderId"] = folderId
                next.remove("missing")
                next.remove("removed")
                next
            }
            return Outcome.ADDED
        }
        if (known != null) {
            if (fileStamp(known.file) != fileStamp(ref)) refreshKnown(known, ref) else fillCover(known, ref)
            return Outcome.SKIPPED
        }
        // A book the library has under another address.
        findAgain(ref)?.let { book ->
            val wasMissing = book.missing
            relink(book, ref)
            updateBook(ref.id) { b -> bookFields(b).apply { put("folderId", folderId); remove("missing"); remove("removed") } }
            return if (wasMissing) Outcome.ADDED else Outcome.SKIPPED
        }
        return if (ref.size > BIG_FILE_BYTES) oneAtATime { readNew(ref, folderId, added) } else readNew(ref, folderId, added)
    }

    /** Reads the cover of a shelf book with none kept (a restored library carries none) when its file is met again. */
    private fun fillCover(book: BookRecord, ref: FileRef) {
        if (book.coverSet != null || coverFile(files, book.id).exists()) return
        val cover = try { readInfo(ref, book.format).cover } catch (e: Exception) { null } ?: return
        writeCover(book.id, cover)
        if (!book.hasCover) updateBook(book.id) { current -> bookFields(current).apply { put("hasCover", true) } }
    }

    /** Shelf books with no cover kept that may have one in their file (not chosen by hand, not found coverless before). */
    fun booksWithoutCovers(): List<String> {
        val none = storedMap(COVERLESS_KEY)
        return books().filter { b -> b.coverSet == null && !coverFile(files, b.id).exists() && none[b.id] != fileStamp(b.file) }.map { it.id }
    }

    /**
     * Reads and keeps one book's cover ([booksWithoutCovers]); the book as it is now when one was found. A file with no
     * cover is noted and not read again; one that cannot be opened is tried another day.
     */
    fun findCover(id: String): BookRecord? {
        val book = book(id) ?: return null
        if (book.coverSet != null || coverFile(files, id).exists()) return null
        val info = try { readInfo(book.file, book.format) } catch (e: Exception) { return null }
        val cover = info.cover
        if (cover == null) {
            val none = storedMap(COVERLESS_KEY)
            none[id] = fileStamp(book.file)
            try { storage.put(Storage.SETTINGS, COVERLESS_KEY, none) } catch (_: Exception) { /* not kept: looked through for a cover again next time */ }
            return null
        }
        writeCover(id, cover)
        if (!book.hasCover) updateBook(id) { current -> bookFields(current).apply { put("hasCover", true) } }
        return book(id)
    }

    /** The new files being read now (TRYING_KEY). */
    private val trying = LinkedHashMap<String, String>()

    private fun noteTrying(ref: FileRef, on: Boolean) {
        // Written under the lock, so two imports ending together never write it back older.
        synchronized(trying) {
            if (on) trying[ref.id] = fileStamp(ref) else trying.remove(ref.id)
            try { storage.put(Storage.SETTINGS, TRYING_KEY, LinkedHashMap(trying)) } catch (_: Exception) { /* not kept: a book that ends Libri is tried again, as it would be */ }
        }
    }

    /** Big files (BIG_FILE_BYTES) wait for each other, in the order they came. */
    private val bigQueue = ReentrantLock(true)

    private fun <T> oneAtATime(job: () -> T): T = bigQueue.withLock { job() }

    private fun readNew(ref: FileRef, folderId: String?, added: Long): Outcome {
        noteTrying(ref, true)
        try {
            return readNewFile(ref, folderId, added)
        } finally {
            noteTrying(ref, false)
        }
    }

    /**
     * A book sent from another app, opened without being added: a record never stored with the books. Its id comes from
     * the file's name and size, so the same file sent again opens where it was left. Throws when it is no book Libri
     * reads. Import thread.
     */
    fun visitor(ref: FileRef): BookRecord {
        val head = readHead(ref)
        val format = sniffFormat(head, ref.name)
        if (format == null && isRar(head)) throw IOException(RAR_COMIC)
        if (format == null || !isBookFormat(format)) throw IOException(NOT_A_BOOK)
        val info = readInfo(ref, format)
        return BookRecord(
            id = VISITOR + Hash.of("${ref.name}|${ref.size}"),
            file = ref,
            format = format,
            title = info.title,
            author = info.author,
            language = info.language,
            added = now(),
            opened = now(),
            progress = 0.0,
            chapter = "",
            folderId = null,
            hasCover = false,
        )
    }

    fun openVisitor(book: BookRecord): OpenedBook {
        val file = files.open(book.file.uri) ?: throw IOException(NOT_OPENED)
        return OpenedBook(book, file, parsePosition(storage.get(Storage.POSITIONS, book.id)))
    }

    private fun readHead(ref: FileRef): ByteArray {
        val channel = files.open(ref.uri) ?: throw IOException(NOT_OPENED)
        channel.use {
            val head = ByteBuffer.allocate(SNIFF_BYTES)
            while (head.hasRemaining()) {
                if (it.read(head, head.position().toLong()) <= 0) break
            }
            return head.array().copyOf(head.position())
        }
    }

    private fun readNewFile(ref: FileRef, folderId: String?, added: Long): Outcome {
        val head = readHead(ref)
        val format = sniffFormat(head, ref.name)
        if (format == null && isRar(head)) return Outcome.failed(RAR_COMIC)
        if (format == null || !isBookFormat(format)) return Outcome.failed(NOT_A_BOOK)
        val info = readInfo(ref, format)
        info.cover?.let { writeCover(ref.id, it) }
        val record = BookRecord(
            id = ref.id,
            file = ref,
            format = format,
            title = info.title,
            author = info.author,
            language = info.language,
            added = added,
            opened = null,
            progress = 0.0,
            chapter = "",
            folderId = folderId,
            hasCover = info.cover != null,
        )
        storage.put(Storage.BOOKS, ref.id, bookFields(record))
        if (folderId == null) astray?.add(againKey(ref))
        return Outcome.ADDED
    }

    /**
     * A known book whose file was replaced in place: it takes the file's new size and date, its details as read now
     * (unless set by hand) and its cover (unless chosen). Page indexes are keyed by size and date, so they are made again.
     */
    private fun refreshKnown(book: BookRecord, ref: FileRef) {
        val info = try { readInfo(ref, book.format) } catch (_: Exception) { null }
        if (info != null && book.coverSet == null) info.cover?.let { writeCover(book.id, it) }
        updateBook(book.id) { b ->
            bookFields(b).apply {
                put("file", fileFields(ref))
                if (info != null && !b.edited) { put("title", info.title); put("author", info.author); put("language", info.language) }
                if (info?.cover != null && b.coverSet == null) put("hasCover", true)
            }
        }
    }

    /**
     * The one book of this file's name, size and kind that is missing or was picked alone (a folder now holds it). One
     * still in its folder is never moved to another such file: that is a copy. Null when none, or more than one.
     */
    private fun findAgain(ref: FileRef): BookRecord? {
        if (ref.size <= 0 || astray?.contains(againKey(ref)) == false) return null
        val kind = sizeAndKind(ref)
        val found = allBooks().filter { it.id != ref.id && it.file.name == ref.name && sizeAndKind(it.file) == kind && (it.missing || it.folderId == null) }
        return found.singleOrNull()
    }

    /**
     * Name, size and kind of the books [findAgain] could answer with, while many files are added or looked through: it
     * reads the whole shelf, and nearly every file is of none of them. Null: not known, so it is asked each time.
     */
    @Volatile private var astray: MutableSet<String>? = null

    private fun againKey(file: FileRef) = "${file.name}|${sizeAndKind(file)}"

    private fun astrayAmong(books: List<BookRecord>): MutableSet<String> =
        books.filter { it.missing || it.folderId == null }.mapTo(ConcurrentHashMap.newKeySet()) { againKey(it.file) }

    /** A folder inside a watched one, or holding one, would put its books on the shelf twice. */
    private fun refuseNested(folder: FolderRef) {
        nestedFolder(folder.uri, folders().map { it.folder }.filter { it.id != folder.id })?.let { throw NestedFolder(it.name) }
    }

    /** What a folder holds, adding nothing. Throws NestedFolder as addFolder does. */
    fun scanFolder(folder: FolderRef): FolderScan {
        refuseNested(folder)
        val refs = files.scan(folder, BOOK_EXTENSIONS)
        val known = allBooks().map { it.id }.toSet()
        val fresh = refs.filter { it.id !in known }
        return FolderScan(fresh, refs.size - fresh.size)
    }

    private fun rememberFolder(folder: FolderRef) {
        val record = linkedMapOf<String, Any?>(
            "id" to folder.id,
            "folder" to linkedMapOf("id" to folder.id, "uri" to folder.uri, "name" to folder.name),
            "added" to now(),
        )
        storage.put(Storage.FOLDERS, folder.id, record)
    }

    fun addFromFolder(folder: FolderRef, refs: List<FileRef>, onProgress: ProgressCallback? = null): ImportReport {
        rememberFolder(folder)
        return if (refs.isNotEmpty()) add(refs, folder.id, onProgress) else ImportReport(0, 0, emptyList())
    }

    /** Files left out of a folder's list: shown unchecked when it is looked through again. */
    fun skippedFiles(): Set<String> {
        val saved = try { storage.get(Storage.SETTINGS, SKIPPED_KEY) } catch (_: Exception) { null }
        return if (saved is List<*>) saved.filterIsInstance<String>().toCollection(LinkedHashSet()) else LinkedHashSet()
    }

    fun setSkippedFiles(ids: Iterable<String>) {
        storage.put(Storage.SETTINGS, SKIPPED_KEY, ids.toCollection(LinkedHashSet()).toList())
    }

    /** When the folders were last looked through (ms), 0 for never (Looking). */
    fun lastLooked(): Long = ((try { storage.get(Storage.SETTINGS, LOOKED_KEY) } catch (_: Exception) { null }) as? Number)?.toLong() ?: 0L

    fun setLastLooked(at: Long) {
        storage.put(Storage.SETTINGS, LOOKED_KEY, at)
    }

    /** Imports a picked folder's books and remembers it, even with none in it yet (later ones come with the next look). */
    fun addFolder(folder: FolderRef, onProgress: ProgressCallback? = null): ImportReport {
        refuseNested(folder)
        val refs = files.scan(folder, BOOK_EXTENSIONS)
        rememberFolder(folder)
        if (refs.isEmpty()) return ImportReport(0, 0, emptyList())
        return add(refs, folder.id, onProgress)
    }

    /**
     * Rescans remembered folders: new books are listed in `fresh`, to be picked from, books whose files are gone are
     * marked missing (everything kept, found again when the file is back), and a file renamed or moved within its folder
     * (one missing book, one new file of the same size and kind) keeps its book. Books picked alone whose file is gone go
     * missing too. An unreadable folder, or one that comes back empty where it had books, is left as it is.
     */
    fun refreshFolders(): RefreshReport {
        val books = allBooks()
        astray = astrayAmong(books)
        try {
            return refresh(books)
        } finally {
            astray = null
        }
    }

    private fun refresh(books: List<BookRecord>): RefreshReport {
        var changed = 0
        val unreadable = ArrayList<FolderRef>()
        val listed = ArrayList<FolderFile>()
        val removedListed = ArrayList<FolderFile>()
        val known = books.map { it.id }.toSet()
        // Failed before and unchanged since: not offered again, as a rescan does not try them again.
        val failedBefore = storedMap(FAILED_KEY)
        for (folder in folders().map { it.folder }) {
            // Named in the report; its books stay on the shelf, never taken for missing.
            fun cannotRead() { unreadable += folder }
            val readable = try { files.canRead(listOf(folder.uri)).firstOrNull() == true } catch (_: Exception) { false }
            if (!readable) { cannotRead(); continue }
            val refs = try {
                files.scan(folder, BOOK_EXTENSIONS)
            } catch (_: Exception) {
                cannotRead()
                continue
            }
            val inFolder = books.filter { it.folderId == folder.id }
            if (refs.isEmpty() && inFolder.any { !it.missing }) continue
            val present = refs.map { it.id }.toSet()
            for (b in inFolder) if (b.missing && b.id in present && setMissing(b, false)) changed++
            // A file replaced in place.
            val byId = inFolder.associateBy { it.id }
            for (ref in refs) {
                val b = byId[ref.id] ?: continue
                if (!b.missing && fileStamp(b.file) != fileStamp(ref)) { refreshKnown(b, ref); changed++ }
            }
            val missing = inFolder.filter { it.id !in present }
            val fresh = refs.filter { it.id !in known }.toCollection(LinkedHashSet())
            val moved = movedFiles(missing, fresh.toList())
            for (b in missing) {
                val file = moved[b.id]
                if (file != null) {
                    relink(b, file)
                    changed++
                    fresh.remove(file)
                } else if (setMissing(b, true)) {
                    changed++
                    astray?.add(againKey(b.file))
                }
            }
            // Books taken off the shelf whose files are still here: listed apart, to be put back if wanted.
            val refById = refs.associateBy { it.id }
            for (b in inFolder) if (b.removed && !b.missing) refById[b.id]?.let { removedListed.add(FolderFile(it, folder)) }
            for (ref in fresh) {
                if (failedBefore[ref.id] == fileStamp(ref)) continue
                // A book the library has under another address is found again, not offered.
                val again = findAgain(ref)
                if (again == null) { listed.add(FolderFile(ref, folder)); continue }
                relink(again, ref)
                updateBook(ref.id) { b -> bookFields(b).apply { put("folderId", folder.id); remove("missing"); remove("removed") } }
                changed++
            }
        }
        // Books picked alone: in one call where possible, else one by one.
        val alone = books.filter { it.folderId == null }
        val readable = if (alone.isNotEmpty()) try { files.canRead(alone.map { it.file.uri }) } catch (_: Exception) { null } else null
        for ((i, b) in alone.withIndex()) {
            val canRead = readable?.getOrNull(i) ?: try { files.canRead(listOf(b.file.uri)).firstOrNull() ?: true } catch (_: Exception) { true }
            if (setMissing(b, !canRead)) changed++
        }
        return RefreshReport(listed, changed, unreadable, removedListed)
    }

    /** Book id to the file it was renamed or moved to: one-to-one matches by size and kind only, never a guess. */
    private fun movedFiles(missing: List<BookRecord>, fresh: List<FileRef>): Map<String, FileRef> {
        val freshBy = HashMap<String, MutableList<FileRef>>()
        for (ref in fresh) if (ref.size > 0) freshBy.getOrPut(sizeAndKind(ref)) { ArrayList() }.add(ref)
        val missingBy = HashMap<String, Int>()
        for (b in missing) missingBy[sizeAndKind(b.file)] = (missingBy[sizeAndKind(b.file)] ?: 0) + 1
        val moved = HashMap<String, FileRef>()
        for (b in missing) {
            val matches = freshBy[sizeAndKind(b.file)] ?: emptyList<FileRef>()
            if (matches.size == 1 && missingBy[sizeAndKind(b.file)] == 1) moved[b.id] = matches[0]
        }
        return moved
    }

    /** Its books are kept as missing, so adding it again brings them back. `keepAccess`: audiobooks or fonts use it. */
    fun removeFolder(folderId: String, keepAccess: Boolean = false) {
        val record = folders().find { it.id == folderId }
        for (b in allBooks()) if (b.folderId == folderId) setMissing(b, true)
        storage.delete(Storage.FOLDERS, folderId)
        if (record != null && !keepAccess) try { files.forget(record.folder.uri) } catch (_: Exception) { /* kept: Android drops the oldest grants itself */ }
    }

    /** Moves a book and everything saved for it to the id of its renamed or moved file. */
    private fun relink(book: BookRecord, ref: FileRef) {
        val to = ref.id
        // The record as it is now, not as the scan found it.
        val stored = storage.get(Storage.BOOKS, book.id)
        val current = parseBook(stored) ?: book
        val record = bookFields(current)
        record["missing"] = false
        record["id"] = to
        record["file"] = fileFields(ref)
        storage.put(Storage.BOOKS, to, keepUnknown(stored, record, BOOK_FIELDS))
        cover(book.id)?.let { writeCover(to, it) }
        val position = storage.get(Storage.POSITIONS, book.id)
        if (position != null) storage.put(Storage.POSITIONS, to, position)
        for (store in listOf(Storage.BOOKMARKS, Storage.HIGHLIGHTS)) {
            for (item in storage.all(store, "${book.id}:")) {
                val id = (item as? Map<*, *>)?.get("id") as? String ?: continue
                storage.put(store, "$to:$id", item)
            }
        }
        // Told while both records are there: Libri ended here leaves a pair of a book that is.
        parseBook(record)?.let { onRelink?.invoke(current, it) }
        removeRecords(book.id)
    }

    private fun removeRecords(id: String) {
        storage.delete(Storage.BOOKS, id)
        deleteCover(id)
        storage.delete(Storage.POSITIONS, id)
        storage.deletePrefix(Storage.BOOKMARKS, "$id:")
        storage.deletePrefix(Storage.HIGHLIGHTS, "$id:")
    }

    private fun writeCover(id: String, picture: ByteArray) = writeWhole(coverFile(files, id), picture)

    private fun deleteCover(id: String) {
        val file = coverFile(files, id)
        if (file.exists() && !file.delete()) throw IOException("Could not remove the cover of $id")
    }

    fun cover(id: String): ByteArray? {
        val file = coverFile(files, id)
        return if (file.isFile) file.readBytes() else null
    }

    /**
     * A book's record (read once), its file opened and its saved place, each step `told` as it is done. Nothing is
     * written: its opened time waits for its first page ([markOpened]).
     */
    fun open(id: String, told: (OpenStep) -> Unit = {}): OpenedBook {
        val book = book(id) ?: throw IOException(GONE)
        told(OpenStep.RECORD)
        val file = files.open(book.file.uri) ?: throw IOException(NOT_OPENED)
        told(OpenStep.FILE)
        val position = parsePosition(storage.get(Storage.POSITIONS, id))
        told(OpenStep.PLACE)
        return OpenedBook(book, file, position)
    }

    /** [open] for a book whose file the app still holds: its saved place, nothing written. */
    fun reopen(id: String, told: (OpenStep) -> Unit = {}): ReadingPosition? {
        if (book(id) == null) throw IOException(GONE)
        told(OpenStep.RECORD)
        return parsePosition(storage.get(Storage.POSITIONS, id)).also { told(OpenStep.PLACE) }
    }

    /** A book's opened time set, for the shelf's order: once its first page shows, off the opening's way. */
    fun markOpened(id: String) {
        try {
            updateBook(id) { current -> bookFields(current).apply { put("opened", now()) } }
        } catch (error: Exception) {
            System.err.println("Opened time not saved: $error")
        }
    }

    /** As [open] reads it, setting nothing. */
    fun savedPosition(id: String): ReadingPosition? = parsePosition(storage.get(Storage.POSITIONS, id))

    fun savePosition(id: String, position: ReadingPosition) {
        storage.put(Storage.POSITIONS, id, positionFields(position))
        updateBook(id) { book ->
            bookFields(book).apply {
                put("progress", position.fraction)
                put("chapter", position.chapter)
                put("opened", now())
            }
        }
    }
}

/** A folder inside one the library watches, or holding one (`watched`: its name). */
class NestedFolder(val watched: String) : IllegalArgumentException("This folder overlaps one Libri watches: $watched")

/**
 * The watched folder that `uri` is inside of or holds, or null. A tree URI ends in its document id
 * ("primary:Documents/Books"), inside another when it starts with the other's and a "/" (or the other is "primary:").
 */
fun nestedFolder(uri: String, watched: List<FolderRef>): FolderRef? {
    val path = treePath(uri)
    return watched.firstOrNull { w ->
        val other = treePath(w.uri)
        path == other || inside(path, other) || inside(other, path)
    }
}

private fun treePath(uri: String): String {
    val at = uri.indexOf("/tree/")
    if (at < 0) return uri.trimEnd('/')
    val id = uri.substring(at + 6).substringBefore("/document/")
    val authority = uri.substring(0, at)
    return authority + "|" + try { URLDecoder.decode(id, "UTF-8") } catch (_: Exception) { id }
}

private fun inside(path: String, folder: String): Boolean =
    path.startsWith(if (folder.endsWith(":") || folder.endsWith("/")) folder else "$folder/")
