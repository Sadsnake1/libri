package libri.app.screens.library

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.max
import libri.app.kit.FlowRow
import libri.app.kit.TickChip
import libri.app.kit.EmptyPlace
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Pull
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.shared.CoverCache
import libri.app.shell.CrashLog
import libri.app.shell.Sheet
import libri.app.shell.Token
import libri.app.shell.said
import libri.core.audio.audioCoverName
import libri.core.audio.isAudioName
import libri.core.library.AUDIO_FILTER_LABELS
import libri.core.library.Grants
import libri.core.library.SHELF_SORT_MENU
import libri.core.library.ShelfFilter
import libri.core.library.ShelfSort
import libri.core.library.ShelfView
import libri.core.library.SortChoice
import libri.core.library.audioType
import libri.core.library.shelfDiffers
import libri.core.library.shelfSortLabel
import libri.core.library.shelfState
import libri.core.library.sortShelf
import libri.core.library.sortWords
import libri.core.library.sortable
import libri.core.model.AudiobookRecord

/**
 * The Listen tab: the audiobooks as square covers or a list, as the Read shelf has its books, and adding audiobooks and
 * folders of them. Read once on the database thread; sorting, filtering and searching run on what is in memory.
 */
class AudioShelfPage(context: Context, private val screen: LibraryScreen) : FrameLayout(context) {
    fun page(forward: Boolean) = grid.page(forward)

    private val app = context.libri
    private val grid = ShelfGrid(context)
    private val covers = CoverCache({ id, width, done -> app.pictures.cover(audioCoverName(id), width, done) }) { id -> app.pictures.coverTint(audioCoverName(id)) }
    private val painter = MadeCoverPainter(context)
    private val sortRow = SortRow(context, Strings.Listen::audiobooks)
    private val welcome: View
    private val none: Label
    private val token = Token()

    private var all: List<AudiobookRecord> = emptyList()
    /** Audiobooks taken off the shelf with Undo still on offer (LibraryScreen.removeLater): not shown, not yet out of Libri. */
    var leaving: Set<String> = emptySet()
        set(value) { field = value; reload() }
    /** The audiobooks paired with a book, read with the shelf. */
    private var paired: Set<String> = emptySet()
    private var shown: List<AudiobookRecord> = emptyList()
    private var loaded = false

    var sort = ShelfSort.RECENT
        private set
    var reversed = false
        private set
    var view = ShelfView.GRID
        private set
    var filter = ShelfFilter.ALL
        private set

    init {
        grid.gapX = Tokens.dp(context, ShelfPage.GRID_GAP)
        // A cover stands CoverFrame.SIDE inside its cell, so the outer covers' edges fall on the bars' frame lines.
        grid.side = Tokens.dp(context, Tokens.SIDE - CoverFrame.SIDE)
        grid.padTop = Tokens.dp(context, Tokens.S4)
        grid.columnsFor = { inner -> if (view == ShelfView.LIST) 1 else max(1, (inner + grid.gapX) / (ShelfPage.leastCover(context) + grid.gapX)) }
        grid.heightFor = { w, _ ->
            if (view == ShelfView.LIST) ShelfRow.height(context, AudioCell.LIST_COVER)
            else BookCell.cardHeight(context, w, 1f)
        }
        grid.header = sortRow
        grid.pull = Pull(context, { grid.pullRoom = it }, Strings.Listen.LOOKING_IN_FOLDERS) { done -> screen.pullLook(done) }
        sortRow.setOnClickListener { screen.host.sheets.show(AudioSortSheet(this)) }
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        welcome = shelfWelcome(context, Strings.Listen.ADD_ONE, { addFiles() }, Strings.Listen.ADD_FOLDER) { addFolder() }
        addView(welcome, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        none = emptyLine(context, EmptyPlace.SCREEN)
        addView(none, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        welcome.visibility = GONE
        none.visibility = GONE
    }

    /** Whether the old one-folder audiobooks were split this session (once, when the shelf is first read). */
    private var splitChecked = false

    fun reload() {
        val ticket = token.next()
        app.threads.load({ app.audiobooks.list() to app.sync.pairedAudio() }) { (books, pairs) ->
            if (!token.isCurrent(ticket)) return@load
            all = books
            paired = pairs
            if (!loaded) {
                val s = app.settings
                sort = s.audioSort
                hiddenTypes = s.audioHiddenTypes.toSet()
                reversed = s.audioSortReverse
                view = s.audioView
                grid.requestLayout()
            }
            loaded = true
            arrange()
            learnLengths(books)
            if (!splitChecked) {
                splitChecked = true
                splitOld()
            }
        }
    }

    /** Old one-folder audiobooks split into the books they hold, once a session. */
    private fun splitOld() {
        app.threads.load({
            // A folder that cannot be read is not a save that failed: noted and taken as nothing split, so the reader is not
            // told the storage is full.
            runCatching { app.audiobooks.splitOldFolders { id -> app.platform.audio.savedPosition(id)?.let { it.index to it.positionMs } } }
                .onFailure { e -> CrashLog.step("listen: old folders not split (${e.javaClass.simpleName})") }
                .getOrDefault(0)
        }) { split ->
            if (split > 0) {
                screen.host.toast(Strings.Listen.SPLIT)
                reload()
            }
        }
    }

    /** The lengths of the files of folder audiobooks, learned in the background where they are not known yet. */
    private val learning = HashSet<String>()
    private fun learnLengths(books: List<AudiobookRecord>) {
        for (b in books) {
            if (b.tracks.all { it.durationMs > 0 } || !learning.add(b.id)) continue
            app.threads.background {
                val lengths = b.tracks.associate { t -> t.uri to (if (t.durationMs > 0) t.durationMs else app.audioFacts.durationOf(t.uri)) }
                app.threads.store { app.audiobooks.learnDurations(b.id) { lengths[it] ?: -1L } }
            }
        }
    }

    private fun arrange() {
        val filtered = all.filter { b ->
            b.id !in leaving && (filter == ShelfFilter.ALL || shelfState(sortable(b)) == filter) && (hiddenTypes.isEmpty() || typeOf(b) !in hiddenTypes)
        }
        shown = sortShelf(filtered, sort, ::sortable).let { if (reversed) it.reversed() else it }
        // What is picked and no longer shown is let go, as on the book shelf.
        if (picked.isNotEmpty() && picked.retainAll(shown.mapTo(HashSet()) { it.id })) onPicked?.invoke()
        val differs = shelfDiffers(sort, reversed, filter)
        sortRow.set(if (differs.sort || differs.filter) sortWords(sort, reversed, true) else null, shown.size)
        welcome.visibility = if (loaded && all.isEmpty()) VISIBLE else GONE
        none.visibility = if (all.isNotEmpty() && shown.isEmpty()) VISIBLE else GONE
        none.text = Strings.Listen.NONE
        grid.gapY = if (view == ShelfView.LIST) 0 else Tokens.dp(context, BookCell.ROW_GAP)
        grid.show(shown.size, ::makeCell) { v, i ->
            (v as AudioCell).also { it.list = view == ShelfView.LIST; it.picking = selecting; it.picked = shown[i].id in picked }
                .bind(shown[i], sort, shown[i].id in paired)
        }
        screen.shelvesChanged()
    }

    /** The audiobooks picked, by id, in the order picked, as on the book shelf. */
    val picked = LinkedHashSet<String>()

    var selecting = false
        private set

    var onPicked: (() -> Unit)? = null

    private fun makeCell(): View {
        val cell = AudioCell(context, covers, painter)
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

    /** Every audiobook shown picked, or none when every one already is; selecting goes on. */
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

    fun pickedBooks(): List<AudiobookRecord> = all.filter { it.id in picked }

    /** The audiobooks whose title or author hold these words, in the shelf's order (the search's page). Main thread. */
    fun matching(words: String): List<AudiobookRecord> {
        val q = words.trim().lowercase()
        val hits = all.filter { b -> b.id !in leaving && "${b.title} ${b.author}".lowercase().contains(q) }
        return sortShelf(hits, sort, ::sortable).let { if (reversed) it.reversed() else it }
    }

    /** A cell drawn with this shelf's covers, for the search's page. */
    fun bareCell(): AudioCell = AudioCell(context, covers, painter)

    fun isPaired(id: String): Boolean = id in paired

    fun choose(sort: String = this.sort, reversed: Boolean = this.reversed, view: String = this.view, filter: String = this.filter, hidden: Set<String> = this.hiddenTypes) {
        val newView = view != this.view
        this.sort = sort
        this.reversed = reversed
        this.view = view
        this.filter = filter
        this.hiddenTypes = hidden
        val s = app.settings
        if (s.audioSort != sort || s.audioSortReverse != reversed || s.audioView != view || s.audioHiddenTypes.toSet() != hidden) {
            app.saveSettings(s.copy(audioSort = sort, audioSortReverse = reversed, audioView = view, audioHiddenTypes = hidden.toList()))
        }
        if (newView) {
            grid.requestLayout()
            grid.scrollToTop()
        }
        arrange()
    }

    /** The file types left out of the shelf (audioType), as the Read shelf's. */
    var hiddenTypes: Set<String> = emptySet()

    /** An audiobook's type: its file's, or its first track's for a folder. */
    fun typeOf(b: AudiobookRecord): String =
        audioType(if (b.source.kind == "file") b.source.file?.name ?: b.tracks.firstOrNull()?.name ?: "" else b.tracks.firstOrNull()?.name ?: "")

    fun typeCounts(): Map<String, Int> = all.groupingBy(::typeOf).eachCount()

    fun counts(): Map<String, Int> = ShelfFilter.VALUES.associateWith { f -> if (f == ShelfFilter.ALL) all.size else all.count { shelfState(sortable(it)) == f } }

    fun repaint() {
        grid.refresh()
        sortRow.invalidate()
        invalidate()
    }

    fun topRoom(px: Int) = grid.roomAbove(px)

    fun bottomRoom(px: Int) = grid.roomBelow(px)

    /** Lets go of the decoded covers; decoded again as drawn. Main thread. */
    fun trimCovers() = covers.clear()

    // ---------- Adding ----------

    /** Audio files picked one by one; `then` runs once they are in. */
    fun addFiles(then: (() -> Unit)? = null) {
        // Near the most lasting permissions Android keeps, a folder is offered instead (Grants).
        app.threads.load({ app.platform.files.keptGrants() }) { kept ->
            if (Grants.nearMost(kept)) screen.host.sheets.show(GrantsNoteSheet(kept, { pickFolder(then) }, { pickFiles(then) }))
            else pickFiles(then)
        }
    }

    private fun pickFiles(then: (() -> Unit)?) {
        app.platform.files.pickFiles(true, listOf("audio/*", "video/mp4", "application/octet-stream")) { refs ->
            if (refs.isEmpty()) return@pickFiles
            // Reading the files' tags is not the database thread's work.
            app.threads.importing({
                runCatching {
                    var added = 0
                    for (ref in refs) {
                        if (!isAudioName(ref.name)) continue
                        app.audiobooks.addFile(ref)
                        added++
                    }
                    added
                }
            }) { result ->
                result.onSuccess { added -> screen.host.toast(if (added > 0) Strings.Listen.added(added) else Strings.Listen.PICK_AUDIO) }
                    .onFailure { screen.host.toast(said(it, Strings.Errors.NOT_ADDED)) }
                reload()
                then?.invoke()
            }
        }
    }

    /** A folder of audiobooks picked; `then` runs once it is read. */
    fun addFolder(then: (() -> Unit)? = null) {
        screen.host.sheets.show(FolderNoteSheet({ pickFolder(then) }, { addFiles(then) }))
    }

    private fun pickFolder(then: (() -> Unit)?) {
        app.platform.files.pickFolder { folder ->
            folder ?: return@pickFolder
            screen.host.toast(Strings.Listen.READING_FOLDER)
            app.threads.importing({ runCatching { app.audiobooks.addFolder(folder) } }) { result ->
                result.onSuccess { records ->
                    val first = records.firstOrNull()
                    screen.host.toast(when {
                        first == null -> Strings.Listen.FOLDER_EMPTY
                        records.size == 1 -> Strings.Listen.addedOne(first.title)
                        else -> Strings.Listen.added(records.size)
                    })
                }.onFailure { screen.host.toast(said(it, Strings.Errors.NOT_ADDED)) }
                reload()
                then?.invoke()
            }
        }
    }
}

/** Sort and filter on the Listen shelf: covers or list, the order, which audiobooks show, and a key that puts them back. */
class AudioSortSheet(private val shelf: AudioShelfPage) : Sheet() {
    override fun create(context: Context): View {
        val panel = SheetPanel(context, Strings.Sort.TITLE, host.bottomInset())
        panel.viewSwitch(context, shelf.view) { shelf.choose(view = it) }
        val reset = WideKey(context, Strings.Sort.RESET, icon = Icon.Undo, chevron = false)
        fun showReset() {
            val d = shelfDiffers(shelf.sort, shelf.reversed, shelf.filter, shelf.hiddenTypes)
            reset.visibility = if (d.sort || d.filter) View.VISIBLE else View.GONE
        }
        val sorts = panel.sortBoxes(context, 3, SHELF_SORT_MENU, { shelfSortLabel(it, true) }, { SortChoice(shelf.sort, shelf.reversed) },
            { shelf.choose(sort = it.by, reversed = it.reversed) }) { showReset() }
        val counts = shelf.counts()
        val filters = panel.showTrack(context, ShelfFilter.VALUES.map { AUDIO_FILTER_LABELS.getValue(it) }, ShelfFilter.VALUES.map { counts[it] ?: 0 },
            ShelfFilter.VALUES.indexOf(shelf.filter)) { shelf.choose(filter = ShelfFilter.VALUES[it]); showReset() }
        // The file types shown, as on the Read shelf: a tap leaves one out or brings it back, never the last one
        // shown; the types on the shelf and any left out, the most first; one type alone needs none.
        var showTicks: () -> Unit = {}
        val typeCounts = shelf.typeCounts()
        val kinds = (typeCounts.keys + shelf.hiddenTypes).distinct().sortedWith(compareByDescending<String> { typeCounts[it] ?: 0 }.thenBy { it })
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

/** Plus while Listen shows: audiobooks one by one, a folder of them, or Rescan folders. */
class AudioAddSheet(private val screen: LibraryScreen) : Sheet() {
    override fun create(context: Context): View = SheetPanel(context, null, host.bottomInset()).apply {
        fun key(words: String, icon: Icon, act: () -> Unit) = WideKey(context, words, icon = icon, chevron = false).apply {
            onTap { host.sheets.close(); act() }
        }
        keys(key(Strings.Listen.ADD, Icon.FileAdd) { screen.audio.addFiles() },
            key(Strings.Listen.ADD_FOLDER, Icon.FolderAdd) { screen.audio.addFolder() })
        keys(key(Strings.Listen.RESCAN, Icon.Refresh) { screen.rescanAll() })
    }
}
