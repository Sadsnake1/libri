package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.text.Collator
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import libri.app.kit.BookRow
import libri.app.kit.Card
import libri.app.kit.CellRow
import libri.app.kit.Choice
import libri.app.kit.EmptyPlace
import libri.app.kit.HeadLink
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Pager
import libri.app.kit.Menu
import libri.app.kit.PressRow
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.kit.shapeRoom
import libri.app.kit.textPaint
import libri.app.shell.App
import libri.app.shell.MainActivity
import libri.app.shell.Screen
import libri.app.shell.Sheet
import libri.core.AUDIO_EXTENSIONS
import libri.core.library.authorNames
import libri.core.library.isFinished
import libri.core.library.sortable
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.model.Review
import libri.core.platform.FolderRef
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.RateSaves
import libri.core.stats.StatsData
import libri.core.stats.countLine
import libri.core.stats.dayOf
import libri.core.stats.finishedItems
import libri.core.stats.formatDuration
import libri.core.stats.tapStar
import libri.core.util.shortDate

/** A book or an audiobook on the shelves, as the Library pages count it. */
private class Entry(val book: BookRecord?, val audio: AudiobookRecord?) {
    val audiobook: Boolean get() = audio != null
    val id: String get() = book?.id ?: audio!!.id
    val title: String get() = book?.title ?: audio!!.title
    val author: String get() = book?.author ?: audio!!.author
    val narrator: String get() = audio?.narrator ?: ""
    val review: Review? get() = book?.review ?: audio?.review
    val progress: Double get() = book?.progress ?: audio!!.progress
    val opened: Long? get() = book?.opened ?: audio?.opened
    val hasCover: Boolean get() = book?.hasCover ?: audio!!.hasCover
    val finished: Boolean get() = book?.let { isFinished(sortable(it)) } ?: isFinished(sortable(audio!!))
    val key: String get() = "${if (audiobook) FinishedKind.AUDIO else FinishedKind.BOOK}:$id"
    val stars: Double get() = review?.stars ?: 0.0
    val state: String get() = if (finished) FINISHED else if (progress > 0 || opened != null) READING else NOT

    /** When it was finished, else last opened, else added. */
    val lastDate: Long get() = review?.finishedOn ?: book?.finishedAt ?: audio?.finishedAt ?: opened ?: book?.added ?: audio!!.added

    fun item(): FinishedItem =
        FinishedItem(key, if (audiobook) FinishedKind.AUDIO else FinishedKind.BOOK, id, title, author, narrator, lastDate, stars, review?.line ?: "", hasCover)

    fun with(review: Review?): Entry = if (book != null) Entry(BookRecord(book.id, book.file, book.format, book.title, book.author, book.language, book.added, book.opened,
        book.progress, book.chapter, book.folderId, book.hasCover, book.coverSet, book.missing, book.removed, book.finished, review, book.finishedAt, book.edited,
        book.readingDirection), null)
        else Entry(null, copyAudio(audio!!, review))

    companion object {
        const val FINISHED = "finished"
        const val READING = "reading"
        const val NOT = "not"
        const val ALL = "all"
    }
}

/** An audiobook record with another review: the records are plain classes, so it is written out. */
private fun copyAudio(a: AudiobookRecord, review: Review?): AudiobookRecord = AudiobookRecord(
    id = a.id, title = a.title, author = a.author, narrator = a.narrator, tracks = a.tracks, marks = a.marks, hasCover = a.hasCover,
    coverSet = a.coverSet, added = a.added, opened = a.opened, progress = a.progress, source = a.source, resumeIndex = a.resumeIndex,
    resumePositionMs = a.resumePositionMs, planned = a.planned, missing = a.missing, removed = a.removed, finished = a.finished, review = review,
    finishedAt = a.finishedAt, edited = a.edited, startOver = a.startOver,
)

/** Everything on the shelves that are on (Books, Audiobooks), with the stats. Database thread. */
private fun loadShelves(app: App): Pair<List<Entry>, StatsData> {
    val s = app.settings
    val books = if (s.books) app.library.books() else emptyList()
    val audio = if (s.audiobooks) app.audiobooks.list() else emptyList()
    return (books.map { Entry(it, null) } + audio.map { Entry(null, it) }) to app.stats.snapshot()
}

private class AuthorCount(val finished: Int, val total: Int)

/** "1.2 GB", "640 MB": a size on the phone. */
private fun sizeText(bytes: Long): String {
    val gb = bytes / 1_000_000_000.0
    return if (gb >= 1) Strings.Stats.gigabytes(String.format(Locale.ROOT, "%.1f", gb)) else Strings.Stats.megabytes(max(1L, (bytes / 1_000_000.0).roundToInt().toLong()))
}

/** The size its one file has, or null (unknown, or an audiobook in a folder). */
private fun fileSize(e: Entry): Long? {
    if (e.book != null) return e.book.file.size.takeIf { it >= 0 }
    val source = e.audio!!.source
    return if (source.kind == "file") source.file?.size?.takeIf { it >= 0 } else null
}

/** Folder audiobooks' sizes found this session, by audiobook id, so a folder is scanned once. */
private val folderSizes = HashMap<String, Long>()

/** The folder audiobooks' size. Background thread. */
private fun folderBytes(app: App, audiobooks: List<AudiobookRecord>): Long {
    val byFolder = LinkedHashMap<String, Pair<FolderRef, MutableList<AudiobookRecord>>>()
    synchronized(folderSizes) {
        for (a in audiobooks) {
            val folder = a.source.folder ?: continue
            if (a.id in folderSizes || a.source.kind != "folder") continue
            byFolder.getOrPut(folder.uri) { folder to ArrayList() }.second += a
        }
    }
    for ((_, group) in byFolder) {
        val sizeOf = app.platform.files.scan(group.first, AUDIO_EXTENSIONS).associate { it.uri to it.size }
        synchronized(folderSizes) { for (a in group.second) folderSizes[a.id] = a.tracks.sumOf { max(0L, sizeOf[it.uri] ?: 0L) } }
    }
    return synchronized(folderSizes) { audiobooks.sumOf { folderSizes[it.id] ?: 0L } }
}

/** The Library stats page: the shelves' counts, the stars, the most read authors, the formats. `onChange` runs when it is left. */
class LibraryStatsScreen(private val onChange: () -> Unit) : Screen() {
    private lateinit var app: App
    private lateinit var frame: OverlayFrame

    override fun create(context: Context): View {
        app = context.libri
        frame = OverlayFrame(context, Strings.Stats.LIBRARY) { host.screens.pop() }
        reload()
        return frame
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) = frame.insets(top, bottom, left, right)
    override fun onPalette() { frame.repaint(); reload() }
    override fun onDestroy() = onChange()

    private fun reload() {
        app.threads.load({ loadShelves(app).first }) { entries -> render(entries) }
    }

    private fun render(entries: List<Entry>) {
        val context = frame.context
        val s = app.settings
        val authors = countAuthors(entries)
        val books = entries.filter { !it.audiobook }
        val audio = entries.filter { it.audiobook }
        val unrated = finishedItems(books.mapNotNull { it.book }, audio.mapNotNull { it.audio }).filter { it.stars == 0.0 }
        val column = pageColumn(context)
        val shelves = Card(context, Strings.Stats.ON_SHELF, rules = Card.Rules.ALL)
        val bigs = CellRow(context)
        fun big(n: Int, word: String, said: String) = bigs.cell(CountCell(context, n, word).apply { contentDescription = said })
        if (s.books) big(books.size, Strings.Stats.books(books.size), Strings.Library.books(books.size))
        if (s.audiobooks) big(audio.size, Strings.Stats.audiobooks(audio.size), Strings.Listen.audiobooks(audio.size))
        if (authors.isNotEmpty()) big(authors.size, Strings.Stats.authors(authors.size), Strings.Stats.authorsCount(authors.size))
        shelves.section(bigs, bare = true)
        if (entries.isNotEmpty()) shelves.section(stateLine(context, entries), bare = true)
        column.addCard(shelves)
        starsCard(context, entries, unrated)?.let { column.addCard(it) }
        if (authors.isNotEmpty()) column.addCard(authorsCard(context, authors))
        if (entries.isNotEmpty()) column.addCard(formatsCard(context, entries))
        frame.body.removeAllViews()
        frame.body.addView(column)
    }

    /** By person (authorNames: "A and B" is both, "Writer, Jane" is Jane Writer). */
    private fun countAuthors(entries: List<Entry>): Map<String, AuthorCount> {
        val out = LinkedHashMap<String, AuthorCount>()
        for (e in entries) for (name in authorNames(e.author)) {
            val c = out[name] ?: AuthorCount(0, 0)
            out[name] = AuthorCount(c.finished + if (e.finished) 1 else 0, c.total + 1)
        }
        return out
    }

    /** "7 finished | 26 being read | 27 not started", each in a cell, its number bold; each opens its list. */
    private fun stateLine(context: Context, entries: List<Entry>): View {
        val row = CellRow(context, lines = true)
        val parts = listOf(Entry.FINISHED, Entry.READING, Entry.NOT).zip(Strings.Stats.STATE_WORDS)
        for ((state, name) in parts) {
            val count = counted(entries.count { it.state == state })
            val part = Label(context, Tokens.SMALL, muted = true).apply {
                text = inkBold(Strings.Stats.stateCount(count, name), count)
                minHeight = Tokens.dp(context, Tokens.TOUCH)
                gravity = Gravity.CENTER
                setPadding(Tokens.dp(context, 4f), 0, Tokens.dp(context, 4f), 0)
                setOnClickListener { host.screens.push(LibraryBooksScreen(state) { reload() }) }
            }.fitOneLine(0.6f)
            row.cell(part)
        }
        return row
    }

    /** The average stars at the left, their spread at the right, and a link to rate the finished ones with none. */
    private fun starsCard(context: Context, entries: List<Entry>, unrated: List<FinishedItem>): View? {
        val ratings = entries.map { it.stars }.filter { it > 0 }
        if (ratings.isEmpty() && unrated.isEmpty()) return null
        val card = Card(context, Strings.Stats.STARS, rules = Card.Rules.ALL)
        if (unrated.isNotEmpty()) card.end(HeadLink(context, Strings.Reviews.rateWithout(unrated.size)).apply {
            contentDescription = Strings.Reviews.rateWithout(unrated.size)
            onTap { host.sheets.show(RateAllSheet(unrated) { reload() }) }
        })
        val row = CellRow(context, lines = true)
        val pad = Tokens.dp(context, 12f)
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }
        if (ratings.isNotEmpty()) {
            left.addView(StarValue(context, String.format(Locale.ROOT, "%.1f", ratings.average())))
            left.addView(Label(context, Tokens.SMALL).apply { text = Strings.Stats.AVERAGE_SCORE },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 6f) })
            left.addView(Label(context, Tokens.SMALL, muted = true).apply { text = Strings.Stats.fromBooks(ratings.size) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
            left.saidAs(Strings.Speak.average(Strings.Stats.AVERAGE_SCORE, String.format(Locale.ROOT, "%.1f", ratings.average()), Strings.Stats.fromBooks(ratings.size)))
        } else left.addView(emptyLine(context, EmptyPlace.CARD, Strings.Stats.NO_STARS_YET))
        row.cell(left, if (ratings.isNotEmpty()) 0.8f else 1f)
        if (ratings.isNotEmpty()) {
            val right = FrameLayout(context).apply {
                setPadding(pad, pad, Tokens.dp(context, Tokens.S5), pad)
                addView(Spread(context, ratings), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }
            row.cell(right, 1.2f)
        }
        card.section(row, bare = true)
        return card
    }

    /** The five authors with the most finished books. */
    private fun authorsCard(context: Context, authors: Map<String, AuthorCount>): View {
        val names = Collator.getInstance()
        val ranked = authors.entries.filter { it.value.finished > 0 }
            .sortedWith { a, b -> (b.value.finished - a.value.finished).takeIf { it != 0 } ?: (b.value.total - a.value.total).takeIf { it != 0 } ?: names.compare(a.key, b.key) }
        val card = Card(context, Strings.Stats.MOST_READ, rules = Card.Rules.ALL)
        if (ranked.isEmpty()) card.section(Label(context, Tokens.SMALL, muted = true).apply { text = Strings.Stats.FINISH_ONE })
        else ranked.take(5).forEachIndexed { i, (name, count) -> card.section(authorCells(context, i, name, count.finished), bare = true) }
        return card
    }

    /**
     * The formats in two rows, the books' and the audiobooks', each named at its left, the most first, counts
     * bold; and the size on the device. A folder audiobook keeps no size, so its folder is scanned in the background and
     * the sum shown when it is in.
     */
    private fun formatsCard(context: Context, entries: List<Entry>): View {
        fun formatOf(e: Entry): String = e.book?.format?.uppercase()
            ?: e.audio!!.tracks.firstOrNull()?.name?.let { n -> if ('.' in n) n.substringAfterLast('.').uppercase() else Strings.Stats.AUDIO } ?: Strings.Stats.AUDIO
        fun sorted(of: List<Entry>) = of.groupingBy(::formatOf).eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }
        val card = Card(context, Strings.Stats.FORMATS, rules = Card.Rules.ALL)
        val size = Label(context, Tokens.SMALL, muted = true).apply { minHeight = Tokens.dp(context, Tokens.TOUCH); gravity = Gravity.CENTER_VERTICAL }.fitOneLine(0.6f)
        card.end(size)
        val known = entries.sumOf { fileSize(it) ?: 0L }
        val showSize = { bytes: Long -> val shown = sizeText(bytes); size.text = inkBold(Strings.Stats.onDevice(shown), shown) }
        val unsized = entries.filter { it.audiobook && fileSize(it) == null }.mapNotNull { it.audio }
        if (unsized.isNotEmpty()) {
            size.text = Strings.Stats.COUNTING
            app.threads.background {
                val bytes = try { folderBytes(app, unsized) } catch (e: Exception) { -1L }
                app.threads.main { if (bytes >= 0) showSize(known + bytes) else if (known > 0) showSize(known) else size.text = "" }
            }
        } else if (known > 0) showSize(known)
        // Bars in one list: every format, books' and audiobooks' alike, the most first, against the largest count.
        card.section(FormatBars(context, sorted(entries)))
        return card
    }

    /** `sentence` with `part` in the ink and bold, wherever the sentence puts it. */
    private fun inkBold(sentence: String, part: String): SpannableStringBuilder {
        val words = SpannableStringBuilder(sentence)
        val at = words.indexOf(part).coerceAtLeast(0)
        words.setSpan(ForegroundColorSpan(app.palette.ink), at, at + part.length, 0)
        words.setSpan(StyleSpan(Typeface.BOLD), at, at + part.length, 0)
        return words
    }
}

/** An author's row on the Library page: "1. Jane Writer" in one cell, how many finished in another. */
private fun authorCells(context: Context, i: Int, name: String, finished: Int): View {
    val row = CellRow(context, lines = true).apply { minimumHeight = Tokens.dp(context, 40f) }
    val side = Tokens.dp(context, Tokens.S5)
    row.cell(Label(context, Tokens.KEY_TEXT)
        .apply { text = Strings.Stats.ranked(i + 1, name); gravity = Gravity.CENTER_VERTICAL; setPadding(side, 0, Tokens.dp(context, 10f), 0) }.oneLine())
    row.cell(Label(context, Tokens.KEY_TEXT, 700).apply { text = Strings.Common.whole(finished); gravity = Gravity.CENTER; minWidth = Tokens.dp(context, 44f) }, 0f)
    row.contentDescription = Strings.Stats.authorSaid(i + 1, name, finished)
    return row
}

/** How many have each number of stars, five down (a half counts with the whole below it), as grooves filled by share of the largest. */
private class Spread(context: Context, ratings: List<Double>) : View(context) {
    private val rows = (5 downTo 1).map { stars -> stars to ratings.count { floor(it).toInt() == stars } }
    private val most = max(1, rows.maxOf { it.second })
    private val topRow = rows.firstOrNull { it.second == most }?.first
    private val text = textPaint(context, Tokens.SMALL).apply { fontFeatureSettings = "'tnum'" }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    init {
        contentDescription = Strings.Speak.chart(rows.map { Strings.Speak.named(Strings.Stats.stars(it.first), it.second.toString()) })
    }

    private val rowH get() = Tokens.dpf(context, 17f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (rowH * 5 + Tokens.dpf(context, 4f) * 4).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val gap = Tokens.dpf(context, 5f)
        val fm = text.fontMetrics
        rows.forEachIndexed { i, (stars, count) ->
            val y = i * (rowH + Tokens.dpf(context, 4f))
            val color = if (count == 0) p.muted else p.ink
            text.color = color
            text.typeface = context.libri.type.ui(if (stars == topRow) 700 else 400)
            val mid = y + rowH / 2
            val base = mid - (fm.ascent + fm.descent) / 2
            canvas.drawText(stars.toString(), 0f, base, text)
            var x = Tokens.dpf(context, 10f) + gap
            val s = Tokens.dpf(context, 11f)
            Stars.draw(canvas, Stars.FULL, x, mid - s / 2, s, color)
            x += Tokens.dpf(context, 12f) + gap
            val countW = Tokens.dpf(context, 18f)
            val trackW = width - x - gap - countW
            val th = Tokens.dpf(context, 10f)
            Grooves.bar(canvas, p, density, x, mid - th / 2, trackW, th)
            if (count > 0) Grooves.fillAlong(canvas, paint, p, density, x, mid - th / 2, trackW, th, count.toDouble() / most, listen = false)
            val c = count.toString()
            canvas.drawText(c, width - text.measureText(c), base, text)
        }
    }
}

/**
 * The formats as bars, as the Stars card's: each format's name in a column as wide as the widest, a groove
 * filled by its share of the largest count, the count at the end.
 */
private class FormatBars(context: Context, private val rows: List<Pair<String, Int>>) : View(context) {
    private val most = rows.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
    private val text = textPaint(context, Tokens.SMALL).apply { fontFeatureSettings = "'tnum'" }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val rowH get() = Tokens.dpf(context, 17f)
    private val rowGap get() = Tokens.dpf(context, 6f)

    init {
        contentDescription = Strings.Speak.chart(rows.map { Strings.Speak.named(it.first, counted(it.second)) })
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (rowH * rows.size + rowGap * (rows.size - 1)).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val gap = Tokens.dpf(context, 10f)
        val fm = text.fontMetrics
        val countW = text.measureText(counted(most))
        val nameW = rows.maxOfOrNull { text.measureText(it.first) } ?: 0f
        val th = Tokens.dpf(context, 10f)
        rows.forEachIndexed { i, (name, count) ->
            val mid = i * (rowH + rowGap) + rowH / 2
            val base = mid - (fm.ascent + fm.descent) / 2
            text.color = p.ink
            canvas.drawText(name, 0f, base, text)
            val x = nameW + gap
            val trackW = width - x - gap - countW
            Grooves.bar(canvas, p, density, x, mid - th / 2, trackW, th)
            Grooves.fillAlong(canvas, paint, p, density, x, mid - th / 2, trackW, th, count.toDouble() / most, listen = false)
            val c = counted(count)
            canvas.drawText(c, width - text.measureText(c), base, text)
        }
    }
}

/**
 * The Library's books by state, filtered by stars and sorted, each row's stars set in place; a row opens the Rate sheet.
 * Rows come [ROWS_AT_A_TIME] at a time as the list is scrolled.
 */
class LibraryBooksScreen(private val startTab: String, private val onChange: () -> Unit) : Screen() {
    private lateinit var app: App
    private lateinit var frame: OverlayFrame
    private var tab = startTab
    private var starsFilter = ANY
    private var sort = RECENT
    private var entries: List<Entry> = emptyList()
    private var times: Map<String, Long> = emptyMap()
    private var rowsShown = ROWS_AT_A_TIME
    /** [shownEntries] as last drawn: sorted once, not at every step of a scroll. */
    private var shown: List<Entry> = emptyList()
    private lateinit var list: LinearLayout
    private lateinit var head: LinearLayout
    private lateinit var more: Label

    override fun create(context: Context): View {
        app = context.libri
        frame = OverlayFrame(context, Strings.Stats.LIBRARY) { host.screens.pop() }
        val sortButton = Key(context, Icon.SortFilter, Strings.Stats.SORT)
        sortButton.onTap {
            val m = Menu(context)
            for ((value, name) in SORTS) m.item(name, checked = value == sort) { sort = value; fromTop() }
            m.show(sortButton)
        }
        frame.end(sortButton)
        head = looseColumn(context)
        list = looseColumn(context)
        more = Label(context, Tokens.SMALL, muted = true).apply { gravity = Gravity.CENTER; setPadding(0, Tokens.dp(context, Tokens.S5), 0, 0) }
        frame.body.addView(head)
        frame.body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 8f) })
        frame.body.addView(more, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // More rows as the list nears its end.
        frame.scroll.setOnScrollChangeListener { v, _, y, _, _ ->
            if (rowsShown < shown.size && y + v.height > list.bottom - Tokens.dp(context, 600f)) {
                val from = rowsShown
                rowsShown += ROWS_AT_A_TIME
                for (e in shown.subList(from, minOf(rowsShown, shown.size))) addRow(context, e)
            }
        }
        reload()
        return frame
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) = frame.insets(top, bottom, left, right)
    override fun onPalette() { frame.repaint(); render() }
    override fun onDestroy() = onChange()

    private fun reload() {
        app.threads.load({
            val (e, stats) = loadShelves(app)
            val t = HashMap<String, Long>()
            for (day in stats.days.values) for ((k, time) in day.items ?: emptyMap()) t[k] = (t[k] ?: 0L) + time.ms
            e to t
        }) { (e, t) ->
            entries = e
            times = t
            render()
        }
    }

    private fun inTab() = entries.filter { tab == Entry.ALL || it.state == tab }
    private fun fits(e: Entry) = when (starsFilter) { UP4 -> e.stars >= 4; NONE -> e.stars == 0.0; else -> true }

    private fun shownEntries(): List<Entry> {
        val titles = Collator.getInstance()
        val newest = Comparator<Entry> { a, b -> b.lastDate.compareTo(a.lastDate) }
        val byTitle = Comparator<Entry> { a, b -> titles.compare(a.title, b.title) }
        val order = when (sort) {
            STARS -> Comparator<Entry> { a, b -> b.stars.compareTo(a.stars) }.then(newest)
            TITLE -> byTitle
            AUTHOR -> Comparator<Entry> { a, b -> titles.compare(a.author, b.author) }.then(byTitle)
            else -> newest
        }
        return inTab().filter { fits(it) }.sortedWith(order)
    }

    private fun fromTop() {
        rowsShown = ROWS_AT_A_TIME
        render()
    }

    private fun render() {
        val context = frame.context
        head.removeAllViews()
        val counts = entries.groupingBy { it.state }.eachCount()
        val tabs = listOf(Entry.FINISHED to Strings.Stats.finishedTab(counts[Entry.FINISHED] ?: 0), Entry.READING to Strings.Stats.readingTab(counts[Entry.READING] ?: 0),
            Entry.NOT to Strings.Stats.notYetTab(counts[Entry.NOT] ?: 0), Entry.ALL to Strings.Stats.ALL)
        head.addView(scrolling(context, Choice(context, tabs.map { it.second }, fill = false).apply {
            selected = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)
            onPick { i -> tab = tabs[i].first; fromTop() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val noStars = inTab().count { it.stars == 0.0 }
        val chips = listOf(ANY to Strings.Stats.ANY_STARS, UP4 to Strings.Stats.FOUR_UP, NONE to Strings.Stats.noStars(noStars))
        head.addView(scrolling(context, Choice(context, chips.map { it.second }, fill = false).apply {
            selected = chips.indexOfFirst { it.first == starsFilter }.coerceAtLeast(0)
            onPick { i -> starsFilter = chips[i].first; fromTop() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
        shown = shownEntries()
        list.removeAllViews()
        for (e in shown.take(rowsShown)) addRow(context, e)
        more.text = if (shown.isEmpty()) Strings.Stats.NOTHING_HERE else ""
        more.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
    }

    /** Options in a row that scrolls sideways, their shadows kept whole. */
    private fun scrolling(context: Context, choice: Choice): View = Sideways(context, choice, choice.getChildAt(0)?.shapeRoom ?: 0)

    /** A row of the list; its pressed shape stands out past the list's edge as far as its cover keeps in from it. */
    private fun addRow(context: Context, entry: Entry) {
        list.addView(row(context, entry), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = -Tokens.dp(context, ROW_PAD)
            rightMargin = -Tokens.dp(context, ROW_PAD)
        })
    }

    private fun row(context: Context, entry: Entry): View {
        val item = entry.item()
        val pad = Tokens.dp(context, ROW_PAD)
        val row = PressRow(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // As tall as the shelf's book rows.
            setPadding(pad, Tokens.dp(context, BookRow.PAD_Y), pad, Tokens.dp(context, BookRow.PAD_Y))
            clipChildren = false
            clipToPadding = false
        }
        val cover = FinishedCover(context, Tokens.LIFT_WELL).apply {
            // Without its stars: the row shows them.
            subject = CoverSubject.of(item).let { CoverSubject(it.key, it.title, it.author, it.audio, it.hasCover) }
            framed = false
            unmarked = true
            isEnabled = false
        }
        row.addView(cover, LinearLayout.LayoutParams(Tokens.dp(context, BookRow.COVER), ViewGroup.LayoutParams.WRAP_CONTENT))
        val text = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        text.addView(Label(context, BookRow.TITLE, BookRow.TITLE_WEIGHT).apply { this.text = entry.title; maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        val by = listOf(entry.author, if (entry.narrator.isNotEmpty()) Strings.Stats.readBy(entry.narrator) else "").filter { it.isNotEmpty() }.let(Strings.Common::apart)
        if (by.isNotEmpty()) text.addView(Label(context, Tokens.SMALL, muted = true).apply { this.text = by }.oneLine(),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
        text.addView(RowStars(context, entry.stars) { n, set -> setStars(entry, item, n, set) })
        val ms = times[item.key] ?: 0L
        val state = if (entry.finished) Strings.Stats.finishedDay(shortDate(item.finishedOn, true)) else if (entry.progress > 0) "${max(1, floor(entry.progress * 100).toInt())}%"
            else Strings.Stats.NOT_STARTED
        text.addView(Label(context, Tokens.SMALL, muted = true)
            .apply { this.text = listOf(if (ms > 0) formatDuration(ms) else "", state).filter { it.isNotEmpty() }.let(Strings.Common::apart) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(context, BookRow.GAP) })
        row.onTap { FinishedParts.rate(host, item) { reload() } }
        return row
    }

    /** A star tapped on a row: the review kept with its new stars (its line too), or dropped when nothing is left of it. */
    private fun setStars(entry: Entry, item: FinishedItem, n: Int, shown: (Double) -> Unit) {
        val current = entries.firstOrNull { it.key == entry.key } ?: entry
        val stars = tapStar(current.stars, n)
        val review = current.review
        val line = review?.line ?: ""
        val kept = if (stars > 0 || line.isNotEmpty()) Review(stars, review?.finishedOn ?: if (current.finished) dayOf(item.finishedOn) else 0L, line) else null
        // Kept at once, so a quick second tap counts from these stars and not the old ones; put back if not saved.
        entries = entries.map { if (it.key == current.key) it.with(kept) else it }
        shown(stars)
        app.threads.load({ runCatching { FinishedParts.saveReview(app, item, kept) } }) { result ->
            if (result.isSuccess) return@load
            entries = entries.map { if (it.key == current.key) current else it }
            shown(current.stars)
            host.toast(Strings.Stats.NOT_SAVED)
        }
    }

    private companion object {
        const val RECENT = "recent"
        const val STARS = "stars"
        const val TITLE = "title"
        const val AUTHOR = "author"
        val SORTS = listOf(RECENT, STARS, TITLE, AUTHOR).zip(Strings.Stats.SORT_NAMES)
        const val ANY = "any"
        const val UP4 = "up4"
        const val NONE = "none"
        const val ROWS_AT_A_TIME = 40
        /** How far a row's cover and words keep in from its pressed shape, in dp. */
        const val ROW_PAD = 8f
    }
}

/** A row's five stars (17 dp in a 30 dp touch), set by a tap: given filled, not given in a pale outline. */
private class RowStars(context: Context, private var stars: Double, private val tap: (Int, (Double) -> Unit) -> Unit) : View(context) {
    private var down = -1

    init { said() }

    private fun said() {
        contentDescription = Strings.Speak.named(Strings.Stats.STARS, Strings.Speak.stars(stars))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Tokens.dp(context, 150f), Tokens.dp(context, 30f))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val i = (event.x / Tokens.dpf(context, 30f)).toInt().coerceIn(0, 4)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = i; parent?.requestDisallowInterceptTouchEvent(false) }
            MotionEvent.ACTION_UP -> if (down == i) { performClick(); tap(i + 1) { stars = it; said(); invalidate() } }
            MotionEvent.ACTION_CANCEL -> down = -1
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        // Larger than a shown row's stars: each is a key, one in each 30 dp.
        Stars.row(canvas, stars, 0f, height / 2f, Tokens.dpf(context, 17f), 0f, p.ink, Stars.pale(p.ink), cell = Tokens.dpf(context, 30f))
    }
}

/**
 * Rate finished books one by one: a carousel of covers (CoverFlow) over a Rate page per book. Stars are saved a moment
 * after the last tap and the next page comes; a page left, or the sheet closed, saves its stars and day. `onDone` runs
 * once every save is in after closing.
 */
class RateAllSheet(private val items: List<FinishedItem>, private val onDone: () -> Unit) : Sheet() {
    private val forms = arrayOfNulls<RateForm>(items.size)
    /** What each page saved, by its index. */
    private val saved = RateSaves()
    private lateinit var pager: Pager
    private lateinit var flow: CoverFlow
    private lateinit var count: Label
    private lateinit var steps: Steps
    /** The foot: the day of the book in front, and Remove review. */
    private lateinit var actions: DateRow
    /** The page in front, saved when it is left. */
    private var shown = 0
    private var pending = 0
    private var closed = false
    private val advance = Runnable { if (items.size > 1) pager.show(shown + 1) else save(shown) }

    override fun create(context: Context): View {
        val bottom = host.bottomInset()
        val panel = SheetPanel(context, Strings.Stats.RATE_FINISHED, bottom)
        val body = panel.body
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        count = Label(context, Tokens.SMALL, muted = true)
        head.addView(count)
        steps = Steps(context, items.size)
        head.addView(steps, LinearLayout.LayoutParams(0, Tokens.dp(context, Tokens.TOUCH), 1f).apply { leftMargin = Tokens.dp(context, Tokens.S4) })
        body.addView(head)
        pager = Pager(context, items.size, still = true) { i -> form(context, i) }
        flow = CoverFlow(context, items, drive = { e -> pager.onTouchEvent(e) }) { i ->
            pager.removeCallbacks(advance)
            pager.show(i)
        }
        pager.onSlide { i, fraction -> flow.at(i + fraction) }
        body.addView(flow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, Tokens.S5)
            bottomMargin = Tokens.dp(context, Tokens.S3)
        })
        pager.onSettle { i ->
            if (i != shown) save(shown)
            shown = i
            told()
        }
        body.addView(pager, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The one-book sheet's foot, for the book in front; no Skip (a swipe or the covers go on) and no Done (each book
        // is saved as it is left, the last as the sheet closes).
        actions = DateRow(context) { forms[shown] }
        body.addView(actions,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
        told()
        return panel
    }

    /** Page `i`: the Rate layout for its book; its stars, once tapped, save it and bring the next after [ADVANCE_MS]. */
    private fun form(context: Context, i: Int): View {
        val item = items[i]
        val f = RateForm(context, CoverSubject.of(item), item.title, item.author, item.narrator, null, item.finishedOn, compact = true)
        f.onStars { stars ->
            flow.rated(i, stars)
            pager.removeCallbacks(advance)
            if (stars > 0 && shown == i) pager.postDelayed(advance, ADVANCE_MS)
        }
        forms[i] = f
        if (i == shown && this::actions.isInitialized) actions.follow()
        return f
    }

    private fun told() {
        count.text = Strings.Stats.ofCount(shown + 1, items.size)
        steps.at = shown
        if (this::actions.isInitialized) actions.follow()
    }

    /** Page `i`'s stars and day saved, or its review removed, when that changed since its last save ([RateSaves]). */
    private fun save(i: Int) {
        val form = forms[i] ?: return
        val save = saved.toSave(i, form.review(), form.removed) ?: return
        pending++
        val item = items[i]
        val app = host.app
        app.threads.load({ runCatching { FinishedParts.saveReview(app, item, save.review) } }) { result ->
            pending--
            saved.answered(i, save, result.isSuccess)
            if (result.isFailure) host.toast(Strings.Stats.NOT_SAVED)
            if (closed && pending == 0) onDone()
        }
    }

    /** Libri left with the sheet open: the page in front saved as leaving it would (the others were saved as they were left). */
    override fun onPause() = save(shown)

    override fun onClose() {
        pager.removeCallbacks(advance)
        save(shown)
        closed = true
        val rated = items.filterIndexed { i, _ -> saved.rated(i) }
        if (rated.isNotEmpty()) host.toast(Strings.Stats.rated(countLine(rated)))
        if (pending == 0) onDone()
    }

    /** How far along: a groove per page up to twelve, those done filled; more, one groove filled by share. */
    private class Steps(context: Context, private val count: Int) : View(context) {
        var at = 0
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val h = Tokens.dpf(context, 8f)
            val top = (height - h) / 2f
            if (count <= 12) {
                val w = Tokens.dpf(context, 16f)
                val gap = Tokens.dpf(context, 4f)
                val total = count * w + (count - 1) * gap
                var x = (width - total) / 2
                for (i in 0 until count) {
                    Grooves.draw(canvas, p, density, x, top, w, h)
                    if (i <= at) Grooves.fillAlong(canvas, paint, p, density, x, top, w, h, 1.0, listen = false)
                    x += w + gap
                }
            } else {
                // 1 dp in from the view's ends, for the groove's lip.
                val x = density
                val w = width - 2 * density
                Grooves.draw(canvas, p, density, x, top, w, h)
                Grooves.fillAlong(canvas, paint, p, density, x, top, w, h, (at + 1.0) / count, listen = false)
            }
        }
    }

    private companion object {
        /** After the last star tapped, how long the page waits before it is saved and the next slides in. */
        const val ADVANCE_MS = 900L
    }
}

/** Opens Rate one by one from anywhere (Reviews, Share, the Library page). Main thread. */
fun rateAll(host: MainActivity, items: List<FinishedItem>, onDone: () -> Unit) {
    if (items.size == 1) FinishedParts.rate(host, items[0], onDone) else if (items.isNotEmpty()) host.sheets.show(RateAllSheet(items, onDone))
}
