package libri.engine.book

import libri.engine.cache.MadeStore
import libri.engine.cache.PageIndex
import libri.engine.io.BookError
import libri.engine.layout.ChapterLayout
import libri.engine.layout.Halt
import libri.engine.layout.HitTest
import libri.engine.layout.LayoutSpec
import libri.engine.layout.LayoutStopped
import libri.engine.layout.Pager
import libri.engine.layout.TextPiece
import libri.engine.place.Cfi
import libri.engine.place.Place
import libri.engine.place.Progress
import libri.engine.place.Search
import libri.engine.render.DisplayList
import libri.engine.render.PageBuilder
import libri.engine.text.Fonts
import libri.engine.text.Hyphenator
import libri.engine.text.Shaper
import libri.engine.util.FloatList
import libri.engine.util.Interner
import libri.engine.xml.Dom
import libri.engine.xml.Name
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Everything the reading screen asks of the engine for one open book of text. It keeps the page shown and both neighbors
 * ready, so a turn is a swap, and does its work on [Work.reading], one task at a time; calls come from the main thread.
 * A result whose request number is no longer the latest is dropped. `bookKey` must change when the book's file does.
 */
class Reader(
    internal val book: TextBook,
    private val bookKey: String,
    private val names: Interner,
    private val fonts: Fonts,
    private val shaper: Shaper,
    private val defaultFamily: String,
    private val made: MadeStore,
    private val work: Work,
    private val listener: ReaderListener,
    /** Where words may be split; safe to call from several threads. */
    private val hyphenator: Hyphenator = Hyphenator.None,
    /** The book's contents as the screen shows them ([Book.contents]), for [Page.entry]. */
    internal val contents: List<ContentsEntry> = emptyList(),
    /** The words a reader of this book shaped before, to start from; null to start afresh. */
    words: ShapedWords? = null,
) {
    // Its quick pages (QuickPages) and the contents entries its pages are in (PageEntries), extensions of this class, use
    // what is marked internal.

    // Main thread.
    internal val request = AtomicInteger()
    private var hasPrevious = false
    private var hasNext = false
    @Volatile private var indexDone = false
    @Volatile private var canGoBack = false
    @Volatile private var closed = false

    // Any thread: the search wanted now; one whose number is not this is stopped.
    private val searchRun = AtomicInteger()

    // Any thread: what all of this book's sessions share; pictures' sizes, so each file is read for its size once.
    private val text = words?.text ?: SharedText(fonts, shaper)

    /** The words shaped for this book so far, for the next reader of it. */
    val shapedWords: ShapedWords = ShapedWords(text)
    private val pictureSizes = ConcurrentHashMap<String, Long>()

    // Reading thread (read by close too, to stop it at once).
    @Volatile private var indexer: PageIndexer? = null

    // Reading thread.
    internal var live: BookSession? = null
    internal var spec: LayoutSpec? = null
    internal var index: PageIndex? = null
    internal val progress by lazy { Progress(book) }
    internal val layouts = LinkedHashMap<Int, ChapterLayout>(8, 0.75f, true)
    private val spare = ArrayList<ChapterLayout>()
    internal var scratch = ChapterLayout()
    internal var chapter = 0
    internal var page = 0
    private var place: Place? = null

    /** The place the reader means, which a new layout keeps on the page shown, so resizing there and back does not drift. */
    private var anchor: Place? = null

    /**
     * What [open] was asked, its saved place, else its fraction (-1: none), until its first [show]: a [respec] that stops the
     * opening's layout before then goes there, not to the book's start.
     */
    private var openingCfi: String? = null
    private var openingFraction = -1.0

    /** The exact place the last locate(Place) went to, for the anchor; null after a locate by fraction or by chapter. */
    private var located: Place? = null
    private val history = ArrayList<Place>()

    // The request the page shown was shown for, under which the completed index shows it again.
    private var shownFor = 0

    // How many chapters the page index being made has still to hand over.
    private var pending = 0

    // Reading thread: the opening's saved place, whose line scrolled text stands at the top ([open] with land); null after.
    internal var landing: Place? = null

    // The tree of the chapter last parsed without being laid out, so its layout or the next note read there reuses it.
    private var tree: Dom? = null
    private var treeChapter = -1

    /**
     * Opens the book for `spec` at a saved place (`cfi`), else at `fraction` of the way through. With `land` (scrolled
     * text), where the saved place's line begins on the page handed is told with it ([ReaderListener.onLine]), and a quick
     * page whose line is below its top comes with the page after it, so the text stands at its line from the first frame.
     */
    fun open(spec: LayoutSpec, cfi: String?, fraction: Double, land: Boolean = false) {
        val r = request.incrementAndGet()
        reading {
            openingCfi = cfi
            openingFraction = fraction
            use(spec)
            val indexed = cfi == null || index!!.complete
            // Known before the quick page, so its line can be handed with it (the chapter's tree is parsed once either way).
            val saved = cfi?.let { placeOf(it) }
            landing = if (land) saved else null
            var shown = indexed && quick(r, fraction)
            // From the place's own paragraph only deep in a long chapter, where laying out up to it would take seconds.
            if (!indexed && saved != null) shown = quickPlace(r, saved)
            located = null
            if (saved != null) locate(saved)
            else if (!shown) locate(fraction)
            show(r)
            landing = null
            anchored()
            makeIndex()
        }
    }

    /** Whether a turn forward is possible, though the next page may still be being made. Main thread. */
    val canNext: Boolean get() = hasNext

    val canPrevious: Boolean get() = hasPrevious

    /** A new page size or type setting; the page shown keeps the place the reader means. */
    fun respec(spec: LayoutSpec) {
        val r = request.incrementAndGet()
        wanted++
        reading {
            val keep = anchor ?: place
            use(spec)
            if (keep != null) locate(keep)
            else {
                // Before the opening showed a page (its layout stopped by this new size): where it was opened.
                val saved = openingCfi?.let { placeOf(it) }
                if (saved != null) locate(saved) else locate(maxOf(0.0, openingFraction))
            }
            show(r)
            if (keep == null) anchored()
            makeIndex()
        }
    }

    /** Turns forward. False at the book's end. */
    fun next(): Boolean = step(1)

    /** Turns back. False at the book's start. */
    fun previous(): Boolean = step(-1)

    fun goToCfi(cfi: String) = jump { r -> placeOf(cfi)?.let { quickPlace(r, it); locate(it) } }

    /** Jumps to a chapter, at the element whose id is `fragment` when it has one, else at its first page. */
    fun goToChapter(chapter: Int, fragment: String?) = jump { r -> moveTo(chapter, fragment, r) }

    /** Jumps to where contents entry `entry` starts: its anchor, else its chapter's start or past a cover before it ([startsIn]). */
    fun goToEntry(entry: Int) {
        val e = contents.getOrNull(entry) ?: return
        if (e.fragment != null) { goToChapter(e.chapter, e.fragment); return }
        jump { r ->
            val c = e.chapter.coerceIn(0, book.chapterCount - 1)
            val dom = if (c == 0) treeOrNull(c) else null
            var node = 0
            if (dom != null) {
                val starts = entryStarts.getOrPut(c) { startsIn(dom, c) }
                var i = 0
                while (i < starts.size) { if (starts[i] == entry) node = starts[i + 1]; i += 2 }
            }
            if (node <= 0) { moveTo(c, null, r); return@jump }
            chapter = c
            page = 0
            if (c in unreadable) return@jump
            quickTo(r, Place(c, node, 0))
            if (pagesToTurnInto(c) > 0) locate(Place(c, node, 0))
        }
    }

    fun goToFraction(fraction: Double) = jump { r ->
        // With the whole book's index there, the page is handed over from its own paragraph before its chapter is laid out.
        if (index?.complete == true) quick(r, fraction)
        locate(fraction)
    }

    /** Jumps to a page of the whole book; false while the index is not complete. */
    fun goToPage(bookPage: Int): Boolean {
        if (!indexDone) return false
        jump { r ->
            val at = index!!.locate(bookPage)
            if (at >= 0) {
                chapter = (at shr 32).toInt()
                page = at.toInt()
                quickPage(r, chapter, page)
            }
        }
        return true
    }

    /** Follows a link of the chapter shown, the place left kept for [back]. False, nothing done, when the link leaves the book. */
    fun follow(href: String): Boolean {
        if (Links.leavesBook(href)) return false
        jump { r ->
            val target = Links.target(book, chapter, href)
            if (target.chapter >= 0) moveTo(target.chapter, target.fragment, r)
        }
        return true
    }

    /** The word under (x, y) on page `on`, the page under the finger, selected; null when no word is within a few px. */
    fun selectWord(on: Page, x: Float, y: Float, done: (Selection?) -> Unit) = ask(done, null) { wordUnder(on, x, y) }

    /**
     * Scrolled text's place: where the first line still seen `y` px down page `on` begins (a line counts once its foot is
     * past `y`); null when the page is not laid out as shown.
     */
    fun placeFrom(on: Page, y: Float, done: (Place?) -> Unit) = ask(done, null) {
        laidOut(on)?.let { l -> HitTest.placeFrom(l, on.chapter, on.index, y) }
    }

    /** How far down page `on` the line holding `place` begins, in its px; null when it is not on the page. */
    fun lineTop(on: Page, place: Place, done: (Float?) -> Unit) = ask(done, null) {
        if (place.chapter != on.chapter) null else laidOut(on)?.let { l -> HitTest.rowTopOn(l, on.index, place) }
    }

    /** The place a CFI names in this book; null when it names none. */
    fun placeOfCfi(cfi: String, done: (Place?) -> Unit) = ask(done, null) { placeOf(cfi) }

    /** The words from `anchor` (the end that stays) to the char edge nearest (x, y) on page `on`; null when none lie between. */
    fun selectBetween(on: Page, anchor: Place, x: Float, y: Float, done: (Selection?) -> Unit) = ask(done, null) { between(on, anchor, x, y) }

    /**
     * The rectangles of a saved range CFI on `page`, as [Selection.rects] has them, or ending just under the letters
     * (`underLetters`); empty when none of it is on that page.
     */
    fun rectsOf(cfi: String, page: Page, underLetters: Boolean = false, done: (FloatArray) -> Unit) = ask(done, NO_RECTS) { rangeRects(cfi, page, underLetters) }

    /** [rectsOf] for many at once, a page's highlights: one asking of the reading thread, not one each; answers in their order. */
    fun rectsOfAll(cfis: List<String>, page: Page, done: (List<FloatArray>) -> Unit) = ask(done, emptyList()) { cfis.map { rangeRects(it, page, false) } }

    /** The place of the letter nearest (x, y) on page `on`, in its px; null when the page is not laid out as shown. */
    fun placeAt(on: Page, x: Float, y: Float, done: (Place?) -> Unit) = ask(done, null) {
        laidOut(on)?.let { l -> HitTest.placeAt(l, live!!.words, on.chapter, on.index, x, y) }
    }

    /**
     * What a page shows of a voice reading it, in rectangles of its px, a row each: `lines` under the sentence's words, their foot
     * a little under the letters ([HitTest.rects]); `word` the word spoken and `fresh` the words come to since the last
     * time, whole rows high; `edge` where the text read ends, null when that is after the page.
     */
    class SpokenOn(@JvmField val lines: FloatArray, @JvmField val word: FloatArray, @JvmField val fresh: FloatArray, @JvmField val edge: HitTest.Edge?)

    /**
     * [SpokenOn] for the sentence from `from` to `to`, read up to `at`, the end of the word that begins at `word` (null: none is
     * spoken yet); `since`: where it was read up to the last time, null when the voice did not come on from there. All in one
     * answer, so they change together; null when the page is not laid out as shown.
     */
    fun spokenOn(page: Page, from: Place, to: Place, word: Place?, at: Place, since: Place?, done: (SpokenOn?) -> Unit) = ask(done, null) {
        laidOut(page)?.let { l ->
            val words = live!!.words
            fun rects(a: Place?, b: Place, underLetters: Boolean = false): FloatArray {
                if (a == null || a.chapter != page.chapter) return NO_RECTS
                val into = FloatList(16)
                HitTest.rects(l, words, page.index, a, b, into, underLetters)
                return into.data.copyOf(into.size)
            }
            SpokenOn(rects(from, to, underLetters = true), rects(word, at), rects(since, at), HitTest.edge(l, words, page.chapter, page.index, at))
        }
    }

    /** A page's text for the screen reader, a piece per paragraph in reading order ([HitTest.pieces]). */
    fun piecesOf(page: Page, done: (List<TextPiece>) -> Unit) =
        ask(done, emptyList()) { HitTest.pieces(layoutOf(page.chapter), page.chapter, page.index) }

    /** The `href` of the link under (x, y) on page `on`, as the book has it; null when no link is within a few px. */
    fun linkAt(on: Page, x: Float, y: Float, done: (String?) -> Unit) =
        ask(done, null) { laidOut(on)?.let { l -> linkUnder(l, on.index, x, y).let { if (it < 0) null else l.dom!!.attrText(it, Name.HREF) } } }

    /** The note behind the link under (x, y) on page `on`, when the link is a note's mark ([Footnotes.isNoteRef]); else null. */
    fun footnoteAt(on: Page, x: Float, y: Float, done: (Footnote?) -> Unit) = ask(done, null) { noteUnder(on, x, y) }

    /**
     * Searches the whole book on a background thread: at most [SEARCH_LIMIT] hits, then `done` with the count of all finds.
     * A new search, [stopSearch] or [close] stops this one, `done` included.
     */
    fun search(query: String, hit: (SearchHit) -> Unit, done: (Int) -> Unit) {
        val run = searchRun.incrementAndGet()
        work.background {
            val total = Search(book, contents).find(query, SEARCH_LIMIT) { found ->
                val wanted = run == searchRun.get() && !closed
                if (wanted && found.isNotEmpty()) work.main { if (run == searchRun.get() && !closed) for (h in found) hit(h) }
                wanted
            }
            work.main { if (run == searchRun.get() && !closed) done(total) }
        }
    }

    /** The book's pictures in reading order, found on a background thread; `done` on the main thread, unless closed. */
    fun pictures(done: (List<BookPicture>) -> Unit) {
        work.background {
            val list = try { BookPictures.find(book) } catch (e: Throwable) { BookError.from(e) ?: throw e; emptyList() }
            work.main { if (!closed) done(list) }
        }
    }

    /** A picture's file inside the book, read on a background thread; `done` on the main thread, null when it cannot be read. */
    fun pictureFile(path: String, done: (ByteArray?) -> Unit) {
        work.background {
            val bytes = try { book.resource(path) } catch (e: Throwable) { BookError.from(e) ?: throw e; null }
            work.main { if (!closed) done(bytes) }
        }
    }

    /** The file of picture `node` of chapter `chapter`, as a page's display list names it; null when none. */
    fun pictureOf(chapter: Int, node: Int, done: (ByteArray?) -> Unit) = ask(done, null) { session.pictureBytes(chapter, node) }

    /** Short of memory: lets go of the words shaped for this book; pages already made are kept. Any thread. */
    fun trimMemory() = text.forgetWords()

    fun stopSearch() {
        searchRun.incrementAndGet()
    }

    /** Shows the page a place is on, the place left kept for [back]. */
    fun goTo(place: Place) = jump { r -> quickPlace(r, place); locate(place) }

    /** Steps back to where the reader was before the last jump. False when there is nowhere to go back to. */
    fun back(): Boolean {
        if (!canGoBack) return false
        val r = request.incrementAndGet()
        reading {
            located = null
            if (history.isNotEmpty()) history.removeAt(history.size - 1).let { quickPlace(r, it); locate(it) }
            canGoBack = history.isNotEmpty()
            show(r)
            anchored()
        }
        return true
    }

    /** The saved form of a place (an EPUB CFI), handed to `done` on the main thread. */
    fun cfiOf(place: Place, done: (String) -> Unit) {
        reading {
            val chapter = place.chapter.coerceIn(0, book.chapterCount - 1)
            val dom = layouts[chapter]?.dom ?: (live ?: return@reading).tree(chapter)
            val cfi = Cfi.fromPlace(Place(chapter, place.node, place.offset), book, dom)
            work.main { if (!closed) done(cfi) }
        }
    }

    /** The session the pages shown were laid out by. Reading thread only. */
    val session: BookSession get() = live ?: error("the book is not open")

    fun close() {
        closed = true
        request.incrementAndGet()
        wanted++
        indexer?.stop()
        work.reading { indexer?.stop(); indexer = null; layouts.clear(); spare.clear(); live = null; tree = null; scratch.clear() }
    }

    // ---- everything below runs on the reading thread ----

    private fun reading(task: () -> Unit) {
        work.reading { if (!closed) safely(task) }
    }

    private inline fun safely(task: () -> Unit) {
        try {
            task()
        } catch (e: LayoutStopped) {
            // A layout no longer wanted: dropped, nothing said.
        } catch (e: Throwable) {
            // A fault costs the reader one book, not the app.
            val error = BookError.from(e) ?: throw e
            work.main { if (!closed) listener.onError(error) }
        }
    }

    /** A question about a page, answered on the reading thread and handed to `done` on the main one; a fault answers `otherwise`. */
    private fun <T> ask(done: (T) -> Unit, otherwise: T, question: () -> T) {
        work.reading {
            if (closed) return@reading
            val answer = try {
                if (live == null || spec == null) otherwise else question()
            } catch (e: LayoutStopped) {
                otherwise
            } catch (e: Throwable) {
                BookError.from(e) ?: throw e
                otherwise
            }
            work.main { if (!closed) done(answer) }
        }
    }

    /** A jump: `move` is told the request it runs for, to hand a quick page under ([quickTo]). */
    private fun jump(move: (Int) -> Unit) {
        val r = request.incrementAndGet()
        reading {
            (anchor ?: place)?.let { history.add(it); if (history.size > 50) history.removeAt(0) }
            canGoBack = history.isNotEmpty()
            located = null
            move(r)
            show(r)
            anchored()
        }
    }

    private fun step(direction: Int): Boolean {
        // The screen has moved before it asks and these flags may be a turn behind: the step is always taken, or the screen
        // would be left a page off. The answer is whether there was a page that way, as last known.
        val can = if (direction > 0) hasNext else hasPrevious
        val r = request.incrementAndGet()
        reading {
            // Every turn counts, even one whose page a later turn will replace.
            val to = neighbor(chapter, page, direction)
            if (to >= 0) { chapter = (to shr 32).toInt(); page = to.toInt() }
            located = null
            show(r)
            anchored()
        }
        return can
    }

    /** A saved CFI as a place, its chapter parsed but not laid out; null when it names no chapter of this book. */
    private fun placeOf(cfi: String): Place? {
        val path = Cfi.parse(cfi) ?: return null
        val chapter = Cfi.chapterOf(path, book)
        if (chapter < 0) return null
        val dom = treeOrNull(chapter) ?: return Place(chapter, 0, 0)
        return Cfi.toPlace(path, chapter, dom)
    }

    /** Moves to a chapter, at the element whose id is `fragment` when it has one; the page is handed over under `r` first ([quickTo]). */
    private fun moveTo(chapter: Int, fragment: String?, r: Int) {
        var c = chapter.coerceIn(0, book.chapterCount - 1)
        var node = -1
        if (fragment != null && c !in unreadable) {
            val dom = treeOrNull(c)
            if (dom != null) node = dom.elementWithId(fragment)
            if (dom != null && node > 0) {
                // The anchor's first words or picture: an empty anchor may stand at the foot of the page before.
                val words = firstShownFrom(dom, node)
                if (words > 0) node = words
                // Nothing shown after it in its file: its chapter begins in the next file.
                else if (c + 1 < book.chapterCount) { c++; node = -1 }
            }
        }
        this.chapter = c
        page = 0
        if (c in unreadable) return
        quickTo(r, Place(c, maxOf(node, 0), 0))
        if (node > 0 && pagesToTurnInto(c) > 0) locate(Place(c, node, 0))
    }

    /** The first node at `node` or after it that shows words or a picture; -1 for none. */
    private fun firstShownFrom(dom: Dom, node: Int): Int {
        for (n in node until dom.size) if (shows(dom, n)) return n
        return -1
    }

    // ---- marks ----

    /** The chapter of page `on`, laid out, while its page `on.index` still starts at the same word; else null. */
    private fun laidOut(on: Page): ChapterLayout? {
        if (on.chapter !in 0 until book.chapterCount || (pagesToTurnInto(on.chapter) == 0 && on.chapter in unreadable)) return null
        val l = layoutOf(on.chapter)
        if (l.dom == null || on.index !in 0 until l.pageCount) return null
        return if (HitTest.firstPlace(l, on.chapter, on.index) == on.place) l else null
    }

    private fun wordUnder(on: Page, x: Float, y: Float): Selection? {
        val l = laidOut(on) ?: return null
        val page = on.index
        val at = HitTest.placeAt(l, live!!.words, on.chapter, page, x, y)
        val word = HitTest.wordAt(l, at) ?: return null
        val s = selection(l, page, word.first, word.second) ?: return null
        // The nearest word is found beside the text too: only a finger on it counts.
        for (i in 0 until s.rects.size / 4) {
            if (x >= s.rects[i * 4] - WORD_REACH && x <= s.rects[i * 4 + 2] + WORD_REACH && y >= s.rects[i * 4 + 1] - WORD_REACH && y <= s.rects[i * 4 + 3] + WORD_REACH) return s
        }
        return null
    }

    private fun between(on: Page, anchor: Place, x: Float, y: Float): Selection? {
        if (anchor.chapter != on.chapter) return null
        val l = laidOut(on) ?: return null
        val page = on.index
        val pointed = HitTest.placeAt(l, live!!.words, on.chapter, page, x, y)
        // A letter or a space at a time, never snapping to whole words, which would jump under the finger.
        val order = pointed.compareTo(anchor)
        if (order == 0) return null
        return if (order < 0) selection(l, page, pointed, anchor) else selection(l, page, anchor, pointed)
    }

    /** The words from `from` to `to` as a selection on page `page` of `l`; null when there is no text between them. */
    private fun selection(l: ChapterLayout, page: Int, from: Place, to: Place): Selection? {
        val text = HitTest.text(l, from, to)
        if (text.isBlank()) return null
        val rects = FloatList(16)
        HitTest.rects(l, live!!.words, page, from, to, rects)
        return Selection(from, to, text, rects.data.copyOf(rects.size), Cfi.range(from, to, book, l.dom!!))
    }

    private fun rangeRects(cfi: String, on: Page, underLetters: Boolean): FloatArray {
        val path = Cfi.parse(cfi) ?: return NO_RECTS
        if (Cfi.chapterOf(path, book) != on.chapter) return NO_RECTS
        val l = layoutOf(on.chapter)
        val dom = l.dom ?: return NO_RECTS
        val (from, to) = Cfi.rangeToPlaces(cfi, book, dom) ?: return NO_RECTS
        val rects = FloatList(16)
        HitTest.rects(l, live!!.words, on.index, from, to, rects, underLetters)
        return if (rects.size == 0) NO_RECTS else rects.data.copyOf(rects.size)
    }

    /** The link's piece under (x, y), else the nearest link's within [LINK_REACH] px; [HitTest.NONE] for none, or non-link words. */
    private fun linkPiece(l: ChapterLayout, page: Int, x: Float, y: Float): Int {
        val dom = l.dom!!
        val words = live!!.words
        val under = HitTest.pieceAt(l, words, page, x, y, 0f) { true }
        if (under != HitTest.NONE) return if (Links.linkOf(dom, nodeOf(l, under)) > 0) under else HitTest.NONE
        return HitTest.pieceAt(l, words, page, x, y, LINK_REACH) { Links.linkOf(dom, it) > 0 }
    }

    /** The `<a>` of the link under (x, y) on page `page` of `l`, or -1. */
    private fun linkUnder(l: ChapterLayout, page: Int, x: Float, y: Float): Int {
        val piece = linkPiece(l, page, x, y)
        return if (piece == HitTest.NONE) -1 else Links.linkOf(l.dom!!, nodeOf(l, piece))
    }

    private fun nodeOf(l: ChapterLayout, piece: Int): Int = if (piece >= 0) l.segNode[piece] else l.rowNode[-1 - piece]

    private fun noteUnder(on: Page, x: Float, y: Float): Footnote? {
        val l = laidOut(on) ?: return null
        val dom = l.dom!!
        val piece = linkPiece(l, on.index, x, y)
        if (piece == HitTest.NONE) return null
        val a = Links.linkOf(dom, nodeOf(l, piece))
        val href = dom.attrText(a, Name.HREF) ?: return null
        if (Links.leavesBook(href) || !Footnotes.isNoteRef(dom, a, piece >= 0 && l.segShift[piece] < 0f)) return null
        val target = Links.target(book, on.chapter, href)
        val fragment = target.fragment ?: return null
        if (target.chapter < 0) return null
        val tree = treeOf(target.chapter)
        val anchor = tree.elementWithId(fragment)
        if (anchor <= 0) return null
        val note = Footnotes.noteOf(tree, anchor)
        if (note <= 0) return null
        val text = Footnotes.text(tree, note)
        return if (text.isEmpty()) null else Footnote(href, text)
    }

    /** A chapter's tree: its layout's when laid out, else parsed and kept for the next note and the chapter's layout ([keptTree]). */
    internal fun treeOf(chapter: Int): Dom {
        layouts[chapter]?.dom?.let { return it }
        if (treeChapter != chapter || tree == null) { tree = live!!.tree(chapter); treeChapter = chapter }
        return tree!!
    }

    /** [treeOf], or null for a damaged chapter (passed over when laid out). */
    internal fun treeOrNull(chapter: Int): Dom? = try {
        treeOf(chapter)
    } catch (e: OutOfMemoryError) {
        tooLarge(chapter)
        null
    } catch (e: Throwable) {
        passOverDamaged(e)
        null
    }

    /** Returns for a fault that costs one chapter; throws a fault no book is to blame for, or a file no longer readable. */
    internal fun passOverDamaged(e: Throwable) {
        val error = BookError.from(e) ?: throw e
        if (error.cause is IOException) throw error
    }

    /** The tree kept for `chapter` by [treeOf], or null: its layout parses the file. */
    private fun keptTree(chapter: Int): Dom? = if (treeChapter == chapter) tree else null

    private fun use(next: LayoutSpec) {
        if (live == null) live = BookSession(book, names, text.reader, text.reader, defaultFamily, hyphenator, pictureSizes)
        if (spec?.key == next.key) return
        spec = next
        indexer?.stop()
        indexer = null
        spare.addAll(layouts.values)
        layouts.clear()
        val saved = made.get(INDEX, bookKey + "-" + next.key)
        val read = if (saved != null) PageIndex.read(saved, book.chapterCount, next.key) else null
        indexSaved = read != null
        index = read ?: PageIndex(book.chapterCount, next.key)
        indexDone = index!!.complete
    }

    /** A chapter laid out in full. The last few are kept, so turning back and forth across a chapter end lays nothing out twice. */
    private fun layoutOf(chapter: Int): ChapterLayout {
        layouts[chapter]?.let { return it }
        if (layouts.size >= KEPT) spare.add(layouts.remove(layouts.keys.first())!!)
        val l = if (spare.isEmpty()) ChapterLayout() else spare.removeAt(spare.size - 1)
        try {
            live!!.layout(chapter, spec!!, l, tree = keptTree(chapter), halt = halt())
        } catch (e: OutOfMemoryError) {
            // The half-made layout `l` is not given back to the spares.
            throw tooLarge(chapter).also { it.initCause(e) }
        } catch (e: LayoutStopped) {
            // Past its time: passed over. No longer wanted: on up, dropped by [safely].
            if (e.tooLong) throw BookError(BookError.Kind.Damaged, "chapter $chapter took longer than 20 s to lay out").also { it.initCause(e) }
            throw e
        }
        return keep(chapter, l)
    }

    /** Raised on the main thread when the layouts under way are no longer wanted (closed, or a new spec); not by a mere turn. */
    @Volatile private var wanted = 0

    /** What a chapter's layout asks as it goes: whether it is still wanted, and whether its 20 s are up. */
    private fun halt(): Halt {
        val mine = wanted
        val until = System.nanoTime() + Halt.MOST_NS
        return Halt { if (wanted != mine) Halt.UNWANTED else if (System.nanoTime() > until) Halt.TOO_LONG else Halt.GO }
    }

    /**
     * Chapter `c` ran out of memory: what it held is let go (the session's words too when large, with every layout, which
     * points into them), the app is told, and a damaged chapter's error is given, so the chapter is passed over.
     */
    private fun tooLarge(c: Int): BookError {
        if (treeChapter == c) tree = null
        scratch = ChapterLayout()
        spare.clear()
        layouts.remove(c)
        if ((live?.words?.charCount ?: 0) > WORDS_LARGE) {
            layouts.clear()
            live = BookSession(book, names, text.reader, text.reader, defaultFamily, hyphenator, pictureSizes)
        }
        val bytes = book.chapterSize(c)
        work.main { if (!closed) listener.onChapterTooLarge(bytes) }
        return BookError(BookError.Kind.Damaged, "chapter $c ran out of memory as it was laid out ($bytes bytes)")
    }

    /** A quick page's part that turned out to be its whole chapter: kept as the chapter's layout. */
    internal fun adopt(chapter: Int) {
        val l = scratch
        if (!l.complete || l.rowCount == 0 || l.rowParagraph[0] != 0 || layouts[chapter] != null) return
        Pager.paginate(l, spec!!.height)
        scratch = if (spare.isEmpty()) ChapterLayout() else spare.removeAt(spare.size - 1)
        if (layouts.size >= KEPT) spare.add(layouts.remove(layouts.keys.first())!!)
        keep(chapter, l)
    }

    /** Files a chapter's full layout `l` in the page index and among the layouts kept. */
    private fun keep(chapter: Int, l: ChapterLayout): ChapterLayout {
        val idx = index!!
        val had = idx.startsIn(chapter)
        if (indexSaved && had != null && !had.contentEquals(PageIndex.startsOf(l))) {
            // A saved index this layout does not fit (something its key does not name changed): made again.
            indexer?.stop()
            indexer = null
            indexSaved = false
            indexDone = false
            index = PageIndex(book.chapterCount, spec!!.key)
            index!!.set(chapter, l)
            layouts[chapter] = l
            makeIndex()
            return l
        }
        idx.set(chapter, l)
        layouts[chapter] = l
        return l
    }

    /** Whether the index in use was read from the saved one, and so may not fit a layout made now ([keep]). */
    private var indexSaved = false

    /** After an opening, a turn, a jump or Back: the place they went to becomes the [anchor]. */
    private fun anchored() {
        anchor = located ?: place
        located = null
    }

    private fun locate(place: Place) {
        located = place
        chapter = place.chapter.coerceIn(0, book.chapterCount - 1)
        if (pagesToTurnInto(chapter) == 0 && chapter in unreadable) { page = 0; return }
        val l = layoutOf(chapter)
        page = if (l.rowCount > 0) l.pageOfRow(HitTest.rowOf(l, place)) else 0
    }

    private fun locate(fraction: Double) {
        chapter = progress.chapterAt(fraction)
        val n = pagesToTurnInto(chapter)
        page = if (n > 0) Math.round(progress.within(fraction, chapter) * n).toInt().coerceIn(0, n - 1) else 0
    }

    /** The page next to a page, as chapter × 2^32 + page, or -1 at the book's end; non-linear and empty chapters are passed over. */
    private fun neighbor(chapter: Int, page: Int, direction: Int): Long {
        val p = page + direction
        if (p >= 0 && p < pagesToTurnInto(chapter)) return (chapter.toLong() shl 32) or p.toLong()
        var c = chapter + direction
        while (c >= 0 && c < book.chapterCount) {
            if (book.chapterIsLinear(c)) {
                val n = pagesToTurnInto(c)
                if (n > 0) return (c.toLong() shl 32) or (if (direction > 0) 0 else n - 1).toLong()
            }
            c += direction
        }
        return -1
    }

    // The chapters a turn found it could not lay out: each is tried once.
    internal val unreadable = HashSet<Int>()

    // Every chapter passed over, found by a turn or by the page index (reading thread); told once each.
    private val passed = HashSet<Int>()

    /** How many chapters are passed over because they cannot be laid out, as far as is known. */
    @Volatile var passedOver = 0
        private set

    private fun passOver(chapter: Int) {
        if (!passed.add(chapter)) return
        val count = passed.size
        passedOver = count
        work.main { if (!closed) listener.onPassedOver(count) }
    }

    /** How many pages a turn into chapter `c` finds: none in a chapter that cannot be laid out, so one bad chapter costs only itself. */
    private fun pagesToTurnInto(c: Int): Int {
        if (c in unreadable) return 0
        return try {
            layoutOf(c).pageCount
        } catch (e: Throwable) {
            passOverDamaged(e)
            unreadable.add(c)
            passOver(c)
            0
        }
    }

    internal fun linearBeyond(chapter: Int, direction: Int): Boolean {
        var c = chapter + direction
        while (c >= 0 && c < book.chapterCount) { if (book.chapterIsLinear(c)) return true; c += direction }
        return false
    }

    /** Page `page` of a chapter, as page `layoutPage` of `l`; `alone`: `l` is a part not starting at the chapter's start. */
    internal fun build(l: ChapterLayout, chapter: Int, page: Int, layoutPage: Int = page, alone: Boolean = false): Page {
        val list = DisplayList()
        live!!.page(l, layoutPage, 0f, 0f, list)
        val idx = index!!
        val first = if (l.pageCount > 0) HitTest.firstPlace(l, chapter, layoutPage) else Place(chapter, 0, 0)
        val pages = if (idx.pagesIn(chapter) >= 0) idx.pagesIn(chapter) else if (l.complete && !alone) l.pageCount else -1
        val fraction = when {
            pages > 0 -> progress.fraction(chapter, page.toDouble() / pages)
            pages == 0 || (page == 0 && !alone) -> progress.fraction(chapter, 0.0)
            else -> progress.fraction(chapter, charsWithin(l.dom, first))
        }
        val dom = l.dom
        val links = if (dom == null || l.pageCount == 0) FloatArray(0) else {
            val known = HashMap<Int, Boolean>()
            HitTest.rectsOf(l, live!!.words, layoutPage) { node -> known.getOrPut(node) { Links.linkOf(dom, node) > 0 } }
        }
        val entry = entryOf(l, chapter, layoutPage)
        // An entry begins on the page its first words are on, not one that starts inside its text.
        val opens = entry >= 0 && entryStart >= 0 && (if (entryStart == 0) page == 0 else startsOn(entryStart, first))
        val tops = rowTopsOf(l, layoutPage)
        val endsEntry = layoutPage + 1 < l.pageCount && nextEntryBetween(chapter, entry, entryLast, firstNodeOn(l, layoutPage + 1))
        // A file no contents entry starts in goes by its own heading, not by the entry of a file before it.
        val heading = if (entry >= 0 && entryStart < 0 && dom != null && (entryStarts[chapter]?.size ?: 0) == 0)
            headings.getOrPut(chapter) { headingIn(dom) } else ""
        return Page(chapter, page, pages, list, first, fraction, if (idx.complete) idx.pageNumber(chapter, page) else -1, idx.total, links, bottomOf(l, layoutPage),
            entry, opens, tops, if (opens) firstEntryOn(chapter, page, first) else -1, rowBottomsOf(l, layoutPage, tops.size), endsEntry, heading,
            if (layoutPage + 1 < l.pageCount) HitTest.firstPlace(l, chapter, layoutPage + 1) else null)
    }

    // Set by [entryOf], reading thread: where the entry it found starts (-1 for one of a chapter before), and the page's last node.
    internal var entryStart = -1
    internal var entryLast = -1

    /** [startsIn] by chapter: a chapter's tree is the same however it is laid out. Reading thread. */
    internal val entryStarts = HashMap<Int, IntArray>()
    private val headings = HashMap<Int, String>()

    /** How near a link a tap still counts as on it, in the page's px. */
    val linkReach: Float get() = LINK_REACH

    private fun build(at: Long): Page? = if (at < 0) null else build(layoutOf((at shr 32).toInt()), (at shr 32).toInt(), at.toInt())

    /** Hands over the page the reader is on, with its neighbors. */
    private fun show(r: Int) {
        shownFor = r
        var l = if (pagesToTurnInto(chapter) == 0 && chapter in unreadable) NOTHING else layoutOf(chapter)
        if (l.pageCount == 0) {
            // A chapter with nothing on its pages would show bare paper: the nearest page after it, else before.
            val to = neighbor(chapter, 0, 1).let { if (it >= 0) it else neighbor(chapter, 0, -1) }
            if (to >= 0) {
                chapter = (to shr 32).toInt()
                page = to.toInt()
                l = layoutOf(chapter)
            }
        }
        page = page.coerceIn(0, maxOf(0, l.pageCount - 1))
        place = if (l.pageCount > 0) HitTest.firstPlace(l, chapter, page) else Place(chapter, 0, 0)
        openingCfi = null
        openingFraction = -1.0
        if (r != request.get()) return
        val current = build(l, chapter, page)
        // A neighbor across a chapter's end costs a layout, so the page is handed over first and that neighbor follows.
        val before = if (page > 0) build(l, chapter, page - 1) else null
        val after = if (page + 1 < l.pageCount) build(l, chapter, page + 1) else null
        val waitBefore = before == null && linearBeyond(chapter, -1)
        val waitAfter = after == null && linearBeyond(chapter, 1)
        val line = landingTop(l, chapter, page)
        hand(r, before, current, after, before != null || waitBefore, after != null || waitAfter, line)
        if (!waitBefore && !waitAfter) return
        val b = before ?: build(neighbor(chapter, page, -1))
        val a = after ?: build(neighbor(chapter, page, 1))
        hand(r, b, current, a, b != null, a != null, line)
    }

    /** Hands pages over on the main thread; with a `line` above 0, the opening's saved line begins that far down `current`. */
    internal fun hand(r: Int, previous: Page?, current: Page, next: Page?, morePrevious: Boolean, moreNext: Boolean, line: Float = -1f) {
        work.main {
            if (r != request.get() || closed) return@main
            hasPrevious = morePrevious
            hasNext = moreNext
            listener.onPages(previous, current, next)
            if (line > 0f) listener.onLine(current, line)
        }
    }

    /** Starts making the page index of the chapters it lacks ([PageIndexer]) unless under way; with none lacking, it is complete. */
    private fun makeIndex() {
        val idx = index ?: return
        if (indexer != null) return
        val missing = (0 until book.chapterCount).filter { idx.pagesIn(it) < 0 }.toIntArray()
        if (missing.isEmpty()) { indexComplete(idx); return }
        pending = missing.size
        val run = PageIndexer(book, spec!!, text, pictureSizes, defaultFamily, hyphenator, work, missing) { chapter, starts -> if (!closed) safely { indexed(idx, chapter, starts) } }
        indexer = run
        run.start()
    }

    /** A chapter's page starts from the index's workers; dropped when the index they were made for is no longer in use. */
    private fun indexed(idx: PageIndex, chapter: Int, starts: IntArray?) {
        if (idx !== index || closed) return
        if (--pending == 0) indexer = null
        if (starts === PageIndexer.FAILED || starts === PageIndexer.TOO_LARGE) {
            // A turn passes over it too, without laying it out again, unless a layout of it is held already.
            if (layouts[chapter] == null) unreadable.add(chapter)
            passOver(chapter)
        }
        if (starts === PageIndexer.TOO_LARGE) { val bytes = book.chapterSize(chapter); work.main { if (!closed) listener.onChapterTooLarge(bytes) } }
        if (indexDone) return
        if (starts != null && idx.pagesIn(chapter) < 0) idx.set(chapter, starts)
        if (idx.complete) { indexComplete(idx); return }
        val known = idx.known
        val total = book.chapterCount
        work.main { if (!closed) listener.onIndexed(known, total) }
    }

    /** The index knows every chapter: saved the first time, and the pages shown again with their numbers. */
    private fun indexComplete(idx: PageIndex) {
        val fresh = !indexDone
        if (fresh) { made.put(INDEX, bookKey + "-" + spec!!.key, idx.write()); indexDone = true }
        val total = book.chapterCount
        work.main { if (!closed) listener.onIndexed(total, total) }
        if (fresh) show(shownFor)
    }

    companion object {
        /** The most hits a [search] hands over. */
        const val SEARCH_LIMIT = 1000

        private const val INDEX = "index"

        /** The layout of a chapter that cannot be laid out: no pages. */
        private val NOTHING = ChapterLayout()
        private const val KEPT = 4
        /** Chars held by the session's words past which, short of memory, they are let go (some 32 MB of advances). */
        private const val WORDS_LARGE = 8_000_000

        /** How far from a word a long press may land and still select it, and from a link a tap still take it, in px. */
        private const val WORD_REACH = 8f
        private const val LINK_REACH = 10f

        private val NO_RECTS = FloatArray(0)
    }
}
