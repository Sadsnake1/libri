package libri.app.screens.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import libri.app.ink.Baker
import libri.app.kit.Palette
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.page.Gestures
import libri.app.page.PageView
import libri.app.page.TextPages
import libri.app.platform.AndroidPen
import libri.app.platform.Translation
import libri.app.shared.KeptBooks
import libri.app.shell.App
import libri.app.shell.Screen
import libri.app.shell.Timings
import libri.core.model.BookRecord
import libri.core.model.ReadingPosition
import libri.core.reader.PositionSaver
import libri.core.reader.ReadingPace
import libri.core.reader.pageOfShare
import libri.core.reader.shownFraction
import libri.core.reader.themeOf
import libri.core.sync.PAIRED_FORMATS
import libri.engine.book.BookPicture
import libri.engine.book.ContentsEntry
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.engine.book.SearchHit
import libri.engine.book.TextBook
import libri.engine.io.BookError
import libri.engine.io.ChannelSource
import libri.engine.layout.LayoutSpec
import libri.engine.place.Place
import libri.engine.util.Interner
import libri.engine.xml.Name
import java.nio.channels.FileChannel

/**
 * Reading a book of text. It opens on the saved page as soon as that one page is laid out, owns the engine's Reader,
 * and saves the place after each turn (on the database thread, at most once a second, always when left). Its parts live
 * in the Reader*.kt files beside it. `visiting`: a book sent from another app and read without being added.
 */
class ReaderScreen(
    internal val book: BookRecord,
    internal val visiting: Boolean = false,
    /** Where a jump from the paired audiobook opens the book: a CFI; null for its saved place. */
    internal var arriving: String? = null,
) : Screen(), TextPages.Host {
    override val ownPaper: Boolean get() = true
    override val arrivesAtOnce: Boolean get() = true

    internal lateinit var app: App
        private set
    internal lateinit var root: FrameLayout
        private set
    internal lateinit var page: PageView
        private set

    /** Fills a view's area with the page's color (not the paper's texture), for the boxes over the page. */
    val paperUnder: (Canvas, View) -> Unit = { canvas, _ ->
        if (::page.isInitialized) page.colorUnder(canvas)
    }
    internal lateinit var status: StatusLine
        private set
    internal lateinit var statusAbove: StatusLine
        private set
    internal lateinit var bars: ReaderBars
        private set

    internal var channel: FileChannel? = null
    internal var source: ChannelSource? = null
    internal var text: TextBook? = null
    internal var textLanguage: String = ""
    internal var reader: Reader? = null
    internal var pages: TextPages? = null
    internal var contents: List<ContentsEntry> = emptyList()
    /** The contents as the book gives them, without the cover row withStart adds: what a kept book keeps. */
    internal var ownContents: List<ContentsEntry> = emptyList()
    internal var saved: ReadingPosition? = null
    internal var spec: LayoutSpec? = null
    internal var opened = false
    internal var closed = false
        private set
    /** When the book was asked for (the screen is made in the tap's own turn): an opening's timeline starts there. */
    internal val askedAt = SystemClock.uptimeMillis()
    /** Whether the book's opened time was set, at its first page. */
    internal var openedMarked = false
    /** This opening's timeline (Timings), until the page is uncovered. */
    internal var opening: Timings.Run? = null

    internal var viewW = 0
        private set
    internal var viewH = 0
        private set
    internal val insets = IntArray(4)
    internal var pageNumbers = false
        private set
    internal var shownPage: Page? = null
        private set
    /** The open contents drawer, told of each page shown. */
    internal var placeWatch: (() -> Unit)? = null

    internal val pace = ReadingPace()
    internal val time by lazy { ReadingTime(app, book.id) }
    private lateinit var saver: PositionSaver

    internal lateinit var marks: ReaderMarks
        private set
    internal lateinit var selection: ReaderSelection
        private set
    /** ML Kit's translators, made when Translate is first tapped and let go when the book closes. */
    private var translation: Translation? = null
    internal val translator: TranslatePanel by lazy {
        TranslatePanel(app, { translation ?: Translation(app).also { translation = it } }, book.id) { bookLanguage }
    }
    internal val searchState = SearchState()
    /** The sentence a jump opens the book at: underlined when its page arrives. */
    internal var underlineNext: String? = null

    internal val statusLines = ReaderStatus(this)
    private val touches = ReaderTouches(this)
    private val barKeys = ReaderBarKeys(this)
    private val halfFade = HalfFade(this)
    internal val jumps = ReaderJumps(this)
    internal val pictures = ReaderPictures(this)
    /** The paired audiobook read in the book itself. */
    internal val listening = Listening(this)

    override fun create(context: Context): View {
        app = context.libri
        root = FrameLayout(context)
        // The book's file asked for first, so it opens while the views are made: its answers come on the main thread after.
        open()
        page = PageView(context)
        page.gestures = Gestures(context, touches)
        page.onScrolled = { y -> scrolledTo(y) }
        status = StatusLine(context)
        statusAbove = StatusLine(context)
        bars = ReaderBars(context, barKeys)
        bars.paper(paperUnder)
        page.onPaper = { bars.paperChanged() }
        bars.title(book.title)
        marks = ReaderMarks(app, book.id, page) { if (!closed) host.toast(Strings.Marks.NOT_SAVED) }
        marks.onChanged = { refreshBookmark() }
        selection = ReaderSelection(this, app, root, selectionAsks)
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(statusAbove, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        root.addView(jumps.makePill(context),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        // Over the pill, so a handle near the page's foot is never under it; a touch not on a handle goes on to the pill.
        root.addView(selection.layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(bars.top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        bars.listen.actions = object : ListenBar.Actions {
            override fun step(way: Int) = listening.step(way)
            override fun playPause() = listening.playPause()
            override fun speed() = listening.speed()
            override fun close() = listening.close()
        }
        root.addView(bars.listen.pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(bars.bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(bars.strip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM))
        // The backup takes each saved place with its next write, starting no timer of its own.
        saver = PositionSaver({ position -> app.backup.often { app.library.savePosition(book.id, position) } }, SAVE_MS, StoreTimers(app))
        paint()
        coverUntilOpened(context)
        opening?.mark(Strings.Settings.STEP_SCREEN)
        return root
    }

    // ---- opening (ReaderOpening) ----

    /**
     * The name table for this book's tags, attributes, ids and classes, let go with the book (one per process would only
     * grow). Reading thread only. A kept book brings its own.
     */
    internal var names: Interner = Name.interner()

    /**
     * A plain sheet of the paper's color over the page until the first page is made and inked, so the book never shows
     * clean text the ink then comes over. Gone at once if the page is ready quickly, else faded off. Under the bars.
     */
    private fun coverUntilOpened(context: Context) {
        val bg = colorOf(themeOf(app.settings).theme.bg, Color.WHITE)
        val cover = FrameLayout(context).apply {
            setBackgroundColor(bg)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(cover, root.indexOfChild(page) + 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // A book slow to open is announced to TalkBack; the sheet itself stays plain.
        var opened = false
        cover.postDelayed({ if (!opened && !closed) cover.announceForAccessibility(Strings.Reader.OPENING) }, OPENING_AFTER_MS)
        val made = SystemClock.uptimeMillis()
        page.whenOpened {
            opened = true
            // Inked only when the page came: after its wait the sheet goes all the same, and the page is still to come.
            if (opening?.has(Strings.Settings.STEP_HANDED) == true) opening?.mark(Strings.Settings.STEP_INKED)
            if (SystemClock.uptimeMillis() - made < Tokens.MOVE) uncover(cover)
            else cover.animate().alpha(0f).setDuration(Tokens.ms(OPEN_FADE_MS)).withEndAction { uncover(cover) }
        }
    }

    /** The paper-colored sheet taken off: the opening's timeline ends, or ends when its first page is handed over. */
    private fun uncover(cover: View) {
        root.removeView(cover)
        opening?.markLast(Strings.Settings.STEP_UNCOVERED, Strings.Settings.STEP_HANDED)
    }

    /** The book could not be read while something stood over it: the reader goes once it is shown again. */
    internal var failed = false

    // ---- the page's geometry (ReaderFrame) and look (ReaderLook) ----

    internal val density get() = root.resources.displayMetrics.density

    private var lines: MarginLines? = null

    /** Dashed lines round the text area while the Margins card is open, `side` in the accent; null takes them away. */
    fun marginLines(side: String?) {
        if (side == null) { lines?.let { root.removeView(it) }; lines = null; return }
        val l = lines ?: MarginLines(root.context).also {
            lines = it
            root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        l.show(area(), side)
    }

    internal var pen: AndroidPen? = null

    internal var pageColors: Palette? = null

    /** A color being slid in the Aa sheet: the page shows it at once, nothing is saved or laid out. */
    fun previewColors(paper: Int, text: Int) {
        root.setBackgroundColor(paper)
        page.preview(paper, text)
    }

    /** Reading settings changed: re-lay out or only repaint, whichever the change needs. */
    fun applySettings() {
        host.repaint(app.lookOf(app.settings))
        paint()
        applyControls()
        val r = reader ?: return
        if (!opened) return
        val next = specNow()
        if (next.key == spec?.key) { page.invalidate(); return }
        spec = next
        selection.end()
        // The page on screen stays until the new layout's comes, rather than bare paper for the whole re-layout.
        pages?.relaid()
        page.relaying()
        marks.relaid()
        listening.relaid()
        r.respec(next)
    }

    // ---- the page told ----

    override fun onSize(width: Int, height: Int) {
        viewW = width
        viewH = height
        if (opened) resized() else start()
    }

    /** The page has another room: the phone was turned, or its bars came or went. */
    private fun resized() {
        applySettings()
        (host.sheets.open as? MarginsCard)?.resized()
    }

    override fun chapterAfter(page: Page): String? = chapterNameAfter(page)

    override fun openChapterAfter(page: Page) = goToChapterAfter(page)

    override fun onPage(page: Page, turn: Boolean) {
        if (bars.shown) paperBands()
        val before = shownPage
        val turned = before != null && (before.chapter != page.chapter || before.index != page.index)
        // A turn ends the selection, its popup and a note.
        if (turned) selection.end()
        // Another page than the opening's: its line is not this page's to land on.
        if (turned) lineTarget = null
        shownPage = page
        if (turned) jumps.turned()
        if (turned) listening.turned(turn)
        time.page(page.fraction, turned)
        marks.onShown(page)
        refreshBookmark()
        placeWatch?.invoke()
        if (turned) { if (listening.reads) pace.turnedByVoice() else pace.turned(System.currentTimeMillis(), page.fraction) }
        val chapter = titleOf(page)
        bars.chapter(chapter)
        showNumbers(page)
        landOnLine(page)
        // The place, saved at most once a second, as the CFI of the page's first word.
        val r = reader ?: return
        r.cfiOf(page.place) { cfi ->
            if (!closed) saver.update(positionAt(cfi, page, chapter))
        }
    }

    /**
     * The place to save for `page`, now: its first word's `cfi`, its chapter's title and how far through the book it is,
     * as the bar shows it (the last page saves as the whole book read, not 0.993).
     */
    private fun positionAt(cfi: String, page: Page, chapter: String): ReadingPosition =
        ReadingPosition(cfi, shownFraction(page.fraction, page.number.takeIf { it >= 0 }?.plus(1), page.of.takeIf { it > 0 }), chapter, System.currentTimeMillis())

    override fun onPageNumbers(ready: Boolean) {
        if (ready == pageNumbers) return
        pageNumbers = ready
        shownPage?.let { onPage(it) }
    }

    override fun onError(error: BookError) = fail(errorWords(error))

    // ---- contents ----

    /** The title of the contents entry the chapter falls under: the last one that starts at or before it. */
    fun chapterTitle(chapter: Int): String {
        var title = ""
        var at = -1
        for (e in contents) if (e.chapter in 0..chapter) { title = e.title; at = e.chapter }
        return title.trim().ifEmpty { if (at >= 0) Strings.Reader.chapter(at + 1) else "" }
    }

    /** The title of the contents entry a find is in, by its place; else as [chapterTitle] names its file. */
    fun titleOf(hit: SearchHit): String = contents.getOrNull(hit.entry)?.title?.trim()?.ifEmpty { null } ?: chapterTitle(hit.chapter)

    /**
     * The title of the contents entry a page is in (by its place, so a file of many chapters names the one read), or its
     * file's own heading where no entry starts in that file.
     */
    fun titleOf(page: Page): String = page.heading.ifEmpty { null } ?: contents.getOrNull(page.entry)?.title?.trim()?.ifEmpty { null } ?: chapterTitle(page.chapter)

    // For the contents drawer; -1 when not known.
    val entries: List<ContentsEntry> get() = contents
    val chapterNow: Int get() = shownPage?.chapter ?: -1
    val entryNow: Int get() = shownPage?.entry?.takeIf { it in contents.indices } ?: -1
    val bookTitle: String get() = book.title
    val bookAuthor: String get() = book.author
    val fractionNow: Double get() = shownPage?.fraction ?: 0.0
    val wayBack: Double? get() = jumps.wasAt
    val canPreviousChapter: Boolean get() = shownPage?.let { p -> if (p.entry in contents.indices) entryStep(p, -1) != null else previousChapterOf(p) != null } ?: false
    val canNextChapter: Boolean get() = shownPage?.let { p -> if (p.entry in contents.indices) entryStep(p, 1) != null else nextChapterOf(p) != null } ?: false
    val chapterWords: String get() = shownPage?.let { titleOf(it) } ?: ""

    fun goToChapter(chapter: Int, fragment: String?) {
        jumps.noteJump()
        reader?.goToChapter(chapter, fragment)
    }

    fun goToEntry(index: Int) {
        if (index !in contents.indices) return
        jumps.noteJump()
        reader?.goToEntry(index)
    }

    // ---- scrolling, the page numbers and the bars ----

    /** The shown page moved by scrolling: what is under a finger, and the selection's frame, move with it. */
    private fun scrolledTo(y: Float) {
        val tp = pages ?: return
        tp.scrolled = y
        // The reader's own drag: the opening's line is theirs to leave now (a new layout putting the text at its top is not one).
        if (!landing && y != 0f) lineTarget = null
        // The place follows the text once it rests: the first line seen, not the page's first (saveScrolled).
        root.removeCallbacks(saveScrolled)
        root.postDelayed(saveScrolled, SCROLL_SAVE_MS)
        selection.reframe(tp.left, tp.top + y, tp.scale)
        // The chapter's end come into view or gone from it: the numbers count its last page, or the shown one again.
        if (page.scrolledToEnd() != numbersToEnd) shownPage?.let { showNumbers(it) }
    }

    /** The place saved once scrolled text rests: where its first line seen begins. */
    private val saveScrolled = Runnable {
        val r = reader ?: return@Runnable
        val page = shownPage ?: return@Runnable
        if (closed || !::saver.isInitialized) return@Runnable
        placeNow(page) { place -> r.cfiOf(place) { cfi -> if (!closed) saver.update(positionAt(cfi, page, titleOf(page))) } }
    }

    /**
     * Where the reader is on `page`: its first word, or with the text scrolled, where the first line seen begins
     * (a page's top can stand a screen above the line read).
     */
    internal fun placeNow(page: Page, done: (Place) -> Unit) {
        val r = reader
        val tp = pages
        // How far the shown page is moved up: the scroll's y counts upward as below 0.
        val up = -(tp?.scrolled ?: 0f)
        if (r == null || tp == null || !app.settings.scrollText || up <= 0.5f || tp.scale <= 0f) { done(page.place); return }
        r.placeFrom(page, up / tp.scale) { p -> done(p ?: page.place) }
    }

    /**
     * The place the opening goes to, its line to be put at the top of scrolled text when its page comes. Kept while the
     * same page is shown again (an opening shows it twice: at once, then laid out with its chapter, which puts the text
     * back at its top), until a turn to another page, a drag, or [LINE_KEPT_MS].
     */
    internal var lineTarget: String? = null
        set(value) {
            field = value
            root.removeCallbacks(dropLineTarget)
            if (value != null) root.postDelayed(dropLineTarget, LINE_KEPT_MS)
        }
    private val dropLineTarget = Runnable { lineTarget = null }
    /** While the landing itself moves the text, so its own move is not taken for the reader's drag. */
    private var landing = false

    /**
     * Scrolled text's opening: the reader found [lineTarget]'s line `top` px down `page` as it handed it over, so it stands
     * at the top at once. Asked after the page instead ([landOnLine]), the answer waited behind its neighbors' layout and
     * the page showed from its top first, then jumped (the report of 2026-12-20). [landOnLine] still answers, the same.
     */
    internal fun landAt(page: Page, top: Float) {
        val tp = pages ?: return
        if (lineTarget == null || !app.settings.scrollText || top <= 0.5f) return
        val now = shownPage ?: return
        if (now.chapter != page.chapter || now.index != page.index) return
        landing = true
        this.page.scrollToLine(top * tp.scale)
        landing = false
    }

    /** Scrolled text: the page come for [lineTarget] moved up so that line stands at the top. */
    private fun landOnLine(page: Page) {
        val cfi = lineTarget ?: return
        val r = reader ?: return
        val tp = pages ?: return
        if (!app.settings.scrollText) { lineTarget = null; return }
        r.placeOfCfi(cfi) { place ->
            if (place == null || closed) return@placeOfCfi
            if (place.chapter != page.chapter) { lineTarget = null; return@placeOfCfi }
            r.lineTop(page, place) { top ->
                val now = shownPage ?: return@lineTop
                if (lineTarget == null || now.chapter != page.chapter || now.index != page.index) return@lineTop
                if (top == null) { lineTarget = null; return@lineTop }
                if (top > 0.5f) {
                    landing = true
                    this.page.scrollToLine(top * tp.scale)
                    landing = false
                }
            }
        }
    }

    /** How many pages on from the shown page the numbers count (scrolled to a chapter's end: its last page). */
    internal var numbersToEnd = 0

    /** The page numbers in the bars and status line: the shown page's, or the chapter's last when its end is in view. */
    private fun showNumbers(page: Page) {
        numbersToEnd = this.page.scrolledToEnd()
        val number = if (page.number >= 0) page.number + numbersToEnd else -1
        bars.page(if (pageNumbers) number else -1, page.of, shownFraction(page.fraction, number.takeIf { it >= 0 }?.plus(1), page.of.takeIf { it > 0 }))
        statusLines.refreshStatus()
    }

    internal fun showBars(on: Boolean) {
        bars.show(on)
        // The top bar is measured only once it shows.
        paperBands()
        if (on) root.post { paperBands() }
        // The phone's bars come over the page: the page keeps its size.
        phoneBars()
        status.alpha = if (on) 0f else 1f
        statusAbove.alpha = if (on) 0f else 1f
        jumps.showBack()
    }

    // ---- pictures, for Contents' Pictures tab ----

    internal fun showPictures(count: Int, start: Int, load: (Int, (Bitmap?) -> Unit) -> Unit, caption: (Int) -> String, goTo: ((Int) -> Unit)?) =
        pictures.showPictures(count, start, load, caption, goTo)

    internal fun bookPictures(done: (List<BookPicture>) -> Unit) = pictures.bookPictures(done)

    internal fun pictureBitmap(p: BookPicture, w: Int, h: Int, done: (Bitmap?) -> Unit) = pictures.pictureBitmap(p, w, h, done)

    internal fun goToPicture(p: BookPicture) = pictures.goToPicture(p)

    // ---- the bookmark, the drawer's chapter keys and slider, day and night ----

    internal fun refreshBookmark() {
        val on = marks.bookmarkHere() != null
        if (::bars.isInitialized) bars.bookmarked(on)
        if (::status.isInitialized) statusLines.bookmarked = on
    }

    fun chapterStep(way: Int) {
        val p = shownPage ?: return
        if (p.entry in contents.indices) { entryStep(p, way)?.let { goToEntry(it) }; return }
        val to = (if (way < 0) previousChapterOf(p) else nextChapterOf(p)) ?: return
        goToChapter(to, null)
    }

    /** The drawer's slider under the finger at a share of the book. */
    fun seeking(fraction: Double) {
        val p = shownPage ?: return
        val of = if (pageNumbers) p.of else 0
        bars.preview(if (of > 0) pageOfShare(fraction, of) else null, of, fraction)
    }

    fun seek(fraction: Double) {
        jumps.noteJump()
        reader?.goToFraction(fraction)
    }

    /** Day to night or back without the page flashing: `apply` sets the new look under the old one's picture. */
    internal fun switchHalf(apply: () -> Unit) = halfFade.switchHalf(apply)

    // ---- the screen's life ----

    override fun onFocusBack() {
        if (::bars.isInitialized) phoneBars()
        if (::status.isInitialized) { statusLines.refreshStatus(); ticking() }
    }

    /** Keeps the status line's clock on the minute while the book is shown, not only with each page. */
    private val minute = Runnable { if (!closed) { statusLines.refreshStatus(); ticking() } }

    /** With E-ink on no minute is kept: nothing paints while the reader does nothing, and each page brings the line up to date. */
    private fun ticking() {
        if (!::root.isInitialized) return
        root.removeCallbacks(minute)
        if (Tokens.still) return
        root.postDelayed(minute, MINUTE_MS - System.currentTimeMillis() % MINUTE_MS + 50)
    }

    /** Whether the book is paired with an audiobook, read again each time the screen is shown. */
    internal var paired = false

    private fun readPaired() {
        if (visiting || book.format !in PAIRED_FORMATS) return
        app.threads.load({ app.sync.store.forBook(book.id)?.also { app.sync.shown(it) } != null }) { p -> if (!closed) paired = p }
    }

    override fun onShow() {
        readPaired()
        if (failed) { root.post { if (!closed) host.screens.pop() }; return }
        time.shown()
        // Back from a screen that may have changed the settings; with nothing changed this only repaints.
        applySettings()
        listening.back()
        ticking()
    }

    override fun onHide() {
        // Leaving the book stops the voice, but for its player opened over it.
        listening.leave()
        host.pageColors(null)
        time.hidden()
        if (::root.isInitialized) root.removeCallbacks(minute)
        leave()
        val sys = app.platform.system
        sys.volumeKeys(null)
        host.pageKeys = null
        sys.keepScreenOn(false)
        sys.setBrightness(-1f)
        sys.setOrientation("system")
        sys.setBars(darkIcons = !app.palette.dark, hideNavigation = false, hideStatus = false)
    }

    override fun onPause() {
        leave()
        // A turn just before may still have its place being worked out on the reading thread, after the flush above: the
        // shown page's place is asked again and saved at once, or a kill now would lose it.
        val r = reader ?: return
        val page = shownPage ?: return
        if (!::saver.isInitialized) return
        val chapter = titleOf(page)
        placeNow(page) { place ->
            r.cfiOf(place) { cfi ->
                if (closed) return@cfiOf
                saver.update(positionAt(cfi, page, chapter))
                leave()
            }
        }
    }

    internal fun leave() {
        if (!::saver.isInitialized) return
        app.threads.store { saver.flush() }
    }

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        val next = intArrayOf(top, bottom, left, right)
        bars.insets(top, bottom, left, right)
        if (::page.isInitialized) paperBands()
        if (next.contentEquals(insets)) return
        next.copyInto(insets)
        paint()
        if (opened) resized() else start()
    }

    override fun onPalette() = bars.repaint()

    override fun onSettingsChanged() = applySettings()

    override fun onBack(): Boolean {
        pictures.viewer?.let { it.close(); return true }
        // With the bars up, Back still leaves the book; it does not only lower them.
        return selection.back()
    }

    /** Short of memory: the book's shaped words go, made again as needed. */
    internal val trim: () -> Unit = { reader?.trimMemory() }

    override fun onDestroy() {
        opening?.drop()
        if (::root.isInitialized) root.removeCallbacks(minute)
        // The ink's page-sized text buffer goes with the book.
        Baker.dropText(app.threads)
        time.closed()
        listening.gone()
        closed = true
        selection.end()
        translator.cancel()
        translation?.close()
        translation = null
        app.pictures.forgetBook()
        val s = source
        val b = text
        val keeping = s != null && b != null && !visiting
        // The place first, then the reader closed: closing would drop a turn's place still being worked out on the reading
        // thread. The reader closes in the answer, or after LAST_PLACE_MS at most.
        val r = reader
        val page = shownPage
        var finished = false
        val finish = {
            if (!finished) {
                finished = true
                leave()
                r?.close()
                if (!keeping) {
                    val c = channel
                    app.threads.reading { try { s?.close() ?: c?.close() } catch (e: Exception) { /* the book closed: its file let go either way */ } }
                }
            }
        }
        if (r != null && page != null && ::saver.isInitialized) {
            val chapter = titleOf(page)
            placeNow(page) { place ->
                r.cfiOf(place) { cfi ->
                    saver.update(positionAt(cfi, page, chapter))
                    finish()
                }
            }
            app.threads.later(LAST_PLACE_MS) { finish() }
        } else finish()
        // Kept open for its next opening, handed back now so the same book tapped again meanwhile finds it kept; after the
        // place is asked for, so a book too big to keep has its file closed after that answer.
        if (!visiting) KeptBooks.leaving(app, book, if (keeping) KeptBooks.Kept(KeptBooks.keyOf(book), s!!, b!!, ownContents, names, reader?.shapedWords, textLanguage.ifEmpty { null }) else null)
    }

    // ---- for the selection, Contents, search and the paired audiobook ----

    private val selectionAsks = object : ReaderSelection.Asks {
        override val reader: Reader? get() = this@ReaderScreen.reader
        override val pages: TextPages? get() = this@ReaderScreen.pages
        override val shownPage: Page? get() = this@ReaderScreen.shownPage
        override fun pageUnder(y: Float): PageOnScreen? = this@ReaderScreen.pageUnder(y)
        override fun topOf(p: Page): Float? = this@ReaderScreen.topOf(p)
        override fun safeInsets(): IntArray = cardSafe()
        override fun define(word: String) = this@ReaderScreen.define(word)
        override fun followLink(href: String) = this@ReaderScreen.followLink(href)
    }


    /** A page on screen and where its text area's top stands in the view, in px. */
    internal class PageOnScreen(val page: Page, val top: Float)

    /**
     * The page under view height `y`: the shown one, or with scrolled text the one before or after. What a finger points
     * at is asked of that page from its own top, or a long press on the next one would find nothing.
     */
    internal fun pageUnder(y: Float): PageOnScreen? {
        val tp = pages ?: return null
        val shown = tp.current ?: return null
        val top = tp.top + tp.scrolled
        val at = page.scrolledPageAt(y)
        val other = when (at) { -1 -> tp.previous; 1 -> tp.next; else -> null }
        return if (other != null) PageOnScreen(other, top + page.scrolledOffset(at)) else PageOnScreen(shown, top)
    }

    /** The paper alone behind the reading bars while they are up; text between them is not hidden. */
    private fun paperBands() {
        if (!::page.isInitialized) return
        val h = page.height
        if (!bars.shown || h <= 0) { page.paperAbove = 0; page.paperBelow = 0; return }
        page.paperAbove = bars.top.boxBottom.coerceIn(0, h)
        page.paperBelow = bars.footHeight.coerceIn(0, h)
    }

    /** Where page `p` stands on screen now; null when it is not on it. */
    internal fun topOf(p: Page): Float? {
        val tp = pages ?: return null
        val top = tp.top + tp.scrolled
        if (samePage(tp.current, p)) return top
        if (page.scrolling && samePage(tp.next, p)) return top + page.scrolledOffset(1)
        if (page.scrolling && samePage(tp.previous, p)) return top + page.scrolledOffset(-1)
        return null
    }

    internal fun samePage(a: Page?, b: Page): Boolean = a != null && a.chapter == b.chapter && a.index == b.index && a.place == b.place

    /** The book's language, for the dictionary and Translate. */
    internal val bookLanguage: String get() = textLanguage.ifBlank { book.language }

    internal var toldPassedOver = false

    /** A jump from the paired audiobook: the way back noted, then the place's page, the sentence heard underlined on it. */
    internal fun arrive(cfi: String, sentence: String? = null) {
        val r = reader
        if (r == null || !opened) { arriving = cfi; underlineNext = sentence; return }
        hideBars()
        // The text follows the voice by itself (Listening.back): a jump would take the voice to the page's top.
        if (listening.on) return
        sentence?.let { marks.outline(it, under = true) }
        jumps.noteJump()
        r.goToCfi(cfi)
    }

    internal fun hideBars() {
        if (bars.shown) showBars(false)
    }

    private fun define(word: String) {
        host.sheets.show(DictionarySheet(ReaderSelection.Dictionaries.lookup(app), word, bookLanguage))
    }

    internal fun openLink(url: String): Boolean = app.platform.system.openLink(url)

    /** A link in the book followed (the way back noted), or one that leaves the book opened outside. */
    private fun followLink(href: String) {
        val r = reader ?: return
        val was = shownPage
        if (r.follow(href)) {
            listening.jumped()
            if (was != null) { jumps.wasAt = was.fraction; jumps.leftFrom(was.place, was.number) }
        } else if (!openLink(href)) host.toast(Strings.Marks.LINK_NOT_OPENED)
    }

    internal fun shareHighlights() = HighlightsShare.open(host, book, marks.highlights)

    internal fun search(query: String, hit: (SearchHit) -> Unit, done: (Int) -> Unit) {
        // No book open to search yet: over as a stopped search is (-1), so the sheet says so and searches again when opened again.
        val r = reader ?: return done(-1)
        r.search(query, hit, done)
    }

    internal fun stopSearch() {
        reader?.stopSearch()
    }

    /** A search's find: its page, and its words outlined on it for a few seconds. */
    internal fun goToFound(cfi: String) {
        marks.outline(cfi, under = false)
        goToMark(cfi)
    }

    internal fun goToMark(cfi: String) {
        hideBars()
        jumps.noteJump()
        reader?.goToCfi(cfi)
    }

    private companion object {
        /** How long a book may take to open before "Opening…" is announced. */
        const val OPENING_AFTER_MS = 400L
        const val MINUTE_MS = 60_000L
        const val SAVE_MS = 1000L
        /** How long scrolled text rests before its first line seen is taken as the place. */
        const val SCROLL_SAVE_MS = 400L
        /** How long the opening's line is kept for its page shown again. */
        const val LINE_KEPT_MS = 3000L
        /** How long a book that is left waits for its shown page's place before its reader closes anyway. */
        const val LAST_PLACE_MS = 500L
        /** The fade of the paper-colored sheet over a book's first page once it is inked. */
        const val OPEN_FADE_MS = 100L
    }
}
