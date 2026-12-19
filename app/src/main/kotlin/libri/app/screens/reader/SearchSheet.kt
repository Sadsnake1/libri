package libri.app.screens.reader

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import libri.app.kit.Label
import libri.app.kit.ListRow
import libri.app.kit.PressRow
import libri.app.kit.SearchField
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.lineHeightEm
import libri.app.shell.Sheet
import libri.engine.book.Reader
import libri.engine.book.SearchHit

/** What a search found, kept while the book is open, so the results are there again after a jump to one. */
class SearchState {
    var query = ""
    val hits = ArrayList<SearchHit>()
    /** How many finds the whole book has once the search is done; -1 while it runs or when it was stopped. */
    var total = -1
}

/** What the search sheet searches: a book of text or a PDF's pages. */
interface SearchHost {
    val searchState: SearchState
    /** Finds `query`, each find to `hit` as it comes (main thread), then how many the whole book has to `done`. */
    fun search(query: String, hit: (SearchHit) -> Unit, done: (Int) -> Unit)
    fun stopSearch()
    /** The line over a chapter's (or a page's) finds: the contents entry the find is in. */
    fun titleOf(hit: SearchHit): String
    /** Goes to a find, its words outlined on its page. */
    fun goToFound(hit: SearchHit)
    /** Whether the last search found nothing because the book's text could not be read (a PDF's fonts with no letters). */
    val textUnread: Boolean get() = false
}

private class TextSearch(private val screen: ReaderScreen) : SearchHost {
    override val searchState: SearchState get() = screen.searchState
    override fun search(query: String, hit: (SearchHit) -> Unit, done: (Int) -> Unit) = screen.search(query, hit, done)
    override fun stopSearch() = screen.stopSearch()
    override fun titleOf(hit: SearchHit): String = screen.titleOf(hit)
    override fun goToFound(hit: SearchHit) = screen.goToFound(hit.cfi)
}

/**
 * Search in the book: the finds under their chapters as they come, the found words in bold. The search stops when the
 * sheet closes; at most Reader.SEARCH_LIMIT finds are shown, their rows made a chunk at a time as the list scrolls.
 */
class SearchSheet(private val screen: SearchHost) : Sheet() {
    constructor(text: ReaderScreen) : this(TextSearch(text))

    private lateinit var field: SearchField
    private lateinit var status: Label
    private lateinit var rows: LinearLayout
    private var drawn = 0
    private var room = CHUNK
    private var lastChapter = -1
    private var lastEntry = -1
    private var running = false

    private val state: SearchState get() = screen.searchState

    override fun create(context: Context): View {
        val panel = SheetPanel(context, Strings.Reader.SEARCH_IN_BOOK, host.bottomInset())
        // Tall enough that the field stays clear of the keyboard, which is drawn over the window.
        panel.body.minimumHeight = (context.resources.displayMetrics.heightPixels * 0.72f).toInt()
        field = SearchField(context, Strings.Search.HINT)
        field.input.imeOptions = EditorInfo.IME_ACTION_SEARCH
        field.input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                field.leave()
                run(field.text.trim())
                true
            } else false
        }
        panel.body.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        status = Label(context, Tokens.SMALL, muted = true)
        panel.body.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Tokens.dp(context, Tokens.S4)
        })
        rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        panel.body.addView(rows, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // More rows as the list nears its end.
        (panel.body.parent as? ScrollView)?.setOnScrollChangeListener { v, _, y, _, _ ->
            val sv = v as ScrollView
            if (y + sv.height > rows.bottom - sv.height) more()
        }

        if (state.query.isNotEmpty()) {
            field.text = state.query
            field.input.setSelection(state.query.length)
            if (state.total < 0) run(state.query) else { drawSome(); sayCount() }
        } else {
            field.input.requestFocus()
            field.input.postDelayed({
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field.input, 0)
            }, 120)
        }
        return panel
    }

    override fun onClose() {
        if (running) {
            screen.stopSearch()
            running = false
        }
        field.leave()
    }

    private fun run(query: String) {
        state.query = query
        state.hits.clear()
        state.total = -1
        rows.removeAllViews()
        drawn = 0
        room = CHUNK
        lastChapter = -1
        lastEntry = -1
        if (query.isEmpty()) {
            screen.stopSearch()
            running = false
            status.text = ""
            return
        }
        running = true
        status.text = Strings.Search.SEARCHING
        screen.search(query, { hit ->
            state.hits += hit
            if (drawn < room) drawSome()
            status.text = Strings.Search.searching(state.hits.size)
        }) { total ->
            running = false
            state.total = total
            drawSome()
            sayCount()
        }
    }

    private fun sayCount() {
        val n = state.hits.size
        status.text = when {
            n == 0 -> if (screen.textUnread) Strings.Search.UNREAD else Strings.Search.NONE
            state.total > n || n >= Reader.SEARCH_LIMIT -> Strings.Search.capped(Reader.SEARCH_LIMIT)
            else -> Strings.Search.found(state.total.coerceAtLeast(n))
        }
    }

    private fun more() {
        if (drawn >= state.hits.size) return
        room = drawn + CHUNK
        drawSome()
    }

    /** The finds not drawn yet, up to the room there is: a chapter's name over its first. */
    private fun drawSome() {
        val c = rows.context
        while (drawn < state.hits.size && drawn < room) {
            val hit = state.hits[drawn++]
            // A new line where the find's chapter changes, or its entry within a file of many chapters.
            if (hit.chapter != lastChapter || hit.entry != lastEntry) {
                lastChapter = hit.chapter
                lastEntry = hit.entry
                rows.addView(Label(c, Tokens.SMALL, muted = true).oneLine().apply {
                    text = screen.titleOf(hit)
                    setPadding(0, Tokens.dp(c, Tokens.S5), 0, Tokens.dp(c, Tokens.S2))
                })
            }
            rows.addView(row(c, hit), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun row(c: Context, hit: SearchHit): View {
        val words = SpannableString(hit.excerpt)
        val a = hit.matchStart.coerceIn(0, words.length)
        val b = hit.matchEnd.coerceIn(a, words.length)
        if (b > a) words.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return PressRow(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Tokens.dp(c, ListRow.PAD), Tokens.dp(c, 10f), Tokens.dp(c, ListRow.PAD), Tokens.dp(c, 10f))
            addView(Label(c, Tokens.KEY_TEXT).apply {
                text = words
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                lineHeightEm(1.3f)
            })
            onTap {
                host.sheets.close()
                screen.goToFound(hit)
            }
        }
    }

    private companion object {
        const val CHUNK = 60
    }
}
