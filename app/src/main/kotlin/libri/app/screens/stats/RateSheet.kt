package libri.app.screens.stats

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import libri.app.kit.DayPicker
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.libri
import libri.app.kit.shapeRoom
import libri.app.kit.textPaint
import libri.app.shell.Sheet
import libri.core.model.Review
import libri.core.stats.FinishedItem
import libri.core.stats.dayOf
import libri.core.stats.rateSave
import libri.core.stats.starsLabel
import libri.core.stats.tapStar
import libri.core.util.keepTogether
import libri.core.util.shortDate

/**
 * The Rate sheet: [RateForm] over [DateRow]; no Save: what was changed is saved as the sheet closes. `review` is the
 * record's; `after` runs once a review is saved or removed.
 */
class RateSheet(private val item: FinishedItem, private val review: Review?, private val after: () -> Unit) : Sheet() {
    private lateinit var form: RateForm
    /** The review as saved last: the record's, then what closing or leaving Libri saved. */
    private var last: Review? = review

    override fun create(context: Context): View {
        val panel = SheetPanel(context, null, host.bottomInset())
        form = RateForm(context, CoverSubject.of(item), item.title, item.author, item.narrator, review, item.finishedOn)
        panel.body.addView(form, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 6f) })
        panel.body.addView(DateRow(context) { form },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
        return panel
    }

    /** Closed by Back, a swipe or a tap outside: what was changed is saved, with a toast. */
    override fun onClose() = saveChanged(told = true)

    /** Libri left with the sheet open: saved as closing would, quietly, before the library's copies are written. */
    override fun onPause() = saveChanged(told = false)

    /** What changed since the last save is saved ([rateSave]); `told`: with a toast. */
    private fun saveChanged(told: Boolean) {
        val before = last
        val save = rateSave(before, form.review(), form.removed) ?: return
        last = save.review
        val app = host.app
        val h = host
        app.threads.load({ runCatching { FinishedParts.saveReview(app, item, save.review) } }) { result ->
            if (result.isFailure) { last = before; h.toast(Strings.Stats.NOT_SAVED); return@load }
            if (told) h.toast(if (save.review != null) Strings.Stats.SAVED else Strings.Reviews.REMOVED_ONE)
            after()
        }
    }
}

/** The Rate layout: cover, title, author, stars and the day finished (the review's, else `finishedOn`); unclipped for the shadows. */
class RateForm(
    context: Context,
    subject: CoverSubject,
    title: String,
    author: String,
    narrator: String,
    current: Review?,
    finishedOn: Long,
    /** Smaller and with no cover, for rating one by one (CoverFlow shows the covers there). */
    compact: Boolean = false,
) : LinearLayout(context) {
    private val stars = StarRow(context, current?.stars ?: 0.0)
    private var day: Long = dayOf(if (current != null && current.finishedOn > 0) current.finishedOn else finishedOn)
    /** Told the day's words when another day is picked, for the key at the sheet's foot that shows them. */
    var onDay: ((String) -> Unit)? = null
    /** Whether it had stars since it was opened and Remove review has not taken them off. */
    var removable: Boolean = (current?.stars ?: 0.0) > 0
        private set(value) { if (field != value) { field = value; onRemovable?.invoke(value) } }
    /** Told when [removable] changes, for the key at the sheet's foot. */
    var onRemovable: ((Boolean) -> Unit)? = null
    /** Remove review took the stars off, and none were given since: the review goes as the sheet saves. */
    var removed: Boolean = false
        private set
    private var onStars: ((Double) -> Unit)? = null
    /** A review's written line: kept in the record as it is, shown nowhere. */
    private val kept = current?.line ?: ""

    init {
        stars.onChange = { n ->
            if (n > 0) { removed = false; removable = true }
            onStars?.invoke(n)
        }
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
        if (!compact) {
            val coverW = Tokens.dp(context, 112f)
            val picture = FinishedCover(context, Tokens.LIFT_CARD).apply {
                this.subject = CoverSubject(subject.key, subject.title, subject.author, subject.audio, subject.hasCover)
                framed = false
                unmarked = true
                isEnabled = false
            }
            addView(picture, LayoutParams(coverW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Tokens.dp(context, Tokens.S3)
                bottomMargin = Tokens.dp(context, Tokens.S5)
            })
        }
        addView(Label(context, if (compact) Tokens.TITLE else Tokens.FIGURE, 600).apply {
            text = title
            gravity = Gravity.CENTER
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (author.isNotEmpty()) addView(byLine(context, author))
        if (narrator.isNotEmpty()) addView(byLine(context, Strings.Stats.readBy(narrator)))
        addView(stars, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, 48f)).apply {
            topMargin = Tokens.dp(context, 14f)
            bottomMargin = Tokens.dp(context, 2f)
        })
        addView(Label(context, Tokens.TINY, muted = true).apply {
            text = Strings.Stats.HALF_HINT
            maxLines = 1
            gravity = Gravity.CENTER
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** "Finished 25 Nov 2026", the year always said. */
    fun dateWords(): String = keepTogether(Strings.Stats.finishedOn(shortDate(day, withYear = true)))

    private fun byLine(context: Context, words: String) = Label(context, Tokens.KEY_TEXT, muted = true).apply {
        text = words
        gravity = Gravity.CENTER
        setPadding(0, Tokens.dp(context, 2f), 0, 0)
    }

    /** The day picker at the form's end, over the sheet's foot row whose date key opens and closes it. */
    private var days: DayPicker? = null

    fun pickDay() {
        days?.let { removeView(it); days = null; return }
        val picker = DayPicker(context, day, System.currentTimeMillis()) { picked ->
            day = picked
            onDay?.invoke(dateWords())
        }
        days = picker
        addView(picker, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, Tokens.S4) })
    }

    fun review(): Review = Review(stars.value, day, kept)

    fun onStars(action: (Double) -> Unit) { onStars = action }

    /** Remove review: the stars go; what is saved of it goes as the sheet saves. */
    fun remove() {
        removed = true
        removable = false
        stars.clear()
    }
}

/**
 * Five stars with the number at their right: 40 dp each in a 48 dp cell, 2 dp apart, centered as if the number were not
 * there. A tap cycles a star (tapStar); newly filled stars land 85 ms apart, and the fifth throws seven small stars.
 */
class StarRow(context: Context, start: Double) : View(context) {
    var value: Double = start
        private set
    /** Told each time the stars change, by a tap or by TalkBack. */
    var onChange: ((Double) -> Unit)? = null
    private val number = textPaint(context, Tokens.FIGURE_BIG, 700).apply { fontFeatureSettings = "'tnum'" }
    private val landedAt = LongArray(5) { -1 }
    private var numberAt = -1L
    private var sparksAt = -1L
    private var pressedStar = -1
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000
        addUpdateListener { invalidate() }
    }
    private val pop = OvershootInterpolator(2.2f)

    init {
        contentDescription = Strings.Stats.YOUR_STARS
    }

    private fun unit(): Float = min(1f, width / Tokens.dpf(context, 40f + 5 * 48f + 4 * 2f + 40f))

    private fun starLeft(i: Int): Float {
        val u = unit()
        val rowW = Tokens.dpf(context, 40f + 5 * 48f + 4 * 2f + 40f) * u
        val start = (width - rowW) / 2f + Tokens.dpf(context, 40f) * u
        return start + i * Tokens.dpf(context, 50f) * u
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val u = unit()
        val cell = Tokens.dpf(context, 50f) * u
        val i = ((event.x - starLeft(0)) / cell).toInt().takeIf { event.x >= starLeft(0) && it in 0..4 } ?: -1
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressedStar = i; invalidate(); return i >= 0 }
            MotionEvent.ACTION_UP -> {
                val was = pressedStar
                pressedStar = -1
                invalidate()
                if (was >= 0 && was == i) { performClick(); rate(i + 1) }
            }
            MotionEvent.ACTION_CANCEL -> { pressedStar = -1; invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    // To TalkBack one settable control (as a plain view a double tap would land on the third star): an action per number
    // of stars, and a scroll for half a star more or less.
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        for (k in 1..5) info.addAction(AccessibilityNodeInfo.AccessibilityAction(STAR_ACTIONS[k - 1], starsLabel(k.toDouble())))
        if (value < 5.0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (value > 0.0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val k = STAR_ACTIONS.indexOf(action)
        when {
            k >= 0 -> rate(k + 1, (k + 1).toDouble())
            action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> rate(0, min(5.0, value + 0.5))
            action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> rate(0, maxOf(0.0, value - 0.5))
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    fun clear() = rate(0, 0.0)

    private fun rank(fill: String) = when (fill) { Stars.FULL -> 2; Stars.HALF -> 1; else -> 0 }

    /** A tap on star `n` (tapStar's cycle), or `exact` stars as TalkBack sets them. */
    private fun rate(n: Int, exact: Double? = null) {
        val before = value
        val fillsBefore = Stars.fills(before)
        value = exact ?: tapStar(before, n)
        val now = SystemClock.uptimeMillis()
        var landed = 0
        val fifth = value == 5.0 && before < 5
        // With motion off the stars are simply there: landing times would leave a tapped star small and faint.
        if (!Tokens.calm) {
            Stars.fills(value).forEachIndexed { i, fill ->
                if (rank(fill) > rank(fillsBefore[i])) landedAt[i] = now + landed++ * 85L
            }
            if (value != before && value > 0) numberAt = now
            if (fifth) sparksAt = now + max(0, landed - 1) * 50L + 120L
        }
        clock.cancel()
        clock.start()
        contentDescription = if (value > 0) Strings.Speak.ofFive(starsLabel(value)) else Strings.Stats.YOUR_STARS
        invalidate()
        onChange?.invoke(value)
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val u = unit()
        val size = Tokens.dpf(context, 40f) * u
        val cell = Tokens.dpf(context, 48f) * u
        val now = SystemClock.uptimeMillis()
        val fills = Stars.fills(value)
        for (i in 0 until 5) {
            val left = starLeft(i)
            var scale = 1f
            var alpha = 1f
            val at = landedAt[i]
            if (at >= 0) {
                val t = ((now - at) / 180f)
                if (t < 0) { scale = 0.55f; alpha = 0f } else if (t < 1) { scale = 0.55f + 0.45f * pop.getInterpolation(t); alpha = min(1f, t * 5) } else landedAt[i] = -1
            }
            if (pressedStar == i) scale *= 0.9f
            canvas.save()
            canvas.translate(left + cell / 2, height / 2f)
            canvas.scale(scale, scale)
            val color = (p.ink and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)
            Stars.draw(canvas, fills[i], -size / 2, -size / 2, size, color)
            canvas.restore()
        }
        if (value > 0) {
            var s = 1f
            if (numberAt >= 0) {
                val t = (now - numberAt) / 120f
                if (t < 1) s = 1.28f - 0.28f * t else numberAt = -1
            }
            number.textSize = Tokens.sp(context, 26f) * u
            number.color = p.ink
            val words = starsLabel(value)
            val cx = starLeft(4) + cell + Tokens.dpf(context, 2f) * u + Tokens.dpf(context, 20f) * u
            canvas.save()
            canvas.scale(s, s, cx, height / 2f)
            val fm = number.fontMetrics
            canvas.drawText(words, cx - number.measureText(words) / 2, height / 2f - (fm.ascent + fm.descent) / 2, number)
            canvas.restore()
        }
        if (sparksAt >= 0) {
            val t = (now - sparksAt) / 350f
            if (t >= 1) sparksAt = -1
            else if (t >= 0) {
                val cx = starLeft(4) + cell / 2
                val cy = height / 2f
                val spark = Tokens.dpf(context, 10f)
                val e = 1 - (1 - t) * (1 - t)
                SPARKS.forEachIndexed { k, (dx, dy) ->
                    val f = 0.5f + 0.5f * e
                    val x = cx + Tokens.dpf(context, dx.toFloat()) * f
                    val y = cy + Tokens.dpf(context, dy.toFloat()) * f
                    val sc = 1f - 0.4f * e
                    canvas.save()
                    canvas.translate(x, y)
                    canvas.rotate(90f * e + k)
                    canvas.scale(sc, sc)
                    val color = (p.ink and 0x00FFFFFF) or (((1 - t) * 255).toInt() shl 24)
                    Stars.draw(canvas, Stars.FULL, -spark / 2, -spark / 2, spark, color)
                    canvas.restore()
                }
            }
        }
        if (landedAt.any { it >= 0 } || numberAt >= 0 || sparksAt >= 0) postInvalidateOnAnimation()
    }

    private companion object {
        /** The ids of TalkBack's "1 star" to "5 stars" actions (any ids of the app's own). */
        val STAR_ACTIONS = intArrayOf(0x4C495201, 0x4C495202, 0x4C495203, 0x4C495204, 0x4C495205)
        /** The seven small stars' ways out of the fifth, 26 to 52 dp. */
        val SPARKS: List<Pair<Int, Int>> = listOf(-150, -115, -80, -45, -10, 25, 60).mapIndexed { i, degrees ->
            val distance = 26 + (i * 11) % 27
            val angle = Math.toRadians(degrees.toDouble())
            (cos(angle) * distance).roundToInt() to (sin(angle) * distance).roundToInt()
        }
    }
}

/**
 * The foot of a rating sheet: the day finished, a key that opens the calendar, and Remove review beside it, or under it
 * where the font is too large for both. No Save or Done: the sheets save as they close, a removal too, so stars taken
 * off by mistake are tapped on again. `form` is the form the row belongs to, asked each time: the one in front, where
 * they page.
 */
internal class DateRow(context: Context, private val form: () -> RateForm?) : LinearLayout(context) {
    private val date = WideKey(context, "", icon = Icon.Calendar, chevron = false)
    private val remove = WideKey(context, Strings.Reviews.REMOVE_REVIEW, chevron = false)

    init {
        clipChildren = false
        clipToPadding = false
        date.onTap { form()?.pickDay() }
        remove.onTap { form()?.remove() }
        addView(date)
        addView(remove)
        stack(false)
        follow()
    }

    private fun stack(on: Boolean) {
        orientation = if (on) VERTICAL else HORIZONTAL
        val gap = Tokens.dp(context, Tokens.GAP)
        date.layoutParams = if (on) LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            else LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        remove.layoutParams = if (on) LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap }
            else LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = gap }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        date.measure(any, any)
        remove.measure(any, any)
        // The date's words may stand a little smaller beside the key, as a key's words do.
        fun shapeW(key: View) = key.measuredWidth - 2 * key.shapeRoom
        val tight = shapeW(date) * LEAST + Tokens.dp(context, Tokens.GAP) + shapeW(remove) > MeasureSpec.getSize(widthMeasureSpec)
        if (tight != (orientation == VERTICAL)) stack(tight)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Shows the day of the form in front and whether it has stars to take off, and follows both. */
    fun follow() {
        val f = form() ?: return
        date.text = f.dateWords()
        f.onDay = { words -> date.text = words }
        remove.isEnabled = f.removable
        f.onRemovable = { on -> remove.isEnabled = on }
    }

    private companion object {
        /** The least of its own width the date's key may have beside the other. */
        const val LEAST = 0.85f
    }
}
