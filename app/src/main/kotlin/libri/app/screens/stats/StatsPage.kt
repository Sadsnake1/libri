package libri.app.screens.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import libri.app.kit.CellRow
import libri.app.kit.EmptyPlace
import libri.app.kit.Pull
import libri.app.kit.PullScrollView
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.Widest
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.kit.showScrollBar
import libri.app.kit.textPaint
import libri.app.shell.App
import libri.app.shell.MainActivity
import libri.app.shell.Sheet
import libri.app.kit.SheetPanel
import libri.app.screens.library.showTrack
import libri.core.library.authorNames
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.stats.FinishedItem
import libri.core.stats.chartTime
import libri.core.stats.FinishedPeriod
import libri.core.stats.StatsData
import libri.core.stats.StatsKind
import libri.core.stats.StatsPoint
import libri.core.stats.hasAny
import libri.core.stats.inRange
import libri.core.stats.periodPhrase
import libri.core.stats.periodRange
import libri.core.stats.Span
import libri.core.stats.spanRange
import libri.core.stats.weekStats

/** The Stats tab of the library screen: Reviews, Insights and Library, a card each that opens its page. */
class StatsPage(context: Context, private val host: () -> MainActivity) : FrameLayout(context) {
    private val app: App = context.libri
    private val scroll = PullScrollView(context).apply {
        showScrollBar(this)
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
    }
    private val body = looseColumn(context)
    private var books: List<BookRecord> = emptyList()
    private var audiobooks: List<AudiobookRecord> = emptyList()
    /** What Reviews lists: the finished books and audiobooks, those taken off the shelf with their reviews kept too. */
    private var finished: List<FinishedItem> = emptyList()
    private var top = 0
    private var bottom = 0
    private var reading = false
    /** The room a pull opens over the cards. */
    private var pullMark: View? = null
    /** The period the Insights card shows (a Span), picked with the top bar's sort and filter key while Stats is in front. */
    var span: String = Span.WEEK
        private set

    /** The Insights card on another period; the numbers read again. */
    fun showSpan(span: String) {
        if (this.span == span) return
        this.span = span
        refresh()
    }

    init {
        // A pull at the top reads the numbers again.
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val pull = Pull(context, { px -> pullMark?.layoutParams?.let { it.height = px; pullMark?.requestLayout() } }, Strings.Stats.UPDATING) { done ->
            refresh { done(Strings.Stats.UP_TO_DATE) }
        }
        pullMark = pull.mark
        column.addView(pull.mark, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        // At most the widest column, centered, on a wide screen.
        column.addView(Widest(context, body), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.pull = pull
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // With E-ink on, the cards turn by the page, the foot over the tabs as the shelf's.
        addView(scroll.foot(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        pad()
    }

    private class Read(val stats: StatsData, val books: List<BookRecord>, val audiobooks: List<AudiobookRecord>, val finished: List<FinishedItem>)

    /** Reads the numbers again (when the page comes into view, a page it opened is left, or it is pulled); then `done`. */
    fun refresh(done: (() -> Unit)? = null) {
        if (reading) { done?.invoke(); return }
        reading = true
        app.threads.load({
            // Takes in the player's time heard so far.
            app.takeHeard()
            Read(app.stats.snapshot(), app.library.books(), app.audiobooks.list(), FinishedParts.load(app))
        }, failed = { reading = false; done?.invoke() }) { r ->
            reading = false
            books = r.books
            audiobooks = r.audiobooks
            finished = r.finished
            render(r.stats)
            done?.invoke()
        }
    }

    /** Room under the last card for the long pill and the Android buttons, in px. */
    fun bottomRoom(px: Int) {
        bottom = px
        pad()
    }

    /** Room over the first card, in px, past its own. */
    fun topRoom(px: Int) {
        top = px
        pad()
    }

    /** The theme changed. */
    fun repaint() = refresh()

    /** The room above the first card leaves its shadow whole. */
    private fun pad() {
        val side = Tokens.dp(context, Tokens.SIDE)
        body.setPadding(side, Tokens.dp(context, Tokens.S4) + top, side, bottom + Tokens.dp(context, Tokens.S7))
        // A page's first card stands where the first stands at rest, its last over the foot.
        val gap = Tokens.dp(context, Tokens.GAP)
        scroll.coverTop = top + Tokens.dp(context, Tokens.S4)
        scroll.coverBottom = bottom + gap + Tokens.dp(context, Tokens.TOP_ROW) + gap
        (scroll.foot().layoutParams as? LayoutParams)?.bottomMargin = bottom + gap
        scroll.requestLayout()
    }

    private fun render(stats: StatsData) {
        body.removeAllViews()
        // One quiet line instead of empty cards; a library rated before a minute was read still shows Reviews.
        if (!hasAny(stats) && finished.isEmpty()) {
            body.addView(empty(context),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { topMargin = Tokens.dp(context, 96f) })
            return
        }
        // Books and audiobooks together, or only the one that is on.
        val s = app.settings
        val read = s.books || !s.audiobooks
        val listen = s.audiobooks
        val kind = if (read && listen) null else if (read) StatsKind.READ else StatsKind.LISTEN
        val reviews = reviewsCard()
        body.addCard(reviews)
        // As tall as Reviews with its covers; a card of one line there is no measure for a chart.
        body.addCard(insightsCard(stats, read, listen, kind).apply { if (finished.isNotEmpty()) asTallAs = reviews })
        body.addCard(libraryCard())
    }

    /** Reviews this year: how many finished, the average of those with stars, how many this month. */
    private fun reviewsCard(): View {
        // The same list as Reviews', so the two count alike (not only the books still on the shelf).
        val now = System.currentTimeMillis()
        val yearRange = periodRange(FinishedPeriod.YEAR, 0, now)
        val year = inRange(finished, yearRange)
        val month = inRange(finished, periodRange(FinishedPeriod.MONTH, 0, now))
        val card = StatsCard(context, Strings.Stats.REVIEWS, Strings.Stats.SEE_ALL, note = yearOf(now).toString()) { host().screens.push(FinishedScreen { refresh() }) }
        if (year.isEmpty()) {
            val line = emptyLine(context, EmptyPlace.CARD, Strings.Stats.nothingFinished(periodPhrase(yearRange, now))).fitOneLine()
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
            val side = Tokens.dp(context, Tokens.S5)
            line.setPadding(side, Tokens.dp(context, 12f), side, Tokens.dp(context, 12f))
            card.section(line, bare = true)
            latestCovers(card)
            return card
        }
        val rated = year.filter { it.stars > 0 }
        val average = if (rated.isEmpty()) null else String.format(Locale.ROOT, "%.1f", rated.sumOf { it.stars } / rated.size)
        // The covers with their stars or Rate; the counts are said to TalkBack and shown on Reviews.
        card.contentDescription = Strings.Stats.reviewsSaid(year.size, average, month.size)
        latestCovers(card)
        return card
    }

    /** The latest finished as tiles; tapping an unrated one rates every unrated one in turn, from it. */
    private fun latestCovers(card: StatsCard) {
        if (finished.isEmpty()) return
        // The column's width, not the screen's: on a tablet the page keeps to Tokens.WIDEST.
        val column = minOf(resources.configuration.screenWidthDp, Tokens.WIDEST.toInt())
        val places = maxOf(LATEST, (column - 2 * Tokens.SIDE.toInt()) / LATEST_DP)
        val row = CellRow(context)
        val pad = Tokens.dp(context, 6f)
        // Less the cells' padding, so the covers stand in line with the card's title.
        val side = Tokens.dp(context, Tokens.S5) - pad
        row.setPadding(side, Tokens.dp(context, Tokens.S2), side, 0)
        for (i in 0 until places) {
            // An empty place keeps its share of the row, so the covers stand where four would.
            val cell = FrameLayout(context).apply {
                setPadding(pad, pad, pad, pad)
                clipChildren = false
                clipToPadding = false
            }
            finished.getOrNull(i)?.let { item ->
                val tile = ReviewCell(context, item, row = false, ratio = CARD_RATIO)
                // A rated one says its stars, as its tile shows them; an unrated one, Rate.
                tile.contentDescription = if (item.stars > 0) Strings.Speak.named(item.title, Strings.Speak.stars(item.stars)) else Strings.Stats.rateIt(item.title)
                tile.onTap {
                    if (item.stars > 0) FinishedParts.rate(host(), item) { refresh() }
                    else rateAll(host(), listOf(item) + finished.filter { it.stars == 0.0 && it.key != item.key }) { refresh() }
                }
                cell.addView(tile, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            row.cell(cell)
        }
        card.section(row, bare = true)
    }

    /**
     * Insights: the chart of the period picked (span): this week's Monday to Sunday, each day's time over its bar; a month's
     * days, a year's months or every year as Insights draws them, a bar opening Insights on that period.
     */
    private fun insightsCard(stats: StatsData, read: Boolean, listen: Boolean, kind: String?): StatsCard {
        val today = System.currentTimeMillis()
        val note = when (span) {
            Span.MONTH -> Strings.Stats.THIS_MONTH
            Span.YEAR -> Strings.Stats.THIS_YEAR
            Span.ALL -> Strings.Stats.ALL_TIME_NOTE
            else -> Strings.Stats.THIS_WEEK
        }
        val card = StatsCard(context, Strings.Stats.INSIGHTS, Strings.Stats.SEE_MORE, note = note) { host().screens.push(ReadingStatsScreen(span)) }
        val side = Tokens.dp(context, Tokens.S5)
        val chart = FrameLayout(context).apply {
            setPadding(side, Tokens.dp(context, Tokens.S5), side, Tokens.dp(context, Tokens.S4))
            clipChildren = false
            clipToPadding = false
        }
        card.section(chart, bare = true)
        // The chart takes the height the card is given (StatsCard.asTallAs), its own where it is given none.
        (chart.layoutParams as LinearLayout.LayoutParams).weight = 1f
        val full = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        if (span != Span.WEEK) {
            val range = spanRange(span, 0, today, stats)
            val bars = spanSplits(stats, range, today, kind)
            chart.addView(StackedBars(context, range, bars) { host().screens.push(ReadingStatsScreen(span)) }, full)
            card.contentDescription = Strings.Stats.insightsSaid(note, Strings.Speak.duration(bars.sumOf { it.second.total }), barsSaid(range, bars))
            return card
        }
        val week = weekStats(stats, today)
        chart.addView(WeekPlot(context, week.points, read, listen), full)
        val shown = (if (read) week.read else 0L) + (if (listen) week.listen else 0L)
        val days = Strings.Speak.chart(week.points.filter { !it.future }.map { p ->
            Strings.Speak.named(if (p.current) Strings.Stats.TODAY else Strings.Dates.WEEKDAYS[weekdayOf(Calendar.getInstance().apply { timeInMillis = p.date })], Strings.Speak.duration((if (read) p.read else 0L) + (if (listen) p.listen else 0L)))
        })
        card.contentDescription = Strings.Stats.insightsSaid(note, Strings.Speak.duration(shown), days)
        return card
    }

    /** Library: books, audiobooks (each while it is on) and authors, counted by person ("A and B" is both). */
    private fun libraryCard(): View {
        val s = app.settings
        val authors = HashSet<String>()
        if (s.books) for (b in books) authors += authorNames(b.author)
        if (s.audiobooks) for (a in audiobooks) authors += authorNames(a.author)
        val card = StatsCard(context, Strings.Stats.LIBRARY, Strings.Stats.SEE_DATA) { host().screens.push(LibraryStatsScreen { refresh() }) }
        val row = CellRow(context)
        // Each: its number, its word, and said whole ("12 books").
        val cells = ArrayList<Triple<Int, String, String>>()
        if (s.books) cells += Triple(books.size, Strings.Stats.books(books.size), Strings.Library.books(books.size))
        if (s.audiobooks) cells += Triple(audiobooks.size, Strings.Stats.audiobooks(audiobooks.size), Strings.Listen.audiobooks(audiobooks.size))
        cells += Triple(authors.size, Strings.Stats.authors(authors.size), Strings.Stats.authorsCount(authors.size))
        for ((n, word, _) in cells) row.cell(CountCell(context, n, word))
        card.section(row, bare = true)
        card.contentDescription = Strings.Stats.librarySaid(cells.joinToString { it.third })
        return card
    }

    /** Nothing read or heard yet: one plain line in the middle, no icon. */
    private fun empty(context: Context): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val side = Tokens.dp(context, 28f)
        setPadding(side, 0, side, 0)
        addView(emptyLine(context, EmptyPlace.SCREEN, Strings.Stats.EMPTY_LINE))
    }
}

/** The week's chart: a groove a day filled to its time, on one ink line, the day letters under it. */
private class WeekPlot(context: Context, private val points: List<StatsPoint>, private val read: Boolean, private val listen: Boolean) : View(context) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letters = textPaint(context, Tokens.TINY, 500)
    /** Each day's time over its bar, as the Insights page has it. */
    private val value = textPaint(context, Tokens.SMALL, 600).apply { fontFeatureSettings = "'tnum'" }
    private val valueRoom get() = -value.fontMetrics.ascent + dp(VALUE_GAP)
    private val most = max(15 * 60_000L, points.filter { !it.future }.maxOfOrNull { total(it) } ?: 0L).toFloat()
    private val names = points.map { p -> "SMTWTFS"[Calendar.getInstance().apply { timeInMillis = p.date }.get(Calendar.DAY_OF_WEEK) - 1].toString() }

    private fun dp(v: Float) = v * density

    /** The grooves' height, in px, as measured. */
    private var grooveH = 0f

    private fun total(p: StatsPoint) = (if (read) p.read else 0L) + (if (listen) p.listen else 0L)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // WIDTH only where the width is unspecified; EDGE keeps room for the grooves' lip.
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) dp(WIDTH + 2 * EDGE).toInt() else MeasureSpec.getSize(widthMeasureSpec)
        // The grooves take what an exact height leaves them.
        val rest = valueRoom + dp(EDGE + 4f + LETTER_H + EDGE)
        val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        grooveH = if (exact) (MeasureSpec.getSize(heightMeasureSpec) - rest).coerceAtLeast(dp(GROOVE_LEAST)) else dp(GROOVE_H)
        setMeasuredDimension(w, if (exact) MeasureSpec.getSize(heightMeasureSpec) else (rest + grooveH).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        val pal = context.libri.palette
        val e = dp(EDGE)
        val gt = e + valueRoom
        val span = width - 2 * e
        val share = span / points.size.coerceAtLeast(1)
        val gw = (share / 2f).coerceIn(dp(GROOVE_W), dp(GROOVE_MOST))
        val gh = grooveH
        val inset = Grooves.inset(pal, density)
        val first = e + (share - gw) / 2f
        // The letters shrink to fit their column and row at the largest font sizes.
        letters.textSize = Tokens.sp(context, Tokens.TINY)
        letters.typeface = context.libri.type.ui(700)
        val widest = names.maxOfOrNull { letters.measureText(it) } ?: 0f
        val roomW = share - dp(3f)
        val tall = letters.fontMetrics.let { it.descent - it.ascent }
        val k = minOf(1f, if (widest > 0f) roomW / widest else 1f, dp(LETTER_H) / tall)
        if (k < 1f) letters.textSize *= k
        val fm = letters.fontMetrics
        points.forEachIndexed { i, p ->
            val x = first + i * share
            Grooves.bar(canvas, pal, density, x, gt, gw, gh)
            val time = if (p.future) 0L else total(p)
            if (time >= 60_000) {
                val fw = gw - 2 * inset
                val h = max(fw, time / most * (gh - 2 * inset))
                val bottom = gt + gh
                val r = Grooves.round(pal, fw)
                val readPart = if (read) p.read else 0L
                // Each color clipped to its part, split on a whole pixel, or a faint light line shows along the sides.
                val split = if (readPart in 1 until time) Math.round(bottom - h * readPart / time).toFloat() else Float.NaN
                fill.color = if (readPart >= time) pal.accent else pal.second
                canvas.save()
                if (!split.isNaN()) canvas.clipRect(x + inset, bottom - h, x + inset + fw, split)
                canvas.drawRoundRect(x + inset, bottom - h, x + inset + fw, bottom, r, r, fill)
                canvas.restore()
                if (!split.isNaN()) {
                    canvas.save()
                    canvas.clipRect(x + inset, split, x + inset + fw, bottom)
                    fill.color = pal.accent
                    canvas.drawRoundRect(x + inset, bottom - h, x + inset + fw, bottom, r, r, fill)
                    canvas.restore()
                }
                // Over the groove where grooves show; in the flat look, right over the bar. Smaller where it is wider than its column.
                val t = chartTime(time)
                value.textSize = Tokens.sp(context, Tokens.SMALL)
                value.color = pal.ink
                val tw = value.measureText(t)
                if (tw > share - dp(2f)) value.textSize *= (share - dp(2f)) / tw
                val over = if (Grooves.shown(pal)) gt else bottom - h
                canvas.drawText(t, x + gw / 2 - value.measureText(t) / 2, over - dp(VALUE_GAP), value)
            }
            val l = names[i]
            letters.typeface = context.libri.type.ui(if (p.current) 700 else 500)
            letters.color = if (p.current) pal.ink else pal.muted
            val top = gt + gh + dp(4f)
            canvas.drawText(l, x + gw / 2 - letters.measureText(l) / 2, top + (dp(LETTER_H) - (fm.descent - fm.ascent)) / 2 - fm.ascent, letters)
        }
    }

    private companion object {
        const val WIDTH = 150f
        const val GROOVE_W = 12f
        const val GROOVE_MOST = 40f
        const val GROOVE_H = 76f
        const val GROOVE_LEAST = 24f
        /** Between a day's time and the bar under it, in dp. */
        const val VALUE_GAP = 5f
        const val LETTER_H = 14f
        const val EDGE = 2f
    }
}

/** How many of the latest the Reviews card holds on an upright phone. */
private const val LATEST = 4
/** The tiles' covers there, height over width: a little lower than the shelf's, so the card stays short. */
private const val CARD_RATIO = 146f / 108f

/** The room each of the latest wants in a wider column, in dp. */
private const val LATEST_DP = 110

/** Stats' sort and filter key, in the top bar every tab shares: the period the Insights card shows. */
class StatsPeriodSheet(private val page: StatsPage) : Sheet() {
    override fun create(context: Context): View = SheetPanel(context, Strings.Sort.TITLE, host.bottomInset()).apply {
        val spans = listOf(Span.WEEK, Span.MONTH, Span.YEAR, Span.ALL)
        val names = listOf(Strings.Stats.WEEK, Strings.Stats.MONTH, Strings.Stats.YEAR, Strings.Stats.ALL_PERIOD)
        showTrack(context, names, null, spans.indexOf(page.span).coerceAtLeast(0)) { page.showSpan(spans[it]) }
    }
}
