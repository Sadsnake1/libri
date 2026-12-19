package libri.app.screens.library

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import libri.app.ink.InkLayer
import libri.app.ink.InkParams
import libri.app.ink.PaperPainter
import libri.app.ink.PaperParams
import libri.app.kit.Confirm
import libri.app.kit.DockAction
import libri.app.kit.DockBar
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Pager
import libri.app.kit.SearchField
import libri.app.kit.ShelfTabs
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.UNDER_BARS
import libri.app.kit.WideKey
import libri.app.kit.libri
import libri.app.platform.AndroidFiles
import libri.app.screens.player.AudiobookFacts
import libri.app.screens.player.PlayerScreen
import libri.app.screens.player.shareAudioFiles
import libri.app.screens.reader.BookMenu
import libri.app.screens.reader.PagedScreen
import libri.app.screens.reader.ReaderScreen
import libri.app.screens.settings.ReportPage
import libri.app.screens.settings.SettingsScreen
import libri.app.screens.stats.StatsCovers
import libri.app.screens.stats.StatsPage
import libri.app.screens.stats.StatsPeriodSheet
import libri.app.screens.stats.rateAll
import libri.app.screens.stats.showUndoBar
import libri.app.shell.CrashLog
import libri.app.shell.MainActivity
import libri.app.shell.Screen
import libri.core.audio.PlannedAudiobook
import libri.core.library.FolderFile
import libri.core.library.Looking
import libri.core.library.isFinished
import libri.core.library.sortable
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.FolderRef
import libri.core.reader.AppSettings
import libri.core.reader.themeOf
import libri.core.stats.FinishedKind
import libri.core.stats.itemsForKeys

/**
 * The app's first screen: the pages Read, Listen and Stats with their tabs. It must be on screen,
 * with real covers, within its startup budget.
 */
class LibraryScreen : Screen() {
    private lateinit var top: TopRow
    private lateinit var search: SearchField
    private lateinit var tabs: ShelfTabs
    private lateinit var pickTop: TopRow
    private lateinit var pickAllKey: WideKey
    private lateinit var pickDock: DockBar
    private lateinit var pickInfo: DockAction
    private lateinit var pickShare: DockAction
    private lateinit var pickDone: DockAction
    private lateinit var pickUndone: DockAction
    private lateinit var pickRemove: DockAction
    private lateinit var pager: Pager
    lateinit var shelf: ShelfPage
        private set
    lateinit var audio: AudioShelfPage
        private set
    private var audioRead = false
    private var stats: StatsPage? = null
    /** The search's page, up in place of the tabs' pages while the search holds words. */
    private lateinit var found: SearchPage
    /** Android's strip at the foot of the pages (the screen's bottom inset), in px. */
    private var strip = 0
    /** The side insets (a cutout, Android's buttons in landscape), kept clear by the pages as by the bars, in px. */
    private var sideLeft = 0
    private var sideRight = 0
    /** What covers the foot of the pages, in px: Android's strip, and the picking bar too while books are picked. */
    private var footRoom = 0
    /** The air the pages run into, in px: under the head's line and over the tabs' frame (placeLines). */
    private var airTop = 0
    private var airFoot = 0

    override fun create(context: Context): View {
        val root = FrameLayout(context)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        top = TopRow(context, Tokens.TOP_ROW)
        search = SearchField(context, Strings.Library.SEARCH)
        search.onChange { words -> searching(words) }
        top.search(search)
        top.action(Icon.Plus, Strings.Library.ADD) { host.sheets.show(if (listening()) AudioAddSheet(this) else AddSheet(this)) }
        // One top row on every tab: on Stats its sort and filter key picks the Insights card's period.
        top.action(Icon.SortFilter, Strings.Library.SORT) {
            when (kindNow) {
                STATS -> stats?.let { host.sheets.show(StatsPeriodSheet(it)) }
                LISTEN -> host.sheets.show(AudioSortSheet(audio))
                else -> host.sheets.show(SortFilterSheet(this))
            }
        }
        top.action(Icon.Settings, Strings.Library.SETTINGS) {
            leaveSearch()
            host.screens.push(SettingsScreen())
        }
        tabs = ShelfTabs(context)

        shelf = ShelfPage(context, this)
        audio = AudioShelfPage(context, this)
        this.column = column

        pickTop = TopRow(context, Tokens.TOP_ROW).apply { visibility = View.GONE }
        pickTop.back(Strings.Library.PICK_STOP) { unpickAll() }.apply { icon = Icon.Close }
        pickTop.title(Strings.Library.picked(0), big = true)
        pickAllKey = WideKey(context, Strings.Library.PICK_ALL, chevron = false).apply { onTap { if (audio.selecting) audio.pickAll() else shelf.pickAll() } }
        pickTop.item(pickAllKey)
        head = ShelfHead(context, listOf(top, pickTop))
        // Again whenever the head is laid out (a larger font size).
        head.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> head.post { placeLines() } }
        column.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The pages go between the head and the tabs (buildTabs).
        column.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun action(icon: Icon, words: String, act: () -> Unit) = DockAction(context, words, icon).apply { onTap(act) }
        pickDone = action(Icon.Done, Strings.Library.PICK_FINISHED) { finishPicked() }
        pickUndone = action(Icon.Undo, Strings.Library.PICK_UNFINISHED) { finishPicked() }
        pickInfo = action(Icon.Info, Strings.Library.PICK_DETAILS) {
            if (audio.selecting) audio.pickedBooks().singleOrNull()?.let { host.sheets.show(AudiobookFacts(it, null)) }
            else shelf.pickedBooks().singleOrNull()?.let { host.sheets.show(BookSheet(this, it)) }
        }
        pickShare = action(Icon.Share, Strings.Library.PICK_SHARE) {
            if (audio.selecting) audio.pickedBooks().singleOrNull()?.let { shareAudioFiles(host, it) }
            else shelf.pickedBooks().singleOrNull()?.let { BookMenu.shareCopy(host, it) }
        }
        pickDock = DockBar(context).apply { visibility = View.GONE }
        pickRemove = action(Icon.Trash, Strings.Library.PICK_REMOVE) { removePicked() }
        listOf(pickDone, pickUndone, pickInfo, pickShare, pickRemove).forEachIndexed { i, a ->
            pickDock.addView(a, LinearLayout.LayoutParams(0, Tokens.dp(context, DockAction.HEIGHT), 1f).apply { if (i > 0) leftMargin = Tokens.dp(context, Tokens.S3) })
        }
        root.addView(pickDock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        shelf.onPicked = { picking() }
        audio.onPicked = { picking() }
        // Hidden, the decoded covers go: otherwise three caches of up to 48 MB each stay held while a book is read. App keeps
        // its listeners for the whole run, so this one is taken back or it would keep the closed screen.
        val app = context.libri
        app.whenHidden(trimOnHide)
        untilDestroyed { app.notHidden(trimOnHide) }
        buildTabs(context)
        found = SearchPage(context, this).apply {
            visibility = View.GONE
            translationZ = UNDER_BARS
            topRoom(airTop)
            bottomRoom(footRoom + airFoot)
        }
        column.addView(found, column.indexOfChild(pager) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            leftMargin = sideLeft
            rightMargin = sideRight
        })
        paint(root)
        return root
    }

    private lateinit var column: LinearLayout
    private lateinit var head: ShelfHead
    private val trimOnHide: () -> Unit = {
        if (::shelf.isInitialized) shelf.trimCovers()
        if (::audio.isInitialized) audio.trimCovers()
        StatsCovers.trim()
    }

    /** The pages shown, in order: the settings' "Show on the shelf" can leave Read or Listen out. */
    private var kinds = listOf(READ, LISTEN, STATS)

    private fun kindsFor(s: AppSettings): List<Int> {
        val read = s.books || !s.audiobooks // never neither: Read stays when both are switched off
        return listOfNotNull(READ.takeIf { read }, LISTEN.takeIf { s.audiobooks }, STATS)
    }

    private val kindNow: Int get() = if (this::pager.isInitialized) kinds.getOrElse(pager.current) { READ } else READ

    /** The tabs and their pages, made again when the pages to show change (the pages themselves are kept). */
    private fun buildTabs(context: Context) {
        if (this::pager.isInitialized) {
            column.removeView(pager)
            for (v in listOf<View?>(shelf, audio, stats)) (v?.parent as? ViewGroup)?.removeView(v)
        }
        kinds = kindsFor(context.libri.settings)
        val names = mapOf(READ to Strings.Library.READ, LISTEN to Strings.Library.LISTEN, STATS to Strings.Library.STATS)
        // A tab tapped while the search's page is up ends the search and opens that tab.
        tabs.tabs(kinds.map { names.getValue(it) }) { i -> endSearch(); pager.show(i) }
        tabs.selected = 0
        // Round: from Stats one more swipe is Read again, and back.
        pager = Pager(context, kinds.size, loop = true) { i ->
            when (kinds[i]) {
                READ -> shelf
                LISTEN -> audio
                else -> stats ?: StatsPage(context) { host }.also { stats = it; it.topRoom(airTop); it.bottomRoom(footRoom + airFoot); it.refresh() }
            }
        }
        // Drawn before the head and the tabs, so the head's shadow lies over the covers.
        pager.translationZ = UNDER_BARS
        pager.onSlide { position, fraction -> tabs.slide(position, fraction) }
        pager.onSettle { i ->
            tabs.selected = i
            val kind = kinds[i]
            // Picking stays on its own shelf: swiped away from, it ends.
            if (kind != READ) shelf.unpickAll()
            if (kind != LISTEN && ::audio.isInitialized) audio.unpickAll()
            if (kind == LISTEN) readAudio()
            if (kind == STATS) stats?.refresh()
            topFor()
        }
        topFor()
        column.addView(pager, column.indexOfChild(head) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            leftMargin = sideLeft
            rightMargin = sideRight
        })
        pager.post { placeLines() }
        if (kinds.first() == LISTEN) readAudio()
    }

    private var firstShow = true

    override fun onShow() {
        // The first time, the book left open when the app last went away opens over the shelf; any later time no book is
        // open, and none is to be opened at the next start.
        if (firstShow) { firstShow = false; reopenReading() } else reading(null)
        // A look on entering waited for the shelf to be on top.
        if (lookDue) view?.post { if (lookDue && host.screens.all().lastOrNull() === this) entered() }
        // With E-ink on, page keys move the shelf a screenful; a book opened over it takes them back.
        host.pageKeys = { k ->
            if (!Tokens.still || host.screens.all().lastOrNull() !== this) false else {
                val on = k == MainActivity.PageKey.ON || k == MainActivity.PageKey.RIGHT
                when (kindNow) { READ -> shelf.page(on); LISTEN -> audio.page(on); else -> {} }
                kindNow == READ || kindNow == LISTEN
            }
        }
        // Back from Settings: the tabs follow "Show on the shelf".
        if (this::column.isInitialized && kindsFor(column.context.libri.settings) != kinds) buildTabs(column.context)
        shelf.reload()
        if (audioRead || listening()) audio.reload()
        if (kindNow == STATS) stats?.refresh()
        view?.post { offerWaiting() }
        // On an e-reader's first shelf, E-ink offered once (StillScreenOffer).
        view?.post { StillScreenOffer.onShelf(host, this) }
        view?.postDelayed({ paperAhead() }, PAPER_AHEAD_MS)
    }

    /** The reading paper baked while the shelf is in front, so the next book opened finds it made. */
    private fun paperAhead() {
        if (host.screens.all().lastOrNull() !== this) return
        val window = host.window.decorView
        PaperPainter.ahead(host.app.threads, window.context.assets, PaperParams.now(host.app.settings),
            window.width, window.height, window.resources.displayMetrics.density)
        // The ink's shader readied too: with the paper, what a book's first page waited on (2026-12-20).
        val s = host.app.settings
        val now = themeOf(s)
        InkParams.of(now.theme, now.dark, s.fontSize, window.resources.displayMetrics.density)?.let { InkLayer.warm(host.app.threads, it, window.width, window.height) }
    }

    /** The Listen shelf read the first time it is shown, so the Read shelf alone is on the way to the first frame. */
    private fun readAudio() {
        if (audioRead) return
        audioRead = true
        audio.reload()
    }

    fun listening(): Boolean = kindNow == LISTEN

    /**
     * The search's words changed: with words, its page stands in place of the tabs' pages, which keep where they were,
     * and no tab is marked; without, the tab's page is back.
     */
    private fun searching(words: String) {
        val on = words.isNotBlank()
        if (on) found.show(words.trim())
        found.visibility = if (on) View.VISIBLE else View.GONE
        pager.visibility = if (on) View.GONE else View.VISIBLE
        tabs.marked = !on
    }

    /** A shelf was arranged again (books came or went): the search's page, if up, shows what its asked words find now. */
    fun shelvesChanged() {
        if (::found.isInitialized && found.visibility == View.VISIBLE) found.show(search.asked.trim())
    }

    /** The search's words gone and its field left, so a tab can open. */
    private fun endSearch() {
        if (search.text.isEmpty()) return
        search.text = ""
        search.leave()
    }

    /** The one top row on every tab, the search in it too; the selecting row stands in its place while covers are picked. */
    private fun topFor() {
        top.visibility = if (!shelf.selecting && !audio.selecting) View.VISIBLE else View.GONE
    }

    private companion object {
        /** After a pull, how long its line shows before the list of what it found comes. */
        const val OFFER_AFTER_SAID_MS = 600L
        /** How long the shelf is in front before the reading paper is baked ahead. */
        const val PAPER_AHEAD_MS = 1500L
        const val READ = 0
        const val LISTEN = 1
        const val STATS = 2
        private const val READING_PREFS = "libri-reading"
        private const val READING_BOOK = "book"
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        head.inset(top, left, right)
        tabs.inset(left, right, bottom)
        val c = pickDock.context
        pickDock.setPadding(Tokens.dp(c, Tokens.S4) + left, Tokens.dp(c, Tokens.S4), Tokens.dp(c, Tokens.S4) + right, Tokens.dp(c, Tokens.S4) + bottom)
        strip = bottom
        sideLeft = left
        sideRight = right
        val pages = listOfNotNull(pager.takeIf { this::pager.isInitialized }, (if (::found.isInitialized) found else null))
        for (page in pages) (page.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (lp.leftMargin != left || lp.rightMargin != right) { lp.leftMargin = left; lp.rightMargin = right; page.requestLayout() }
        }
        placeFoot()
    }

    /** The pages' last row stops above the selecting bar while selecting; otherwise the tabs are under the pages. */
    private fun placeFoot(again: Boolean = false) {
        val c = pickDock.context
        val dock = pickDock.shadowRoom + 2 * Tokens.dp(c, Tokens.S4) + Tokens.dp(c, DockAction.HEIGHT) + strip - tabs.height
        val room = if (pickDock.visibility == View.VISIBLE) maxOf(0, dock) else 0
        if (room == footRoom && !again) return
        footRoom = room
        shelf.bottomRoom(room + airFoot)
        audio.bottomRoom(room + airFoot)
        stats?.bottomRoom(room + airFoot)
        if (::found.isInitialized) found.bottomRoom(room + airFoot)
    }

    /**
     * The pages stand from the line of the head's box to the line of the tabs' frame, so what scrolls is cut at the frames'
     * lines. The air they run into is added to each page's room, so at rest the rows stand where they would.
     */
    private fun placeLines() {
        if (!this::pager.isInitialized) return
        val a = head.airUnder
        val b = tabs.airOver
        for (page in listOfNotNull(pager, (if (::found.isInitialized) found else null))) (page.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (lp.topMargin != -a || lp.bottomMargin != -b) { lp.topMargin = -a; lp.bottomMargin = -b; page.layoutParams = lp }
        }
        if (a == airTop && b == airFoot) return
        airTop = a
        airFoot = b
        shelf.topRoom(a)
        audio.topRoom(a)
        stats?.topRoom(a)
        if (::found.isInitialized) found.topRoom(a)
        placeFoot(again = true)
    }

    fun showLeftOut() {
        if (!lookThrough(asked = true, leftOutOnly = true)) host.toast(Strings.Listen.LOOKING_IN_FOLDERS)
    }

    /** How many files the reader left out of lists, as the last look found them. */
    var leftOutCount = 0
        private set

    /**
     * Every book and audiobook folder looked through again: what went leaves the shelves, what is new comes as a list to
     * pick from. `then` runs when the look is done, and again once what was picked is added.
     */
    fun rescanAll(then: (() -> Unit)? = null) {
        if (!lookThrough(asked = true, then = then)) host.toast(Strings.Listen.LOOKING_IN_FOLDERS)
    }

    /** A pull at the top of a shelf: `done` says how it went, under the refresh arrows. */
    fun pullLook(done: (String) -> Unit) {
        if (!lookThrough(asked = true, said = done)) done(Strings.Listen.LOOKING_IN_FOLDERS)
    }

    /**
     * The app come to the front: the folders looked through quietly, at most once a day (Looking), and not while a book or
     * the player is on top. New files are offered once the shelf is in front, never those left out or offered before.
     */
    fun entered() {
        // The kept books may have gone while the app was away.
        if (::shelf.isInitialized) shelf.readAhead()
        if (host.screens.all().lastOrNull() !== this) { lookDue = true; return }
        lookDue = false
        val app = host.app
        // Not read: as never looked, so the folders are looked through now, and that look says what it cannot read.
        app.threads.importing({ runCatching { app.library.lastLooked() to app.library.skippedFiles().size }.getOrDefault(0L to 0) }) { (last, leftOut) ->
            if (last > app.lastLooked) app.lastLooked = last
            leftOutCount = leftOut
            if (Looking.byItself(last, System.currentTimeMillis())) lookThrough(asked = false)
        }
    }

    private var looking = false
    private var lookDue = false
    private var waitingFound: Found? = null
    /** The files offered in this run, before the left-out store has them: not offered again. */
    private val offered = HashSet<String>()

    /** The last look through the folders read none of them (set on the import thread, read after on the main one). */
    @Volatile private var failedAll = false

    /**
     * Looks through the folders; false when a look is under way already. Asked for, what it found is said (to `said` when
     * given, else in a toast) and offered as a list; `then` runs when it is done and after what was picked is added.
     */
    private fun lookThrough(asked: Boolean, said: ((String) -> Unit)? = null, then: (() -> Unit)? = null, leftOutOnly: Boolean = false): Boolean {
        if (looking) return false
        looking = true
        val app = host.app
        if (asked && said == null) host.toast(Strings.Listen.LOOKING_IN_FOLDERS)
        val withAudio = app.settings.audiobooks
        app.threads.importing({
            val books = runCatching { app.library.refreshFolders() }.getOrNull()
            val sounds = if (withAudio) runCatching { app.audiobooks.refreshFolders() }.getOrNull() else null
            val fresh = books?.fresh ?: emptyList()
            // Not read: none counts as left out; nothing is written over, as nothing is kept from an empty set below.
            var skipped = runCatching { app.library.skippedFiles() }.getOrDefault(emptySet())
            // A look that read every folder forgets the left-out files gone from them or changed since (Looking.kept).
            if (books != null && (!withAudio || sounds != null)) {
                val present = fresh.map { Triple(it.ref.id, it.ref.size, it.ref.modified) } + (sounds?.fresh ?: emptyList()).map { Triple(it.key, it.size, it.modified) }
                val kept = Looking.kept(skipped, present)
                // The look's result must reach the screen (it lets go of `looking`): a save that fails here is noted, not thrown.
                if (kept != skipped) {
                    runCatching { app.library.setSkippedFiles(kept) }
                        .onFailure { e -> CrashLog.step("the left-out files not saved (${e.javaClass.simpleName})") }
                    skipped = kept
                }
            }
            runCatching { app.library.setLastLooked(System.currentTimeMillis()) }
                .onFailure { e -> CrashLog.step("the time of the look not saved (${e.javaClass.simpleName})") }
            // Only a hint that a found file is likely a copy: without it every file is still offered.
            val found = Found(fresh, sounds?.fresh ?: emptyList(), skipped,
                runCatching { app.library.likelyCopies(fresh.map { it.ref }) }.getOrDefault(emptyMap()), books?.removedFiles ?: emptyList())
            failedAll = books == null && (!withAudio || sounds == null)
            Triple(found, ((books?.changed ?: 0) > 0) to ((sounds?.removed ?: 0) > 0), books?.unreadable ?: emptyList())
        }) { (found, changes, unreadable) ->
            val (booksChanged, audioChanged) = changes
            looking = false
            leftOutCount = found.onlyLeftOut().let { it.keys.size + it.removed.size }
            // A folder that stopped answering: said once a run, with the key that gives access again, after any list.
            unreadable.firstOrNull { it.id !in toldUnreadable }?.let { folder -> toldUnreadable += folder.id; waitingAccess = folder }
            app.lastLooked = System.currentTimeMillis()
            CrashLog.step("looked through the folders" + (if (asked) " (asked)" else "") + ": ${found.books.size} books and ${found.audiobooks.size} audiobooks not on the shelves")
            if (booksChanged) shelf.reload()
            if (audioChanged && ::audio.isInitialized) audio.reload()
            then?.invoke()
            if (leftOutOnly) {
                val only = found.onlyLeftOut()
                if (only.isEmpty) { host.toast(Strings.Listen.NOTHING_NEW); offerWaiting() } else offerFound(only)
                return@importing
            }
            if (asked) {
                val words = when {
                    found.books.size + found.audiobooks.size > 0 -> Strings.Listen.foundNew(found.books.size + found.audiobooks.size)
                    found.removed.isNotEmpty() -> Strings.Library.removedFound(found.removed.size)
                    failedAll -> Strings.Listen.FOLDERS_NOT_READ
                    else -> Strings.Listen.NOTHING_NEW
                }
                when {
                    said != null -> said(words)
                    found.isEmpty -> host.toast(words)
                }
                // Under the arrows the line is read first, then the list comes.
                if (!found.isEmpty) { if (said != null) view?.postDelayed({ offerFound(found, then) }, OFFER_AFTER_SAID_MS) else offerFound(found, then) }
                else offerWaiting()
                return@importing
            }
            val new = found.notLeftOut(offered)
            if (new.isEmpty) { offerWaiting(); return@importing }
            offered += new.keys
            waitingFound = new
            offerWaiting()
        }
        return true
    }

    /** The folders already said to have stopped answering in this run; the one waiting to be said. */
    private val toldUnreadable = HashSet<String>()
    private var waitingAccess: FolderRef? = null

    /** The same folder given access again is read at once; another one picked is added as Add a folder adds it. */
    private fun askAccess(folder: FolderRef) {
        host.sheets.show(FolderAccessSheet(folder) {
            host.app.platform.files.pickFolder(folder.uri) { picked ->
                picked ?: return@pickFolder
                if (picked.uri != folder.uri) { shelf.folderPicked(picked); return@pickFolder }
                host.toast(Strings.Library.ACCESS_BACK)
                lookThrough(asked = true, said = { words -> host.toast(words) })
            }
        })
    }

    /** The list waiting from the look on entering, then a folder that stopped answering, once the shelf is in front. */
    private fun offerWaiting() {
        if (host.screens.all().lastOrNull() !== this || host.sheets.open != null) return
        waitingFound?.let { waitingFound = null; offerFound(it); return }
        waitingAccess?.let { waitingAccess = null; askAccess(it) }
    }

    /** The list of what a look found. `then` runs once what was picked is added. */
    private fun offerFound(found: Found, then: (() -> Unit)? = null) {
        val app = host.app
        // Shown, every file of the list is kept as left out at once, so even with the app killed meanwhile it is not offered
        // by itself again. Add takes the added ones out again.
        app.threads.importing({ app.library.setSkippedFiles(app.library.skippedFiles() + found.leftOutKeys(found.keys)) }) {}
        val skip: (List<String>) -> Unit = { keys -> app.threads.importing({ app.library.setSkippedFiles(app.library.skippedFiles() + found.leftOutKeys(keys)) }) {} }
        host.screens.push(FoundScreen(found, Strings.Library.FOUND_TITLE, skip) { books, audiobooks, leftOut -> addFound(found, books, audiobooks, leftOut, then) })
    }

    private fun addFound(found: Found, books: List<FolderFile>, audiobooks: List<PlannedAudiobook>, leftOut: List<String>, then: (() -> Unit)?) {
        val app = host.app
        host.toast(Strings.Library.ADDING)
        app.threads.importing({
            var added = 0
            for ((folder, files) in books.groupBy { it.folder.id }.values.map { it.first().folder to it.map { f -> f.ref } }) {
                // A folder that fails does not stop the others.
                added += runCatching { app.library.addFromFolder(folder, files).added }
                    .onFailure { e -> CrashLog.step("books found in a folder not added (${e.javaClass.simpleName})") }.getOrDefault(0)
            }
            val heard = runCatching { app.audiobooks.addPlanned(audiobooks).size }
                .onFailure { e -> CrashLog.step("audiobooks found not added (${e.javaClass.simpleName})") }.getOrDefault(0)
            runCatching { app.library.setSkippedFiles(found.skippedAfter(leftOut)) }
                .onFailure { e -> CrashLog.step("the left-out files not saved (${e.javaClass.simpleName})") }
            Pair(added, heard)
        }) { (added, heard) ->
            host.toast(Strings.Library.addedFromFolders(added, heard))
            shelf.reload()
            if (::audio.isInitialized) audio.reload()
            then?.invoke()
        }
    }

    override fun onPalette() {
        view?.let { paint(it) }
        shelf.repaint()
        audio.repaint()
        stats?.repaint()
    }

    private fun paint(root: View) {
        val p = root.context.libri.palette
        root.setBackgroundColor(p.surface)
        search.paint()
        tabs.paint()
        top.paint()
        pickTop.paint()
        pickDock.invalidate()
        redraw(root)
    }

    private fun redraw(v: View) {
        if (v is Label) v.paint()
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redraw(v.getChildAt(i))
    }

    /** The bars as selecting wants them, the same for books and audiobooks. */
    private fun picking() {
        val on = shelf.selecting || audio.selecting
        top.visibility = if (on) View.GONE else View.VISIBLE
        pickTop.visibility = if (on) View.VISIBLE else View.GONE
        pickDock.visibility = if (on) View.VISIBLE else View.GONE
        placeFoot()
        if (!on) return
        val listening = audio.selecting
        val n = if (listening) audio.picked.size else shelf.picked.size
        pickTop.title(Strings.Library.picked(n), big = true)
        pickAllKey.text = if (if (listening) audio.allPicked() else shelf.allPicked()) Strings.Library.PICK_NONE else Strings.Library.PICK_ALL
        val allFinished = n > 0 && (if (listening) audio.pickedBooks().all { isFinished(sortable(it)) }
            else shelf.pickedBooks().all { isFinished(sortable(it)) })
        pickDone.visibility = if (allFinished) View.GONE else View.VISIBLE
        pickUndone.visibility = if (allFinished) View.VISIBLE else View.GONE
        pickDone.isEnabled = n > 0
        pickRemove.isEnabled = n > 0
        pickInfo.isEnabled = n == 1
        pickShare.isEnabled = n == 1
    }

    private fun unpickAll() {
        shelf.unpickAll()
        audio.unpickAll()
    }

    /** The audiobooks picked marked finished, or not when all already are; those newly finished offered to rate. */
    private fun finishPickedAudio() {
        val books = audio.pickedBooks()
        if (books.isEmpty()) return
        val on = !books.all { isFinished(sortable(it)) }
        val app = host.app
        app.threads.load({
            for (b in books) app.audiobooks.setFinished(b.id, on)
            if (!on) emptyList() else {
                val fresh = books.mapNotNull { app.audiobooks.get(it.id) }.filter { it.review == null }
                itemsForKeys(emptyList(), fresh, fresh.map { "${FinishedKind.AUDIO}:${it.id}" })
            }
        }) { toRate ->
            host.toast(if (on) Strings.Player.MARKED_FINISHED else Strings.Player.MARKED_UNFINISHED)
            audio.unpickAll()
            audio.reload()
            if (toRate.isNotEmpty()) rateAll(host, toRate) { audio.reload() }
        }
    }

    private fun removePickedAudio() {
        val books = audio.pickedBooks()
        if (books.isEmpty()) return
        audio.unpickAll()
        removeLater(emptyList(), books)
    }

    /** Books and audiobooks off the shelves with Undo still on offer, and what takes back the card that offers it. */
    private class Leaving(val books: List<BookRecord>, val audiobooks: List<AudiobookRecord>, var card: () -> Unit = {})
    private var leaving: Leaving? = null

    /**
     * Takes books or audiobooks off the shelves (their files stay). Those with bookmarks or highlights are asked about
     * first and, once the reader says yes, leave at once: no Undo would bring their marks back. The rest go off the
     * shelves at once with Undo on a card, and leave Libri only when the card goes by itself. A second removal while a
     * card is up sends the first on its way at once; a Libri closed under the card leaves them in Libri. Main thread.
     */
    fun removeLater(books: List<BookRecord>, audiobooks: List<AudiobookRecord>) {
        if (books.isEmpty() && audiobooks.isEmpty()) return
        val app = host.app
        app.threads.load({ marksGoing(books, audiobooks) }) { question ->
            if (question == null) offerUndo(books, audiobooks)
            else Confirm(host, question, Strings.Common.REMOVE, Strings.Common.CANCEL).show { yes ->
                if (!yes) return@show
                goNow()
                stopPlaying(audiobooks)
                val l = Leaving(books, audiobooks)
                shelf.leaving = shelf.leaving + books.map { it.id }
                audio.leaving = audio.leaving + audiobooks.map { it.id }
                leave(l)
            }
        }
    }

    /** The question before books or audiobooks go whose marks would go with them; null when none has any. Off the main thread. */
    private fun marksGoing(books: List<BookRecord>, audiobooks: List<AudiobookRecord>): String? {
        val app = host.app
        if (audiobooks.isNotEmpty()) {
            val marks = audiobooks.sumOf { app.audiobooks.bookmarks(it.id).size }
            return if (marks == 0) null else Strings.Listen.bookmarksGo(audiobooks.size, marks)
        }
        var bookmarks = 0
        var highlights = 0
        for (b in books) app.library.marksOf(b.id).let { (m, h) -> bookmarks += m; highlights += h }
        return if (bookmarks + highlights == 0) null else Strings.Book.marksGo(books.size, bookmarks, highlights)
    }

    /** An audiobook removed while it plays stops first. */
    private fun stopPlaying(audiobooks: List<AudiobookRecord>) {
        val player = host.app.platform.audio
        if (audiobooks.any { it.id == player.state().id }) player.stop()
    }

    private fun offerUndo(books: List<BookRecord>, audiobooks: List<AudiobookRecord>) {
        goNow()
        stopPlaying(audiobooks)
        val l = Leaving(books, audiobooks)
        leaving = l
        shelf.leaving = shelf.leaving + books.map { it.id }
        audio.leaving = audio.leaving + audiobooks.map { it.id }
        // One kind at a time.
        val words = if (audiobooks.isEmpty()) Strings.Book.removed(books.size) else Strings.Listen.removed(audiobooks.size)
        val root = view as? FrameLayout ?: run { leave(l); return }
        l.card = showUndoBar(root, words, head.bottom + Tokens.dp(root.context, Tokens.S3), gone = { leave(l) }) {
            if (leaving === l) leaving = null
            shelf.leaving = shelf.leaving - books.map { it.id }.toSet()
            audio.leaving = audio.leaving - audiobooks.map { it.id }.toSet()
        }
    }

    private fun goNow() {
        val l = leaving ?: return
        l.card()
        leave(l)
    }

    /** Out of Libri: the books purged, the audiobooks removed with their place in the player. */
    private fun leave(l: Leaving) {
        if (leaving === l) leaving = null
        val app = host.app
        val player = app.platform.audio
        // So the same files added again start afresh.
        for (b in l.audiobooks) player.forget(b.id)
        val done = {
            shelf.leaving = shelf.leaving - l.books.map { it.id }.toSet()
            audio.leaving = audio.leaving - l.audiobooks.map { it.id }.toSet()
        }
        // On a failure midway those before it are gone: the shelves are read again, and the threads tell.
        app.threads.load({
            for (b in l.books) app.library.purge(b.id)
            for (b in l.audiobooks) app.audiobooks.remove(b.id)
        }, done) { done() }
    }

    /** The books picked marked finished, or not when all already are; those newly finished offered to rate. */
    private fun finishPicked() {
        if (audio.selecting) { finishPickedAudio(); return }
        val books = shelf.pickedBooks()
        if (books.isEmpty()) return
        val on = !books.all { isFinished(sortable(it)) }
        val app = host.app
        app.threads.load({
            for (b in books) app.library.setFinished(b.id, on)
            if (!on) emptyList() else {
                val fresh = books.mapNotNull { app.library.book(it.id) }.filter { it.review == null }
                itemsForKeys(fresh, emptyList(), fresh.map { "book:${it.id}" })
            }
        }) { toRate ->
            host.toast(if (on) Strings.Reader.MARKED_FINISHED else Strings.Reader.MARKED_UNFINISHED)
            shelf.unpickAll()
            shelf.reload()
            if (toRate.isNotEmpty()) rateAll(host, toRate) { shelf.reload() }
        }
    }

    private fun removePicked() {
        if (audio.selecting) { removePickedAudio(); return }
        val books = shelf.pickedBooks()
        if (books.isEmpty()) return
        shelf.unpickAll()
        removeLater(books, emptyList())
    }

    override fun onBack(): Boolean {
        if (shelf.selecting || audio.selecting) { unpickAll(); return true }
        if (search.text.isNotEmpty()) {
            search.text = ""
            search.leave()
            return true
        }
        if (search.input.hasFocus()) {
            search.leave()
            return true
        }
        if (pager.current != 0) {
            pager.show(0)
            return true
        }
        return false
    }

    /** The keyboard put away and the search field left, so it does not stay up over the book being opened. */
    private fun leaveSearch() {
        val input = search.input
        input.clearFocus()
        input.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    /**
     * The book being read, kept in the app's preferences, so the app opens on it again after it was closed or let go while
     * a book was open. Null when the reader went back to the shelf. Main thread.
     */
    private fun reading(id: String?) {
        val prefs = host.app.getSharedPreferences(READING_PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(READING_BOOK, null) == id) return
        prefs.edit().apply { if (id == null) remove(READING_BOOK) else putString(READING_BOOK, id) }.apply()
    }

    /** A file was sent to Libri: the book read last is not opened again over it. */
    private var sent = false

    /** At the start: the book that was open, opened again if it is still on the shelf. */
    private fun reopenReading() {
        val app = host.app
        // A file sent to Libri opens instead (visitFromIntent).
        if (sent) return
        val id = app.getSharedPreferences(READING_PREFS, Context.MODE_PRIVATE).getString(READING_BOOK, null) ?: return
        // The shelf out of sight while the book is found, so it does not flash first (AndroidSystem.launchColor).
        view?.visibility = View.INVISIBLE
        val shelfAgain = { view?.visibility = View.VISIBLE }
        app.threads.load({ app.library.book(id) }, failed = shelfAgain) { book ->
            // Not when something else opened meanwhile ("Open with Libri").
            if (book == null || book.removed || book.missing) { shelfAgain(); reading(null); return@load }
            if (host.screens.top === this) open(book) else shelfAgain()
        }
    }

    fun open(book: BookRecord) {
        reading(book.id)
        leaveSearch()
        host.screens.push(if (paged(book)) PagedScreen(book) else ReaderScreen(book))
    }

    /** Pages of pictures (a comic, a PDF) have their own screen; every other book is read as text. */
    private fun paged(book: BookRecord) = book.format == "cbz" || book.format == "pdf"

    fun open(audiobook: AudiobookRecord) {
        leaveSearch()
        host.screens.push(PlayerScreen(audiobook))
    }

    /** Report a problem, asked by the line said at the start after Libri ended on its own. */
    fun reportProblem() = host.screens.push(ReportPage())

    fun addFromIntent(uri: String) = shelf.addUri(uri)

    /**
     * A book sent from another app, opened without being added to the library. Its place is kept under an id of its own
     * (Library.visitor), so the same file sent again opens where it was left.
     */
    fun visitFromIntent(uri: String) {
        sent = true
        val app = host.app
        app.threads.importing({
            runCatching {
                val ref = (app.platform.files as AndroidFiles).fromIntent(uri) ?: error(Strings.Errors.NOT_OPENED_SENT)
                app.library.visitor(ref)
            }
        }) { result ->
            result.onSuccess { book ->
                leaveSearch()
                // The same book sent again while it is open stays as it is. Any other book open closes first, so two readers
                // never stack: the one under would write its older place last.
                val top = host.screens.top
                val open = (top as? ReaderScreen)?.book?.id ?: (top as? PagedScreen)?.book?.id
                if (open == book.id) return@onSuccess
                while (host.screens.depth > 1) host.screens.pop()
                host.screens.push(if (paged(book)) PagedScreen(book, visiting = true) else ReaderScreen(book, visiting = true))
            }.onFailure { host.toast(libri.app.shell.said(it, Strings.Errors.NOT_OPENED_SENT)) }
        }
    }
}
