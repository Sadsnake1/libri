package libri.app.screens.library

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import libri.app.shared.CoverCache
import libri.app.shell.Sheet
import libri.core.library.AUDIO_FILTER_LABELS
import libri.core.library.Grants
import libri.core.library.SHELF_FILTER_LABELS
import libri.core.library.SHELF_SORT_MENU
import libri.core.library.ShelfDiffers
import libri.core.library.ShelfFilter
import libri.core.library.ShelfSearch
import libri.core.library.ShelfSort
import libri.core.library.ShelfView
import libri.core.library.SortChoice
import libri.core.library.Sortable
import libri.core.library.shelfDiffers
import libri.core.library.shelfSortLabel
import libri.core.library.shelfState
import libri.core.library.sortShelf
import libri.core.library.sortWords
import kotlin.math.max

/**
 * A tab of the library: its books or its audiobooks as a grid of covers or a list. They are read once on the database
 * thread; sorting, filtering, searching and picking run on what is in memory. The Read and Listen tabs (ShelfPage,
 * AudioShelfPage) say what is their own: what is read, the cells, the words, and adding.
 */
abstract class Shelf<T : Any, C : View>(
    context: Context,
    protected val screen: LibraryScreen,
    protected val covers: CoverCache,
    countWords: (Int) -> String,
    addWords: String,
    folderWords: String,
    private val noneWords: String,
) : FrameLayout(context) {
    protected val app = context.libri
    protected val grid = ShelfGrid(context)
    protected val painter = MadeCoverPainter(context)
    private val sortRow = SortRow(context, countWords)
    private val welcome: View
    private val none: Label

    protected var all: List<T> = emptyList()
    /** Those taken off the shelf with Undo still on offer (LibraryScreen.removeLater): not shown, not yet out of Libri. */
    var leaving: Set<String> = emptySet()
        set(value) { field = value; reload() }
    protected var shown: List<T> = emptyList()
    protected var loaded = false

    /** The order, its direction and the view are kept in the settings; the filter for this session only. */
    var sort = ShelfSort.RECENT
        private set
    var reversed = false
        private set
    var view = ShelfView.GRID
        private set
    var filter = ShelfFilter.ALL
        private set
    /** The kinds of file left off the shelf, as the settings keep them. */
    var hiddenTypes: Set<String> = emptySet()
        private set

    /** The Listen tab, whose words are its own ("Listening"). */
    abstract val audio: Boolean
    protected abstract fun idOf(item: T): String
    protected abstract fun sorted(item: T): Sortable
    protected abstract fun typeOf(item: T): String
    /** The kinds of file on the shelf, and any left out, in the sheet's order. */
    abstract fun kinds(counts: Map<String, Int>): List<String>
    /** A cell drawn with this shelf's covers, also for the search's page. */
    abstract fun bareCell(): C
    protected abstract fun bind(cell: C, item: T, list: Boolean, picking: Boolean, picked: Boolean)
    /** A cell's height in the list, and on the grid at the width `w`. */
    protected abstract fun listHeight(): Int
    protected abstract fun cardHeight(w: Int): Int
    protected abstract fun open(item: T)
    /** What differs from the usual, told over the shelf. */
    protected abstract fun differs(): ShelfDiffers
    /** Kept in the settings, where it changed. */
    protected abstract fun keep(sort: String, reversed: Boolean, view: String, hidden: Set<String>)
    /** Reads the shelf (on the database thread) and draws it. */
    abstract fun reload()
    abstract fun addFiles(then: (() -> Unit)? = null)
    abstract fun addFolder(then: (() -> Unit)? = null)

    init {
        grid.gapX = Tokens.dp(context, ShelfPage.GRID_GAP)
        // A cover stands CoverFrame.SIDE inside its cell, so the outer covers' edges fall on the bars' frame lines.
        grid.side = Tokens.dp(context, Tokens.SIDE - CoverFrame.SIDE)
        grid.padTop = Tokens.dp(context, Tokens.S4)
        grid.columnsFor = { inner -> if (view == ShelfView.LIST) 1 else max(1, (inner + grid.gapX) / (ShelfPage.leastCover(context) + grid.gapX)) }
        grid.heightFor = { w, _ -> if (view == ShelfView.LIST) listHeight() else cardHeight(w) }
        grid.header = sortRow
        grid.pull = Pull(context, { grid.pullRoom = it }, Strings.Listen.LOOKING_IN_FOLDERS) { done -> screen.pullLook(done) }
        sortRow.setOnClickListener { screen.host.sheets.show(SortFilterSheet(this)) }
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        welcome = shelfWelcome(context, addWords, { addFiles() }, folderWords) { addFolder() }
        addView(welcome, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        none = emptyLine(context, EmptyPlace.SCREEN)
        addView(none, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        welcome.visibility = GONE
        none.visibility = GONE
    }

    /** What was read, drawn: with the order and view of the settings the first time. */
    protected fun took(items: List<T>, sort: String, reversed: Boolean, view: String, hidden: Collection<String>) {
        all = items
        if (!loaded) {
            this.sort = sort
            this.reversed = reversed
            this.view = view
            hiddenTypes = hidden.toSet()
            grid.requestLayout()
        }
        loaded = true
        arrange()
    }

    private fun arrange() {
        val filtered = all.filter { b ->
            idOf(b) !in leaving &&
                (filter == ShelfFilter.ALL || shelfState(sorted(b)) == filter) &&
                (hiddenTypes.isEmpty() || typeOf(b) !in hiddenTypes)
        }
        shown = sortShelf(filtered, sort, ::sorted).let { if (reversed) it.reversed() else it }
        // What is picked and no longer shown is let go, so an action such as Remove never takes away what is out of sight.
        if (picked.isNotEmpty() && picked.retainAll(shown.mapTo(HashSet()) { idOf(it) })) onPicked?.invoke()
        val differs = differs()
        sortRow.set(if (differs.sort || differs.filter) sortWords(sort, reversed, audio) else null, shown.size)
        welcome.visibility = if (loaded && all.isEmpty()) VISIBLE else GONE
        none.visibility = if (all.isNotEmpty() && shown.isEmpty()) VISIBLE else GONE
        none.text = noneWords
        // The list's rows touch.
        grid.gapY = if (view == ShelfView.LIST) 0 else Tokens.dp(context, BookCell.ROW_GAP)
        grid.show(shown.size, ::makeCell) { v, i ->
            @Suppress("UNCHECKED_CAST")
            bind(v as C, shown[i], list = view == ShelfView.LIST, picking = selecting, picked = idOf(shown[i]) in picked)
        }
        screen.shelvesChanged()
    }

    /** Those picked, by id, in the order picked: holding a cover starts selecting, a tap then picks or unpicks. */
    val picked = LinkedHashSet<String>()

    /** From a hold on a cover until closed (its ×, Back, an action done), with none picked too. */
    var selecting = false
        private set

    var onPicked: (() -> Unit)? = null

    private fun makeCell(): View {
        val cell = bareCell()
        cell.isClickable = true
        cell.setOnClickListener {
            val i = grid.indexOf(cell).takeIf { it >= 0 } ?: return@setOnClickListener
            if (selecting) pick(idOf(shown[i])) else open(shown[i])
        }
        cell.setOnLongClickListener {
            grid.indexOf(cell).takeIf { it >= 0 }?.let { i -> if (!selecting) { selecting = true; picked.clear() }; pick(idOf(shown[i])) }
            true
        }
        return cell
    }

    fun pick(id: String) {
        if (!picked.add(id)) picked.remove(id)
        grid.refresh()
        onPicked?.invoke()
    }

    /** All those shown picked, or none when every one already is; selecting goes on. */
    fun pickAll() {
        val ids = shown.map { idOf(it) }
        if (picked.containsAll(ids)) picked.clear() else picked.addAll(ids)
        grid.refresh()
        onPicked?.invoke()
    }

    fun allPicked(): Boolean = shown.isNotEmpty() && shown.all { idOf(it) in picked }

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

    fun pickedBooks(): List<T> = all.filter { idOf(it) in picked }

    /**
     * Those whose title or author hold these words, in the shelf's order, whatever the filter shows (the search's page,
     * SearchPage). Main thread.
     */
    fun matching(words: String): List<T> {
        val search = ShelfSearch(words)
        val hits = all.filter { b -> idOf(b) !in leaving && sorted(b).let { search.finds(it.title, it.author) } }
        return sortShelf(hits, sort, ::sorted).let { if (reversed) it.reversed() else it }
    }

    fun choose(sort: String = this.sort, reversed: Boolean = this.reversed, view: String = this.view, filter: String = this.filter, hidden: Set<String> = this.hiddenTypes) {
        val newView = view != this.view
        this.sort = sort
        this.reversed = reversed
        this.view = view
        this.filter = filter
        this.hiddenTypes = hidden
        keep(sort, reversed, view, hidden)
        if (newView) {
            grid.requestLayout()
            grid.scrollToTop()
        }
        arrange()
    }

    /** How many of each kind of file are on the shelf. */
    fun typeCounts(): Map<String, Int> = all.groupingBy(::typeOf).eachCount()

    /** How many each filter shows. */
    fun counts(): Map<String, Int> = ShelfFilter.VALUES.associateWith { f -> if (f == ShelfFilter.ALL) all.size else all.count { shelfState(sorted(it)) == f } }

    fun repaint() {
        grid.refresh()
        sortRow.invalidate()
        invalidate()
    }

    fun topRoom(px: Int) = grid.roomAbove(px)

    fun bottomRoom(px: Int) = grid.roomBelow(px)

    fun page(forward: Boolean) = grid.page(forward)

    /** Files picked one by one (`files`), or, near the most lasting permissions Android keeps, a folder offered instead (Grants). */
    protected fun filesOrFolder(files: () -> Unit, folder: () -> Unit) {
        app.threads.load({ app.platform.files.keptGrants() }) { kept ->
            if (Grants.nearMost(kept)) screen.host.sheets.show(GrantsNoteSheet(kept, folder, files)) else files()
        }
    }
}

/** An empty shelf: its two keys, adding one and adding a folder, and nothing else. */
private fun shelfWelcome(context: Context, addWords: String, add: () -> Unit, folderWords: String, addFolder: () -> Unit): View =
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

/** Sort and filter: covers or list, the order, which of them show, the file types, and a key that puts them back. */
class SortFilterSheet(private val shelf: Shelf<*, *>) : Sheet() {
    override fun create(context: Context): View {
        val panel = SheetPanel(context, Strings.Sort.TITLE, host.bottomInset())
        panel.viewSwitch(context, shelf.view) { shelf.choose(view = it) }
        val reset = WideKey(context, Strings.Sort.RESET, icon = Icon.Undo, chevron = false)
        fun showReset() {
            val d = shelfDiffers(shelf.sort, shelf.reversed, shelf.filter, shelf.hiddenTypes)
            reset.visibility = if (d.sort || d.filter) View.VISIBLE else View.GONE
        }
        val sorts = panel.sortBoxes(context, 3, SHELF_SORT_MENU, { shelfSortLabel(it, shelf.audio) }, { SortChoice(shelf.sort, shelf.reversed) },
            { shelf.choose(sort = it.by, reversed = it.reversed) }) { showReset() }
        val counts = shelf.counts()
        val labels = if (shelf.audio) AUDIO_FILTER_LABELS else SHELF_FILTER_LABELS
        val filters = panel.showTrack(context, ShelfFilter.VALUES.map { labels.getValue(it) }, ShelfFilter.VALUES.map { counts[it] ?: 0 },
            ShelfFilter.VALUES.indexOf(shelf.filter)) { shelf.choose(filter = ShelfFilter.VALUES[it]); showReset() }
        var showTicks: () -> Unit = {}
        // The kinds of file shown: a tap leaves one out or brings it back, never the last one shown. Only the kinds on the
        // shelf (and any left out) have a tick; one kind alone needs none.
        val typeCounts = shelf.typeCounts()
        val kinds = shelf.kinds(typeCounts)
        if (kinds.size > 1) {
            panel.heading(Strings.Sort.TYPES)
            val types = FlowRow(context)
            val chips = kinds.map { kind -> TickChip(context, "${kind.uppercase()} ${typeCounts[kind] ?: 0}") }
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
