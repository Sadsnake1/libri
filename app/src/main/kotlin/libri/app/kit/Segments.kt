package libri.app.kit

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Choices in one raised track, the chosen one a pill pressed in inside it that slides to the one tapped. Each option is
 * a radio button to TalkBack, said by its words, or by [spoken] where the words are a sign (an arrow). [selected] -1 is
 * none chosen (the sleep timer off): no pill, and the first pick shows in place.
 */
class Segments(context: Context, private val labels: List<String>, spoken: List<String>? = null) : LinearLayout(context) {
    var selected: Int = 0
        set(value) {
            if (field == value) return
            field = value
            slideTo(value)
            for (i in 0 until childCount) getChildAt(i).invalidate()
        }
    private var pick: ((Int) -> Unit)? = null
    private val density = resources.displayMetrics.density
    /** Room round the track for its shadows. */
    private val room = ceil(Surface.margin(Tokens.LIFT_KEY_WIDE * density)).toInt()
    /** Its margins pulled in by the room, so the track's edges line up with the boxes and keys above and below it. */
    private val rooms = Room(room)
    private val inset = Tokens.dpf(context, 4f)
    /** Where the raised pill stands, in options (0 at the first; between two while it slides). */
    private var at = 0f
    private var slide: ValueAnimator? = null
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    private val wordsSize = words.textSize

    /** One word too wide for `room` px is set smaller (to 70%), never broken over two lines; words with a space wrap instead. */
    private fun fit(label: String, room: Float) {
        words.textSize = wordsSize
        if (' ' in label) return
        val w = words.measureText(label)
        if (w > room && room > 0f) words.textSize = wordsSize * maxOf(0.7f, room / w)
    }
    /** Each option's words, wrapped where one line does not hold them in its share of the track. */
    private val lines = labels.map { KeyLines(words, centered = true) }

    init {
        orientation = HORIZONTAL
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        clipChildren = false
        clipToPadding = false
        setPadding(room + inset.toInt(), room + inset.toInt(), room + inset.toInt(), room + inset.toInt())
        labels.forEachIndexed { i, label ->
            addView(Option(context, i, spoken?.getOrNull(i) ?: label), LayoutParams(0, Tokens.dp(context, OPTION_H), 1f))
        }
    }

    override fun setLayoutParams(params: ViewGroup.LayoutParams) {
        rooms.grow(params)
        super.setLayoutParams(params)
    }

    fun onPick(action: (Int) -> Unit) { pick = action }

    /** Every option as tall as the one that needs most lines, so a long label at a large font size wraps, never cut. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (notes == null && marks == null && childCount > 0 && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val share = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight) / childCount.toFloat()
            // Measured in the chosen one's weight, the wider, so a label does not change its lines when picked.
            words.typeface = context.libri.type.ui(600)
            var tallest = 0f
            val room = share - 2 * Tokens.dpf(context, OPTION_SIDE)
            labels.forEachIndexed { i, label -> fit(label, room); tallest = maxOf(tallest, lines[i].measure(label, room)) }
            words.textSize = wordsSize
            val h = maxOf(Tokens.dpf(context, OPTION_H), tallest + 2 * Tokens.dpf(context, KeyLines.PAD)).toInt()
            for (i in 0 until childCount) (getChildAt(i).layoutParams as LayoutParams).height = h
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** The least width, in px, that holds every option's words (or icon) on one line, with air inside the pill; the shadow's room apart. */
    fun needs(): Int {
        words.typeface = context.libri.type.ui(600)
        words.textSize = wordsSize
        val widest = if (marks != null) Tokens.dpf(context, ICON_DP) else labels.maxOf { words.measureText(it) }
        return ceil(childCount * (widest + 2 * Tokens.dpf(context, OPTION_AIR))).toInt() + 2 * inset.toInt()
    }

    /** A second, smaller line under each option's words (the books it shows), or none. */
    fun notes(notes: List<String>) {
        this.notes = notes
        for (i in 0 until childCount) {
            val o = getChildAt(i)
            o.layoutParams = (o.layoutParams as LayoutParams).apply { height = Tokens.dp(context, OPTION_NOTED_H) }
            o.contentDescription = "${labels[i]}, ${notes.getOrNull(i) ?: ""}"
        }
        requestLayout()
        invalidate()
    }
    private var notes: List<String>? = null
    private val small = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }

    /** An icon in place of each option's words, turned by its degrees (the up arrow turned, as no left or right one ships). */
    fun icons(icons: List<Pair<Icon, Float>>, scales: List<Float> = emptyList()) {
        marks = icons
        markScales = scales
        drawn.clear()
        for (i in 0 until childCount) getChildAt(i).invalidate()
    }
    private var marks: List<Pair<Icon, Float>>? = null
    /** Each icon's size against [ICON_DP], for an icon drawn smaller than its neighbors within its box (1 when not given). */
    private var markScales: List<Float> = emptyList()
    private val drawn = HashMap<Icon, Drawable>()

    /** Off, the track stands gray and the pill level. */
    fun enabled(on: Boolean) {
        isEnabled = on
        for (i in 0 until childCount) getChildAt(i).isEnabled = on
        invalidate()
    }

    private fun slideTo(i: Int) {
        slide?.cancel()
        if (!isLaidOut || Tokens.calm || i < 0 || at < 0f) { at = i.toFloat(); invalidate(); for (k in 0 until childCount) getChildAt(k).invalidate(); return }
        val from = at
        slide = ValueAnimator.ofFloat(at, i.toFloat()).apply {
            duration = Tokens.MOVE.toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                at = from + (i - from) * it.animatedFraction
                invalidate()
                // The words under the pill change color as it passes.
                for (k in 0 until childCount) getChildAt(k).invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val left = room.toFloat()
        val top = room.toFloat()
        val w = width - room * 2f
        val h = height - room * 2f
        // The track is the chosen pill's frame.
        Surface.shared.draw(canvas, left, top, w, h, h / 2, Tokens.LIFT_KEY_WIDE * density, 1f, p, density)
        if (childCount == 0 || at < 0f) return
        // The chosen one pressed in inside the track (level while disabled).
        val ow = (w - inset * 2) / childCount
        val oh = h - inset * 2
        val x = left + inset + ow * at
        if (isEnabled) Chosen.inset(canvas, x, top + inset, ow, oh, oh / 2, p, density)
        else Surface.shared.draw(canvas, x, top + inset, ow, oh, oh / 2, Tokens.LIFT_KEY_WIDE * density * 0.3f, 0f, p, density)
    }

    // Its onTouchEvent only refuses a touch while it is off; the platform's own click runs.
    @SuppressLint("ClickableViewAccessibility")
    private inner class Option(context: Context, private val index: Int, said: String) : View(context) {
        init {
            contentDescription = said
            isClickable = true
            isFocusable = true
            setOnClickListener {
                // Two choices are a toggle: a tap anywhere on the track switches it, the chosen one too.
                val to = if (labels.size == 2 && index == selected) 1 - index else index
                selected = to
                pick?.invoke(to)
            }
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.RadioButton"
            info.isCheckable = true
            info.isChecked = index == selected
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) return false
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val on = index == selected
            // Under the pill (all of it, or part while it slides) the words are in the page's color.
            val under = if (isEnabled) 1f - abs(at - index).coerceIn(0f, 1f) else 0f
            val color = if (!isEnabled) p.second else blend(p.muted, Chosen.on(p), under)
            marks?.getOrNull(index)?.let { (icon, degrees) ->
                val d = drawn.getOrPut(icon) { icon.drawable(context, color, ICON_DP * (markScales.getOrNull(index) ?: 1f)) }
                d.setTint(color)
                val s = d.bounds.width()
                canvas.save()
                canvas.rotate(degrees, width / 2f, height / 2f)
                canvas.translate((width - s) / 2f, (height - d.bounds.height()) / 2f)
                d.draw(canvas)
                canvas.restore()
                return
            }
            words.color = color
            val label = labels[index]
            // Fitted in the chosen one's weight, the wider, as it was measured.
            words.typeface = context.libri.type.ui(600)
            fit(label, width - 2 * Tokens.dpf(context, OPTION_SIDE))
            words.typeface = context.libri.type.ui(if (on) Chosen.WEIGHT else 500)
            val fm = words.fontMetrics
            val note = notes?.getOrNull(index)
            if (note == null) {
                lines[index].draw(canvas, label, width / 2f, height / 2f)
                return
            }
            // The words over the note, the two centered together.
            val sfm = small.fontMetrics
            val gap = Tokens.dpf(context, 2f)
            val wordsH = fm.descent - fm.ascent
            val total = wordsH + gap + (sfm.descent - sfm.ascent)
            val top = (height - total) / 2f
            canvas.drawText(label, (width - words.measureText(label)) / 2f, top - fm.ascent, words)
            small.color = color
            canvas.drawText(note, (width - small.measureText(note)) / 2f, top + wordsH + gap - sfm.ascent, small)
        }
    }

    private companion object {
        /** Each option's height inside the track, in dp: the track is a little taller. */
        const val OPTION_H = 40f
        /** The same with a note under the words. */
        const val OPTION_NOTED_H = 50f
        /** An icon's size in an option, in dp. */
        const val ICON_DP = 22f
        /** The room either side of an option's words, in dp. */
        const val OPTION_SIDE = 6f
        /** The same where a track may choose how wide it is ([needs]). */
        const val OPTION_AIR = 9f
    }
}
