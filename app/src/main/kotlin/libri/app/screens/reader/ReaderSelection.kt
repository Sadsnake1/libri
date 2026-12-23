package libri.app.screens.reader

import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.page.SelectionLayer
import libri.app.platform.HttpFetch
import libri.app.screens.stats.QuoteShare
import libri.app.screens.sync.ReadAndListen
import libri.app.shell.App
import libri.core.model.Highlight
import libri.core.reader.STILL_SELECTION_MS
import libri.core.reader.drawSelectionNow
import libri.core.reader.wordsIn
import libri.engine.book.Footnote
import libri.engine.book.Page
import libri.engine.book.Reader
import libri.app.page.TextPages
import libri.app.shared.Lookup
import libri.engine.book.Selection
import libri.engine.place.Place
import java.net.URLEncoder

/**
 * Words selected on the page: a long press selects a word, the layer shows it with two handles, and the popup stands by
 * it. Dragging a handle asks the engine one question at a time (the latest point waits while one is out, the ones
 * between are dropped), so the handle keeps up with the finger.
 *
 * Every x and y the engine is given is in CSS px from the page's text area. Main thread.
 */
class ReaderSelection internal constructor(private val screen: ReaderScreen, private val app: App, private val root: FrameLayout,
    private val asks: Asks) : SelectionLayer.Listener {
    /** What the selection asks of its screen and nothing else does. */
    internal interface Asks {
        val reader: Reader?
        val pages: TextPages?
        val shownPage: Page?
        fun pageUnder(y: Float): ReaderScreen.PageOnScreen?
        fun topOf(p: Page): Float?
        /** The room kept clear at the top and the foot, in px. */
        fun safeInsets(): IntArray
        fun define(word: String)
        fun followLink(href: String)
    }

    val layer = SelectionLayer(root.context, this)

    private var sel: Selection? = null
    /** The page the selection began on (with scrolled text, maybe not the shown one). */
    private var selPage: Page? = null
    /** The end that stays while a handle is dragged; null between drags. */
    private var anchor: Place? = null
    private var asking = false
    /** The finger's latest point (page px) while a question is out. */
    private var waiting: FloatArray? = null
    private var settling = false
    private var bar: SelectionBar? = null
    /** The highlight the popup is for, when it is for one. */
    private var barHighlight: Highlight? = null
    private var note: FootnoteCard? = null
    /** Raised by every tap and every end, so a late answer to an earlier tap does nothing. */
    private var tapRun = 0

    /** Something of the selection is shown: the words, the popup or a note. */
    val active: Boolean get() = sel != null || bar != null || note != null

    // ---- selecting ----

    fun longPress(x: Float, y: Float) {
        end()
        val r = asks.reader ?: return
        val at = asks.pageUnder(y) ?: return
        val p = toPage(x, y, at.top) ?: return
        val run = tapRun
        r.selectWord(at.page, p[0], p[1]) { s ->
            if (s == null || run != tapRun) return@selectWord
            sel = s
            selPage = at.page
            val tp = asks.pages
            if (tp != null) reframe(tp.left, tp.top + tp.scrolled, tp.scale)
            layer.show(s.rects)
            openBar(s.text, null)
        }
    }

    /** Frames the words' layer over the selection's page (`shownTop`: the shown page's top). */
    fun reframe(left: Float, shownTop: Float, scale: Float) {
        layer.frame(left, selPage?.let { asks.topOf(it) } ?: shownTop, scale)
    }

    override fun onHandle(start: Boolean, x: Float, y: Float) {
        val s = sel ?: return
        bar?.stepAside(true)
        if (anchor == null) {
            anchor = if (start) s.to else s.from
            // With E-ink on the drag's start counts as the words' last drawing (the popup steps aside in its paint).
            if (Tokens.still) { drawnAt = SystemClock.uptimeMillis(); drawnWords = wordsIn(s.text) }
        }
        val top = selPage?.let { asks.topOf(it) } ?: return
        val p = toPage(x, y, top) ?: return
        if (asking) { waiting = p; return }
        ask(p)
    }

    private fun ask(p: FloatArray) {
        val r = asks.reader ?: return
        val from = anchor ?: return
        val on = selPage ?: return
        asking = true
        r.selectBetween(on, from, p[0], p[1]) { s ->
            asking = false
            // Nothing between the two ends: the selection shown stays as it is.
            if (s != null && sel != null) {
                sel = s
                if (Tokens.still) drawWhenDue(s) else layer.show(s.rects)
            }
            val next = waiting
            waiting = null
            if (next != null && anchor != null && sel != null) ask(next)
            else if (settling) settled()
        }
    }

    /** With E-ink on: when the words were last drawn while a handle moved, and how many they were then. */
    private var drawnAt = 0L
    private var drawnWords = 0

    /**
     * With E-ink on, an answer while a handle moves is drawn only as drawSelectionNow says: when the word under the
     * finger has changed, and no sooner than STILL_SELECTION_MS after the last drawing. A word changed too soon is drawn
     * when its time comes; the lift draws the last answer whatever came of the others.
     */
    private fun drawWhenDue(s: Selection) {
        val now = SystemClock.uptimeMillis()
        val words = wordsIn(s.text)
        if (drawSelectionNow(drawnAt, now, words != drawnWords)) {
            root.removeCallbacks(drawDue)
            layer.show(s.rects)
            drawnAt = now
            drawnWords = words
        } else if (words != drawnWords) {
            root.removeCallbacks(drawDue)
            root.postDelayed(drawDue, drawnAt + STILL_SELECTION_MS - now)
        }
    }

    /** The newest answer, when its time comes, while the handle is still held. */
    private val drawDue = Runnable { val s = sel; if (s != null && anchor != null && !settling) drawWhenDue(s) }

    override fun onSettled() {
        settling = true
        if (!asking) settled()
    }

    /** The handle let go and the last question answered: the popup comes back by the new words. */
    private fun settled() {
        settling = false
        anchor = null
        val s = sel ?: return
        // With E-ink on the layer drew nothing as the handle was let go: the words once more, exactly, before the popup
        // is placed by them.
        if (Tokens.still) { root.removeCallbacks(drawDue); layer.show(s.rects) }
        val b = bar
        if (b == null || b.isClosed) { openBar(s.text, null); return }
        b.stepAside(false)
        b.update(s.text)
        b.anchor(wordsOfSelection() ?: return)
    }

    /** Everything shown goes: the words, the popup and a note. */
    fun end() {
        tapRun++
        sel = null
        selPage = null
        anchor = null
        waiting = null
        settling = false
        layer.clear()
        bar?.close(false)
        bar = null
        barHighlight = null
        note?.close()
        note = null
    }

    /** Back: closes what is shown; false when nothing was. */
    fun back(): Boolean {
        if (!active) return false
        end()
        return true
    }

    // ---- the popup ----

    private fun openBar(text: String, highlight: Highlight?) {
        bar?.close(false)
        screen.hideBars()
        val words = if (highlight == null) wordsOfSelection() else null
        val b = SelectionBar(root.context, text, highlight?.color, SelectionBar.Options(
            onCopy = { words -> TranslatePanel.copyText(root.context, words).also { if (!it) screen.host.toast(Strings.Marks.NOT_COPIED) } },
            onSearch = { words -> searchWeb(words) },
            onShare = { share(highlight) },
            onHighlight = { color -> if (highlight == null) highlightSelection(color) else recolor(color) },
            onRemove = { barHighlight?.let { screen.marks.removeHighlight(it.id) } },
            onDefine = { word -> asks.define(word) },
            lookup = if (app.settings.lookUpWords) Dictionaries.lookup(app) else null,
            language = screen.bookLanguage,
            translator = screen.translator,
            onClose = { dismissed ->
                bar = null
                barHighlight = null
                // Back, a color or Listen ends the selection with the popup; a button that opened something else leaves it.
                if (dismissed && highlight == null) {
                    sel = null
                    layer.clear()
                }
            },
            safe = { asks.safeInsets() },
            paper = screen.paperUnder,
            // The paired audiobook from the sentence the selection begins in.
            onListen = if (screen.paired) { { listenFrom(highlight) } } else null,
        ))
        bar = b
        barHighlight = highlight
        root.addView(b, b.params())
        if (words != null) b.anchor(words)
        b.start()
    }

    /** The popup for a highlight, by its words on the page. */
    fun openHighlight(highlight: Highlight, box: FloatArray) {
        end()
        openBar(highlight.text, highlight)
        bar?.anchor(SelectionBar.Words(box[0], box[1], box[2], box[3], 0f, 0f))
    }

    private fun highlightSelection(color: String) {
        val s = sel ?: return
        val page = selPage ?: asks.shownPage ?: return
        val box = layer.wordsBox()
        screen.marks.addHighlight(s.cfi, SelectionBar.oneLine(s.text), color, screen.titleOf(page), page.fraction) { made ->
            // Not saved: ReaderMarks has said so.
            if (made == null) return@addHighlight
            // Then the new highlight's own popup: another color changes it, its own removes it.
            if (box != null && !active) openHighlight(made, box)
        }
    }

    /** The voice from the first of the words selected, or of a highlight's. */
    private fun listenFrom(highlight: Highlight?) {
        val r = screen.reader ?: return
        if (highlight == null) { sel?.from?.let { screen.listening.sending(); ReadAndListen.listen(screen, it) }; return }
        screen.listening.sending()
        r.placeOfCfi(highlight.cfi) { place -> if (place != null) ReadAndListen.listen(screen, place) else screen.listening.unsent() }
    }

    private fun recolor(color: String) {
        val h = barHighlight ?: return
        screen.marks.recolor(h, color) { made -> if (made != null && barHighlight?.id == made.id) barHighlight = made }
    }

    private fun searchWeb(words: String) {
        if (!screen.openLink("https://www.google.com/search?q=" + URLEncoder.encode(words, "UTF-8"))) screen.host.toast(Strings.Marks.LINK_NOT_OPENED)
    }

    /** The words with their paragraph breaks, as a picture with the book they are from. */
    private fun share(highlight: Highlight?) {
        val words = highlight?.text ?: sel?.text?.lines()?.map { SelectionBar.oneLine(it) }?.filter { it.isNotEmpty() }?.joinToString("\n") ?: return
        val book = screen.book
        QuoteShare.open(screen.host, words, book.title, book.author)
    }

    /** Where the selected words are on the screen, past the handles under them (or over them, on the page's last lines). */
    private fun wordsOfSelection(): SelectionBar.Words? {
        val b = layer.wordsBox() ?: return null
        val reach = layer.handleRoom()
        val flipped = layer.handlesOver(b[3])
        return SelectionBar.Words(b[0], b[1], b[2], b[3], if (flipped) 0f else reach, if (flipped) reach else 0f)
    }

    // ---- taps: notes and links ----

    /**
     * A tap with nothing selected: a note's mark shows its note, a link is followed, anything else is `otherwise`. A tap
     * away from every link is `otherwise` at once; one on a link asks both questions together, so the answer takes one trip.
     */
    fun tap(x: Float, y: Float, otherwise: () -> Unit) {
        val r = asks.reader
        val at = asks.pageUnder(y)
        val p = if (at != null) toPage(x, y, at.top) else null
        if (r == null || at == null || p == null) { otherwise(); return }
        if (!near(at.page.links, p[0], p[1], r.linkReach)) { otherwise(); return }
        val run = ++tapRun
        var found: Footnote? = null
        r.footnoteAt(at.page, p[0], p[1]) { found = it }
        r.linkAt(at.page, p[0], p[1]) { href ->
            if (run != tapRun) return@linkAt
            val n = found
            when {
                n != null -> showNote(n, x, y)
                href != null -> asks.followLink(href)
                else -> otherwise()
            }
        }
    }

    private fun showNote(n: Footnote, x: Float, y: Float) {
        screen.hideBars()
        val reach = Tokens.dpf(root.context, 12f)
        val card = FootnoteCard(root.context, n, floatArrayOf(x - reach, y - reach, x + reach, y + reach), { asks.safeInsets() }, { href ->
            asks.followLink(href)
        }) { note = null }
        note = card
        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Whether (x, y) is within `reach` of one of the rectangles (four numbers each). */
    private fun near(rects: FloatArray, x: Float, y: Float, reach: Float): Boolean {
        var i = 0
        while (i + 3 < rects.size) {
            if (x >= rects[i] - reach && x <= rects[i + 2] + reach && y >= rects[i + 1] - reach && y <= rects[i + 3] + reach) return true
            i += 4
        }
        return false
    }

    /** A point of the view in a page's px, the page's text area's top standing at `top` in the view. */
    private fun toPage(x: Float, y: Float, top: Float): FloatArray? {
        val tp = asks.pages ?: return null
        return floatArrayOf((x - tp.left) / tp.scale, (y - top) / tp.scale)
    }

    /** One dictionary look-up for the app, so the last answers are kept from book to book. */
    object Dictionaries {
        private var made: Lookup? = null

        fun lookup(app: App): Lookup = made ?: Lookup(app.threads, HttpFetch) { app.settings.dictLanguage }.also { made = it }
    }
}
