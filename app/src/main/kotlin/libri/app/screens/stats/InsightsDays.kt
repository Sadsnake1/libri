package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.core.stats.Span
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Reading against listening in one lying groove: reading's share in the accent, listening's the rest in the second tone. */
internal class SplitBar(context: Context, private val read: Long, private val listen: Long) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Tokens.dp(context, HEIGHT_DP))
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val total = read + listen
        val w = width.toFloat()
        val h = height.toFloat()
        Grooves.draw(canvas, p, density, 0f, 0f, w, h)
        if (total <= 0) return
        if (listen > 0) Grooves.fillAlong(canvas, paint, p, density, 0f, 0f, w, h, 1.0, listen = true)
        if (read > 0) Grooves.fillAlong(canvas, paint, p, density, 0f, 0f, w, h, read.toDouble() / total, listen = false)
    }

    private companion object {
        const val HEIGHT_DP = 12f
    }
}

/** A time of day's lying groove, as full as its time against `most`: reading in the accent, listening after it. */
internal class PartGroove(context: Context, private val read: Long, private val listen: Long, private val most: Long) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Tokens.dp(context, 12f))
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val w = width.toFloat()
        val h = height.toFloat()
        Grooves.draw(canvas, p, density, 0f, 0f, w, h)
        if (most <= 0 || read + listen < MINUTE) return
        if (listen > 0) Grooves.fillAlong(canvas, paint, p, density, 0f, 0f, w, h, (read + listen).toDouble() / most, listen = true)
        if (read > 0) Grooves.fillAlong(canvas, paint, p, density, 0f, 0f, w, h, read.toDouble() / most, listen = false)
    }
}

/** One day of a [DayGrid]: its key ("2026-12-14"), its time, its place in the week (0 Monday), its date and month. */
internal class DayCell(val key: String, val ms: Long, val weekday: Int, val date: Int, val month: Int, val future: Boolean, val today: Boolean)

/**
 * A period's days as dishes filled stronger the more time they hold, today ringed: a week's row, a month's calendar, or a
 * year's grid of week columns. A tap on a day that has come gives `tap` its key.
 */
internal class DayGrid(context: Context, private val span: String, private val days: List<DayCell>, private val tap: (String) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val letters = textPaint(context, Tokens.SMALL)
    private val numbers = textPaint(context, Tokens.TINY, 600).apply { fontFeatureSettings = "'tnum'" }
    private val density = resources.displayMetrics.density
    private val most = max(MINUTE, days.filter { !it.future }.maxOfOrNull { it.ms } ?: 0L)
    /** The first day's place in its week: the slots before it stay empty. */
    private val lead = days.firstOrNull()?.weekday ?: 0
    private val weeks = ceil((lead + days.size) / 7.0).toInt().coerceAtLeast(1)

    private fun dp(v: Float) = v * density
    private val letterH get() = -letters.fontMetrics.ascent + letters.fontMetrics.descent

    /** A cell's side and the gap between cells, in px, for a view `w` wide. */
    private fun cell(w: Float): Pair<Float, Float> = when (span) {
        Span.WEEK -> min(w / 7f * 0.72f, dp(36f)) to 0f
        Span.MONTH -> min(w / 7f * 0.8f, dp(38f)) to 0f
        else -> {
            val gap = dp(YEAR_GAP)
            ((w - gap * (weeks - 1)) / weeks) to gap
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val (s, gap) = cell(w)
        val h = when (span) {
            Span.WEEK -> s + dp(6f) + letterH
            Span.MONTH -> letterH + dp(6f) + weeks * (w / 7f)
            else -> letterH + dp(4f) + 7 * s + 6 * gap
        }
        setMeasuredDimension(w.toInt(), ceil(h).toInt())
    }

    /** Where day `i` stands: its cell's left and top, in px. */
    private fun at(i: Int, w: Float): Pair<Float, Float> {
        val (s, gap) = cell(w)
        val k = lead + i
        return when (span) {
            Span.WEEK -> (w / 7f * i + (w / 7f - s) / 2) to 0f
            Span.MONTH -> {
                val slot = w / 7f
                (slot * (k % 7) + (slot - s) / 2) to (letterH + dp(6f) + slot * (k / 7) + (slot - s) / 2)
            }
            else -> ((k / 7) * (s + gap)) to (letterH + dp(4f) + (k % 7) * (s + gap))
        }
    }

    /** The fill's alpha for a day's time: four steps of the fullest day; 0 under a minute. */
    private fun level(ms: Long): Int {
        if (ms < MINUTE) return 0
        val t = ms.toFloat() / most
        return if (t < 0.25f) 0x52 else if (t < 0.5f) 0x85 else if (t < 0.75f) 0xB8 else 0xFF
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val w = width.toFloat()
        val (s, _) = cell(w)
        val fm = letters.fontMetrics
        // A month's weekdays over its columns, a year's months over the columns they begin in.
        when (span) {
            Span.MONTH -> for (c in 0 until 7) {
                val l = Strings.Dates.WEEKDAY_LETTERS[c]
                letters.color = p.muted
                canvas.drawText(l, w / 7f * c + w / 14f - letters.measureText(l) / 2, -fm.ascent, letters)
            }
            Span.YEAR, Span.ALL -> days.forEachIndexed { i, d ->
                if (d.date != 1) return@forEachIndexed
                val l = Strings.Dates.MONTH_LETTERS[d.month]
                letters.color = p.muted
                canvas.drawText(l, at(i, w).first, -fm.ascent, letters)
            }
        }
        val flat = span != Span.WEEK && span != Span.MONTH
        val inset = if (flat) 0f else Grooves.inset(p, density)
        days.forEachIndexed { i, d ->
            val (x, y) = at(i, w)
            // A day still to come is an empty square outlined in the quiet color; a year's days gone lie flat, a
            // faint square each; a week's and a month's are dishes.
            if (d.future) {
                ring.color = p.muted
                ring.strokeWidth = max(1f, Style.of(p.dark).outline * density * (if (flat) 0.5f else 1f))
                val half = ring.strokeWidth / 2
                val r = Grooves.round(p, s) * (if (flat) 0.5f else 1f)
                canvas.drawRoundRect(x + half, y + half, x + s - half, y + s - half, r, r, ring)
            } else if (flat) {
                paint.color = p.ink
                paint.alpha = 0x14
                val r = Grooves.round(p, s) * 0.5f
                canvas.drawRoundRect(x, y, x + s, y + s, r, r, paint)
            } else Grooves.draw(canvas, p, density, x, y, s, s)
            val a = if (d.future) 0 else level(d.ms)
            if (a > 0) {
                paint.color = p.accent
                paint.alpha = a
                val f = s - 2 * inset
                val r = if (flat) Grooves.round(p, s) * 0.5f else Grooves.round(p, f)
                canvas.drawRoundRect(x + inset, y + inset, x + inset + f, y + inset + f, r, r, paint)
            }
            if (d.today) {
                ring.color = p.ink
                ring.strokeWidth = dp(if (flat) 1f else 1.5f)
                val o = ring.strokeWidth / 2 + if (flat) 0f else dp(1f)
                val r = Grooves.round(p, s + 2 * o) * if (flat) 0.5f else 1f
                canvas.drawRoundRect(x - o, y - o, x + s + o, y + s + o, r, r, ring)
            }
            when (span) {
                Span.WEEK -> {
                    val l = Strings.Dates.WEEKDAY_LETTERS[d.weekday]
                    letters.typeface = context.libri.type.ui(if (d.today) 700 else 400)
                    letters.color = if (d.today) p.ink else p.muted
                    canvas.drawText(l, x + s / 2 - letters.measureText(l) / 2, s + dp(6f) - fm.ascent, letters)
                }
                Span.MONTH -> {
                    val n = d.date.toString()
                    numbers.color = if (a >= 0xB8) p.surface else if (d.future) p.muted else p.ink
                    numbers.alpha = if (d.future) 0x80 else 0xFF
                    val nm = numbers.fontMetrics
                    canvas.drawText(n, x + s / 2 - numbers.measureText(n) / 2, y + s / 2 - (nm.ascent + nm.descent) / 2, numbers)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_UP) return true
        val w = width.toFloat()
        val (s, gap) = cell(w)
        val reach = max(s, dp(12f)) / 2 + gap
        val hit = days.indices.minByOrNull { i ->
            val (x, y) = at(i, w)
            val dx = event.x - (x + s / 2)
            val dy = event.y - (y + s / 2)
            dx * dx + dy * dy
        } ?: return true
        val (x, y) = at(hit, w)
        if (abs(event.x - (x + s / 2)) <= reach && abs(event.y - (y + s / 2)) <= reach && !days[hit].future) {
            performClick()
            tap(days[hit].key)
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private companion object {
        /** The gap between a year's days, in dp. */
        const val YEAR_GAP = 1.5f
    }
}
