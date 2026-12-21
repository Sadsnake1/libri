package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.core.stats.Span
import libri.core.stats.SpanBar
import libri.core.stats.SpanRange
import libri.core.stats.chartTime
import kotlin.math.max

/** Each weekday's average day as a filled groove, the highest in the full accent and its letter bold. */
internal class WeekdayBars(context: Context, private val averages: List<Double>, private val best: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letters = textPaint(context, Tokens.SMALL)
    private val density = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Tokens.dp(context, 64f + 10f))
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val gap = Tokens.dpf(context, 8f)
        val col = (width - gap * 6) / 7f
        val barW = minOf(col, Tokens.dpf(context, 22f))
        val area = Tokens.dpf(context, 64f) - Tokens.dpf(context, 18f)
        val most = max(1.0, averages.maxOrNull() ?: 1.0)
        val inset = Grooves.inset(p, density)
        val fw = barW - 2 * inset
        val r = Grooves.round(p, fw)
        val fm = letters.fontMetrics
        averages.forEachIndexed { i, a ->
            val cx = i * (col + gap) + col / 2
            val top = Tokens.dpf(context, 2f)
            val bottom = top + area
            Grooves.bar(canvas, p, density, cx - barW / 2, top, barW, area)
            val h = max(fw, (max(0.06, a / most) * (area - 2 * inset)).toFloat())
            paint.color = if (i == best) p.accent else (p.accent and 0x00FFFFFF) or (0x73 shl 24)
            canvas.drawRoundRect(cx - fw / 2, bottom - inset - h, cx + fw / 2, bottom - inset, r, r, paint)
            letters.typeface = context.libri.type.ui(if (i == best) 700 else 400)
            letters.color = if (i == best) p.ink else p.muted
            val l = Strings.Dates.WEEKDAY_LETTERS[i]
            canvas.drawText(l, cx - letters.measureText(l) / 2, bottom + Tokens.dpf(context, 4f) - fm.ascent, letters)
        }
    }
}

/**
 * The period's bars, each a groove filled to its time (listening over reading). A week writes each day's total over it;
 * a month names only its first day, today and its last. A tapped bar goes to `tap`, its fill lighter under the finger.
 */
internal class StackedBars(context: Context, private val range: SpanRange, private val bars: List<Pair<SpanBar, Split>>, private val tap: (SpanBar) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val value = textPaint(context, Tokens.SMALL, 600).apply { fontFeatureSettings = "'tnum'" }
    private val label = textPaint(context, Tokens.SMALL).apply { fontFeatureSettings = "'tnum'" }
    private val density = resources.displayMetrics.density
    private var down = -1

    /** The chart's height over its labels, in px: its own, or what an exact height leaves it. */
    private var chartH = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val labelH = -label.fontMetrics.ascent + label.fontMetrics.descent
        val rest = Tokens.dpf(context, 8f) + labelH
        val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        chartH = if (exact) (MeasureSpec.getSize(heightMeasureSpec) - rest).coerceAtLeast(Tokens.dpf(context, 40f))
            else Tokens.dpf(context, if (range.span == Span.WEEK) 100f else 80f)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), if (exact) MeasureSpec.getSize(heightMeasureSpec) else (rest + chartH).toInt())
    }

    private fun slot(): Float = (width + Tokens.dpf(context, 3f)) / bars.size.coerceAtLeast(1)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val i = (event.x / slot()).toInt().coerceIn(0, bars.size - 1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = i; invalidate() }
            MotionEvent.ACTION_UP -> { val was = down; down = -1; invalidate(); if (was == i && bars.isNotEmpty()) { performClick(); tap(bars[i].first) } }
            MotionEvent.ACTION_CANCEL -> { down = -1; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        if (bars.isEmpty()) return
        val p = context.libri.palette
        val slot = slot()
        val colW = slot - Tokens.dpf(context, 3f)
        val most = max(15 * MINUTE, bars.maxOf { it.second.total }).toFloat()
        // The grooves keep 2 under the chart's top and above its foot for their lip.
        val e = 2 * density
        val base = chartH - e
        val valueRoom = if (range.span == Span.WEEK) -value.fontMetrics.ascent + Tokens.dpf(context, 5f) else e
        val inset = Grooves.inset(p, density)
        bars.forEachIndexed { i, (bar, split) ->
            val x = i * slot
            val cx = x + colW / 2
            val w = if (range.span == Span.MONTH) minOf(colW * 0.8f, Tokens.dpf(context, 10f)) else minOf(colW * 0.64f, Tokens.dpf(context, 26f))
            Grooves.bar(canvas, p, density, cx - w / 2, valueRoom, w, base - valueRoom)
            if (!bar.future && split.total >= MINUTE) {
                val fw = w - 2 * inset
                val room = base - valueRoom - 2 * inset
                val h = max(fw, max(0.04f, split.total / most) * room)
                val bottom = base - inset
                val r = Grooves.round(p, fw)
                val alpha = if (down == i) 204 else 255
                // Each color clipped to its own part, split on a whole pixel: two half-covered edges meeting would leave a
                // faint light line along the sides.
                val cut = if (split.read in 1 until split.total) Math.round(bottom - h * split.read / split.total).toFloat() else Float.NaN
                paint.color = if (split.read >= split.total) p.accent else p.second
                paint.alpha = alpha
                canvas.save()
                if (!cut.isNaN()) canvas.clipRect(cx - fw / 2, bottom - h, cx + fw / 2, cut)
                canvas.drawRoundRect(cx - fw / 2, bottom - h, cx + fw / 2, bottom, r, r, paint)
                canvas.restore()
                if (!cut.isNaN()) {
                    canvas.save()
                    canvas.clipRect(cx - fw / 2, cut, cx + fw / 2, bottom)
                    paint.color = p.accent
                    paint.alpha = alpha
                    canvas.drawRoundRect(cx - fw / 2, bottom - h, cx + fw / 2, bottom, r, r, paint)
                    canvas.restore()
                }
                if (range.span == Span.WEEK) {
                    value.color = p.ink
                    val t = chartTime(split.total)
                    // Over the groove where grooves show; in the flat look, right over the bar.
                    val over = if (Grooves.shown(p)) valueRoom else bottom - h
                    canvas.drawText(t, cx - value.measureText(t) / 2, over - Tokens.dpf(context, 5f), value)
                }
            }
            val named = range.span != Span.MONTH || i == 0 || bar.current || i == bars.size - 1
            if (named) {
                label.typeface = context.libri.type.ui(if (bar.current) 700 else 400)
                label.color = if (bar.current) p.ink else p.muted
                val l = TextUtils.ellipsize(bar.label, label, slot + if (range.span == Span.MONTH) Tokens.dpf(context, 30f) else 0f, TextUtils.TruncateAt.END).toString()
                val lx = (cx - label.measureText(l) / 2).coerceIn(0f, width - label.measureText(l))
                canvas.drawText(l, lx, chartH + Tokens.dpf(context, 8f) - label.fontMetrics.ascent, label)
            }
        }
    }
}

/** A share as a groove filled from its start: the accent for reading, the second tone for listening. */
internal class ShareTrack(context: Context, private val share: Double, private val listen: Boolean = false) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        // 1 in from the view's ends and 2 from its top and foot, for the groove's lip.
        val x = density
        val y = 2 * density
        val w = width - 2 * density
        val h = height - 4 * density
        Grooves.bar(canvas, p, density, x, y, w, h)
        Grooves.fillAlong(canvas, paint, p, density, x, y, w, h, share, listen)
    }
}

/** The day's 24 hours as small grooves, filled stronger for more time, with hour labels under them. */
internal class HourStrip(context: Context, private val hours: List<Long>) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = textPaint(context, Tokens.SMALL)
    private val density = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (Tokens.dpf(context, 2f + 26f + 4f) - label.fontMetrics.ascent + label.fontMetrics.descent).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val gap = Tokens.dpf(context, 2f)
        // 1 in from the view's ends and 2 from its top, for the grooves' lip.
        val e = density
        val cell = (width - 2 * e - gap * 23) / 24f
        val top = 2 * e
        val h = Tokens.dpf(context, 26f)
        val most = max(1L, hours.maxOrNull() ?: 1L).toFloat()
        val inset = Grooves.inset(p, density)
        val r = Grooves.round(p, minOf(cell, h) - 2 * inset)
        hours.forEachIndexed { i, ms ->
            val x = e + i * (cell + gap)
            Grooves.draw(canvas, p, density, x, top, cell, h)
            val a = if (ms > 0) 0.15f + ms / most * 0.85f else 0f
            if (a > 0) {
                paint.color = (p.accent and 0x00FFFFFF) or ((a * 255).toInt() shl 24)
                canvas.drawRoundRect(x + inset, top + inset, x + cell - inset, top + h - inset, r, r, paint)
            }
        }
        label.color = p.muted
        val names = Strings.Stats.HOUR_LABELS
        val y = top + h + Tokens.dpf(context, 4f) - label.fontMetrics.ascent
        // Spread over five places, the last one empty.
        for (i in 0 until names.size - 1) {
            val x = i * width / (names.size - 1f)
            canvas.drawText(names[i], x, y, label)
        }
    }
}
