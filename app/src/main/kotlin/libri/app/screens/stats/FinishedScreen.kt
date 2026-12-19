package libri.app.screens.stats

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.min
import libri.app.kit.Card
import libri.app.kit.DockAction
import libri.app.kit.DockBar
import libri.app.kit.EmptyPlace
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Pills
import libri.app.kit.SearchField
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.screens.library.showTrack
import libri.app.screens.library.sortBoxes
import libri.app.screens.library.viewSwitch
import libri.app.shell.App
import libri.app.shell.Screen
import libri.app.shell.Sheet
import libri.core.library.ShelfView
import libri.core.library.dayWords
import libri.core.library.SortChoice
import libri.core.reader.AppSettings
import libri.core.stats.FINISHED_SORTS
import libri.core.stats.FINISHED_SORT_LABELS
import libri.core.stats.FinishedInclude
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedPeriod
import libri.core.stats.FinishedSort
import libri.core.stats.finishedDiffers
import libri.core.stats.finishedSortWords
import libri.core.stats.inRange
import libri.core.stats.only
import libri.core.stats.periodPhrase
import libri.core.stats.periodRange
import libri.core.stats.periodShort
import libri.core.stats.pickLine
import libri.core.stats.pickedOf
import libri.core.stats.setPicked
import libri.core.stats.sortFinished
import libri.core.stats.togglePick

/**
 * Reviews: a period's finished books as a grid or a list, by date a card per month; a book opens the Rate sheet.
 * Share picks here: all shown starts picked and only what is left out is remembered, so the period, filter, sort and
 * search narrow the pick. A hold starts selecting. `onClose` runs when the screen is left.
 */
class FinishedScreen(private val onClose: () -> Unit) : Screen() {
    private lateinit var app: App
    private lateinit var root: FrameLayout
    private lateinit var frame: OverlayFrame
    private lateinit var backButton: Key

    private var include = FinishedInclude.BOTH
    /** The search's words, lowercased; empty: every one in the period shows. */
    private var query = ""
    private var period = FinishedPeriod.YEAR
    private var offset = 0
    private var allItems: List<FinishedItem> = emptyList()
    private var read = false
    /** The books of the period and the filter, before the search. */
    private var ofKind: List<FinishedItem> = emptyList()
    /** The books on screen (period, filter and search), in their order. */
    private var shownItems: List<FinishedItem> = emptyList()
    private var unratedNow: List<FinishedItem> = emptyList()

    /** Picking: the books left out by hand; everything else shown is picked. */
    private var picking = false
    private var leftOut: Set<String> = emptySet()
    /** Selecting: the keys of those selected. Picking and selecting are never on together. */
    private var selecting = false
    private var selected: Set<String> = emptySet()

    private lateinit var searchButton: Key
    private lateinit var sortButton: Key
    private lateinit var shareButton: Key
    private lateinit var pickAllButton: WideKey
    private lateinit var search: SearchField
    private lateinit var head: Card
    private lateinit var periodPill: PeriodPill
    private lateinit var rateBox: RateBox
    private lateinit var rateRow: FrameLayout
    private lateinit var pills: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var empty: Label
    private lateinit var pickBar: DockBar
    private lateinit var pickCount: Label
    private lateinit var makeButton: WideKey
    private lateinit var selectBar: DockBar
    private lateinit var shareAction: DockAction
    private lateinit var unfinishAction: DockAction
    private lateinit var deleteAction: DockAction
    private var searchWait: (() -> Unit)? = null

    /** How far the list has drawn [shownItems] (a chunk at a time as it is scrolled), and whether as rows. */
    private var drawn = 0
    private var asList = false
    /** The one card the rows go in, with no heading; the grid the tiles go in, with no card round it. */
    private var card: Card? = null
    private var box: ViewGroup? = null
    private val cells = ArrayList<ReviewCell>()

    override fun create(context: Context): View {
        app = context.libri
        root = FrameLayout(context)
        frame = OverlayFrame(context, Strings.Reviews.TITLE) { back() }
        backButton = frame.backKey
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        searchButton = Key(context, Icon.Search, Strings.Reviews.SEARCH_OPEN)
        searchButton.onTap { openSearch() }
        sortButton = Key(context, Icon.SortFilter, Strings.Reviews.SORT)
        sortButton.onTap { openSort() }
        shareButton = Key(context, Icon.Share, Strings.Reviews.SHARE_PICK)
        shareButton.onTap { startPicking() }
        pickAllButton = WideKey(context, Strings.Reviews.NONE, chevron = false)
        pickAllButton.onTap { pickAllOrNone() }
        pickAllButton.visibility = View.GONE
        frame.end(searchButton)
        frame.end(shareButton)
        frame.end(sortButton)
        frame.end(pickAllButton)

        val body = frame.body
        search = SearchField(context, Strings.Reviews.SEARCH)
        search.visibility = View.GONE
        search.onChange { words ->
            searchWait?.invoke()
            searchWait = app.threads.later(150) {
                query = words.trim().lowercase()
                render()
            }
        }
        body.addView(search,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Tokens.dp(context, Tokens.S4) })

        periodPill = PeriodPill(context, PERIOD_KINDS.filter { it.first != FinishedPeriod.WEEK },
            holds = { from, to -> allItems.any { it.finishedOn in from until to } },
            firstYear = { allItems.minOfOrNull { yearOf(it.finishedOn) } },
            titled = true,
        ) { kind, newOffset ->
            period = kind
            offset = newOffset
            render()
        }
        head = Card(context, "", noteAtEnd = true).apply { visibility = View.GONE }
        head.lead(periodPill.view)
        head.noteCentered()
        rateBox = RateBox(context, bare = true)
        rateBox.onTap { rateAll() }
        rateRow = FrameLayout(context).apply {
            val side = Tokens.dp(context, Tokens.S5)
            setPadding(side, 0, side, Tokens.dp(context, Tokens.S2))
            addView(rateBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        head.section(rateRow, bare = true)
        body.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        pills = looseRow(context).apply { visibility = View.GONE; minimumHeight = Tokens.dp(context, Pills.ROW) }
        body.addView(pills, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S2) })
        list = looseColumn(context)
        body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S5) })
        empty = emptyLine(context, EmptyPlace.SCREEN).apply { visibility = View.GONE }
        body.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, Tokens.S7)
            bottomMargin = Tokens.dp(context, Tokens.S7)
        })
        // The rest of a long list is drawn as it comes near.
        frame.scroll.setOnScrollChangeListener { v, _, y, _, _ ->
            if (drawn < shownItems.size && y + v.height >= body.height - Tokens.dp(context, 800f)) drawMore()
        }

        pickBar = DockBar(context)
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        pickCount = Label(context, Tokens.KEY_TEXT, muted = true).oneLine()
        words.addView(pickCount)
        words.addView(Label(context, Tokens.SMALL, muted = true).apply { text = Strings.Reviews.PICK_SUB; setPadding(0, Tokens.dp(context, 2f), 0, 0) }.oneLine())
        pickBar.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        makeButton = WideKey(context, Strings.Reviews.MAKE_PICTURE, chevron = false).also { it.strong = true }
        makeButton.onTap { makePicture() }
        pickBar.addView(makeButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, Tokens.S4) })
        root.addView(pickBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        selectBar = DockBar(context)
        shareAction = DockAction(context, Strings.Reviews.SHARE, Icon.Share).also { it.onTap { shareSelection() } }
        unfinishAction = DockAction(context, Strings.Reviews.UNFINISHED, Icon.Undo).also { it.onTap { unfinishSelection() } }
        deleteAction = DockAction(context, Strings.Reviews.DELETE, Icon.Trash).also { it.onTap { deleteSelection() } }
        listOf(shareAction, unfinishAction, deleteAction).forEachIndexed { i, a ->
            selectBar.addView(a, LinearLayout.LayoutParams(0, Tokens.dp(context, DockAction.HEIGHT), 1f).apply { if (i > 0) leftMargin = Tokens.dp(context, Tokens.S3) })
        }
        root.addView(selectBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        pickBar.visibility = View.GONE
        selectBar.visibility = View.GONE

        reload()
        return root
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        frame.insets(top, bottom, left, right)
        val c = root.context
        val side = Tokens.dp(c, Tokens.S5)
        pickBar.setPadding(side + left, Tokens.dp(c, Tokens.S4), side + right, Tokens.dp(c, Tokens.S4) + bottom)
        selectBar.setPadding(Tokens.dp(c, Tokens.S4) + left, Tokens.dp(c, Tokens.S4), Tokens.dp(c, Tokens.S4) + right, Tokens.dp(c, Tokens.S4) + bottom)
        padForBars()
    }

    /** While a bar is docked at the foot the list ends above it. */
    private fun padForBars() {
        val c = root.context
        val b = frame.body
        val extra = if (picking || selecting) Tokens.dp(c, 120f) else 0
        b.setPadding(b.paddingLeft, b.paddingTop, b.paddingRight, Tokens.dp(c, Tokens.S7) + extra)
    }

    override fun onPalette() {
        frame.repaint()
        pickBar.invalidate()
        selectBar.invalidate()
        search.paint()
        render()
    }

    override fun onBack(): Boolean {
        if (picking) { endPicking(); return true }
        if (selecting) { endSelecting(); return true }
        if (search.visibility == View.VISIBLE) { closeSearch(); return true }
        return false
    }

    override fun onDestroy() {
        searchWait?.invoke()
        onClose()
    }

    /** The bar's back: a close while picking or selecting (the screen stays), else away. */
    private fun back() {
        when {
            picking -> endPicking()
            selecting -> endSelecting()
            else -> host.screens.pop()
        }
    }

    private fun reload() {
        app.threads.load({ FinishedParts.load(app) }) { items ->
            allItems = items
            read = true
            render(keepPlace = true)
        }
    }

    private fun openSearch() {
        search.visibility = View.VISIBLE
        searchButton.visibility = View.GONE
        search.input.requestFocus()
        search.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(search.input, 0)
    }

    private fun closeSearch() {
        search.leave()
        search.text = ""
        query = ""
        search.visibility = View.GONE
        searchButton.visibility = View.VISIBLE
        render()
    }

    // ---------- Drawing ----------

    /** Draws the screen again; `keepPlace` keeps the list where it was scrolled (a review changed under it). */
    private fun render(keepPlace: Boolean = false) {
        if (!read || !this::list.isInitialized) return
        val s = app.settings
        val now = System.currentTimeMillis()
        val range = periodRange(period, offset, now)
        ofKind = only(inRange(allItems, range), include)
        val found = if (query.isEmpty()) ofKind else ofKind.filter { it.title.lowercase().contains(query) || it.author.lowercase().contains(query) }
        shownItems = sortFinished(found, s.finishedSort).let { if (s.finishedSortReverse) it.reversed() else it }
        head.visibility = View.VISIBLE
        periodPill.set(period, offset, periodShort(range))
        head.note.text = headLine(shownItems, app.palette.ink)
        val differs = finishedDiffers(s.finishedSort, s.finishedSortReverse, include)
        paintPills(differs.filter, differs.sort)
        unratedNow = ofKind.filter { it.stars == 0.0 }
        rateBox.text = Strings.Reviews.rateWithout(unratedNow.size)
        showMode()
        // What is selected and no longer shown (another period, the filter) is let go.
        if (selecting) selected = selected.filter { k -> shownItems.any { it.key == k } }.toSet()
        drawList(s.finishedView == ShelfView.LIST, keepPlace)
        empty.visibility = if (shownItems.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (ofKind.isNotEmpty() && query.isNotEmpty()) Strings.Reviews.NOTHING_MATCHES else Strings.Reviews.nothingFinished(periodPhrase(range, now))
        shareButton.isEnabled = shownItems.isNotEmpty()
    }

    /** The filter's pill while it differs, the sort's while it is not the usual one, and how many show. */
    private fun paintPills(filter: Boolean, sort: Boolean) {
        val c = root.context
        pills.removeAllViews()
        val s = app.settings
        if (!filter && !sort) { pills.visibility = View.GONE; return }
        pills.visibility = View.VISIBLE
        if (filter) {
            val name = KINDS.firstOrNull { it.first == include }?.second ?: Strings.Reviews.ALL
            pills.addView(OnPill(c, name, Strings.Reviews.SHOW_ALL, { openSort() }) { include = FinishedInclude.BOTH; render() })
        }
        if (sort) {
            pills.addView(OnPill(c, finishedSortWords(s.finishedSort, s.finishedSortReverse), Strings.Reviews.SORT_BY_STARS, { openSort() }) {
                saveSettings(s.copy(finishedSort = FinishedSort.STARS, finishedSortReverse = false))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (filter) leftMargin = Tokens.dp(c, Tokens.S3)
            })
        }
        pills.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        pills.addView(Label(c, Tokens.KEY_TEXT, muted = true).apply { text = Strings.Reviews.shown(shownItems.size, include == FinishedInclude.AUDIO) }.oneLine(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(c, Tokens.S3) })
    }

    /** What stands where while looking, picking and selecting. */
    private fun showMode() {
        val mode = picking || selecting
        searchButton.visibility = if (mode || search.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        sortButton.visibility = View.VISIBLE
        shareButton.visibility = if (mode) View.GONE else View.VISIBLE
        rateRow.visibility = if (mode || unratedNow.isEmpty()) View.GONE else View.VISIBLE
        pickBar.visibility = if (picking) View.VISIBLE else View.GONE
        selectBar.visibility = if (selecting) View.VISIBLE else View.GONE
        pickAllButton.visibility = if (mode) View.VISIBLE else View.GONE
        backButton.icon = if (mode) Icon.Close else Icon.Back
        backButton.contentDescription = if (picking) Strings.Reviews.STOP_PICKING else if (selecting) Strings.Reviews.STOP_SELECTING else Strings.Stats.BACK
        frame.title = when {
            picking -> Strings.Reviews.PICK_TITLE
            selecting -> Strings.Reviews.selected(selectedItems().size)
            else -> Strings.Reviews.TITLE
        }
        padForBars()
    }

    private fun drawList(listView: Boolean, keepPlace: Boolean) {
        val keep = if (keepPlace) drawn else 0
        list.removeAllViews()
        cells.clear()
        box = null
        card = null
        drawn = 0
        asList = listView
        if (!keepPlace) frame.scroll.scrollTo(0, 0)
        drawMore()
        while (drawn < min(keep, shownItems.size)) drawMore()
    }

    private fun drawMore() {
        val c = root.context
        val end = min(shownItems.size, drawn + CHUNK)
        for (i in drawn until end) {
            val item = shownItems[i]
            val cell = bookCell(c, item)
            if (asList) {
                // One card with no heading holds the rows, in the order chosen.
                val holder = card ?: Card(c, "").apply { heading(null) }.also { list.addCard(it); card = it }
                // Its pressed shape 8 dp in from the card's sides, its words PAD further in, so 16 dp.
                cell.inBox = true
                holder.section(FrameLayout(c).apply {
                    val side = Tokens.dp(c, Tokens.S5 - ReviewCell.PAD)
                    setPadding(side, 0, side, 0)
                    clipChildren = false
                    clipToPadding = false
                    addView(cell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }, bare = true)
            } else (box ?: GridBox(c).also { box = it; list.addCard(it) }).addView(cell)
        }
        drawn = end
        paintMode()
    }

    private fun bookCell(context: Context, item: FinishedItem): ReviewCell {
        val cell = ReviewCell(context, item, asList, if (asList) null else sortedBy(item))
        // A rated one says its stars, as its cell shows them; an unrated one, Rate.
        cell.contentDescription = if (item.stars > 0) Strings.Speak.named(item.title, Strings.Speak.stars(item.stars)) else Strings.Reviews.rateIt(item.title)
        cell.onTap {
            when {
                picking -> { leftOut = togglePick(leftOut, item.key); paintMode() }
                selecting -> { selected = togglePick(selected, item.key); paintMode() }
                else -> FinishedParts.rate(host, item) { reload() }
            }
        }
        // A hold (not while picking) starts selecting with it, as on the shelf.
        cell.onHold {
            if (picking) return@onHold
            cell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (selecting) { selected = togglePick(selected, item.key); paintMode() } else startSelecting(item.key)
        }
        cells += cell
        return cell
    }

    /** A tile's line under its stars: what the books are sorted by, when it is not the stars themselves. */
    private fun sortedBy(item: FinishedItem): String? = when (app.settings.finishedSort) {
        FinishedSort.DATE -> dayWords(item.finishedOn)
        FinishedSort.TITLE -> item.title
        FinishedSort.AUTHOR -> item.author.ifEmpty { null }
        else -> null
    }

    // ---------- Picking and selecting ----------

    private fun paintMode() {
        val mode = if (picking) ReviewCell.PICKING else if (selecting) ReviewCell.SELECTING else ReviewCell.LOOKING
        for (cell in cells) {
            val on = when (mode) {
                ReviewCell.PICKING -> cell.item.key !in leftOut
                ReviewCell.SELECTING -> cell.item.key in selected
                else -> true
            }
            cell.show(mode, on)
        }
        if (selecting) paintSelection() else if (picking) paintPicks()
    }

    private fun setPickAll(all: Boolean) {
        pickAllButton.text = if (all) Strings.Reviews.NONE else Strings.Reviews.ALL
    }

    private fun pickAllOrNone() {
        val keys = shownItems.map { it.key }
        if (selecting) selected = if (selectedItems().size == keys.size) emptySet() else keys.toSet()
        else leftOut = setPicked(leftOut, keys, pickedOf(shownItems, leftOut).size < keys.size)
        paintMode()
    }

    /** The share screen with these books; taking one off there leaves it out here, putting it back takes it back. */
    private fun shareBooks(picked: List<FinishedItem>, onTakeOff: (String) -> Unit, onPutBack: (String) -> Unit) {
        if (picked.isEmpty()) return
        host.screens.push(ShareScreen(ShareStart(
            period, offset, include, picked = picked, fromReviews = true,
            onChanged = { reload() },
            onTakeOff = { key -> onTakeOff(key); paintMode() },
            onPutBack = { key -> onPutBack(key); paintMode() },
        )))
    }

    private fun selectedItems(): List<FinishedItem> = shownItems.filter { it.key in selected }

    private fun startSelecting(key: String) {
        if (picking || selecting) return
        selecting = true
        selected = setOf(key)
        // In place, never a new draw: the cover held is under the finger, and a long list would jump to its top.
        showMode()
        paintMode()
    }

    private fun endSelecting() {
        if (!selecting) return
        selecting = false
        selected = emptySet()
        showMode()
        paintMode()
    }

    private fun paintSelection() {
        val items = selectedItems()
        frame.title = Strings.Reviews.selected(items.size)
        shareAction.isEnabled = items.isNotEmpty()
        deleteAction.isEnabled = items.isNotEmpty()
        unfinishAction.isEnabled = items.any { !it.gone }
        setPickAll(items.size == shownItems.size && shownItems.isNotEmpty())
    }

    private fun shareSelection() {
        shareBooks(selectedItems(), { key -> selected = selected - key }, { key -> selected = selected + key })
    }

    private fun unfinishSelection() = FinishedParts.unfinishAll(host, selectedItems()) { endSelecting(); reload() }

    private fun deleteSelection() = FinishedParts.deleteAll(host, selectedItems()) { endSelecting(); reload() }

    private fun startPicking() {
        if (picking) return
        endSelecting()
        picking = true
        render()
    }

    /** Ends picking without sharing: the ticks are forgotten. */
    private fun endPicking() {
        if (!picking) return
        picking = false
        leftOut = emptySet()
        render()
    }

    private fun paintPicks() {
        val picked = pickedOf(shownItems, leftOut).size
        pickCount.text = picked(picked)
        pickCount.contentDescription = pickLine(shownItems.size, picked)
        makeButton.isEnabled = picked > 0
        setPickAll(picked == shownItems.size)
    }

    /** "3 picked": the number big and bold, its word gray. */
    private fun picked(n: Int): CharSequence {
        val words = Strings.Reviews.picked(n)
        val number = n.toString()
        val out = SpannableString(words)
        out.setSpan(RelativeSizeSpan(Tokens.FIGURE / Tokens.KEY_TEXT), 0, number.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(ForegroundColorSpan(app.palette.ink), 0, number.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(StyleSpan(Typeface.BOLD), 0, number.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return out
    }

    /** The share screen with the books picked; back from it comes back here with the ticks as they were. */
    private fun makePicture() {
        shareBooks(pickedOf(shownItems, leftOut), { key -> leftOut = leftOut + key }, { key -> leftOut = leftOut - key })
    }

    private fun rateAll() {
        if (unratedNow.isNotEmpty()) host.sheets.show(RateAllSheet(unratedNow) { reload() })
    }

    // ---------- Sort and filter ----------

    private fun saveSettings(next: AppSettings) {
        app.saveSettings(next)
        render()
    }

    private fun openSort() = host.sheets.show(SortSheet())

    /** Sort and filter: View, Sort, Show; the screen behind changes as it is tapped. */
    private inner class SortSheet : Sheet() {
        override fun create(context: Context): View {
            val panel = SheetPanel(context, Strings.Sort.TITLE, host.bottomInset())
            panel.viewSwitch(context, app.settings.finishedView) { saveSettings(app.settings.copy(finishedView = it)) }
            panel.sortBoxes(context, 2, FINISHED_SORTS, { FINISHED_SORT_LABELS.getValue(it) },
                { SortChoice(app.settings.finishedSort, app.settings.finishedSortReverse) },
                { saveSettings(app.settings.copy(finishedSort = it.by, finishedSortReverse = it.reversed)) })
            panel.showTrack(context, KINDS.map { it.second }, null, KINDS.indexOfFirst { it.first == include }) { include = KINDS[it].first; render() }
            return panel
        }
    }

    private companion object {
        /** Covers drawn at a time; the rest are drawn as the list is scrolled. */
        const val CHUNK = 36
        val KINDS = listOf(
            FinishedInclude.BOTH to Strings.Reviews.ALL,
            FinishedInclude.BOOKS to Strings.Reviews.BOOKS,
            FinishedInclude.AUDIO to Strings.Reviews.AUDIOBOOKS,
        )
    }
}
