package libri.app.screens.library

import android.content.Context
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.platform.AndroidFiles
import libri.app.shared.Backups
import libri.app.shared.CoverCache
import libri.app.shared.KeptBooks
import libri.app.shell.Token
import libri.app.shell.said
import libri.core.library.FolderFile
import libri.core.library.ImportReport
import libri.core.library.NestedFolder
import libri.core.library.ProgressCallback
import libri.core.library.SHELF_TYPES
import libri.core.library.ShelfDiffers
import libri.core.library.Sortable
import libri.core.library.shelfDiffers
import libri.core.library.shelfType
import libri.core.library.sortable
import libri.core.library.toContinue
import libri.core.model.BookRecord
import libri.core.platform.FileRef
import libri.core.platform.FolderRef

/**
 * The Read tab (Shelf): the books, the one read last read ahead, covers sought where there are none, and adding books and
 * folders.
 */
class ShelfPage(context: Context, screen: LibraryScreen) : Shelf<BookRecord, BookCell>(context, screen,
    CoverCache({ id, width, done -> context.libri.pictures.cover(id, width, done) }) { id -> context.libri.pictures.coverTint(id) },
    Strings.Library::books, Strings.Library.ADD_A_BOOK, Strings.Library.ADD_FOLDER, Strings.Library.NO_BOOKS) {
    override val audio: Boolean get() = false
    private val token = Token()

    override fun idOf(item: BookRecord): String = item.id
    override fun sorted(item: BookRecord): Sortable = sortable(item)
    override fun typeOf(item: BookRecord): String = shelfType(item.format)
    override fun kinds(counts: Map<String, Int>): List<String> = SHELF_TYPES.filter { (counts[it] ?: 0) > 0 || it in hiddenTypes }
    override fun bareCell(): BookCell = BookCell(context, covers, painter)
    override fun bind(cell: BookCell, item: BookRecord, list: Boolean, picking: Boolean, picked: Boolean) {
        cell.list = list
        cell.picking = picking
        cell.picked = picked
        cell.bind(item, sort)
    }
    override fun listHeight(): Int = ShelfRow.height(context, BookCell.LIST_COVER_W * BookCell.RATIO)
    override fun cardHeight(w: Int): Int = BookCell.cardHeight(context, w)
    override fun open(item: BookRecord) = screen.open(item)
    override fun differs(): ShelfDiffers = shelfDiffers(sort, reversed, filter, hiddenTypes)
    override fun keep(sort: String, reversed: Boolean, view: String, hidden: Set<String>) {
        val s = app.settings
        val hiddenList = SHELF_TYPES.filter { it in hidden }
        if (s.bookSort != sort || s.bookSortReverse != reversed || s.shelfView != view || s.shelfHiddenTypes != hiddenList) {
            app.saveSettings(s.copy(bookSort = sort, bookSortReverse = reversed, shelfView = view, shelfHiddenTypes = hiddenList))
        }
    }

    private fun host() = screen.host

    override fun reload() {
        val ticket = token.next()
        app.threads.load({ app.library.books() }) { books ->
            if (!token.isCurrent(ticket)) return@load
            val s = app.settings
            took(books, s.bookSort, s.bookSortReverse, s.shelfView, s.shelfHiddenTypes)
            if (!coversSought) {
                coversSought = true
                seekCovers()
            }
            readAhead()
        }
    }

    /**
     * The book read last is read ahead (KeptBooks), once the covers have had their turn, so it opens at once; again whenever
     * nothing is kept any more.
     */
    fun readAhead() {
        if (!loaded || !KeptBooks.isEmpty()) return
        toContinue(all) { it.opened }?.let { b -> postDelayed({ KeptBooks.warm(app, b) }, WARM_AFTER_MS) }
    }

    private var coversSought = false

    /**
     * Books with no cover on the phone (a library from a backup carries none) are read for one, one book at a time, so the
     * shelf's own reads on the database thread go in between.
     */
    private fun seekCovers() {
        app.threads.load({ app.library.booksWithoutCovers() }) { ids -> seekCover(ids, 0) }
    }

    private fun seekCover(ids: List<String>, i: Int) {
        if (i >= ids.size || !isAttachedToWindow && i > 0) return
        val id = ids[i]
        app.threads.load({ app.library.findCover(id) }) { found ->
            if (found != null) {
                covers.forget(id)
                all = all.map { if (it.id == id) found else it }
                shown = shown.map { if (it.id == id) found else it }
                grid.refresh()
            }
            seekCover(ids, i + 1)
        }
    }

    // ---------- Adding ----------

    /** Books picked one by one; `then` runs once they are in. */
    override fun addFiles(then: (() -> Unit)?) = filesOrFolder({ pickFiles(then) }, { pickFolder(then) })

    private fun pickFiles(then: (() -> Unit)?) {
        app.platform.files.pickFiles(true, listOf("*/*")) { refs ->
            if (refs.isEmpty()) return@pickFiles
            app.threads.importing({ runCatching { app.library.add(refs, null, progress()) } }) { result ->
                result.onSuccess { report -> after(report) }
                    .onFailure { host().toast(said(it, Strings.Errors.NOT_ADDED)) }
                then?.invoke()
            }
        }
    }

    /** A folder of books, its new files shown to pick from; the folder is kept once Add is tapped. */
    override fun addFolder(then: (() -> Unit)?) {
        host().sheets.show(FolderNoteSheet({ pickFolder(then) }, { addFiles(then) }))
    }

    private fun pickFolder(then: (() -> Unit)?) {
        app.platform.files.pickFolder { folder ->
            folder ?: return@pickFolder
            folderPicked(folder, then)
        }
    }

    /**
     * A folder that holds Libri's automatic backup first offers to bring that library back; taken up, nothing is added
     * here. A folder with nothing new in it is kept at once.
     */
    fun folderPicked(folder: FolderRef, then: (() -> Unit)? = null) {
        Backups.offerFolderBackup(host(), folder) { comingBack ->
            if (comingBack) return@offerFolderBackup
            app.threads.importing({
                runCatching {
                    val scan = app.library.scanFolder(folder)
                    Triple(scan, app.library.skippedFiles(), app.library.likelyCopies(scan.fresh))
                }
            }) { result ->
                result.onSuccess { (scan, skipped, copies) ->
                    if (scan.fresh.isEmpty()) keepFolder(folder, scan.known)
                    else {
                        val found = Found(scan.fresh.map { FolderFile(it, folder) }, emptyList(), skipped, copies)
                        host().screens.push(FoundScreen(found, Strings.Library.addFrom(folder.name)) { books, _, leftOut ->
                            addPicked(folder, found, books.map { it.ref }, leftOut)
                        })
                    }
                }.onFailure { host().toast(if (it is NestedFolder) Strings.Errors.nestedFolder(it.watched) else said(it, Strings.Errors.NOT_ADDED)) }
                then?.invoke()
            }
        }
    }

    private fun keepFolder(folder: FolderRef, known: Int) {
        app.threads.importing({ runCatching { app.library.addFromFolder(folder, emptyList()) } }) { result ->
            result.onSuccess { host().toast(if (known > 0) Strings.Library.FOLDER_ALL_THERE else Strings.Library.FOLDER_EMPTY) }
                .onFailure { host().toast(said(it, Strings.Errors.NOT_ADDED)) }
        }
    }

    /** What was picked from a folder added, the folder kept, the rest remembered as left out. */
    private fun addPicked(folder: FolderRef, found: Found, refs: List<FileRef>, leftOut: List<String>) {
        host().toast(Strings.Library.ADDING)
        app.threads.importing({
            runCatching {
                val report = app.library.addFromFolder(folder, refs, progress())
                app.library.setSkippedFiles(found.skippedAfter(leftOut))
                report
            }
        }) { result ->
            result.onSuccess { report -> if (refs.isEmpty()) host().toast(Strings.Library.FOLDER_KEPT) else after(report) }
                .onFailure { host().toast(said(it, Strings.Errors.NOT_ADDED)) }
        }
    }

    /** A book sent from another app. */
    fun addUri(uri: String) {
        app.threads.importing({
            runCatching {
                val ref = (app.platform.files as AndroidFiles).fromIntent(uri) ?: error(Strings.Errors.NOT_ADDED)
                app.library.add(listOf(ref), null, progress())
            }
        }) { result ->
            result.onSuccess { report -> after(report) }
                .onFailure { host().toast(said(it, Strings.Errors.NOT_ADDED)) }
        }
    }

    /** The failed and the skipped are counted too, so "9 books added" never hides 3 that failed. */
    private fun after(report: ImportReport) {
        host().toast(Strings.Library.addReport(report.added, report.skipped, report.failed.size, report.failed.firstOrNull()?.reason, report.copies?.size ?: 0))
        reload()
    }

    /** How far adding has come, a line kept at the foot until the report replaces it. Told on the import thread. */
    private fun progress(): ProgressCallback = { done, total, _ ->
        app.threads.main { host().toast(Strings.Library.adding(done, total), keep = true) }
    }

    companion object {
        /** How long after the shelf first shows its books the one read last is read ahead. */
        private const val WARM_AFTER_MS = 1500L
        /** Between covers on the grid, and the narrowest a cover may be (three across on a phone), in dp. */
        const val GRID_GAP = 6f
        const val MIN_COVER = 96f
        /** The narrowest a cover may be as a share of the screen's shorter side: on a tablet the covers grow with it. */
        private const val COVER_BY_SCREEN = 0.17f

        /** The narrowest a cover may be, in px: [MIN_COVER] on a phone, a share of the shorter side on a larger screen. */
        fun leastCover(context: Context): Int =
            Tokens.dp(context, maxOf(MIN_COVER, context.resources.configuration.smallestScreenWidthDp * COVER_BY_SCREEN))
    }
}
