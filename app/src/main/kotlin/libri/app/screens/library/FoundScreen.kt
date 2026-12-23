package libri.app.screens.library

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import libri.app.kit.EmptyPlace
import libri.app.kit.FlowRow
import libri.app.kit.Label
import libri.app.kit.PageScrollView
import libri.app.kit.SearchField
import libri.app.kit.Segments
import libri.app.kit.Strings
import libri.app.kit.TickChip
import libri.app.kit.TickRow
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.WideKey
import libri.app.kit.Widest
import libri.app.kit.emptyLine
import libri.app.kit.equalRow
import libri.app.kit.libri
import libri.app.kit.scrollToLines
import libri.app.kit.showScrollBar
import libri.app.shell.Screen
import libri.core.audio.PlannedAudiobook
import libri.core.library.FolderFile
import libri.core.library.Looking
import libri.core.library.sizeLabel
import libri.core.util.shortDate

/** What a look through the folders found that is not on the shelves: books, audiobooks, those left out before, likely copies. */
class Found(
    val books: List<FolderFile>,
    val audiobooks: List<PlannedAudiobook>,
    /** Left out of an earlier list (Library.skippedFiles): offered unticked. */
    val skipped: Set<String>,
    /** A new file's id, and the title of the book on the shelf it is likely a copy of. */
    val copies: Map<String, String>,
    /** The files of books taken off the shelf, still in their folders: offered unticked, apart, to be put back. */
    val removed: List<FolderFile> = emptyList(),
) {
    val isEmpty: Boolean get() = books.isEmpty() && audiobooks.isEmpty() && removed.isEmpty()
    val keys: List<String> get() = books.map { it.ref.id } + audiobooks.map { it.key }

    /** Whether a file was left out of a list before, unchanged since (Looking). */
    fun wasLeftOut(f: FolderFile): Boolean = Looking.isLeftOut(skipped, f.ref.id, f.ref.size, f.ref.modified)
    fun wasLeftOut(a: PlannedAudiobook): Boolean = Looking.isLeftOut(skipped, a.key, a.size, a.modified)

    /** What the files of `keys` are kept as when left out: their keys with their size and time. */
    fun leftOutKeys(keys: Collection<String>): List<String> {
        val asked = keys.toHashSet()
        return books.filter { it.ref.id in asked }.map { Looking.leftOutKey(it.ref.id, it.ref.size, it.ref.modified) } +
            audiobooks.filter { it.key in asked }.map { Looking.leftOutKey(it.key, it.size, it.modified) }
    }

    /** The left-out store once `leftOut` are left out: the list's own files out of it first. */
    fun skippedAfter(leftOut: List<String>): List<String> {
        val mine = (keys + leftOutKeys(keys)).toHashSet()
        return skipped.filter { it !in mine } + leftOutKeys(leftOut)
    }

    /** Only the files left out before and those removed (the Add sheet's Left out). */
    fun onlyLeftOut(): Found = Found(books.filter { wasLeftOut(it) }, audiobooks.filter { wasLeftOut(it) }, skipped, copies, removed)

    /** Only the files not left out before and not among `offered`: a look by itself offers nothing twice. */
    fun notLeftOut(offered: Set<String>): Found =
        Found(books.filter { !wasLeftOut(it) && it.ref.id !in offered }, audiobooks.filter { !wasLeftOut(it) && it.key !in offered }, skipped, copies)
}

/**
 * The files to pick from: what a look through the folders found, or what a folder being added holds. Add adds the ticked
 * ones and remembers the rest as left out. Leaving any other way adds nothing and hands [notNow] every file of the list,
 * so the look on opening the app does not offer them again.
 */
class FoundScreen(
    private val found: Found,
    private val title: String,
    private val notNow: ((keys: List<String>) -> Unit)? = null,
    private val add: (books: List<FolderFile>, audiobooks: List<PlannedAudiobook>, leftOut: List<String>) -> Unit,
) : Screen() {
    private class Item(val key: String, val name: String, val type: String, val sub: String, val modified: Long, val size: Long, val before: Boolean,
        val removed: Boolean = false)

    private val items = ArrayList<Item>()
    /** Ticked or not, by key: kept as the list is ordered or searched again. */
    private val ticked = HashMap<String, Boolean>()
    private val rows = ArrayList<Pair<Item, TickRow>>()
    /** Every row made so far, by key: a letter typed in the search moves rows, it makes none. */
    private val made = HashMap<String, TickRow>()
    private val typeTicks = ArrayList<Pair<String, TickChip>>()
    private var words = ""

    private lateinit var bar: TopRow
    private lateinit var column: LinearLayout
    private lateinit var foot: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var all: TickRow
    private lateinit var summary: Label
    private lateinit var go: WideKey

    override fun create(context: Context): View {
        val w = Strings.Library
        fun fileItem(f: FolderFile, before: Boolean, removed: Boolean): Item {
            val type = f.ref.name.substringAfterLast('.', "").uppercase()
            val sub = (if (removed) null else found.copies[f.ref.id]?.let { w.likelyCopy(it) })
                ?: w.foundDetails(type, if (f.ref.size >= 0) sizeLabel(f.ref.size) else "", day(f.ref.modified), f.folder.name)
            return Item(f.ref.id, f.ref.name.substringBeforeLast('.'), type, sub, f.ref.modified, maxOf(0L, f.ref.size), before, removed)
        }
        for (f in found.books) items += fileItem(f, found.wasLeftOut(f), removed = false)
        for (a in found.audiobooks) {
            val sub = w.foundDetails(w.AUDIO_TYPE, w.audiobookFiles(a.files), if (a.size > 0) sizeLabel(a.size) else "", day(a.modified), a.folder.name)
            items += Item(a.key, a.name, w.AUDIO_TYPE, sub, a.modified, maxOf(0L, a.size), found.wasLeftOut(a))
        }
        // Taken off the shelf before and still in its folder: unticked, in a part of its own.
        for (f in found.removed) items += fileItem(f, before = true, removed = true)
        for (i in items) ticked[i.key] = !i.before

        val app = context.libri
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(app.palette.surface) }
        bar = TopRow(context, Tokens.TOP_ROW)
        bar.back(Strings.Settings.BACK) { host.screens.pop() }
        bar.title(title, big = true)
        // In the same column as the list and the foot, so their edges stand in line on a wide screen.
        root.addView(Widest(context, bar), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        column.addView(Label(context, Tokens.SMALL, muted = true).apply { text = w.foundLine(found.books.size, found.audiobooks.size) })
        if (items.size > SEARCH_FROM) {
            val search = SearchField(context, w.SEARCH_FILES)
            search.onChange { s -> words = s.trim().lowercase(); fill() }
            column.addView(search, gap(context, Tokens.S4))
        }
        if (items.size > 1) {
            val order = Segments(context, w.FOUND_SORTS)
            order.selected = sortBy
            order.onPick { sortBy = it; fill() }
            column.addView(order, gap(context, Tokens.S3))
        }
        // A tick for each type, with its count, that ticks or unticks all of that type.
        val types = items.groupingBy { it.type }.eachCount().toSortedMap()
        if (types.size > 1) {
            val flow = FlowRow(context)
            for ((type, n) in types) {
                val chip = TickChip(context, "$type $n")
                chip.onTap {
                    val on = !chip.on
                    for (i in items) if (i.type == type) ticked[i.key] = on
                    for ((i, r) in rows) if (i.type == type) r.on = on
                    count()
                }
                typeTicks += type to chip
                flow.addView(chip)
            }
            column.addView(flow, gap(context, Tokens.S3))
        }
        all = TickRow(context, w.TICK_ALL)
        all.onTap {
            val on = !all.on
            for (i in items) ticked[i.key] = on
            for ((_, r) in rows) r.on = on
            count()
        }
        if (items.size > 1) column.addView(all, gap(context, Tokens.S3))
        list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // With E-ink on it turns by the page; the foot below is the screen's own, so its place is the mark in the corner.
        val scroll = PageScrollView(context).apply { cornerMark = true; showScrollBar(this); addView(Widest(context, column)) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        scrollToLines(scroll, over = { bar.airUnder }, watch = listOf(bar))

        foot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        summary = Label(context, Tokens.SMALL, muted = true)
        foot.addView(summary)
        go = WideKey(context, "", chevron = false).also { it.strong = true }
        go.onTap { done() }
        val later = WideKey(context, w.NOT_NOW, chevron = false).apply { onTap { host.screens.pop() } }
        foot.addView(equalRow(context, listOf(later, go)), gap(context, Tokens.S2))
        root.addView(Widest(context, foot), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fill()
        return root
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        val c = column.context
        val side = Tokens.dp(c, Tokens.SIDE)
        bar.inset(top, left, right)
        column.setPadding(side + left, Tokens.dp(c, Tokens.S4), side + right, Tokens.dp(c, Tokens.S5))
        foot.setPadding(side + left, Tokens.dp(c, Tokens.S3), side + right, Tokens.dp(c, Tokens.S3) + bottom)
    }

    /** The rows in the order chosen and matching the search: the new ones, then those left out or removed, each under a line. */
    private fun fill() {
        val c = list.context
        list.removeAllViews()
        rows.clear()
        val order: Comparator<Item> = when (sortBy) {
            BY_NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            BY_TYPE -> compareBy<Item, String>(String.CASE_INSENSITIVE_ORDER) { it.type }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            BY_SIZE -> compareByDescending<Item> { it.size }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            else -> compareByDescending<Item> { it.modified }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        val shown = if (words.isEmpty()) items else items.filter { it.name.lowercase().contains(words) }
        val (before, new) = shown.partition { it.before }
        val (removed, leftOut) = before.partition { it.removed }
        for (i in new.sortedWith(order)) row(i)
        for ((part, name) in listOf(leftOut to Strings.Library.LEFT_OUT_BEFORE, removed to Strings.Library.REMOVED_BEFORE)) {
            if (part.isEmpty()) continue
            list.addView(Label(c, Tokens.SMALL, muted = true).apply {
                text = name
                setPadding(0, Tokens.dp(c, Tokens.S4), 0, Tokens.dp(c, Tokens.S2))
            })
            for (i in part.sortedWith(order)) row(i)
        }
        if (shown.isEmpty()) list.addView(emptyLine(c, EmptyPlace.CARD, Strings.Library.NO_FILES_MATCH).apply { setPadding(0, Tokens.dp(c, Tokens.S4), 0, 0) })
        count()
    }

    private fun row(i: Item) {
        val r = made.getOrPut(i.key) { TickRow(list.context, i.name, i.sub).apply { onTap { on = !on; ticked[i.key] = on; count() } } }
        r.on = ticked[i.key] == true
        rows += i to r
        list.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun count() {
        val on = items.filter { ticked[it.key] == true }
        go.text = Strings.Library.addTicked(on.size)
        go.isEnabled = on.isNotEmpty()
        summary.text = Strings.Library.tickedOf(on.size, items.size, sizeLabel(on.sumOf { it.size }))
        all.on = on.size == items.size
        for ((type, chip) in typeTicks) chip.on = items.filter { it.type == type }.all { ticked[it.key] == true }
    }

    /** Whether Add was tapped: leaving without it is a Not now. */
    private var added = false

    private fun done() {
        added = true
        val on = ticked.filterValues { it }.keys
        val leftOut = items.map { it.key }.filter { it !in on }
        host.screens.pop()
        // A removed book ticked goes back on the shelf (Library.importOne); unticked, it is not kept as left out.
        add((found.books + found.removed).filter { it.ref.id in on }, found.audiobooks.filter { it.key in on },
            leftOut.filter { k -> found.removed.none { it.ref.id == k } })
    }

    override fun onDestroy() {
        if (!added) notNow?.invoke(items.map { it.key })
    }

    private fun day(at: Long): String = if (at > 0) shortDate(at, withYear = true) else ""

    private fun gap(context: Context, dp: Float) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = Tokens.dp(context, dp)
    }

    private companion object {
        const val BY_NAME = 1
        const val BY_TYPE = 2
        const val BY_SIZE = 3
        /** A search over the list once it is longer than this. */
        const val SEARCH_FROM = 6
        /** The order last chosen, kept while the app runs; 0 is newest first. */
        var sortBy = 0
    }
}
