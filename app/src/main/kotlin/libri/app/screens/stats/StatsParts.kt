package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import java.util.Locale
import kotlin.math.abs
import libri.app.kit.Card
import libri.app.kit.HeadLink
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.PageScrollView
import libri.app.kit.Room
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.TopRow
import libri.app.kit.libri
import libri.app.kit.scrollToLines
import libri.app.kit.showScrollBar
import libri.app.kit.textPaint
import libri.core.stats.formatDuration

// ---------- The stars ----------

/** The rating star, the interface's and the share pictures', each on a 24-unit box. */
object Stars {
    const val FULL = "full"
    const val HALF = "half"
    const val EMPTY = "empty"
    const val OUTLINE = "outline"

    /** The interface's star: sharp, with mitered corners. */
    private val ui: Path = star(floatArrayOf(12f, 2.8f, 14.29f, 9.24f, 21.13f, 9.43f, 15.71f, 13.61f, 17.64f, 20.17f, 12f, 16.3f, 6.36f, 20.17f, 8.29f, 13.61f, 2.87f, 9.43f, 9.71f, 9.24f))

    /** The share pictures' star: five sharp points, straight edges. */
    val picture: Path =
        star(floatArrayOf(12f, 2.1f, 14.49f, 9.27f, 22.08f, 9.42f, 16.03f, 14.01f, 18.23f, 21.28f, 12f, 16.94f, 5.77f, 21.28f, 7.97f, 14.01f, 1.92f, 9.42f, 9.51f, 9.27f))

    private fun star(xy: FloatArray) = Path().apply {
        moveTo(xy[0], xy[1])
        var i = 2
        while (i < xy.size) { lineTo(xy[i], xy[i + 1]); i += 2 }
        close()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.MITER }

    /** A book's stars' size in a row (the Reviews tile and row), and the gap between two, in dp. */
    const val ROW = 14f
    const val ROW_GAP = 2f

    /** The outline of a star not given, in a row: the ink, faint. */
    fun pale(ink: Int): Int = (ink and 0x00FFFFFF) or (0x66 shl 24)

    /** Five stars from x, centered on cy, `gap` apart or each centered in a `cell`; returns the row's right edge. */
    fun row(canvas: Canvas, stars: Double, x: Float, cy: Float, size: Float, gap: Float, color: Int, empty: Int, cell: Float = 0f): Float {
        var at = x
        for (f in fills(stars)) {
            val sx = if (cell > 0f) at + (cell - size) / 2 else at
            when (f) {
                FULL -> draw(canvas, FULL, sx, cy - size / 2, size, color)
                HALF -> { draw(canvas, OUTLINE, sx, cy - size / 2, size, empty); draw(canvas, HALF, sx, cy - size / 2, size, color) }
                else -> draw(canvas, OUTLINE, sx, cy - size / 2, size, empty)
            }
            at += if (cell > 0f) cell else size + gap
        }
        return if (cell > 0f) at else at - gap
    }

    /** The fill of each of the five stars for a rating (halves too); all outlines for none. */
    fun fills(stars: Double): List<String> {
        if (stars <= 0) return List(5) { OUTLINE }
        return List(5) { i -> if (stars >= i + 1) FULL else if (stars >= i + 0.5) HALF else EMPTY }
    }

    /** One star in a box `size` px square at (x, y). The paint is shared, hence synchronized: any thread may draw. */
    fun draw(canvas: Canvas, fill: String, x: Float, y: Float, size: Float, color: Int) = synchronized(paint) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 24f, size / 24f)
        paint.color = color
        paint.strokeWidth = 1.5f
        if (fill == FULL) {
            // Filled out to the outline's outer edge, so a filled star is as big as an outlined one beside it.
            paint.style = Paint.Style.FILL_AND_STROKE
            canvas.drawPath(ui, paint)
        } else {
            paint.style = Paint.Style.STROKE
            canvas.drawPath(ui, paint)
            if (fill == HALF) {
                canvas.clipRect(0f, 0f, 12f, 24f)
                paint.style = Paint.Style.FILL
                canvas.drawPath(ui, paint)
            }
        }
        canvas.restore()
    }
}

// ---------- Cards ----------

/** A card of the Stats tab: a card whose head ends in its See link, the whole card a tap that opens its page. */
class StatsCard(context: Context, title: String, see: String, note: String = "", private val open: () -> Unit) : Card(context, title, note, rules = Rules.ALL) {
    /** The card over it in the same column whose height it takes, its part with a weight giving or taking the rest; null, its own. */
    var asTallAs: View? = null

    // The column measures its cards from the top, so the one over it has its height by now.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = asTallAs?.measuredHeight ?: 0
        super.onMeasure(widthMeasureSpec, if (h > 0) MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY) else heightMeasureSpec)
    }

    private var pressed = false
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        contentDescription = title
        end(HeadLink(context, see).apply { onTap(open) })
        isClickable = true
    }

    /** Whether a point is on the card's shape, not in the room round it kept for its shadow. */
    private fun onCard(x: Float, y: Float): Boolean = x >= room && x <= width - room && y >= room && y <= height - room

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!onCard(event.x, event.y)) return false
                pressed = true
                downX = event.x
                downY = event.y
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                depth = PRESSED_DEPTH
            }
            MotionEvent.ACTION_MOVE -> if (pressed && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) { pressed = false; depth = 1f }
            MotionEvent.ACTION_UP -> {
                val was = pressed
                pressed = false
                depth = 1f
                if (was) performClick()
            }
            MotionEvent.ACTION_CANCEL -> { pressed = false; depth = 1f }
        }
        return true
    }

    /** The card opens inside performClick, so TalkBack's double tap opens it too, not only a finger's tap. */
    override fun performClick(): Boolean {
        super.performClick()
        open()
        return true
    }

    private companion object {
        /** How far the card stays raised under the finger: it settles, it does not sink. */
        const val PRESSED_DEPTH = 0.45f
    }
}

/** A value (a figure, or a drawing of its own) over its word in small spaced capitals, centered; it stands in a [CellRow]. */
internal class CountCell(context: Context, value: View, word: String) : LinearLayout(context) {
    constructor(context: Context, count: Int, word: String) : this(context, listOf(counted(count) to true), word)

    /** A figure in parts, the numbers big (true) and the words between them small and gray: "12 min", "4 of 30". */
    constructor(context: Context, parts: List<Pair<String, Boolean>>, word: String) : this(context, figure(context, parts), word)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val pad = Tokens.dp(context, 10f)
        setPadding(Tokens.dp(context, 4f), pad, Tokens.dp(context, 4f), pad)
        addView(value)
        addView(smallCaps(context, word),
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
    }

    private fun smallCaps(context: Context, words: String): Label =
        Label(context, Tokens.TINY, 600, muted = true).apply { text = words.uppercase(); letterSpacing = 0.12f; gravity = Gravity.CENTER }.fitOneLine(0.6f)
}

/** A cell's figure: its numbers semi-bold, its words between them smaller, medium and gray. */
internal fun figure(context: Context, parts: List<Pair<String, Boolean>>): Label {
    val out = SpannableStringBuilder()
    val p = context.libri.palette
    for ((words, big) in parts) {
        if (out.isNotEmpty()) out.append(" ")
        val start = out.length
        out.append(words)
        if (big) continue
        out.setSpan(RelativeSizeSpan(Tokens.SMALL / Tokens.TITLE), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(ForegroundColorSpan(p.muted), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(TypefaceSpan(context.libri.type.ui(500)), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return Label(context, Tokens.TITLE, 600).apply { text = out; fontFeatureSettings = "'tnum'"; gravity = Gravity.CENTER }.fitOneLine()
}

/** A number with a filled star after it: an average of stars. */
internal class StarValue(context: Context, private val words: String) : View(context) {
    private val starDp = 15f
    private val text = textPaint(context, Tokens.TITLE, 600)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = text.measureText(words) + Tokens.dpf(context, 6f + starDp)
        setMeasuredDimension(w.toInt() + 1, (-text.fontMetrics.ascent + text.fontMetrics.descent).toInt())
    }
    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        text.color = p.ink
        val fm = text.fontMetrics
        val base = -fm.ascent
        canvas.drawText(words, 0f, base, text)
        val s = Tokens.dpf(context, starDp)
        Stars.draw(canvas, Stars.FULL, text.measureText(words) + Tokens.dpf(context, 6f), (height - s) / 2, s, p.ink)
    }
}

/** "13h 03", "42 min": the numbers as they are, the units half as big, in `unitColor` when one is given. */
fun timeWithUnits(ms: Long, unitColor: Int? = null): CharSequence {
    val out = SpannableStringBuilder()
    for (m in Regex("\\d+|\\D+").findAll(formatDuration(ms))) {
        val part = m.value
        if (part[0].isDigit()) out.append(part)
        else {
            val start = out.length
            out.append(" ").append(part.trim()).append(" ")
            out.setSpan(RelativeSizeSpan(0.5f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (unitColor != null) out.setSpan(ForegroundColorSpan(unitColor), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return out
}

/** A count with UK grouping: "1,204". */
fun counted(n: Int): String = String.format(Locale.UK, "%,d", n)

/** TalkBack reads this view as one line, `words` (a number or a chart in words), not its drawn parts one by one. */
internal fun <V : View> V.saidAs(words: String): V {
    contentDescription = words
    isScreenReaderFocusable = true
    if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    return this
}

// ---------- A screen over the app ----------

/** A whole screen over the app: the top row over the scrolling body, children unclipped so shadows show. */
class OverlayFrame(context: Context, title: String, back: () -> Unit) : LinearLayout(context) {
    val bar: TopRow = TopRow(context)
    /** The back key at the row's start (a close while a screen picks or selects). */
    val backKey: Key = bar.back(Strings.Stats.BACK, back)
    var title: String = title
        set(value) { field = value; bar.title(value, big = true) }
    val scroll: PageScrollView = PageScrollView(context).apply {
        showScrollBar(this)
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
    }
    val body: LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        bar.title(title, big = true)
        addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // With E-ink on, a page longer than the screen turns by the page, its foot under it.
        addView(scroll.foot(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The body cut at the row's line as it scrolls.
        scrollToLines(scroll, over = { bar.airUnder }, watch = listOf(bar))
        repaint()
    }

    /** Adds a part at the row's end, in the row itself, so keys side by side share one box. */
    fun end(v: View) {
        bar.item(v)
        bar.paint()
    }

    /** The system bars and cutout, in px; the list stops above the navigation buttons. */
    fun insets(top: Int, bottom: Int, left: Int, right: Int) {
        val c = context
        bar.inset(top, left, right)
        setPadding(0, 0, 0, bottom)
        body.setPadding(Tokens.dp(c, Tokens.SIDE) + left, Tokens.dp(c, Tokens.S4), Tokens.dp(c, Tokens.SIDE) + right, Tokens.dp(c, Tokens.S7))
    }

    /** The theme changed: every view takes the palette again. */
    fun repaint() {
        setBackgroundColor(context.libri.palette.surface)
        bar.paint()
        redraw(this)
    }

    private fun redraw(v: View) {
        if (v is Label) v.paint()
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redraw(v.getChildAt(i))
    }
}

/** A sideways row whose parts keep their shadows: padded by their `room` inside, pulled out by as much outside. */
internal class Sideways(context: Context, content: View, room: Int) : HorizontalScrollView(context) {
    private val rooms = Room(room)

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        clipToPadding = false
        content.setPadding(room, room, room, room)
        addView(content)
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams) {
        rooms.grow(params)
        super.setLayoutParams(params)
    }

    private var downX = 0f
    private var paging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    /** With E-ink on the row does not follow the finger: a swipe moves it a view's width when it lifts. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!Tokens.still) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; paging = false }
            MotionEvent.ACTION_MOVE -> if (!paging && abs(ev.x - downX) > slop) {
                paging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!Tokens.still) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = ev.x
            MotionEvent.ACTION_UP -> if (abs(ev.x - downX) > slop) {
                val across = width - paddingLeft - paddingRight
                scrollTo(scrollX + if (ev.x < downX) across else -across, 0)
            }
        }
        return true
    }
}

/** A row of views centered on its middle line that leaves its children unclipped, so the shadows of raised parts in it show. */
internal fun looseRow(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    clipChildren = false
    clipToPadding = false
}

internal fun looseColumn(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    clipChildren = false
    clipToPadding = false
}

/** The pages' column, its cards' shadows unclipped. */
fun pageColumn(context: Context): LinearLayout = looseColumn(context)

/** Adds a card to a page's column, a group's gap under the one before. */
fun LinearLayout.addCard(card: View) {
    addView(card,
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (childCount > 0) topMargin = Tokens.dp(context, Tokens.GROUP_GAP) })
}

