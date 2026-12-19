package libri.app.screens.stats

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.RectF
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.max
import libri.app.kit.BookRow
import libri.app.kit.FootPill
import libri.app.kit.Segments
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.libri
import libri.app.shell.App
import libri.app.shell.Screen
import libri.core.stats.BOARDS
import libri.core.stats.BoardKind
import libri.core.stats.FinishedItem
import libri.core.stats.PeriodRange
import libri.core.stats.SharedRecords
import libri.core.stats.boardsOffered
import libri.core.stats.finishedItems
import libri.core.stats.inRange
import libri.core.stats.itemsForKeys
import libri.core.stats.only
import libri.core.stats.periodRange
import libri.core.stats.periodTitle
import libri.core.stats.stillShared
import libri.core.stats.titleSize

/**
 * The share screen: the picture, the boards that can be made from the books, the books' picker, Save and Share. Pictures
 * are drawn on a background thread, the old one staying up meanwhile; shown dark while the app is, always shared light.
 */
class ShareScreen(private val start: ShareStart) : Screen() {
    internal lateinit var app: App
        private set
    private lateinit var root: FrameLayout
    private lateinit var frame: OverlayFrame
    /** The status bar's height, for the Undo card under the top bar. */
    private var topInset = 0
    private lateinit var column: LinearLayout
    private lateinit var stage: FrameLayout
    private lateinit var picture: PictureView
    private lateinit var titleInput: EditText
    private lateinit var boardsRow: LinearLayout
    /** The boards' toggle bar and the boards it offers, kept so a pick slides rather than being made again. */
    private var boards: Segments? = null
    private var boardKinds: List<String> = emptyList()
    private lateinit var booksButton: RateBox
    private lateinit var under: FrameLayout
    private lateinit var unratedLine: RateBox
    private lateinit var pickedRow: LinearLayout
    private lateinit var bar: FootPill
    /** Upright, the room under the picture for its controls, for the picture's width (PictureView.roomBelow). */
    private var uprightRoom: ((Int) -> Int)? = null
    /** All but the picture: under it upright, beside it in landscape. */
    private lateinit var side: LinearLayout
    private lateinit var sideSpace: View
    /** Whether [arrange] laid the screen out in landscape; null before it ran. */
    private var wide: Boolean? = null
    private lateinit var saveButton: Key
    private lateinit var shareButton: Key
    private var full: FullView? = null
    private var cancelUndo: (() -> Unit)? = null
    private var cancelTitle: (() -> Unit)? = null
    private lateinit var prep: SharePrep

    private val range: PeriodRange = periodRange(start.period, start.offset, System.currentTimeMillis())
    internal var books: List<FinishedItem> = emptyList()
        private set
    private var single: FinishedItem? = null
    /** Those finished when the screen opened: one found unfinished later has gone back to the shelf. */
    private var finishedAtStart: Set<String> = emptySet()
    private val fromShelf = start.picked != null && !start.fromReviews
    internal val leftOut = LinkedHashSet<String>()
    /** Null: each board's own. */
    private var typedTitle: String? = null
    private var editingTitle = false
    internal var kind = BoardKind.WALL
        private set
    internal var loaded = false
        private set
    private var closed = false
    private var unratedNow: List<FinishedItem> = emptyList()

    private class Drawn(val bitmap: Bitmap, val hits: List<ShareBoards.CoverHit>, val titleLines: List<RectF>)

    /** The last four pictures drawn, by board and look, each with the stamp of what it was drawn from. */
    private val cache = object : LinkedHashMap<String, Pair<String, Drawn>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, Drawn>>?): Boolean = size > 4
    }
    private var drawRun = 0
    /** The picture shown, and the one Share and Save send. */
    private var shown: Drawn? = null
    private var shared: Bitmap? = null

    internal val onPicture: List<FinishedItem> get() = books.filter { it.key !in leftOut }

    /** The one book it is for, as its record is now, while it is on the picture. */
    private fun singleOnPicture(): FinishedItem? {
        val s = single ?: return null
        if (s.key in leftOut) return null
        return books.firstOrNull { it.key == s.key } ?: s
    }

    private fun offered(): List<String> = boardsOffered(onPicture.map { it.stars }, range.period, fromShelf)
    private val pictureAsks = object : PictureView.Asks {
        override fun titleFor(board: String) = this@ShareScreen.titleFor(board)
        override fun placeTitle() = this@ShareScreen.placeTitle()
        override fun startTitle() = this@ShareScreen.startTitle()
        override fun pickCover(item: FinishedItem) = this@ShareScreen.pickCover(item)
        override fun clearPick() = this@ShareScreen.clearPick()
        override fun takeOff(item: FinishedItem) = this@ShareScreen.takeOff(item)
        override fun showBoardBeside(way: Int) = this@ShareScreen.showBoardBeside(way)
        override fun showFull() = this@ShareScreen.showFull()
    }

    private fun titleFor(board: String): String = if (board == BoardKind.ONE) oneShown()?.title.orEmpty() else typedTitle ?: periodTitle(range)

    /** The book One book shows, as ShareBoards picks it. */
    internal fun oneShown(): FinishedItem? = singleOnPicture() ?: onPicture.maxByOrNull { it.finishedOn }

    internal fun showOne(item: FinishedItem) {
        setOff(item, false)
        single = item
        redraw()
    }
    private fun boardName(board: String): String = BOARDS.firstOrNull { it.first == board }?.second ?: board
    private fun shownLook(): String = if (app.palette.dark) SharePictures.EBONY else SharePictures.IVORY

    override fun create(context: Context): View {
        app = context.libri
        prep = SharePrep(app, jpeg = true)
        // Unclipped, so the shadows of the keys in the bar at the foot are whole.
        root = FrameLayout(context).apply { clipChildren = false }
        frame = OverlayFrame(context, Strings.Share.TITLE) { host.screens.pop() }
        // No scrolling here: the picture takes the room the rest leaves.
        frame.removeView(frame.scroll)
        column = looseColumn(context)
        frame.addView(column, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        stage = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
        picture = PictureView(context, this, pictureAsks)
        stage.addView(picture, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        titleInput = titleField(context)
        stage.addView(titleInput, FrameLayout.LayoutParams(0, 0))
        column.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { bottomMargin = gap(context) })
        side = looseColumn(context)
        column.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        boardsRow = looseRow(context)
        side.addView(boardsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap(context) })

        // One line of room for either, so swapping them does not resize the picture.
        under = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
        unratedLine = RateBox(context, raised = true)
        unratedLine.onTap { rateAll(unratedNow) }
        pickedRow = looseRow(context).apply { visibility = View.GONE }
        under.addView(unratedLine, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)))
        under.addView(pickedRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)))
        side.addView(under, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)))
        sideSpace = View(context).apply { visibility = View.GONE }
        side.addView(sideSpace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // One bar at the foot, as the reader's: the books on the picture (the wide cell, with its word and count), Download,
        // Share, in that order.
        bar = FootPill(context)
        saveButton = Key(context, Icon.Download, Strings.Share.SAVE)
        saveButton.onTap { save() }
        booksButton = RateBox(context, star = false, raised = true).apply { text = Strings.Share.BOOKS }
        booksButton.onTap { host.sheets.show(BooksPicker(this, one = kind == BoardKind.ONE)) }
        shareButton = Key(context, Icon.Share, Strings.Share.SHARE)
        shareButton.onTap { sharePicture() }
        bar.tools(listOf(saveButton, shareButton), booksButton, at = 0)
        // Upright, the picture as tall as its width makes it, the controls straight under it, the room left over under
        // them.
        uprightRoom = { w ->
            side.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            side.measuredHeight + gap(context)
        }
        root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        enableSending(false)
        paint()
        load()
        return root
    }

    private fun gap(context: Context) = Tokens.dp(context, 10f)

    // ---------- Opening ----------

    private fun load() {
        app.threads.load({
            val shared = readShared(app)
            val picked = start.picked
            val (list, one) = if (!picked.isNullOrEmpty()) {
                picked to (if (picked.size == 1) picked[0] else null)
            } else {
                val all = FinishedParts.load(app)
                val inPeriod = only(inRange(all, range), start.include)
                val s = all.firstOrNull { it.key == start.one }
                (if (s != null && inPeriod.none { it.key == s.key }) listOf(s) + inPeriod else inPeriod) to s
            }
            Loaded(list, one, shared.finished)
        }) { l ->
            if (closed) return@load
            books = l.books
            single = l.single
            finishedAtStart = l.finished
            // The board used last when it is on offer; One book when there is one book to show.
            val oneFirst = start.one != null || (single != null && books.size == 1)
            kind = if (oneFirst) BoardKind.ONE else if (app.settings.shareBoard in offered()) app.settings.shareBoard else BoardKind.WALL
            loaded = true
            paintBoards()
            draw()
        }
    }

    private class Loaded(val books: List<FinishedItem>, val single: FinishedItem?, val finished: Set<String>)

    /** Every book and audiobook's item as its record is now, and which are finished. Database thread. */
    private fun readShared(app: App): SharedRecords {
        val all = app.library.booksForReviews()
        val audio = app.audiobooks.listForReviews()
        val keys = all.map { "book:${it.id}" } + audio.map { "audio:${it.id}" }
        return SharedRecords(itemsForKeys(all, audio, keys).associateBy { it.key }, finishedItems(all, audio).map { it.key }.toHashSet())
    }

    // ---------- Drawing ----------

    private fun stampOf(board: String): String =
        listOf(board, titleFor(board), leftOut.sorted(), books, single?.key).toString()

    /** The cached picture when nothing changed, else drawn now. Background thread. */
    private fun boardPicture(input: ShareBoards.Input, stamp: String): Drawn {
        val key = "${input.kind} ${input.look}"
        synchronized(cache) { cache[key]?.let { (s, d) -> if (s == stamp) return d } }
        val drawn = Drawn(ShareBoards.draw(app, input), input.hits, input.titleLines)
        synchronized(cache) { cache[key] = stamp to drawn }
        return drawn
    }

    private fun inputFor(board: String, look: String): ShareBoards.Input = ShareBoards.Input(
        kind = board, look = look, range = range, items = onPicture,
        one = if (board == BoardKind.ONE) singleOnPicture() else null,
        title = titleFor(board),
    )

    private fun draw() {
        if (!loaded || closed) return
        val run = ++drawRun
        clearPick()
        paintBooksButton()
        paintUnrated()
        if (onPicture.isEmpty()) {
            picture.show(null, emptyList(), emptyList())
            shown = null
            shared = null
            enableSending(false)
            placeTitle()
            return
        }
        val board = kind
        val stamp = stampOf(board)
        val look = shownLook()
        val shownInput = inputFor(board, look)
        val sharedInput = if (look == SharePictures.IVORY) null else inputFor(board, SharePictures.IVORY)
        val name = pictureName()
        app.threads.background {
            val drawn = try { boardPicture(shownInput, stamp) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            app.threads.main {
                if (run != drawRun || closed) return@main
                if (drawn == null) { host.toast(Strings.Stats.NOT_MADE); return@main }
                shown = drawn
                picture.show(drawn.bitmap, drawn.hits, drawn.titleLines)
                placeTitle()
            }
            if (drawn == null) return@background
            val light = if (sharedInput == null) drawn else try { boardPicture(sharedInput, stamp) } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            app.threads.main {
                if (run != drawRun || closed || light == null) return@main
                shared = light.bitmap
                enableSending(true)
                prep.prepare(light.bitmap, name)
            }
        }
    }

    internal fun redraw() = draw()

    private fun enableSending(on: Boolean) {
        shareButton.isEnabled = on
        saveButton.isEnabled = on
    }

    private fun pictureName(): String {
        val name = if (kind == BoardKind.ONE) (single?.title ?: "book") else "${boardName(kind)} ${titleFor(kind).ifEmpty { periodTitle(range) }}"
        val plain = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return "libri-${plain.ifEmpty { "picture" }}.jpg"
    }

    // ---------- The title, typed on the picture ----------

    private fun titleField(context: Context): EditText = EditText(context).apply {
        background = null
        setPadding(0, 0, 0, 0)
        includeFontPadding = false
        isSingleLine = true
        gravity = Gravity.CENTER_HORIZONTAL
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE
        filters = arrayOf(InputFilter.LengthFilter(60))
        contentDescription = Strings.Share.TITLE_FIELD
        hint = Strings.Share.ADD_TITLE
        typeface = context.libri.type.ui(600)
        visibility = View.GONE
        setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_DONE) { stopTitle(); true } else false }
        setOnFocusChangeListener { _, has -> if (!has && editingTitle) stopTitle() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!editingTitle) return
                typedTitle = s?.toString() ?: ""
                placeTitle()
                cancelTitle?.invoke()
                cancelTitle = app.threads.later(220) { redraw() }
            }
        })
    }

    /** The field over the title's place on the picture, in its size scaled with the preview; shown while typed. */
    private fun placeTitle() {
        val box = picture.box()
        if (box == null || !editingTitle) {
            titleInput.visibility = View.GONE
            return
        }
        val context = titleInput.context
        val scale = box.width() / ShareBoards.PAGE_W
        val text = titleInput.text.toString()
        val size = titleSize(text.ifEmpty { Strings.Share.ADD_TITLE }).toFloat() * scale
        val look = SharePictures.LOOKS.getValue(shownLook())
        titleInput.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        titleInput.setTextColor(look.fg)
        titleInput.setHintTextColor(look.muted)
        titleInput.setBackgroundColor(look.bg)
        val params = titleInput.layoutParams as FrameLayout.LayoutParams
        params.leftMargin = (box.left + ShareBoards.TITLE_X * scale).toInt()
        params.topMargin = (box.top + ShareBoards.TITLE_TOP * scale).toInt()
        params.width = (ShareBoards.TITLE_W * scale).toInt()
        params.height = max(size * 1.15f, Tokens.dpf(context, 30f)).toInt()
        titleInput.layoutParams = params
        titleInput.visibility = View.VISIBLE
    }

    private fun startTitle() {
        if (editingTitle || kind == BoardKind.ONE) return
        editingTitle = true
        picture.typing = true
        clearPick()
        titleInput.setText(titleFor(kind))
        titleInput.setSelection(titleInput.text.length)
        placeTitle()
        titleInput.requestFocus()
        titleInput.context.getSystemService(InputMethodManager::class.java)?.showSoftInput(titleInput, 0)
        boardsRow.visibility = View.GONE
    }

    private fun stopTitle() {
        if (!editingTitle) return
        editingTitle = false
        picture.typing = false
        titleInput.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(titleInput.windowToken, 0)
        titleInput.clearFocus()
        boardsRow.visibility = View.VISIBLE
        placeTitle()
        cancelTitle?.invoke()
        redraw()
    }

    // ---------- A cover picked on the picture ----------

    private fun pickCover(item: FinishedItem) {
        val context = pickedRow.context
        picture.picked = item.key
        pickedRow.removeAllViews()
        pickedRow.addView(Label(context, BookRow.TITLE, BookRow.TITLE_WEIGHT).apply { text = item.title }.oneLine(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val rate = WideKey(context, Strings.Share.RATE, chevron = false)
        rate.onTap { FinishedParts.rate(host, item) { reread() } }
        val off = WideKey(context, Strings.Share.TAKE_OFF, chevron = false).also { it.strong = true }
        off.onTap { takeOff(item) }
        val gap = Tokens.dp(context, Tokens.S3)
        pickedRow.addView(rate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Tokens.dp(context, Tokens.TOUCH)).apply { leftMargin = gap })
        pickedRow.addView(off, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Tokens.dp(context, Tokens.TOUCH)).apply { leftMargin = gap })
        pickedRow.visibility = View.VISIBLE
        unratedLine.visibility = View.GONE
    }

    private fun clearPick() {
        if (!this::picture.isInitialized) return
        picture.picked = null
        pickedRow.visibility = View.GONE
        paintUnrated()
    }

    /** A book off the picture, or back on it; Reviews is told too. */
    internal fun setOff(item: FinishedItem, off: Boolean) {
        if (off == item.key in leftOut) return
        if (off) {
            leftOut += item.key
            start.onTakeOff?.invoke(item.key)
        } else {
            leftOut -= item.key
            start.onPutBack?.invoke(item.key)
        }
    }

    private fun takeOff(item: FinishedItem) {
        setOff(item, true)
        redraw()
        cancelUndo?.invoke()
        cancelUndo = showUndoBar(root, Strings.Share.offPicture(item.title), topInset + Tokens.dp(root.context, Tokens.TOP_ROW + Tokens.S3)) {
            setOff(item, false)
            redraw()
        }
    }

    // ---------- The boards ----------

    private fun paintBoards() {
        val context = boardsRow.context
        val kinds = offered()
        if (kind !in kinds) kind = kinds.firstOrNull() ?: BoardKind.WALL
        val shown = boards
        if (shown != null && kinds == boardKinds) { shown.selected = kinds.indexOf(kind); return }
        // One toggle bar: the boards in one track, the chosen one pressed in, sliding to the one tapped.
        boardsRow.removeAllViews()
        boardKinds = kinds
        val track = Segments(context, kinds.map(::boardName)).apply { selected = kinds.indexOf(kind) }
        track.onPick { i -> boardKinds.getOrNull(i)?.let { showBoard(it) } }
        track.contentDescription = Strings.Share.BOARDS
        boards = track
        boardsRow.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** Another board; from a swipe, the picture comes in from the way it was swiped. */
    private fun showBoard(board: String, way: Int = 0) {
        if (board == kind) return
        kind = board
        app.saveSettings(app.settings.copy(shareBoard = board))
        paintBoards()
        if (way != 0) {
            picture.translationX = way * Tokens.dpf(picture.context, 28f)
            picture.alpha = 0.4f
            picture.animate().translationX(0f).alpha(1f).setDuration(Tokens.ms(130)).start()
        }
        redraw()
    }

    private fun showBoardBeside(way: Int) {
        val kinds = offered()
        val next = kinds.getOrNull(kinds.indexOf(kind) + way) ?: return
        showBoard(next, way)
    }

    // ---------- Books, and the books with no stars ----------

    private fun paintBooksButton() {
        val one = if (kind == BoardKind.ONE) oneShown() else null
        if (one != null) {
            booksButton.text = Strings.Share.bookIs(one.title)
            booksButton.trailing = ""
            booksButton.contentDescription = Strings.Share.bookIs(one.title)
            return
        }
        val n = onPicture.size
        booksButton.text = Strings.Share.BOOKS
        booksButton.trailing = n.toString()
        booksButton.contentDescription = Strings.Share.booksOn(n)
    }

    private fun paintUnrated() {
        unratedNow = onPicture.filter { it.stars == 0.0 }
        unratedLine.text = Strings.Reviews.rateWithout(unratedNow.size)
        unratedLine.visibility = if (unratedNow.isEmpty() || pickedRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun rateAll(items: List<FinishedItem>) {
        if (items.isEmpty()) return
        host.sheets.show(RateAllSheet(items) { reread() })
    }

    /** The books reread after a change, those gone from the set dropped; with none left the screen closes. */
    private fun reread() {
        app.threads.load({ readShared(app) }) { shared ->
            if (closed) return@load
            books = stillShared(books, finishedAtStart, shared)
            start.onChanged?.invoke()
            if (books.isEmpty()) {
                if (host.screens.top === this) host.screens.pop()
                return@load
            }
            paintBoards()
            draw()
        }
    }

    // ---------- Save and Share ----------

    private fun sharePicture() {
        val picture = shared ?: return
        enableSending(false)
        val h = host
        prep.get(picture, pictureName()) { made ->
            enableSending(shared != null)
            if (made == null) { h.toast(Strings.Share.NOT_SHARED); return@get }
            Sharing.send(h, made.uri, prep.type)
        }
    }

    private fun save() {
        val picture = shared ?: return
        val h = host
        prep.get(picture, pictureName()) { made ->
            if (made == null) { h.toast(Strings.Share.NOT_SAVED); return@get }
            app.platform.files.saveAs(made.file, made.name, prep.type) { ok -> if (ok) h.toast(Strings.Share.saved(made.name)) }
        }
    }

    // ---------- Full screen ----------

    private fun showFull() {
        val d = shown ?: return
        clearPick()
        val v = FullView(root.context, d.bitmap)
        v.setOnClickListener { closeFull() }
        root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        full = v
    }

    private fun closeFull() {
        full?.let { root.removeView(it) }
        full = null
    }

    // ---------- The screen's life ----------

    override fun onInsets(top: Int, bottom: Int, left: Int, right: Int) {
        val c = root.context
        topInset = top
        frame.insets(top, bottom, left, right)
        arrange(c.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        // The column's edges the bars' (Tokens.SIDE), as the other screens' cards.
        val pad = Tokens.dp(c, Tokens.SIDE)
        if (wide == true) {
            // The bar sits at the side column's foot; the frame's own padding holds the navigation bar.
            column.setPadding(pad + left, Tokens.dp(c, Tokens.S3), pad + right, Tokens.dp(c, Tokens.S3))
            bar.strip(0)
            bar.groundBelow = false
        } else {
            // The bar over Android's strip, as the reader's; the column ends above it.
            bar.strip(bottom)
            bar.groundBelow = true
            column.setPadding(pad + left, Tokens.dp(c, Tokens.S3), pad + right, bar.covers + Tokens.dp(c, Tokens.S3))
        }
    }

    /** In landscape two columns, the bar at the foot of the right one, so the picture is not shrunk to a thumbnail. */
    private fun arrange(landscape: Boolean) {
        if (wide == landscape) return
        wide = landscape
        val c = root.context
        column.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        // Upright the stage is as tall as the picture and the rest follows it; side by side it fills its half.
        picture.roomBelow = if (landscape) null else uprightRoom
        (stage.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (landscape) 0 else ViewGroup.LayoutParams.MATCH_PARENT
            height = if (landscape) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (landscape) 1f else 0f
            bottomMargin = if (landscape) 0 else gap(c)
            rightMargin = if (landscape) Tokens.dp(c, Tokens.S5) else 0
        }
        (side.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (landscape) 0 else ViewGroup.LayoutParams.MATCH_PARENT
            height = if (landscape) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
            weight = if (landscape) 1f else 0f
        }
        sideSpace.visibility = if (landscape) View.VISIBLE else View.GONE
        (bar.parent as? ViewGroup)?.removeView(bar)
        // Side by side, the bar's own room at its sides taken back, so its edges are the column's.
        if (landscape) side.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = -Tokens.dp(c, Tokens.PILL_SIDE)
            rightMargin = -Tokens.dp(c, Tokens.PILL_SIDE)
        })
        else root.addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        column.requestLayout()
    }

    override fun onPalette() = paint()

    private fun paint() {
        val p = app.palette
        frame.repaint()
        root.setBackgroundColor(p.surface)
        redrawViews(root)
        if (loaded) {
            paintBoards()
            draw()
        }
    }

    private fun redrawViews(v: View) {
        if (v is Label) v.paint()
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redrawViews(v.getChildAt(i))
    }

    override fun onBack(): Boolean {
        if (full != null) { closeFull(); return true }
        if (editingTitle) { stopTitle(); return true }
        if (picture.picked != null) { clearPick(); return true }
        return false
    }

    override fun onDestroy() {
        closed = true
        drawRun++
        cancelUndo?.invoke()
        cancelTitle?.invoke()
        prep.cancel()
        SharePictures.forgetCovers()
        synchronized(cache) { cache.clear() }
    }
}
