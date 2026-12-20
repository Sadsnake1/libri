package libri.app.screens.reader

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.nio.channels.FileChannel
import libri.app.kit.Icon
import libri.app.kit.NumberPad
import libri.app.kit.Strings
import libri.app.kit.libri
import libri.app.page.ComicPages
import libri.app.page.Gestures
import libri.app.page.PageStrip
import libri.app.page.PageView
import libri.app.page.PdfPages
import libri.app.page.PicturePages
import libri.app.page.TileCache
import libri.app.page.byParts
import libri.app.page.partNow
import libri.app.page.stepPart
import libri.app.platform.PdfDoc
import libri.app.screens.library.LibraryScreen
import libri.app.shell.App
import libri.app.shell.MainActivity
import libri.app.shell.Screen
import libri.core.model.BookRecord
import libri.core.model.Bookmark
import libri.core.model.ReadingPosition
import libri.core.reader.NavGroup
import libri.core.reader.Navigation
import libri.core.reader.PageDirection
import libri.core.reader.PageFit
import libri.core.reader.PageMove
import libri.core.reader.PageSpread
import libri.core.reader.PositionSaver
import libri.core.reader.TurnAnimation
import libri.core.reader.directionOf
import libri.core.reader.keepsScreenOn
import libri.core.reader.navigationOf
import libri.core.reader.nightLightLevel
import libri.core.reader.nightLightOf
import libri.core.reader.pageOfShare
import libri.core.reader.withHalf
import libri.engine.book.ContentsEntry
import libri.engine.io.ChannelSource
import libri.engine.place.Cfi

/**
 * Reading a PDF or a comic: pages turn, or scroll down or across, as core's Navigation says. With the bars up the page
 * shrinks into a strip of pages (PageStrip). The place is saved as `epubcfi(/6/N)` for page N / 2 - 1, with its fraction
 * and chapter, at most once a second and always when the screen is left. Parts: PagedOpening, PagedTouches,
 * PagedSelection, PagedContents.
 *
 * `visiting`: a book sent from another app and read without being added.
 */
class PagedScreen(internal val book: BookRecord, internal val visiting: Boolean = false) : Screen(), ReaderBars.Actions {
    override val ownPaper: Boolean get() = true
    override val arrivesAtOnce: Boolean get() = true

    internal lateinit var app: App
        private set
    internal lateinit var root: FrameLayout
        private set
    internal lateinit var page: PageView
        private set
    private lateinit var counter: PageCount
    internal lateinit var bars: ReaderBars
        private set

    val isPdf: Boolean = book.format == "pdf"
    internal var pages: PicturePages? = null
        private set
    internal var comic: ComicPages? = null
    internal var pdf: PdfPages? = null
    @Volatile internal var doc: PdfDoc? = null
    internal var channel: FileChannel? = null
    @Volatile internal var source: ChannelSource? = null
    internal var saved: ReadingPosition? = null
    internal var closed = false
        private set

    private var viewW = 0
    private var viewH = 0
    /** The screen's size the pages were last framed for. */
    private var framedW = 0
    private var framedH = 0
    internal val insets = IntArray(4)
    internal var shown = -1
        private set
    internal var count = 0
        private set
    /** Each comic page's fraction of the book by bytes, up to and with it; null for a PDF. */
    internal var shares: DoubleArray? = null

    /** A PDF's outline, or a comic's pages by name; each entry's `chapter` is its page. */
    internal var contents: List<ContentsEntry> = emptyList()
    /** The pages the outline's entries start on, in order, for the bar's chevrons. */
    internal var starts: IntArray = IntArray(0)
    internal var placeWatch: (() -> Unit)? = null
    internal lateinit var marks: PagedMarks
        private set
    internal var finder: PdfSearch? = null

    /** The direction kept with the book, and the book's own (a manga's ComicInfo). */
    private var keptDirection: String? = book.readingDirection
    internal var ownDirection: String? = null
    /** Dark or light PDF pages as View chose while the book is open; null follows the app's day or night. */
    private var darkChosen: Boolean? = null

    internal val time by lazy { ReadingTime(app, book.id) }
    private lateinit var saver: PositionSaver

    internal val selection = PagedSelection(this)
    private val touches = PagedTouches(this)
    private val contentsHost = PagedContents(this)

    override fun create(context: Context): View {
        app = context.libri
        app.whenShortOfMemory(trim)
        untilDestroyed { app.notShortOfMemory(trim) }
        root = FrameLayout(context)
        page = PageView(context)
        page.gestures = Gestures(context, touches).apply {
            doubleTap = true
            pinch = true
            longPress = isPdf
        }
        bars = ReaderBars(context, this)
        bars.forPictures()
        bars.title(book.title)
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(selection.makeHandles(context), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        counter = PageCount(context).apply { visibility = View.GONE }
        root.addView(counter, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        root.addView(bars.top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(bars.bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(bars.strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM))
        // The backup takes the place with its next write, starting no timer of its own.
        saver = PositionSaver({ position -> app.backup.often { app.library.savePosition(book.id, position) } }, SAVE_MS, StoreTimers(app))
        marks = PagedMarks(app, book.id) { if (!closed) host.toast(Strings.Marks.NOT_SAVED) }
        marks.onChanged = { refreshBookmark(); selection.pushHighlights() }
        marks.load()
        touches.brightness = EdgeBrightness(app, root)
        page.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            if (r - l != viewW || b - t != viewH) { viewW = r - l; viewH = b - t; layoutChanged() }
        }
        paint()
        open()
        return root
    }

    // ---- opening ----

    internal val tiles: TileCache by lazy {
        val memoryClass = (root.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).memoryClass
        TileCache(minOf(128L, maxOf(24L, memoryClass / 3L)) shl 20)
    }

    internal fun ready(p: PicturePages, start: Int) {
        pages = p
        selection.pushHighlights()
        count = p.pageCount
        p.onPage = { i -> onPage(i) }
        // The handles follow the selection as the page moves or zooms, placed after the frame, not inside it.
        p.onSelectionDrawn = { root.post { if (!closed) selection.placeHandles() } }
        // E-ink: the part of a zoomed page shown, changed with the page in one paint.
        p.onPart = { if (!closed) refreshStatus() }
        applyNavigation(p)
        p.goTo(start)
        paint()
        // The frame before the source, so the pages are laid out once, at their final size.
        layoutChanged()
        page.source = p
        onPage(p.page)
    }

    /** The book could not be read while something stood over the screen: it goes once shown again. */
    internal var failed = false

    // ---- the way pages go ----

    private val direction: String get() = directionOf(ownDirection, keptDirection, app.settings.pageDirection)
    private val rightToLeft: Boolean get() = direction == PageDirection.RTL

    fun navigation(): Navigation = navigationOf(app.settings, direction, viewW > viewH)

    private fun applyNavigation(p: PicturePages) {
        val n = navigation()
        p.fit = n.fit
        p.move = n.move
        p.spread = n.move == PageMove.TURN && n.pages == PageSpread.TWO
        p.rightToLeft = n.direction == PageDirection.RTL
    }

    /** A card picked in View. Direction is kept with the book; the rest are every book's. */
    fun pick(group: String, key: String) {
        val s = app.settings
        when (group) {
            NavGroup.FIT -> app.saveSettings(s.copy(pageFit = key))
            NavGroup.PAGES -> app.saveSettings(s.copy(pageSpread = key))
            NavGroup.MOVE -> app.saveSettings(s.copy(pageMove = key))
            NavGroup.DIRECTION -> {
                keptDirection = key
                app.threads.store { app.library.setDirection(book.id, key) }
            }
        }
        val p = pages ?: return
        applyNavigation(p)
        p.relayout()
        onPage(p.page)
    }

    fun pdfDark(): Boolean = isPdf && (darkChosen ?: app.palette.dark)

    fun pdfDark(dark: Boolean) {
        darkChosen = if (dark == app.palette.dark) null else dark
        paint()
    }

    // ---- the look and the geometry ----

    internal val density get() = root.resources.displayMetrics.density

    /** The pages fill the screen inside the cutout; there is no status line, only [counter]. */
    private fun layoutChanged() {
        val p = pages ?: return
        if (viewW <= 0 || viewH <= 0) return
        // The phone's bars come with the reader's, over the pages, which keep their place meanwhile; unless the screen
        // itself changed size (turned with the bars up).
        if (bars.shown && viewW == framedW && viewH == framedH) return
        framedW = viewW
        framedH = viewH
        val wasSpread = p.spread
        applyNavigation(p)
        // Fit to the width, the status bar stays and the pages start under it.
        val top = if (widthFit()) insets[0].toFloat() else 0f
        val bottom = viewH.toFloat()
        if (wasSpread != p.spread) p.relayout()
        p.frame(insets[2].toFloat(), top, (viewW - insets[3]).toFloat(), bottom)
    }

    private fun paint() {
        val s = app.settings
        val dark = pdfDark()
        val ground = if (dark) Color.BLACK else app.palette.surface
        val ink = if (dark) 0xFFE6E6E6.toInt() else app.palette.ink
        root.setBackgroundColor(ground)
        page.colors(ground, ink)
        pages?.let { it.ground = ground; it.night = dark }
        selection.pushHighlights()
        strip?.night = dark
        // Again, in case day or night was switched while the strip is open.
        strip?.setBackgroundColor(app.palette.surface)
        counter.colors(ink, ground)
        (counter.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.rightMargin = insets[3] + (COUNTER_SIDE * density).toInt()
            lp.bottomMargin = (COUNTER_FOOT * density).toInt()
            counter.layoutParams = lp
        }
        bars.repaint()
        // None on a still screen; a PDF's pages always slide, whatever is chosen.
        page.turnStyle = when {
            s.stillScreen -> TurnAnimation.NONE
            isPdf -> TurnAnimation.SLIDE
            else -> s.turnAnimation
        }
        bars.still(s.stillScreen)
        // No brightness slide along the edges on a still screen, as in a book: an e-reader has its own light.
        page.gestures?.edgeSlide = !s.stillScreen
        page.gestures?.swipe = s.swipeToTurn
        phoneBars()
        refreshStatus()
    }

    /** Keep-awake, orientation, brightness and the volume keys, as the settings say. */
    fun applyControls() {
        val s = app.settings
        val sys = app.platform.system
        sys.keepScreenOn(keepsScreenOn(s))
        sys.setOrientation(s.orientation)
        sys.setBrightness(s.brightness?.toFloat() ?: -1f)
        sys.volumeKeys(if (s.volumeKeys) { up -> onward(up == s.volumeUpForward) } else null)
        host.pageKeys = { k ->
            if (selection.picked != null) false else {
                when (k) {
                    MainActivity.PageKey.ON -> onward(true)
                    MainActivity.PageKey.BACK -> onward(false)
                    MainActivity.PageKey.RIGHT -> sideways(1)
                    MainActivity.PageKey.LEFT -> sideways(-1)
                }
                true
            }
        }
        bars.nightLight(nightLightLevel(nightLightOf(s.nightLights, app.palette.dark)) > 0)
    }

    // ---- the page read ----

    internal fun shareOf(i: Int): Double = shares?.getOrNull(i) ?: if (count > 0) (i + 1.0) / count else 0.0

    /** A comic page's file name; for a PDF, the title of the outline entry the page is under. */
    internal fun chapterOf(i: Int): String = comic?.comic?.name(i) ?: outlineTitle(i)

    /** The entry starting nearest before or on page `i` (of two on one page, the later); "" for none. */
    internal fun outlineTitle(i: Int): String {
        var best = -1
        var title = ""
        for (e in contents) if (e.chapter in 0..i && e.chapter >= best) { best = e.chapter; title = e.title }
        return title.trim()
    }

    internal fun onPage(i: Int) {
        if (count <= 0) return
        if (i != shown && selection.picked != null) selection.clearSelection()
        val first = shown < 0
        val moved = i != shown
        shown = i
        val share = shareOf(i)
        time.page(share, !first && moved, count)
        bars.chapter(chapterOf(i))
        // Counted as the slider's preview counts (pageOfShare), so the number under the finger is where it lands.
        bars.page(i, count, (i + 1.0) / count)
        refreshBookmark()
        refreshStatus()
        placeWatch?.invoke()
        if (!moved && !first) return
        saver.update(ReadingPosition(placeOf(i), share, chapterOf(i), System.currentTimeMillis()))
    }

    /** `epubcfi(/6/N)`, N counting a comic's pages in the order its saved places use (Comic.oldIndex). */
    private fun placeOf(i: Int): String = Cfi.forPage(comic?.comic?.oldIndex(i)?.takeIf { it >= 0 } ?: i)

    /** The page a place names (a bookmark's, a highlight's, a find's), or -1. */
    internal fun pageOfPlace(cfi: String): Int {
        val old = Cfi.pageOf(cfi)
        if (old < 0) return -1
        val c = comic?.comic ?: return if (old < count) old else -1
        c.fromOldIndex(old).takeIf { it >= 0 }?.let { return it }
        return if (old < c.pages.size) old else -1
    }

    private fun refreshStatus() {
        // E-ink on a zoomed page: which part of it is shown, before the page.
        val part = pages?.partNow()
        if (count > 0 && shown >= 0) counter.text = if (part != null) Strings.Paged.part(part[0] + 1, part[1], shown + 1, count) else Strings.Paged.counter(shown + 1, count)
        counter.visibility = if (count > 0 && shown >= 0 && !bars.shown) View.VISIBLE else View.GONE
    }

    internal fun goTo(i: Int) {
        val p = pages ?: return
        shown.takeIf { it >= 0 }?.let { wayBack = (it + 1.0) / count }
        p.goTo(i)
        strip?.moveTo(i)
    }

    // ---- turning ----

    /** The keys, and the tap zones other than the sides. With E-ink a zoomed page goes a part at a time, then turns. */
    internal fun onward(forward: Boolean) {
        if (bars.shown) showBars(false)
        val p = pages ?: return
        if (p.byParts && p.stepPart(forward)) return
        if (p.move != PageMove.TURN) { p.step(forward); return }
        page.turn(if (forward != p.rightToLeft) 1 else -1)
    }

    /** `way`: right +1, left -1. A right-to-left book turns back on the right. */
    internal fun sideways(way: Int) {
        if (bars.shown) showBars(false)
        val p = pages ?: return
        if (p.byParts && p.stepPart(if (p.move == PageMove.DOWN) way > 0 else (way > 0) != p.rightToLeft)) return
        if (p.move != PageMove.TURN) { p.step(if (p.move == PageMove.ACROSS && p.rightToLeft) way < 0 else way > 0); return }
        page.turn(way)
    }

    // ---- the strip and the phone's bars ----

    private var strip: PageStrip? = null

    private fun showStrip(on: Boolean) {
        if (!on) { strip?.close(); return }
        val p = pages ?: return
        if (count <= 0) return
        // Made again when the pages now run the other way.
        strip?.let { if (it.rtl != rightToLeft) { root.removeView(it); strip = null } }
        val s = strip ?: PageStrip(root.context, p, count, rightToLeft,
            onCenter = { i -> bars.page(i, count, (i + 1.0) / count) },
            onPick = { i -> showBars(false); goTo(i) },
            onDismiss = { bars.page(shown, count, (shown + 1.0) / count); showBars(false) },
        ).also {
            strip = it
            it.night = pdfDark()
            it.visibility = View.GONE
            root.addView(it, root.indexOfChild(bars.top), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val topRoom = if (bars.top.height > 0) bars.top.height else insets[0] + (64 * density).toInt()
        val footRoom = (if (bars.bottom.height > 0) bars.bottom.height else (84 * density).toInt()) + insets[1]
        s.setPadding(0, topRoom, 0, footRoom)
        s.setBackgroundColor(app.palette.surface)
        s.open(shown.coerceAtLeast(0))
    }

    /** The phone's status bar and navigation come only with the reader's bars, over the pages. */
    private fun phoneBars() {
        // Shown for a moment without the bars, the navigation strip stands on the pages' ground.
        val groundDark = pdfDark() || app.palette.dark
        app.platform.system.setBars(darkIcons = if (bars.shown) !app.palette.dark else !groundDark, hideNavigation = !bars.shown,
            hideStatus = !bars.shown && !widthFit(), darkNavIcons = if (bars.shown) !app.palette.dark else !groundDark)
    }

    private fun widthFit(): Boolean = navigation().fit == PageFit.WIDTH

    override fun onFocusBack() {
        if (!::bars.isInitialized) return
        phoneBars()
        refreshStatus()
    }

    internal fun showBars(on: Boolean) {
        bars.show(on)
        showStrip(on)
        phoneBars()
        // The bars' foot says the page while they are up.
        counter.visibility = if (!on && count > 0 && shown >= 0) View.VISIBLE else View.GONE
        if (!on) layoutChanged()
    }

    // ---- the bars ----

    override fun back() { host.screens.pop() }

    /** On the pages on screen (both of a spread). */
    private fun bookmarksHere(): List<Bookmark> {
        val on = pages?.pagesShown() ?: return emptyList()
        if (!::marks.isInitialized) return emptyList()
        return marks.bookmarks.filter { pageOfPlace(it.cfi) in on }
    }

    private fun refreshBookmark() {
        if (::bars.isInitialized) bars.bookmarked(bookmarksHere().isNotEmpty())
    }

    /** Removes every bookmark on screen, else adds one at the page read, with a PDF page's first words. */
    override fun bookmark() {
        if (pages == null || shown < 0) return
        val here = bookmarksHere()
        if (here.isNotEmpty()) { marks.remove(here.map { it.id }); return }
        val i = shown
        val place = placeOf(i)
        val share = shareOf(i)
        val chapter = chapterOf(i)
        val d = doc
        if (!isPdf || d == null) { marks.add(place, share, chapter, ""); return }
        // Read where the renderer lives.
        app.threads.reading {
            val words = try { SelectionBar.oneLine(d.text(i)).take(EXCERPT) } catch (e: Exception) { "" }
            app.threads.main { if (!closed) marks.add(place, share, chapter, words) }
        }
    }

    override fun more(anchor: View) {
        BookMenu.show(host, anchor, book.id, flush = { leave() }) { menu ->
            if (isPdf) menu.item(Strings.Reader.SEARCH_IN_BOOK, Icon.Search) { host.sheets.show(SearchSheet(contentsHost)) }
            menu.item(Strings.Reader.GO_TO_PAGE, Icon.Turning) { pageNumber() }
            if (visiting) menu.item(Strings.Reader.ADD_TO_SHELF, Icon.Plus) { (host.screens.all().firstOrNull() as? LibraryScreen)?.addFromIntent(book.file.uri) }
        }
    }

    override fun pageNumber() {
        if (count <= 0) return
        host.sheets.show(NumberPad(Strings.Reader.GO_TO_PAGE, count) { n -> goTo(n - 1) })
    }

    /** The start of the outline entry the page is in, or the one before when already at its start. */
    internal fun previousStart(i: Int): Int? {
        val own = starts.lastOrNull { it <= i }
        if (own != null && own < i) return own
        return starts.lastOrNull { it < i }
    }

    internal fun nextStart(i: Int): Int? = starts.firstOrNull { it > i }

    /** A comic steps a page; a PDF steps through its outline. */
    fun chapterStep(way: Int) {
        if (shown < 0) return
        if (comic != null) {
            goTo((shown + if (way > 0) 1 else -1).coerceIn(0, count - 1))
            return
        }
        val to = (if (way < 0) previousStart(shown) else nextStart(shown)) ?: return
        goTo(to)
    }

    fun seeking(fraction: Double) {
        if (count <= 0) return
        bars.preview(pageOfShare(fraction, count), count, fraction)
    }

    fun seek(fraction: Double) {
        if (count <= 0) return
        goTo(pageOfShare(fraction, count) - 1)
    }

    override fun contents() = host.sheets.show(ContentsSheet(contentsHost))

    /** View, in Aa's place. */
    override fun text() = host.sheets.show(ViewSheet(this))

    /** Switches the app's day or night (and the books' paper with it); the pages follow unless View chose otherwise. */
    override fun dayNight() {
        // The page made again in the new look before the window crosses over, as a book's reader does.
        host.fadeLook(waitFor = { go -> page.whenLookReady(go) }, first = { host.lookBands(bars.top, listOf(bars.bottom, bars.strip) + listOfNotNull(host.sheets.openPanel)) }) {
            if (closed) return@fadeLook
            val night = !app.palette.dark
            val next = withHalf(app.settings, night).copy(uiNight = night)
            app.saveSettings(next)
            host.repaint(app.lookOf(next))
            paint()
        }
    }

    override fun light() = host.sheets.show(PagedLightSheet(this))

    // ---- Contents ----

    /** The page before the last jump, as a fraction of the book; null for none. */
    internal var wayBack: Double? = null
        private set

    // ---- the screen's life ----

    override fun onShow() {
        if (failed) { root.post { if (!closed) host.screens.pop() }; return }
        time.shown()
        applyControls()
        paint()
    }

    override fun onHide() {
        time.hidden()
        leave()
        val sys = app.platform.system
        sys.volumeKeys(null)
        host.pageKeys = null
        sys.keepScreenOn(false)
        sys.setBrightness(-1f)
        sys.setOrientation("system")
        sys.setBars(darkIcons = !app.palette.dark, hideNavigation = false, hideStatus = false)
    }

    override fun onPause() = leave()

    private fun leave() {
        if (!::saver.isInitialized) return
        app.threads.store { saver.flush() }
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        bars.insets(top, bottom, left, right)
        val next = intArrayOf(top, bottom, left, right)
        if (next.contentEquals(insets)) return
        next.copyInto(insets)
        paint()
        layoutChanged()
    }

    override fun onPalette() {
        bars.repaint()
        paint()
    }

    override fun onBack(): Boolean {
        // A selection goes first, then a zoom.
        if (selection.picked != null) { selection.clearSelection(); return true }
        val p = pages
        if (p != null && p.zoomed && !bars.shown) { p.unzoom(); return true }
        return false
    }

    /** Short of memory: pictures and tiles go, made again as shown. */
    private val trim: () -> Unit = {
        tiles.clear()
        pages?.trimMemory()
    }

    override fun onDestroy() {
        time.closed()
        closed = true
        selection.close()
        leave()
        finder?.stop()
        pages?.close()
        val c = channel
        // On the reading thread, after the renderer's last call and after an opening still under way has set them. Each is
        // let go either way: one that fails must not keep the other open.
        app.threads.reading {
            try { doc?.close() } catch (e: Exception) { /* let go either way */ }
            try { source?.close() ?: c?.close() } catch (e: Exception) { /* let go either way */ }
        }
    }

    private companion object {
        /** The page count's room from the right edge and the foot, in dp, clear of a curved screen's edge. */
        const val COUNTER_SIDE = 24f
        const val COUNTER_FOOT = 12f
        const val SAVE_MS = 1000L
        /** Characters a bookmark keeps of its page's words. */
        const val EXCERPT = 140
    }
}
