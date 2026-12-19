package libri.app.screens.library

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.max
import libri.app.kit.EmptyPlace
import libri.app.kit.FlowRow
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Pull
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.TickChip
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.platform.AndroidFiles
import libri.app.shared.Backups
import libri.app.shared.CoverCache
import libri.app.shared.KeptBooks
import libri.app.shell.Sheet
import libri.app.shell.Token
import libri.app.shell.said
import libri.core.library.FolderFile
import libri.core.library.Grants
import libri.core.library.ImportReport
import libri.core.library.NestedFolder
import libri.core.library.ProgressCallback
import libri.core.library.SHELF_FILTER_LABELS
import libri.core.library.SHELF_SORT_MENU
import libri.core.library.SHELF_TYPES
import libri.core.library.SHELF_TYPE_LABELS
import libri.core.library.ShelfFilter
import libri.core.library.ShelfSort
import libri.core.library.ShelfView
import libri.core.library.SortChoice
import libri.core.library.shelfDiffers
import libri.core.library.shelfSortLabel
import libri.core.library.shelfState
import libri.core.library.shelfType
import libri.core.library.sortShelf
import libri.core.library.sortWords
import libri.core.library.sortable
import libri.core.library.toContinue
import libri.core.model.BookRecord
import libri.core.platform.FileRef
import libri.core.platform.FolderRef

/**
 * The Read tab: the book shelf as a grid or list, and adding books and folders. The books are read once on the database
 * thread; sorting, filtering and searching run on what is in memory.
 */
class ShelfPage(context: Context, private val screen: LibraryScreen) : FrameLayout(context) {
    fun page(forward: Boolean) = grid.page(forward)

    private val app = context.libri
    private val grid = ShelfGrid(context)
    private val covers = CoverCache({ id, width, done -> app.pictures.cover(id, width, done) }) { id -> app.pictures.coverTint(id) }
    private val painter = MadeCoverPainter(context)
    private val sortRow = SortRow(context, Strings.Library::books)
    private val welcome: View
    private val none: Label
    private val token = Token()

    private var all: List<BookRecord> = emptyList()
    /** Books taken off the shelf with Undo still on offer (LibraryScreen.removeLater): not shown, not yet out of Libri. */
    var leaving: Set<String> = emptySet()
        set(value) { field = value; reload() }
    private var shown: List<BookRecord> = emptyList()
    private var loaded = false

    /** The order, its direction and the view are kept in the settings; the filter for this session only. */
    var sort = ShelfSort.RECENT
        private set
    var reversed = false
        private set
    var view = ShelfView.GRID
        private set
    var filter = ShelfFilter.ALL
        private set
    /** The kinds of file left off the shelf (SHELF_TYPES), as the settings keep them. */
    var hiddenTypes: Set<String> = emptySet()
        private set

    init {
        grid.gapX = Tokens.dp(context, GRID_GAP)
        // A cover stands CoverFrame.SIDE inside its cell, so the outer covers' edges fall on the bars' frame lines.
        grid.side = Tokens.dp(context, Tokens.SIDE - CoverFrame.SIDE)
        grid.padTop = Tokens.dp(context, Tokens.S4)
        grid.columnsFor = { inner -> if (view == ShelfView.LIST) 1 else max(1, (inner + grid.gapX) / (leastCover(context) + grid.gapX)) }
        grid.heightFor = { w, _ ->
            if (view == ShelfView.LIST) ShelfRow.height(context, BookCell.LIST_COVER_W * BookCell.RATIO)
            else BookCell.cardHeight(context, w)
        }
        grid.header = sortRow
        grid.pull = Pull(context, { grid.pullRoom = it }, Strings.Listen.LOOKING_IN_FOLDERS) { done -> screen.pullLook(done) }
        sortRow.setOnClickListener { host().sheets.show(SortFilterSheet(screen)) }
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        welcome = shelfWelcome(context, Strings.Library.ADD_A_BOOK, { addFiles() }, Strings.Library.ADD_FOLDER) { addFolder() }
        addView(welcome, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        none = emptyLine(context, EmptyPlace.SCREEN)
        addView(none, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        welcome.visibility = GONE
        none.visibility = GONE
    }

    private fun host() = screen.host

    /** Reads the books (on the database thread) and draws the shelf. */
    fun reload() {
        val ticket = token.next()
        app.threads.load({ app.library.books() }) { books ->
            if (!token.isCurrent(ticket)) return@load
            all = books
            if (!loaded) {
                val s = app.settings
                sort = s.bookSort
                reversed = s.bookSortReverse
                view = s.shelfView
                hiddenTypes = s.shelfHiddenTypes.toSet()
                grid.requestLayout()
            }
            loaded = true
            arrange()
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

    private fun arrange() {
        val filtered = all.filter { b ->
            b.id !in leaving &&
                (filter == ShelfFilter.ALL || shelfState(sortable(b)) == filter) &&
                (hiddenTypes.isEmpty() || shelfType(b.format) !in hiddenTypes)
        }
        shown = sortShelf(filtered, sort, ::sortable).let { if (reversed) it.reversed() else it }
        // What is picked and no longer shown is let go, so an action such as Remove never takes books out of sight.
        if (picked.isNotEmpty() && picked.retainAll(shown.mapTo(HashSet()) { it.id })) onPicked?.invoke()
        val differs = shelfDiffers(sort, reversed, filter, hiddenTypes)
        sortRow.set(if (differs.sort || differs.filter) sortWords(sort, reversed, false) else null, shown.size)
        welcome.visibility = if (loaded && all.isEmpty()) VISIBLE else GONE
        none.visibility = if (all.isNotEmpty() && shown.isEmpty()) VISIBLE else GONE
        none.text = Strings.Library.NO_BOOKS
        // The list's rows touch.
        grid.gapY = if (view == ShelfView.LIST) 0 else Tokens.dp(context, BookCell.ROW_GAP)
        grid.show(shown.size, ::makeCell) { v, i ->
            (v as BookCell).also { it.list = view == ShelfView.LIST; it.picking = selecting; it.picked = shown[i].id in picked }.bind(shown[i], sort)
        }
        screen.shelvesChanged()
    }

    /** The books picked, by id, in the order picked: holding a cover starts selecting, a tap then picks or unpicks. */
    val picked = LinkedHashSet<String>()

    /** From a hold on a cover until closed (its ×, Back, an action done), with none picked too. */
    var selecting = false
        private set

    var onPicked: (() -> Unit)? = null

    private fun makeCell(): View {
        val cell = BookCell(context, covers, painter)
        cell.isClickable = true
        cell.setOnClickListener {
            val i = grid.indexOf(cell).takeIf { it >= 0 } ?: return@setOnClickListener
            if (selecting) pick(shown[i].id) else screen.open(shown[i])
        }
        cell.setOnLongClickListener {
            grid.indexOf(cell).takeIf { it >= 0 }?.let { i -> if (!selecting) { selecting = true; picked.clear() }; pick(shown[i].id) }
            true
        }
        return cell
    }

    fun pick(id: String) {
        if (!picked.add(id)) picked.remove(id)
        grid.refresh()
        onPicked?.invoke()
    }

    /** Every book shown picked, or none when every one already is; selecting goes on. */
    fun pickAll() {
        val ids = shown.map { it.id }
        if (picked.containsAll(ids)) picked.clear() else picked.addAll(ids)
        grid.refresh()
        onPicked?.invoke()
    }

    fun allPicked(): Boolean = shown.isNotEmpty() && shown.all { it.id in picked }

    /** Selecting ends, nothing picked. */
    fun unpickAll() {
        if (!selecting && picked.isEmpty()) return
        selecting = false
        picked.clear()
        grid.refresh()
        onPicked?.invoke()
    }

    /** Lets go of the decoded covers; decoded again as drawn. Main thread. */
    fun trimCovers() = covers.clear()

    fun pickedBooks(): List<BookRecord> = all.filter { it.id in picked }

    /**
     * The books whose title or author hold these words, in the shelf's order, whatever the filter shows (the search's page,
     * SearchPage). Main thread.
     */
    fun matching(words: String): List<BookRecord> {
        val q = words.trim().lowercase()
        val hits = all.filter { b -> b.id !in leaving && "${b.title} ${b.author}".lowercase().contains(q) }
        return sortShelf(hits, sort, ::sortable).let { if (reversed) it.reversed() else it }
    }

    /** A cell drawn with this shelf's covers, for the search's page. */
    fun bareCell(): BookCell = BookCell(context, covers, painter)

    fun choose(sort: String = this.sort, reversed: Boolean = this.reversed, view: String = this.view, filter: String = this.filter, hidden: Set<String> = this.hiddenTypes) {
        val newView = view != this.view
        this.sort = sort
        this.reversed = reversed
        this.view = view
        this.filter = filter
        this.hiddenTypes = hidden
        val s = app.settings
        val hiddenList = SHELF_TYPES.filter { it in hidden }
        if (s.bookSort != sort || s.bookSortReverse != reversed || s.shelfView != view || s.shelfHiddenTypes != hiddenList) {
            app.saveSettings(s.copy(bookSort = sort, bookSortReverse = reversed, shelfView = view, shelfHiddenTypes = hiddenList))
        }
        if (newView) {
            grid.requestLayout()
            grid.scrollToTop()
        }
        arrange()
    }

    /** How many books of each kind of file are on the shelf. */
    fun typeCounts(): Map<String, Int> = all.groupingBy { shelfType(it.format) }.eachCount()

    /** How many books each filter shows. */
    fun counts(): Map<String, Int> = ShelfFilter.VALUES.associateWith { f -> if (f == ShelfFilter.ALL) all.size else all.count { shelfState(sortable(it)) == f } }

    fun repaint() {
        grid.refresh()
        sortRow.invalidate()
        invalidate()
    }

    fun topRoom(px: Int) = grid.roomAbove(px)

    fun bottomRoom(px: Int) = grid.roomBelow(px)

    // ---------- Adding ----------

    /** Books picked one by one; `then` runs once they are in. */
    fun addFiles(then: (() -> Unit)? = null) {
        // Near the most lasting permissions Android keeps, a folder is offered instead (Grants).
        app.threads.load({ app.platform.files.keptGrants() }) { kept ->
            if (Grants.nearMost(kept)) host().sheets.show(GrantsNoteSheet(kept, { pickFolder(then) }, { pickFiles(then) }))
            else pickFiles(then)
        }
    }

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
    fun addFolder(then: (() -> Unit)? = null) {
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

/** An empty shelf: its two keys, adding one and adding a folder, and nothing else. */
internal fun shelfWelcome(context: Context, addWords: String, add: () -> Unit, folderWords: String, addFolder: () -> Unit): View =
    LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val side = Tokens.dp(context, 48f)
        setPadding(side, 0, side, 0)
        // Raised keys throw their shadows into the padding: it does not clip them.
        clipChildren = false
        clipToPadding = false
        val one = WideKey(context, addWords, icon = Icon.Plus, chevron = false).also { it.strong = true }
        one.onTap(add)
        addView(one, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val folder = WideKey(context, folderWords, icon = Icon.FolderAdd, chevron = false)
        folder.onTap(addFolder)
        addView(folder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
    }

/** Sort and filter: covers or list, the order, which books show, the file types, and a key that puts them back. */
class SortFilterSheet(private val screen: LibraryScreen) : Sheet() {
    override fun create(context: Context): View {
        val shelf = screen.shelf
        val panel = SheetPanel(context, Strings.Sort.TITLE, host.bottomInset())
        panel.viewSwitch(context, shelf.view) { shelf.choose(view = it) }
        val reset = WideKey(context, Strings.Sort.RESET, icon = Icon.Undo, chevron = false)
        fun showReset() {
            val d = shelfDiffers(shelf.sort, shelf.reversed, shelf.filter, shelf.hiddenTypes)
            reset.visibility = if (d.sort || d.filter) View.VISIBLE else View.GONE
        }
        val sorts = panel.sortBoxes(context, 3, SHELF_SORT_MENU, { shelfSortLabel(it, false) }, { SortChoice(shelf.sort, shelf.reversed) },
            { shelf.choose(sort = it.by, reversed = it.reversed) }) { showReset() }
        val counts = shelf.counts()
        val filters = panel.showTrack(context, ShelfFilter.VALUES.map { SHELF_FILTER_LABELS.getValue(it) }, ShelfFilter.VALUES.map { counts[it] ?: 0 },
            ShelfFilter.VALUES.indexOf(shelf.filter)) { shelf.choose(filter = ShelfFilter.VALUES[it]); showReset() }
        var showTicks: () -> Unit = {}
        // The kinds of file shown: a tap leaves one out or brings it back, never the last one shown. Only the kinds on the
        // shelf (and any left out) have a tick; one kind alone needs none.
        val typeCounts = shelf.typeCounts()
        val kinds = SHELF_TYPES.filter { (typeCounts[it] ?: 0) > 0 || it in shelf.hiddenTypes }
        if (kinds.size > 1) {
            panel.heading(Strings.Sort.TYPES)
            val types = FlowRow(context)
            val chips = kinds.map { kind -> TickChip(context, "${SHELF_TYPE_LABELS.getValue(kind)} ${typeCounts[kind] ?: 0}") }
            showTicks = { chips.forEachIndexed { i, c -> c.on = kinds[i] !in shelf.hiddenTypes } }
            showTicks()
            chips.forEachIndexed { i, chip ->
                chip.onTap {
                    val hidden = shelf.hiddenTypes.toMutableSet()
                    if (kinds[i] in hidden) hidden.remove(kinds[i]) else hidden.add(kinds[i])
                    if (kinds.all { it in hidden }) return@onTap
                    shelf.choose(hidden = hidden.toSet())
                    showTicks()
                    showReset()
                }
                types.addView(chip)
            }
            panel.body.addView(types)
        }
        reset.onTap {
            shelf.choose(sort = ShelfSort.RECENT, reversed = false, filter = ShelfFilter.ALL, hidden = emptySet())
            sorts.selected = SHELF_SORT_MENU.indexOf(ShelfSort.RECENT)
            sorts.arrowUp = false
            filters.selected = ShelfFilter.VALUES.indexOf(ShelfFilter.ALL)
            showTicks()
            showReset()
        }
        showReset()
        panel.body.addView(reset,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S5) })
        return panel
    }
}

