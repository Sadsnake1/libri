package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.widget.FrameLayout
import libri.app.kit.CountWell
import libri.app.kit.FootPill
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.libri
import libri.core.reader.StatusFont
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The reading view's bars, shown and hidden at once with no animation: the top row, the foot
 * pill with its page count, and a [strip] under Android's navigation that comes and goes with them.
 */
class ReaderBars(context: Context, private val actions: Actions) {
    interface Actions {
        fun back()
        fun bookmark()
        fun more(anchor: View)
        fun pageNumber()
        fun contents()
        fun text()
        fun dayNight()
        fun light()
    }

    private val well = CountWell(context).apply {
        spoken = { top, bottom -> if (bottom.isEmpty()) top else Strings.Reader.pages(top.toIntOrNull() ?: 0, bottom.toIntOrNull() ?: 0) }
        onTap { actions.pageNumber() }
    }
    private val contentsTool = tool(context, Icon.Lines, Strings.Reader.CONTENTS) { actions.contents() }.apply { cornerDp = 12f }
    private val textTool = tool(context, Icon.Text, Strings.Reader.TEXT) { actions.text() }
    private val dayNightTool = tool(context, Icon.DayNight, Strings.Reader.NIGHT) { actions.dayNight() }.apply { solid = true }
    private val lightTool = tool(context, Icon.Sun, Strings.Reader.BRIGHTNESS) { actions.light() }

    /** Clickable, so a tap on it is not a tap on the page. */
    val top: TopRow = TopRow(context, Tokens.TOP_ROW).apply {
        isClickable = true
        back(Strings.Reader.BACK) { actions.back() }
        // The chapter a size smaller than other screens' lines: a book's own heading runs long.
        underSize = Tokens.TINY
        title("")
    }
    private val bookmarkKey: Key = top.action(Icon.Bookmark, Strings.Reader.BOOKMARK) { actions.bookmark() }
    private val moreKey: Key = top.action(Icon.More, Strings.Reader.MORE) { actions.more(moreKeyView()) }

    private fun moreKeyView(): View = moreKey

    val bottom: FootPill = FootPill(context).apply {
        tools(listOf(contentsTool, textTool, dayNightTool, lightTool), well)
        frame = true
    }

    /** The mini player, in the foot pill's place while listening in the book. */
    val listen = ListenBar(context)
    var listening = false
        set(value) { field = value; show(shown) }

    /** Under Android's navigation while the bars are up, in the foot frame's color. */
    val strip: View = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    private var title = ""
    private var chapter = ""

    init {
        show(false)
    }

    var shown = false
        private set

    fun show(on: Boolean) {
        shown = on
        val v = if (on) View.VISIBLE else View.GONE
        top.visibility = v
        bottom.visibility = if (on && !listening) View.VISIBLE else View.GONE
        // Hidden while reading, so Android's buttons, shown for a moment, stand on the paper.
        strip.visibility = v
        listen.pill.visibility = if (on && listening) View.VISIBLE else View.GONE
    }

    private var stripHeight = 0

    /** From the pill's top down through Android's navigation, in px. */
    val footHeight: Int get() = stripHeight + if (listening) listen.pill.covers else bottom.covers

    fun insets(topInset: Int, bottomInset: Int, left: Int, right: Int) {
        stripHeight = bottomInset
        top.inset(topInset, left, right)
        // Clear at the sides too: in landscape the phone's keys stand at a side.
        (bottom.layoutParams as? FrameLayout.LayoutParams)?.let { it.bottomMargin = bottomInset; it.leftMargin = left; it.rightMargin = right; bottom.layoutParams = it }
        (listen.pill.layoutParams as? FrameLayout.LayoutParams)?.let { it.bottomMargin = bottomInset; it.leftMargin = left; it.rightMargin = right; listen.pill.layoutParams = it }
        (strip.layoutParams as? FrameLayout.LayoutParams)?.let { it.height = bottomInset; strip.layoutParams = it }
    }

    fun title(words: String) {
        title = words
        top.title(title, chapter)
    }

    fun chapter(words: String) {
        chapter = words
        top.title(title, chapter)
    }

    /** `number` from 0; the percent while the pages are being counted (number -1). */
    fun page(number: Int, of: Int, fraction: Double) = preview(if (number >= 0) number + 1 else null, of, fraction)

    /** `page` from 1, or null for the percent. */
    fun preview(page: Int?, of: Int, fraction: Double) {
        if (page != null && of > 0) {
            well.top = page.toString()
            well.bottom = of.toString()
        } else {
            well.top = percent(fraction)
            well.bottom = ""
        }
    }

    fun bookmarked(on: Boolean) {
        if (bookmarkKey.solid == on) return
        bookmarkKey.solid = on
        bookmarkKey.accent = on
        bookmarkKey.contentDescription = if (on) Strings.Reader.REMOVE_BOOKMARK else Strings.Reader.BOOKMARK
    }

    /** For a PDF or a comic: View in place of Text (`text()` opens it). */
    fun forPictures() {
        textTool.icon = Icon.Navigation
        textTool.contentDescription = Strings.Paged.VIEW
    }

    /** The key's name says where a tap goes. */
    fun night(isNight: Boolean) { dayNightTool.contentDescription = if (isNight) Strings.Reader.DAY else Strings.Reader.NIGHT }

    fun nightLight(on: Boolean) { lightTool.icon = if (on) Icon.Sleep else Icon.Sun }

    /** The page's paper, drawn under the bars' boxes when the style says (Style.pageBoxes). */
    fun paper(draw: ((Canvas, View) -> Unit)?) {
        top.paper = draw
        bottom.paper = draw
        listen.pill.paper = draw
    }

    fun paperChanged() {
        if (!shown) return
        top.invalidate()
        bottom.invalidate()
        listen.pill.invalidate()
    }

    fun repaint() {
        val p = top.context.libri.palette
        // The e-ink look: a boxed top bar, and bars floating on the paper with no frame behind them.
        val st = Style.of(p.dark)
        val ground = if (st.floatingBars) Color.TRANSPARENT else p.surface
        top.setBackgroundColor(ground)
        strip.setBackgroundColor(ground)
        top.boxed = st.boxedTop
        bottom.frame = !st.floatingBars
        bottom.bare = st.floatingBars
        listen.pill.frame = !st.floatingBars
        listen.pill.bare = st.floatingBars
        top.paint()
        bottom.paint()
        listen.pill.paint()
    }

    private fun percent(fraction: Double): String = "${(fraction.coerceIn(0.0, 1.0) * 100).roundToInt()}%"

    private fun tool(context: Context, icon: Icon, name: String, act: () -> Unit): Key =
        Key(context, icon, name, Tokens.KEY_PILL).apply { onTap(act) }
}

/**
 * The line of small facts (clock, battery, chapter, page, time left) along the page's top or bottom edge while reading:
 * left, middle and right pieces, as high as its words need ([band]). On a bookmarked page a small bookmark stands beside
 * one piece ([bookmarkAt]).
 */
class StatusLine(context: Context) : View(context) {
    private var items = listOf("", "", "")
    private var color = 0
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)

    /** The line stands in the phone's status bar band (the phone's own hidden while reading), clear of the cutout. */
    var phoneStrip: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun set(items: List<String>, color: Int) {
        if (items == this.items && color == this.color) return
        this.items = items
        this.color = color
        invalidate()
    }

    /**
     * The piece (0 left, 1 middle, 2 right) the bookmark stands beside on its inner side, or at the line's end when that
     * piece is empty; -1 for none.
     */
    var bookmarkAt: Int = -1
        set(value) { if (field != value) { field = value; invalidate() } }
    private var mark: Drawable? = null
    private var markColor = 0
    private var markSize = 0

    /** Beside a piece at `x`, `w` wide (0: the piece is empty), its middle at `cy`. */
    private fun drawMark(canvas: Canvas, piece: Int, x: Float, w: Float, cy: Float, side: Float, right: Float) {
        // The icon's box as high as the words: the bookmark in it about a capital's height.
        val size = words.textSize.roundToInt().coerceAtLeast(1)
        val m = mark?.takeIf { markColor == color && markSize == size }
            ?: Icon.Bookmark.drawable(context, color, size / resources.displayMetrics.density, solid = true).also { mark = it; markColor = color; markSize = size }
        m.setBounds(0, 0, size, size)
        // The box has air either side of the shape; a little more to the words.
        val gap = Tokens.dpf(context, 1f)
        val left = when {
            w <= 0f -> if (piece == 0) side - size * 0.2f else right - size * 0.8f
            piece == 0 -> x + w + gap
            else -> x - gap - size
        }
        canvas.save()
        canvas.translate(left, cy - size / 2f)
        m.draw(canvas)
        canvas.restore()
    }

    /** Keep the progress bar's room whether it is drawn or not, so the text area keeps its height when it is switched. */
    var barRoom: Boolean = false
        set(value) { if (field != value) { field = value; requestLayout(); invalidate() } }

    /** 0 to 1, drawn as a thin bar under the words; below 0 for none. */
    var progress: Float = -1f
        set(value) { if (field != value) { field = value; invalidate() } }

    /** `font` a StatusFont; `size` in sp. */
    fun font(font: String, size: Double, weight: Double, face: Typeface?) {
        // A loaded font comes as `face`; till then, and for Libri's own, the interface's.
        val base = face ?: when (font) {
            StatusFont.SYSTEM -> Typeface.DEFAULT
            StatusFont.LITERATA -> context.libri.type.serif()
            else -> context.libri.type.ui()
        }
        // At its weight: a variable font along its axis, a font of fixed weights by the nearest one (drawn heavier past it).
        val w = weight.toInt().coerceIn(1, 1000)
        words.typeface = Typeface.create(base, w, false)
        words.fontVariationSettings = "'wght' $w"
        words.textSize = Tokens.sp(context, size.toFloat())
        words.fontFeatureSettings = "'tnum'"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec)
            else band(context, words.textSize, barRoom || progress >= 0f)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    override fun onDraw(canvas: Canvas) {
        if (phoneStrip) { drawStrip(canvas); return }
        words.color = color
        val side = Tokens.dpf(context, Tokens.S6) + paddingLeft
        val right = width - Tokens.dpf(context, Tokens.S6) - paddingRight
        // The capitals centered in the room over the progress bar's.
        val over = height - if (barRoom || progress >= 0f) Tokens.dpf(context, BAR_ROOM) else 0f
        val baseline = (over + words.textSize * CAPS) / 2f
        val room = (right - side) / 3f
        for (i in 0..2) {
            val text = items.getOrNull(i) ?: ""
            if (text.isEmpty()) {
                if (i == bookmarkAt) drawMark(canvas, i, 0f, 0f, baseline - words.textSize * CAPS / 2f, side, right)
                continue
            }
            val fitted = TextUtils.ellipsize(text, words, if (i == 1) room else room * 1.4f, TextUtils.TruncateAt.END).toString()
            val w = words.measureText(fitted)
            val x = when (i) { 0 -> side; 1 -> (width - w) / 2f; else -> right - w }
            canvas.drawText(fitted, x, baseline, words)
            if (i == bookmarkAt) drawMark(canvas, i, x, w, baseline - words.textSize * CAPS / 2f, side, right)
        }
        // A faint track, the part read over it.
        if (progress >= 0f) {
            val h = Tokens.dpf(context, BAR)
            val y = height - Tokens.dpf(context, BAR + UNDER_BAR)
            val r = h / 2 * Style.of(context.libri.palette.dark).corners
            bar.color = (color and 0xFFFFFF) or (0x33 shl 24)
            canvas.drawRoundRect(side, y, right, y + h, r, r, bar)
            bar.color = color
            canvas.drawRoundRect(side, y, side + (right - side) * progress.coerceIn(0f, 1f), y + h, r, r, bar)
        }
    }

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stripMetrics = Paint.FontMetrics()

    /** In the phone's status bar band: a piece a cutout would cover moves clear of it, or (the middle) is left out. */
    private fun drawStrip(canvas: Canvas) {
        words.color = color
        val side = Tokens.dpf(context, STRIP_SIDE) + paddingLeft
        val right = width - Tokens.dpf(context, STRIP_SIDE) - paddingRight
        val fm = stripMetrics.also { words.getFontMetrics(it) }
        val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
        val cuts = cutouts()
        val gap = Tokens.dpf(context, 6f)
        for (i in 0..2) {
            val text = items.getOrNull(i) ?: ""
            if (text.isEmpty()) {
                if (i == bookmarkAt) drawMark(canvas, i, 0f, 0f, height / 2f, side, right)
                continue
            }
            val w = words.measureText(text)
            var x = when (i) { 0 -> side; 1 -> (width - w) / 2f; else -> right - w }
            for (c in cuts) {
                if (x < c.right && x + w > c.left && c.top < height) {
                    when (i) {
                        0 -> x = c.right + gap
                        2 -> x = c.left - gap - w
                        else -> x = Float.NaN
                    }
                }
            }
            if (x.isNaN()) continue
            canvas.drawText(text, x, baseline, words)
            if (i == bookmarkAt) drawMark(canvas, i, x, w, height / 2f, side, right)
        }
    }

    /** In this view's coordinates. */
    private fun cutouts(): List<RectF> {
        val cut = rootWindowInsets?.displayCutout ?: return emptyList()
        val at = IntArray(2)
        getLocationInWindow(at)
        return cut.boundingRects.map { r -> RectF((r.left - at[0]).toFloat(), (r.top - at[1]).toFloat(), (r.right - at[0]).toFloat(), (r.bottom - at[1]).toFloat()) }
    }

    companion object {
        /** The phone's status bar's side inset, in dp. */
        const val STRIP_SIDE = 22f
        /** A capital's height, in em (near enough for the fonts the line takes). */
        private const val CAPS = 0.7f
        /** Room over and under the capitals, in dp: enough for descenders. */
        private const val PAD = 4f
        /** The progress bar's thickness and the room under it, in dp: clear of the screen's round corners. */
        private const val BAR = 2f
        private const val UNDER_BAR = 6f
        private const val BAR_ROOM = BAR + UNDER_BAR

        /** The line's height in px for words `textSize` px high: the capitals with [PAD] over and under, and the bar's room. */
        fun band(context: Context, textSize: Float, bar: Boolean): Int =
            ceil(textSize * CAPS + Tokens.dpf(context, 2 * PAD + if (bar) BAR_ROOM else 0f)).toInt()
    }
}
