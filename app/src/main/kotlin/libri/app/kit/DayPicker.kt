package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.LinearLayout
import java.util.Calendar

/**
 * Picks a day, in the period picker's look: the month in one raised bar between its back and on keys (one piece, as the
 * app's bars), the weekdays Monday first, the days in a compact grid of seven; today underlined, days after
 * [latest] gray and not to be picked. A tap picks at once and tells [onPick] the day's start.
 */
class DayPicker(context: Context, day: Long, private val latest: Long, private val onPick: (Long) -> Unit) : LinearLayout(context) {
    private var chosen = startOf(day)
    private var year: Int
    private var month: Int
    private val title = Label(context, Tokens.BODY, HeadLine.TITLE_WEIGHT).apply { gravity = Gravity.CENTER }
    private val after = Key(context, Icon.ChevronRight, Strings.Dates.NEXT_MONTH)
    private val grid = Grid(context)

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        Calendar.getInstance().apply { timeInMillis = chosen }.let { year = it.get(Calendar.YEAR); month = it.get(Calendar.MONTH) }
        val before = Key(context, Icon.Back, Strings.Dates.PREVIOUS_MONTH)
        // One raised bar, the keys its flat end cells, a line between each and the month where the look draws lines.
        val head = object : Panel(context, Tokens.LIFT_KEY_WIDE) {
            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                val p = context.libri.palette
                if (!Style.of(p.dark).separators) return
                val d = resources.displayMetrics.density
                val top = room.toFloat()
                val bottom = height - room.toFloat()
                Surface.shared.separator(canvas, (before.right - before.room).toFloat(), top, bottom, p, d)
                Surface.shared.separator(canvas, (after.left + after.room).toFloat(), top, bottom, p, d)
            }
        }.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        before.inBox = true
        after.inBox = true
        before.onTap { step(-1) }
        after.onTap { step(1) }
        head.addView(before)
        head.addView(title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(after)
        addView(head, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(grid, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S3) })
        show()
    }

    private fun step(by: Int) {
        val c = Calendar.getInstance().apply { clear(); set(year, month, 1); add(Calendar.MONTH, by) }
        year = c.get(Calendar.YEAR)
        month = c.get(Calendar.MONTH)
        show()
    }

    private fun show() {
        title.text = Strings.Dates.monthYear(month, year)
        val last = Calendar.getInstance().apply { timeInMillis = latest }
        after.isEnabled = year * 12 + month < last.get(Calendar.YEAR) * 12 + last.get(Calendar.MONTH)
        grid.requestLayout()
        grid.invalidate()
        grid.targets.changed()
    }

    /** The month's days drawn in a grid of seven under the weekdays' letters, each a node of its own to TalkBack. */
    @SuppressLint("ViewConstructor")
    private inner class Grid(context: Context) : View(context) {
        private val letters = textPaint(context, Tokens.SMALL, 500)
        private val numbers = textPaint(context, Tokens.KEY_TEXT, 500).apply { fontFeatureSettings = "'tnum'" }
        /** Today's mark: a short line under its number, so the chosen weight is the chosen day's alone. */
        private val todayLine = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = Rect()
        private var down = -1

        /** The weekday (Monday 0) the month's first falls on, and how many days the month has. */
        private fun first(): Int = Calendar.getInstance().apply { clear(); set(year, month, 1) }.let { (it.get(Calendar.DAY_OF_WEEK) + 5) % 7 }
        private fun days(): Int = Calendar.getInstance().apply { clear(); set(year, month, 1) }.getActualMaximum(Calendar.DAY_OF_MONTH)
        private fun dayStart(d: Int): Long = Calendar.getInstance().apply { clear(); set(year, month, d) }.timeInMillis
        private val lettersH get() = Tokens.dp(context, LETTERS)
        private val cellH get() = Tokens.dp(context, CELL)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val weeks = (first() + days() + 6) / 7
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), lettersH + weeks * cellH)
        }

        private fun cell(d: Int, out: Rect) {
            val at = first() + d - 1
            val w = width / 7
            val x = (at % 7) * w
            val y = lettersH + (at / 7) * cellH
            out.set(x, y, x + w, y + cellH)
        }

        private fun allowed(d: Int): Boolean = dayStart(d) <= latest

        private fun at(x: Float, y: Float): Int {
            if (y < lettersH) return -1
            val col = (x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = ((y - lettersH) / cellH).toInt()
            val d = row * 7 + col - first() + 1
            return if (d in 1..days()) d else -1
        }

        private fun pick(d: Int) {
            if (!allowed(d)) return
            chosen = dayStart(d)
            invalidate()
            targets.changed()
            onPick(chosen)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = at(event.x, event.y)
                MotionEvent.ACTION_UP -> { val d = at(event.x, event.y); if (d == down && d > 0) pick(d); down = -1 }
                MotionEvent.ACTION_CANCEL -> down = -1
            }
            return true
        }

        val targets = DrawnTargets(this, object : DrawnTargets.Targets {
            override fun count() = days()
            override fun label(i: Int) = Strings.Dates.dayMonthYear(i + 1, month, year)
            override fun bounds(i: Int, out: Rect) = cell(i + 1, out)
            override fun role(i: Int) = Part.ROLE_RADIO
            override fun checked(i: Int) = dayStart(i + 1) == chosen
            override fun pick(i: Int): Boolean { pick(i + 1); return allowed(i + 1) }
            override fun hostRole() = "android.widget.GridView"
        })

        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = targets

        override fun dispatchHoverEvent(event: MotionEvent): Boolean = targets.hover(event) || super.dispatchHoverEvent(event)

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val w = width / 7f
            letters.color = p.muted
            val lf = letters.fontMetrics
            for (i in 0 until 7) {
                val l = Strings.Dates.WEEKDAY_LETTERS[i]
                canvas.drawText(l, i * w + (w - letters.measureText(l)) / 2, lettersH / 2f - (lf.ascent + lf.descent) / 2, letters)
            }
            val today = startOf(System.currentTimeMillis())
            val nf = numbers.fontMetrics
            for (d in 1..days()) {
                cell(d, box)
                val start = dayStart(d)
                val on = start == chosen
                if (on) {
                    // The picked day pressed in as a chosen option is, a round pill inside its cell.
                    val h = box.height() - Tokens.dpf(context, 6f)
                    val pw = minOf(box.width() - Tokens.dpf(context, 4f), h * 1.2f)
                    Chosen.inset(canvas, box.exactCenterX() - pw / 2, box.exactCenterY() - h / 2, pw, h, h / 2, p, resources.displayMetrics.density)
                }
                numbers.color = if (on) Chosen.on(p) else if (!allowed(d)) p.second else p.ink
                numbers.typeface = context.libri.type.ui(if (on) Chosen.WEIGHT else 500)
                val n = Strings.Common.whole(d)
                val baseline = box.exactCenterY() - (nf.ascent + nf.descent) / 2
                val nw = numbers.measureText(n)
                canvas.drawText(n, box.exactCenterX() - nw / 2, baseline, numbers)
                if (start == today) {
                    val d1 = resources.displayMetrics.density
                    todayLine.color = numbers.color
                    val y = baseline + nf.descent * 0.6f
                    canvas.drawRect(box.exactCenterX() - nw / 2, y, box.exactCenterX() + nw / 2, y + 1.5f * d1, todayLine)
                }
            }
        }
    }

    private companion object {
        /** The letters' row and a day's cell, high, in dp. */
        const val LETTERS = 20f
        const val CELL = 34f

        fun startOf(at: Long): Long = Calendar.getInstance().apply {
            timeInMillis = at
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
