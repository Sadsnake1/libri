package libri.app.screens.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt
import libri.app.kit.ActionRow
import libri.app.kit.DrawerPanel
import libri.app.kit.EmptyPlace
import libri.app.kit.Icon
import libri.app.kit.IconTap
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.ListRow
import libri.app.kit.PageScrollView
import libri.app.kit.SheetTabs
import libri.app.kit.Slider
import libri.app.kit.Strings
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.cardTitle
import libri.app.kit.emptyLine
import libri.app.kit.libri
import libri.app.kit.markRow
import libri.app.kit.scrollToLines
import libri.app.kit.showScrollBar
import libri.app.kit.textPaint
import libri.app.page.PicturePages
import libri.app.shell.Sheet
import libri.core.model.Bookmark
import libri.core.model.Highlight
import libri.engine.book.BookPicture
import libri.engine.book.ContentsEntry

/** What Contents shows and where its rows go: a book of text (ReaderScreen) or a PDF or comic (PagedScreen). */
interface ContentsHost {
    val entries: List<ContentsEntry>
    val chapterNow: Int
    /** The entry read now, when known by its place (a file can hold many); -1 to go by [chapterNow]. */
    val entryNow: Int get() = -1
    fun goToEntry(entry: ContentsEntry)
    val bookmarks: List<Bookmark>
    val highlights: List<Highlight>
    val showsHighlights: Boolean get() = true
    fun removeBookmark(id: String)
    fun removeHighlight(id: String)
    fun goToMark(cfi: String)
    fun shareHighlights()
    /** The number at an entry's right (a PDF's page), or null. */
    fun pageNumberOf(entry: ContentsEntry): Int? = null
    fun bookmarkWords(b: Bookmark): String = b.excerpt.ifEmpty { "…" }

    val bookTitle: String
    val bookAuthor: String
    /** 0 to 1. */
    val fractionNow: Double
    /** Where the way back goes, a tick on the track; null for none. */
    val wasAtShare: Double? get() = null
    /** The track being dragged, at a share of the book. */
    fun seeking(fraction: Double)
    fun seek(fraction: Double)
    fun chapterStep(way: Int)
    val canPrevious: Boolean
    val canNext: Boolean
    val placeWords: String
    /** Called on each page shown while the drawer is open; null when it closes. */
    fun watchPlace(moved: (() -> Unit)?) {}

    val hasPictures: Boolean get() = false
    /** The book's pictures in reading order, found off the reading thread. */
    fun pictures(done: (List<BookPicture>) -> Unit) = done(emptyList())
    /** A picture at most `w` x `h` px, delivered on the main thread. */
    fun pictureBitmap(p: BookPicture, w: Int, h: Int, done: (Bitmap?) -> Unit) = done(null)
    fun openPictures(list: List<BookPicture>, at: Int) {}
    fun chapterTitleOf(chapter: Int): String = entries.firstOrNull { it.chapter == chapter }?.title ?: ""

    /** Pages for the Pages tab; 0 for a book of text. */
    val pageCount: Int get() = 0
    val pageNow: Int get() = 0
    /** Page `i` made `w` px wide, on the main thread; null when it cannot be (or is no longer `wanted`). */
    fun pageThumb(i: Int, w: Int, wanted: () -> Boolean, done: (Bitmap?) -> Unit) = done(null)
    val pagesDark: Boolean get() = false
    /** Height to width, for the box before the page is made. */
    fun pageAspect(i: Int): Float = 1.41f
    fun goToPage(i: Int) {}
}

private class TextContents(private val screen: ReaderScreen) : ContentsHost {
    override val entries: List<ContentsEntry> get() = screen.entries
    override val chapterNow: Int get() = screen.chapterNow
    override val entryNow: Int get() = screen.entryNow
    override fun goToEntry(entry: ContentsEntry) { if (entry.chapter >= 0) screen.goToEntry(screen.entries.indexOf(entry)) }
    override val bookmarks: List<Bookmark> get() = screen.marks.bookmarks
    override val highlights: List<Highlight> get() = screen.marks.highlights
    override fun removeBookmark(id: String) = screen.marks.removeBookmark(id)
    override fun removeHighlight(id: String) = screen.marks.removeHighlight(id)
    override fun goToMark(cfi: String) = screen.goToMark(cfi)
    override fun shareHighlights() = screen.shareHighlights()
    override val bookTitle: String get() = screen.bookTitle
    override val bookAuthor: String get() = screen.bookAuthor
    override val fractionNow: Double get() = screen.fractionNow
    override val wasAtShare: Double? get() = screen.wayBack
    override fun seeking(fraction: Double) = screen.seeking(fraction)
    override fun seek(fraction: Double) = screen.seek(fraction)
    override fun chapterStep(way: Int) = screen.chapterStep(way)
    override val canPrevious: Boolean get() = screen.canPreviousChapter
    override val canNext: Boolean get() = screen.canNextChapter
    override val placeWords: String get() = screen.chapterWords
    override fun watchPlace(moved: (() -> Unit)?) { screen.placeWatch = moved }
    override val hasPictures: Boolean get() = true
    override fun pictures(done: (List<BookPicture>) -> Unit) = screen.bookPictures(done)
    override fun pictureBitmap(p: BookPicture, w: Int, h: Int, done: (Bitmap?) -> Unit) = screen.pictureBitmap(p, w, h, done)
    override fun openPictures(list: List<BookPicture>, at: Int) = screen.showPictures(list.size, at,
        { i, done -> screen.pictureBitmap(list[i], 0, 0, done) },
        { i -> captionOf(list[i].alt).ifEmpty { chapterTitleOf(list[i].chapter) } },
        { i -> screen.goToPicture(list[i]) })
}

/** A picture's alt text worth showing: not a file name, nor "image 3", "fig. 2", "cover" and the like. */
internal fun captionOf(alt: String): String {
    val a = alt.trim()
    if (a.isEmpty()) return ""
    if (PLAIN_NAME.matches(a)) return ""
    if (FILE_NAME.containsMatchIn(a)) return ""
    return a
}

/** Alt text that only names a picture ("image 3", "fig. 2", "cover"), and alt text that is a file's name. */
private val PLAIN_NAME = Regex("^(images?|img|pictures?|figures?|fig\\.?|cover|illustrations?|photos?|graphics?|plates?)\\s*\\d*$", RegexOption.IGNORE_CASE)
private val FILE_NAME = Regex("\\.(jpe?g|png|gif|svg|webp)$", RegexOption.IGNORE_CASE)

/**
 * Contents, a drawer from the left: the book's head with a draggable progress track, tabs for
 * chapters, pages, pictures, bookmarks and highlights, and the chapter before and after at the foot.
 */
class ContentsSheet(private val screen: ContentsHost) : Sheet() {
    constructor(text: ReaderScreen) : this(TextContents(text))

    override val drawer: Boolean get() = true

    private var tab = CHAPTERS
    private lateinit var list: LinearLayout
    private lateinit var scroll: PageScrollView
    private lateinit var place: Label
    private lateinit var previous: Key
    private lateinit var next: Key
    /** Marks taken away on the tab shown, so its empty line comes when the last goes. */
    private var gone = 0
    private var count = 0
    /** A foot key was tapped: the list is redrawn once the new page shows. */
    private var stepped = false

    override fun create(context: Context): View {
        val p = context.libri.palette
        val panel = DrawerPanel(context, Strings.Reader.CONTENTS)
        val side = Tokens.dp(context, Tokens.SHEET_SIDE)
        panel.setPadding(side, host.topInset() + Tokens.dp(context, 18f), side, host.bottomInset())
        // The head goes on a short window, so the list keeps room for several rows.
        val head = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        panel.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // With E-ink on nothing scrolls to show the rest of a long title: it wraps to a second line.
        val title = Label(context, Tokens.TITLE, 600, serif = true).apply { text = screen.bookTitle }
        if (Tokens.still) title.apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END } else title.oneLine()
        head.addView(title)
        val read = (screen.fractionNow.coerceIn(0.0, 1.0) * 100).roundToInt()
        val meta = Label(context, Tokens.SMALL, muted = true).oneLine().apply { text = Strings.Reader.readSoFar(screen.bookAuthor, read) }
        head.addView(meta, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 4f) })
        val track = Slider(context).apply {
            contentDescription = Strings.Reader.READ_SO_FAR
            value = screen.fractionNow
            tick = screen.wasAtShare
            onMove { v -> screen.seeking(v); meta.text = Strings.Reader.readSoFar(screen.bookAuthor, (v * 100).roundToInt()) }
            onDone { v -> screen.seek(v); host.sheets.close() }
        }
        head.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, 36f)).apply { topMargin = Tokens.dp(context, 4f) })
        panel.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            val short = (bottom - top) / v.resources.displayMetrics.density < SHORT_DP
            if ((head.visibility == View.GONE) != short) v.post { head.visibility = if (short) View.GONE else View.VISIBLE; if (tab == CHAPTERS) fill() }
        }
        val kinds = listOfNotNull(CHAPTERS, PAGES.takeIf { screen.pageCount > 0 }, PICTURES.takeIf { screen.hasPictures }, BOOKMARKS, HIGHLIGHTS.takeIf { screen.showsHighlights })
        val names = mapOf(CHAPTERS to Strings.Marks.CHAPTERS, BOOKMARKS to Strings.Marks.BOOKMARKS, HIGHLIGHTS to Strings.Marks.HIGHLIGHTS, PICTURES to Strings.Reader.PICTURES,
            PAGES to Strings.Reader.PAGES)
        val tabs = SheetTabs(context, kinds.map { names.getValue(it) })
        val tabIcons = mapOf(CHAPTERS to Icon.Lines, PAGES to Icon.Grid, PICTURES to Icon.Image, BOOKMARKS to Icon.Bookmark, HIGHLIGHTS to Icon.Highlighter)
        tabs.icons = kinds.map { tabIcons.getValue(it) }
        tabs.onPick { i -> tab = kinds[i]; fill() }
        panel.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 10f) })
        list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            setPadding(0, Tokens.dp(context, Tokens.S3), 0, Tokens.dp(context, Tokens.S3))
        }
        // With E-ink on it turns by the page, by its own foot (below) on every tab: no mark in its corner.
        scroll = PageScrollView(context).apply {
            showScrollBar(this)
            addView(list)
        }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Tokens.dp(context, 6f) })
        // The foot: chapter before, place, chapter after; its box's sides lined up with the tabs' box.
        val footSide = Tokens.dp(context, TopRow.BOX_PAD) + tabs.airSide
        val foot = TopRow(context, Tokens.TOUCH + 4f, gapDp = 0f).apply { setPadding(footSide, 0, footSide, 0); boxDp = Tokens.TOUCH }
        previous = Key(context, Icon.Back, Strings.Reader.PREVIOUS_SECTION).apply { onTap { step(-1) } }
        next = Key(context, Icon.ChevronRight, Strings.Reader.NEXT_SECTION).apply { onTap { step(1) } }
        place = Label(context, Tokens.KEY_TEXT, 600).fitOneLine().apply { gravity = Gravity.CENTER }
        foot.start(previous)
        foot.middle(place)
        foot.item(next)
        foot.paint()
        // With E-ink on the foot is the list's pager, as every paged list's is: the chapter keys go (the row under the one
        // outlined is the next chapter), and the place they showed is the row outlined.
        val footShown: View = if (Tokens.still) scroll.foot() else foot
        panel.addView(footShown, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, Tokens.S3)
            bottomMargin = Tokens.dp(context, Tokens.S6)
        })
        val footAir = { if (Tokens.still) 0 else foot.airOver }
        scrollToLines(scroll, over = { tabs.airUnder }, under = { Tokens.dp(context, Tokens.S3) + footAir() }, watch = listOf(footShown))
        showPlace()
        fill()
        return panel
    }

    /** The drawer stays open and follows once the page lands. */
    private fun step(way: Int) {
        stepped = true
        screen.chapterStep(way)
    }

    override fun onShow() = screen.watchPlace {
        showPlace()
        if (stepped) { stepped = false; if (tab == CHAPTERS) fill() }
    }

    override fun onClose() = screen.watchPlace(null)

    private fun showPlace() {
        place.text = screen.placeWords
        previous.isEnabled = screen.canPrevious
        next.isEnabled = screen.canNext
    }

    private fun fill() {
        list.removeAllViews()
        gone = 0
        scroll.scrollTo(0, 0)
        when (tab) {
            CHAPTERS -> chapters(list)
            BOOKMARKS -> bookmarks(list)
            PICTURES -> pictures(list)
            PAGES -> pages(list)
            else -> highlights(list)
        }
    }

    // ---- pages ----

    /** Bumped per drawing of the tab: replies to an older one are dropped. */
    private var pagesRun = 0

    /**
     * Every page small, three across. Rows are laid out at once in their pages' shapes; a page is made only near the view
     * (a PDF may have hundreds), nearest first, and let go again far from it.
     */
    private fun pages(body: LinearLayout) {
        val run = ++pagesRun
        val c = body.context
        val n = screen.pageCount
        val gap = Tokens.dp(c, Tokens.GAP)
        val cells = ArrayList<PageCell>(n)
        val now = screen.pageNow.coerceIn(0, n - 1)
        for (start in 0 until n step 3) {
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
            for (k in 0 until 3) {
                val i = start + k
                if (i >= n) { row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { if (k > 0) leftMargin = gap }); continue }
                val cell = PageCell(c, i, screen.pageAspect(i), i == now, screen.pagesDark) { host.sheets.close(); screen.goToPage(i) }
                cell.contentDescription = Strings.Reader.pageOf(i + 1, n)
                cells += cell
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (k > 0) leftMargin = gap })
            }
            body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        }
        var making = false
        fun make() {
            if (making || run != pagesRun || tab != PAGES || !body.isAttachedToWindow) return
            val top = scroll.scrollY
            val bottom = top + scroll.height
            val visible = cells.filter { cell ->
                val row = cell.parent as? View ?: return@filter false
                row.bottom >= top - scroll.height / 2 && row.top <= bottom + scroll.height / 2
            }
            for (cell in cells) if (cell.bitmap != null && cell !in visible) cell.bitmap = null
            val mid = (top + bottom) / 2
            val next = visible.filter { it.bitmap == null && !it.failed }.minByOrNull { cell -> abs(((cell.parent as View).top + (cell.parent as View).bottom) / 2 - mid) }
                ?: return
            making = true
            val w = (next.width.coerceAtLeast(Tokens.dp(c, 90f)) * 1.5f).toInt()
            screen.pageThumb(next.page, w, { run == pagesRun && tab == PAGES && body.isAttachedToWindow }) { b ->
                making = false
                if (run != pagesRun) return@pageThumb
                if (b == null) next.failed = true else next.bitmap = b
                make()
            }
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> make() }
        body.post {
            if (run != pagesRun) return@post
            val row = cells.getOrNull(now)?.parent as? View
            if (row != null) {
                if (Tokens.still) scroll.showPageOf(row.top) else scroll.scrollTo(0, (row.top - (scroll.height - row.height) / 2).coerceAtLeast(0))
            }
            make()
        }
    }

    /** A page in its own shape, its number under it; the page read ringed. */
    private class PageCell(context: Context, val page: Int, private val aspect: Float, private val current: Boolean, dark: Boolean, open: () -> Unit) : View(context) {
        var bitmap: Bitmap? = null
            set(value) { field = value; invalidate() }
        /** Could not be made: not asked for again. */
        var failed = false
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeJoin = Paint.Join.MITER }
        private val number = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }
        private val box = RectF()

        init {
            isClickable = true
            setOnClickListener { open() }
            if (dark) paint.colorFilter = ColorMatrixColorFilter(PicturePages.DARK_PAGES)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val pageH = (w * aspect.coerceIn(0.5f, 2f)).toInt()
            setMeasuredDimension(w, pageH + (24 * density).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val inset = 4 * density
            val pageH = height - 24 * density
            box.set(inset, inset, width - inset, pageH - inset)
            Surface.shared.draw(canvas, box.left, box.top, box.width(), box.height(), 0f, 0f, 1f, p, density)
            val b = bitmap
            if (b != null) canvas.drawBitmap(b, null, box, paint)
            if (current) {
                ring.color = p.accent
                val r = ring.strokeWidth / 2
                canvas.drawRect(box.left - r, box.top - r, box.right + r, box.bottom + r, ring)
            }
            number.color = if (current) p.ink else p.muted
            val n = (page + 1).toString()
            canvas.drawText(n, width / 2f - number.measureText(n) / 2, pageH + 14 * density, number)
        }
    }

    // ---- pictures ----

    /** Bumped per drawing of the tab: replies to an older one are dropped. */
    private var picturesRun = 0

    /** The book's pictures by chapter, three across; a tap opens one over the page, to step through them all. */
    private fun pictures(body: LinearLayout) {
        val run = ++picturesRun
        empty(body, Strings.Reader.LOOKING_FOR_PICTURES)
        screen.pictures { found ->
            if (run != picturesRun || tab != PICTURES) return@pictures
            body.removeAllViews()
            if (found.isEmpty()) { empty(body, Strings.Reader.NO_PICTURES); return@pictures }
            val c = body.context
            val gap = Tokens.dp(c, Tokens.GAP)
            val thumbs = ArrayList<Thumb>(found.size)
            var row: LinearLayout? = null
            var inRow = 0
            var chapter = Int.MIN_VALUE
            fun closeRow() { val r = row ?: return; while (inRow < 3) { r.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = gap }); inRow++ } }
            found.forEachIndexed { i, p ->
                if (p.chapter != chapter) {
                    closeRow(); row = null
                    chapter = p.chapter
                    val name = screen.chapterTitleOf(p.chapter).ifEmpty { if (screen.entries.none { it.chapter in 0..p.chapter }) Strings.Reader.BEFORE_CHAPTERS else "" }
                    if (name.isNotEmpty()) body.addView(cardTitle(c, name),
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(c, 14f) })
                }
                if (row == null || inRow == 3) {
                    closeRow()
                    row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
                    body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(c, 112f)).apply { topMargin = gap })
                    inRow = 0
                }
                val thumb = Thumb(c) { host.sheets.close(); screen.openPictures(found, i) }
                thumb.contentDescription = captionOf(p.alt).ifEmpty { Strings.Reader.PICTURE }
                row!!.addView(thumb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (inRow > 0) leftMargin = gap })
                inRow++
                thumbs += thumb
            }
            closeRow()
            // As the Pages tab: only what is near the view is kept (every picture of a long book would be hundreds of MB).
            val side = Tokens.dp(c, 112f) * 2
            var making = false
            fun make() {
                if (making || run != picturesRun || tab != PICTURES || !body.isAttachedToWindow) return
                val top = scroll.scrollY
                val bottom = top + scroll.height
                fun rowOf(t: Thumb) = t.parent as? View
                val near = thumbs.indices.filter { i -> rowOf(thumbs[i])?.let { r -> r.bottom >= top - scroll.height / 2 && r.top <= bottom + scroll.height / 2 } == true }
                for (i in thumbs.indices) if (thumbs[i].bitmap != null && i !in near) thumbs[i].bitmap = null
                val mid = (top + bottom) / 2
                val i = near.filter { thumbs[it].bitmap == null && !thumbs[it].failed }.minByOrNull { k -> rowOf(thumbs[k])!!.let { r -> abs((r.top + r.bottom) / 2 - mid) } }
                    ?: return
                making = true
                screen.pictureBitmap(found[i], side, side) { b ->
                    making = false
                    if (run != picturesRun) return@pictureBitmap
                    if (b == null) thumbs[i].failed = true else thumbs[i].bitmap = b
                    make()
                }
            }
            scroll.setOnScrollChangeListener { _, _, _, _, _ -> make() }
            body.post { make() }
        }
    }

    /** A picture cropped to its box; a well until it is made. */
    private class Thumb(context: Context, private val open: () -> Unit) : View(context) {
        var bitmap: Bitmap? = null
            set(value) { field = value; invalidate() }
        var failed = false
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val box = RectF()
        private val drawn = RectF()

        init {
            isClickable = true
            setOnClickListener { open() }
        }

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val inset = 2 * density
            box.set(inset, inset, width - inset, height - inset)
            val b = bitmap
            if (b == null) {
                Surface.shared.draw(canvas, box.left, box.top, box.width(), box.height(), 0f, Tokens.LIFT_WELL * density, -1f, p, density)
                return
            }
            Surface.shared.draw(canvas, box.left, box.top, box.width(), box.height(), 0f, 0f, 1f, p, density)
            canvas.save()
            canvas.clipRect(box)
            val s = maxOf(box.width() / b.width, box.height() / b.height)
            val w = b.width * s
            val h = b.height * s
            drawn.set(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2)
            canvas.drawBitmap(b, null, drawn, paint)
            canvas.restore()
        }
    }

    private fun empty(body: LinearLayout, words: String) {
        body.addView(emptyLine(body.context, EmptyPlace.LIST, words).apply {
            setPadding(Tokens.dp(context, ListRow.PAD), Tokens.dp(context, Tokens.S5), 0, 0)
        })
    }

    // ---- chapters ----

    /** Entries folded shut. At first every part is, but those round the one being read. */
    private var folded: MutableSet<Int>? = null

    /** `keep` keeps the scroll (a part opened or folded) instead of going to the entry read. */
    private fun chapters(body: LinearLayout, keep: Boolean = false) {
        val context = body.context
        val entries = screen.entries
        if (entries.isEmpty()) { empty(body, Strings.Reader.NO_CONTENTS); return }
        val now = screen.chapterNow
        var current = screen.entryNow
        if (current !in entries.indices) entries.forEachIndexed { i, e -> if (e.chapter in 0..now) current = i }
        val parent = IntArray(entries.size) { i -> (i - 1 downTo 0).firstOrNull { entries[it].depth < entries[i].depth } ?: -1 }
        val holds = BooleanArray(entries.size) { i -> i + 1 < entries.size && entries[i + 1].depth > entries[i].depth }
        val shut = folded ?: HashSet<Int>().also { set ->
            val open = HashSet<Int>()
            var p = if (current in entries.indices) parent[current] else -1
            while (p >= 0) { open += p; p = parent[p] }
            for (i in entries.indices) if (holds[i] && i !in open) set += i
            folded = set
        }
        // Stepped into a folded part: it opens.
        if (!keep && current in entries.indices) { var p = parent[current]; while (p >= 0) { shut -= p; p = parent[p] } }
        fun hidden(i: Int): Boolean { var p = parent[i]; while (p >= 0) { if (p in shut) return true; p = parent[p] }; return false }
        var currentRow: View? = null
        // With parts, every row gets a chevron column at the left; without, titles are indented by level alone.
        val parts = holds.any { it }
        val level = Tokens.dp(context, LEVEL_DP)
        entries.forEachIndexed { i, e ->
            if (hidden(i)) return@forEachIndexed
            val depth = e.depth.coerceIn(0, MOST_LEVELS)
            val named = e.title.trim().ifEmpty { Strings.Reader.chapter(e.chapter + 1) }
            val row = ListRow(context, named, named, screen.pageNumberOf(e)?.toString(), if (parts) 0f else (level * depth).toFloat()) {
                host.sheets.close()
                screen.goToEntry(e)
            }
            // A part with no page of its own in gray.
            row.mark(i == current, e.chapter < 0)
            if (i == current) currentRow = row
            if (!parts) {
                body.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                return@forEachIndexed
            }
            val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false }
            val column = LinearLayout.LayoutParams(Tokens.dp(context, CHEVRON_DP), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = level * depth }
            if (!holds[i]) {
                line.addView(View(context), column)
                line.addView(row, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                body.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                return@forEachIndexed
            }
            val isShut = i in shut
            val key = IconTap(context, if (isShut) Icon.ChevronRight else Icon.ChevronDown,
                if (isShut) Strings.Reader.showPart(named) else Strings.Reader.foldPart(named), 18f, muted = true).apply {
                onTap {
                    if (isShut) shut -= i else shut += i
                    val y = scroll.scrollY
                    list.removeAllViews()
                    chapters(list, keep = true)
                    list.post { scroll.scrollTo(0, y) }
                }
            }
            line.addView(key, column)
            line.addView(row, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            body.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        if (keep) return
        body.post {
            val row = currentRow ?: return@post
            val top = (row.parent as? View)?.takeIf { it !== body }?.top ?: row.top
            if (Tokens.still) scroll.showPageOf(top) else scroll.scrollTo(0, (top - Tokens.dp(context, Tokens.ROW) * 2).coerceAtLeast(0))
        }
    }

    // ---- bookmarks and highlights ----

    private fun bookmarks(body: LinearLayout) {
        val marks = screen.bookmarks
        if (marks.isEmpty()) { empty(body, Strings.Marks.NO_BOOKMARKS); return }
        count = marks.size
        for (b in marks) body.addView(markOf(body, b, null))
    }

    private fun highlights(body: LinearLayout) {
        val marks = screen.highlights
        if (marks.isEmpty()) { empty(body, Strings.Marks.NO_HIGHLIGHTS); return }
        count = marks.size
        body.addView(ActionRow(body.context, Strings.Marks.SHARE_HIGHLIGHTS, Icon.Share) { screen.shareHighlights() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Long lists a chunk at a time, as scrolled.
        var drawn = 0
        fun drawTo(n: Int) {
            while (drawn < minOf(n, marks.size)) body.addView(markOf(body, null, marks[drawn++]))
        }
        drawTo(CHUNK)
        scroll.setOnScrollChangeListener { v, _, y, _, _ ->
            if (tab == HIGHLIGHTS && drawn < marks.size && y + v.height > body.height - v.height) drawTo(drawn + CHUNK)
        }
    }

    private fun markOf(body: LinearLayout, bookmark: Bookmark?, highlight: Highlight?): View {
        val c = body.context
        val p = c.libri.palette
        val chapter = (bookmark?.chapter ?: highlight?.chapter ?: "").trim()
        val fraction = bookmark?.fraction ?: highlight?.fraction ?: 0.0
        val where =
            Strings.Marks.where(chapter.ifEmpty { if (bookmark != null) Strings.Marks.BOOKMARK else Strings.Marks.HIGHLIGHT }, (fraction.coerceIn(0.0, 1.0) * 100).roundToInt())
        val lead = if (bookmark != null) Icon.Bookmark.drawable(c, p.accent, 14f, solid = true)
        else ColorDrawable(highlightColor(highlight!!.color))
        val words = if (bookmark != null) screen.bookmarkWords(bookmark) else highlight!!.text
        return markRow(c, lead, where, words, 3, if (bookmark != null) Strings.Marks.DELETE_BOOKMARK else Strings.Marks.DELETE_HIGHLIGHT, {
            host.sheets.close()
            screen.goToMark(bookmark?.cfi ?: highlight!!.cfi)
        }) { row ->
            if (bookmark != null) screen.removeBookmark(bookmark.id) else screen.removeHighlight(highlight!!.id)
            body.removeView(row)
            gone++
            val left = count - gone
            if (left <= 0) {
                body.removeAllViews()
                empty(body, if (bookmark != null) Strings.Marks.NO_BOOKMARKS else Strings.Marks.NO_HIGHLIGHTS)
            }
        }
    }

    private companion object {
        /** Below this height the drawer leaves its head out. */
        const val SHORT_DP = 480f
        const val CHAPTERS = 0
        const val BOOKMARKS = 1
        const val HIGHLIGHTS = 2
        const val PICTURES = 3
        const val PAGES = 4
        const val CHUNK = 60
        /** A level's indent, the chevrons' column; the deepest level indented. */
        const val LEVEL_DP = 16f
        const val CHEVRON_DP = 36f
        const val MOST_LEVELS = 4
    }
}
