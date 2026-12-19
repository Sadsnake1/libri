package libri.app.screens.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.PopupWindow
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.max
import libri.app.kit.Chosen
import libri.app.kit.HeadLine
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Label
import libri.app.kit.Palette
import libri.app.kit.Panel
import libri.app.kit.Part
import libri.app.kit.SmallBox
import libri.app.kit.Strings
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.popupHolder
import libri.app.kit.textPaint
import libri.core.stats.FinishedPeriod
import libri.core.stats.Holds
import libri.core.stats.PickCell
import libri.core.stats.PickPage
import libri.core.stats.monthsOf
import libri.core.stats.offsetFor
import libri.core.stats.pageOf
import libri.core.stats.rangeOf
import libri.core.stats.weeksOf
import libri.core.stats.yearsFrom

/**
 * The period's name with a down arrow, on a small pill or as a card's title (`titled`); a tap opens the picker. `kinds`
 * are the screen's periods (FinishedPeriod / Span values) with their names; `holds` says whether a stretch has anything.
 */
class PeriodPill(
    context: Context,
    private val kinds: List<Pair<String, String>>,
    private val holds: Holds,
    private val firstYear: () -> Int?,
    titled: Boolean = false,
    private val onPick: (kind: String, offset: Int) -> Unit,
) {
    val view: Part = if (titled) PeriodTitle(context) else SmallBox(context, "", Icon.ChevronDown)
    private var kind = kinds.first().first
    private var offset = 0

    init {
        view.onTap { PeriodPicker(view, kinds, kind, offset, holds, firstYear(), onPick).show() }
    }

    fun set(kind: String, offset: Int, label: String) {
        this.kind = kind
        this.offset = offset
        when (val v = view) {
            is SmallBox -> v.text = label
            is PeriodTitle -> v.text = label
        }
        view.contentDescription = Strings.Stats.changePeriod(label)
    }
}

/** The period as a card's title: its name and a gray down arrow, with no shape of its own. */
private class PeriodTitle(context: Context) : Part(context, Tokens.LIFT_WELL, raisable = false) {
    var text: String = ""
        set(value) { field = value; requestLayout(); invalidate() }
    private val words = textPaint(context, Tokens.BODY, HeadLine.TITLE_WEIGHT)
    private var arrow: Drawable? = null

    override val paintsShape: Boolean get() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = words.measureText(text) + Tokens.dpf(context, ARROW_GAP + ARROW)
        measureShape(w.toInt() + 1, Tokens.dp(context, Tokens.TOUCH), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        words.color = p.ink
        val fm = words.fontMetrics
        canvas.drawText(text, shape.left, shape.centerY() - (fm.ascent + fm.descent) / 2f, words)
        val s = Tokens.dp(context, ARROW)
        val d = arrow ?: Icon.ChevronDown.drawable(context, p.muted, ARROW).also { arrow = it }
        d.setTint(p.muted)
        val left = (shape.right - s).toInt()
        val top = (shape.centerY() - s / 2f).toInt()
        d.setBounds(left, top, left + s, top + s)
        d.draw(canvas)
    }

    private companion object {
        /** The arrow's size and its gap after the name, in dp. */
        const val ARROW = Tokens.CHEVRON
        const val ARROW_GAP = 4f
    }
}

/**
 * The period picker, a menu card under the pill: the kinds on top, then a year's months, the years, or a month's weeks.
 * A cell after today cannot be picked. A cell picked closes it; changing the kind keeps it open and picks the period of
 * that kind holding the one chosen (All time closes it).
 */
private class PeriodPicker(
    private val anchor: Part,
    private val kinds: List<Pair<String, String>>,
    private var kind: String,
    private var offset: Int,
    private val holds: Holds,
    private val firstYear: Int?,
    private val onPick: (String, Int) -> Unit,
) {
    private val context = anchor.context
    private val now = System.currentTimeMillis()
    private var page: PickPage = pageOf(kind, offset, now)
    private val box = Panel(context, Tokens.LIFT_CARD, Tokens.POPUP)
    private lateinit var popup: PopupWindow

    fun show() {
        val pad = Tokens.dp(context, 10f)
        box.setPadding(pad, pad, pad, pad)
        val most = context.resources.displayMetrics.widthPixels - Tokens.dp(context, 32f)
        val w = minOf(Tokens.dp(context, 312f), most)
        render()
        // In a popup's holder, as a menu's: the card's shadow inside the window, the night light over it.
        val holder = popupHolder(context, box)
        popup = PopupWindow(holder, w + 2 * box.room, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = 0f
        if (Tokens.calm) popup.animationStyle = 0
        popup.isClippingEnabled = false
        // Shapes, not views, aligned: 6 dp under the pill, left edges in line, less the room each keeps for its shadow.
        popup.showAsDropDown(anchor, anchor.room - box.room, Tokens.dp(context, 6f) - anchor.room - box.room, Gravity.START)
    }

    private fun choose(k: String, o: Int) {
        kind = k
        offset = o
        onPick(k, o)
    }

    private fun render() {
        box.removeAllViews()
        val gap = Tokens.dp(context, Tokens.S4)
        box.addView(kindSwitch(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, Tokens.TOUCH)))
        for (part in pageParts()) box.addView(part, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
    }

    private fun kindSwitch(): View {
        val row = looseRow(context)
        kinds.forEachIndexed { i, (k, name) ->
            val cell = Cell(context, name, chosen = k == kind, empty = false, future = false)
            cell.onTap { pickKind(k) }
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = Tokens.dp(context, Tokens.GAP) })
        }
        return row
    }

    private fun pickKind(next: String) {
        if (next == kind) return
        if (next == FinishedPeriod.ALL) {
            choose(next, 0)
            popup.dismiss()
            return
        }
        val nextOffset = offsetFor(next, rangeOf(kind, offset, now), now)
        choose(next, nextOffset)
        page = pageOf(next, nextOffset, now)
        render()
    }

    private fun pageParts(): List<View> {
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val thisYear = today.get(Calendar.YEAR)
        val onThisYear = page.year >= thisYear
        if (kind == FinishedPeriod.MONTH || kind == FinishedPeriod.ALL) {
            return listOf(
                arrows(page.year.toString(), { page = PickPage(page.year - 1, page.month) }, if (onThisYear) null else { { page = PickPage(page.year + 1, page.month) } }),
                grid(monthsOf(page.year, now, holds), 4),
            )
        }
        if (kind == FinishedPeriod.YEAR) {
            // From the first year that holds anything, or the one chosen if it comes before.
            val chosenYear = Calendar.getInstance().apply { timeInMillis = rangeOf(FinishedPeriod.YEAR, offset, now).start }.get(Calendar.YEAR)
            return listOf(grid(yearsFrom(minOf(firstYear ?: chosenYear, chosenYear), now, holds), 4))
        }
        val turn = { by: Int ->
            val month = page.month + by
            page = PickPage(page.year + Math.floorDiv(month, 12), Math.floorMod(month, 12))
        }
        val onThisMonth = onThisYear && page.month >= today.get(Calendar.MONTH)
        return listOf(
            arrows(Strings.Dates.shortMonthYear(page.month, page.year), { turn(-1) }, if (onThisMonth) null else { { turn(1) } }),
            grid(weeksOf(page.year, page.month, now, holds), 2),
        )
    }

    /** The page's name between two round keys; with no `ahead` the right one is off (the page holds today). */
    private fun arrows(label: String, back: () -> Unit, ahead: (() -> Unit)?): View {
        val row = looseRow(context)
        val before = Key(context, Icon.Back, Strings.Stats.BEFORE)
        before.onTap { back(); render() }
        val after = Key(context, Icon.ChevronRight, Strings.Stats.AFTER)
        if (ahead == null) after.isEnabled = false else after.onTap { ahead(); render() }
        row.addView(before)
        row.addView(Label(context, Tokens.BODY, HeadLine.TITLE_WEIGHT).apply { text = label; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(after)
        return row
    }

    private fun grid(cells: List<PickCell>, columns: Int): View {
        val column = looseColumn(context)
        val gap = Tokens.dp(context, Tokens.GAP)
        cells.chunked(columns).forEachIndexed { r, rowCells ->
            val row = looseRow(context)
            for (i in 0 until columns) {
                val c = rowCells.getOrNull(i)
                val params = LinearLayout.LayoutParams(0, Tokens.dp(context, Tokens.TOUCH), 1f).apply { if (i > 0) leftMargin = gap }
                if (c == null) {
                    // An empty place takes a cell's share, with the room a cell keeps round its shape.
                    val room = ceil(Surface.margin(Tokens.dpf(context, Tokens.LIFT_KEY_WIDE))).toInt()
                    row.addView(View(context), params.apply { leftMargin -= room; rightMargin = -room })
                    continue
                }
                val cell = Cell(context, c.label, chosen = c.kind == kind && c.offset == offset, empty = c.empty, future = c.future)
                if (c.future) cell.isEnabled = false
                else cell.onTap {
                    choose(c.kind, c.offset)
                    popup.dismiss()
                }
                row.addView(cell, params)
            }
            column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (r > 0) topMargin = gap })
        }
        return column
    }

    /** A raised pill, pressed in when chosen; gray words when it holds nothing, the second tone for one to come. */
    private class Cell(context: Context, private val words: String, chosen: Boolean, private val empty: Boolean, private val future: Boolean) :
        Part(context, Tokens.LIFT_KEY_WIDE) {
        private val text = textPaint(context, Tokens.KEY_TEXT, 600).apply { fontFeatureSettings = "'tnum'" }

        init {
            contentDescription = words
            sunk = chosen
        }

        override val role: String get() = ROLE_RADIO

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            info.isChecked = sunk
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureShape(max(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * room), max(0, MeasureSpec.getSize(heightMeasureSpec) - 2 * room), widthMeasureSpec, heightMeasureSpec)
        }

        override fun drawContent(canvas: Canvas, p: Palette) {
            text.color = if (sunk) Chosen.on(p) else if (future) p.second else if (empty) p.muted else p.ink
            text.typeface = context.libri.type.ui(if (sunk) Chosen.WEIGHT else 500)
            val fm = text.fontMetrics
            val shown = TextUtils.ellipsize(words, text, shape.width() - Tokens.dpf(context, 12f), TextUtils.TruncateAt.END).toString()
            canvas.drawText(shown, shape.centerX() - text.measureText(shown) / 2f, shape.centerY() - (fm.ascent + fm.descent) / 2, text)
        }
    }
}

/** The kinds of period a screen offers, with their names. */
val PERIOD_KINDS: List<Pair<String, String>> = listOf(
    FinishedPeriod.WEEK to Strings.Stats.WEEK,
    FinishedPeriod.MONTH to Strings.Stats.MONTH,
    FinishedPeriod.YEAR to Strings.Stats.YEAR,
    FinishedPeriod.ALL to Strings.Stats.ALL_PERIOD,
)
