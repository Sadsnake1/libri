package libri.app.kit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeProvider
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Lets a scrolling frame in a column reach up to the line of the bar above it and down to the line of what stands under
 * it, so what scrolls is cut at those lines. [over]: px from the line above down to the foot of the view the scroll
 * follows. [under]: px from the scroll's foot down to the next view's line (negative: it stops that far short). The air
 * reached into becomes the scroll's padding, so at rest the rows stand where they stood. Reckoned again when any of
 * [watch] is laid out and when the returned function is called (new insets).
 */
fun scrollToLines(scroll: View, over: () -> Int, under: () -> Int = { 0 }, watch: List<View> = emptyList()): () -> Unit {
    (scroll as? ViewGroup)?.clipToPadding = false
    // Drawn before the bars it runs under, so their shadows lie over what scrolls.
    scroll.translationZ = UNDER_BARS
    var base: IntArray? = null
    fun apply() {
        val lp = scroll.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val m = base ?: intArrayOf(lp.topMargin, lp.bottomMargin).also { base = it }
        val a = over()
        val b = under()
        val top = -a
        val bottom = -b
        val padTop = (a + m[0]).coerceAtLeast(0)
        val padBottom = (b + m[1]).coerceAtLeast(0)
        if (lp.topMargin == top && lp.bottomMargin == bottom && scroll.paddingTop == padTop && scroll.paddingBottom == padBottom) return
        lp.topMargin = top
        lp.bottomMargin = bottom
        scroll.setPadding(scroll.paddingLeft, padTop, scroll.paddingRight, padBottom)
        scroll.layoutParams = lp
    }
    for (v in watch) v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroll.post { apply() } }
    scroll.post { apply() }
    return { apply() }
}

/** A drawing order below the bars' (0): negative, so it casts no shadow of Android's own. */
const val UNDER_BARS = -1f

/**
 * A screen's top row: round keys at its ends, a title (and a quieter line under it) or a search field between them. The
 * screen adds the status bar's height on top with [inset].
 */
class TopRow(context: Context, private val heightDp: Float = Tokens.TOP_ROW, private val gapDp: Float = Tokens.GAP) : LinearLayout(context) {
    private var titleView: Label? = null
    private var underView: Label? = null
    /** The size of the quieter line under the title, set before the first [title]: the reader's chapter is smaller. */
    var underSize: Float = Tokens.SMALL
    private var titleBlock: View? = null
    private var middle: View? = null
    private var top = 0

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        val side = Tokens.dp(context, Tokens.SIDE)
        setPadding(side, 0, side, 0)
    }

    /** Room for the status bar above the row, and the screen's side insets. */
    fun inset(top: Int, left: Int = 0, right: Int = 0) {
        this.top = top
        val side = Tokens.dp(context, Tokens.SIDE)
        setPadding(side + left, top, side + right, 0)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        endRooms()
        // Its own height, or more where its words need it at a large font size: never cutting them.
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        var need = Tokens.dp(context, heightDp)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            need = maxOf(need, c.measuredHeight + lp.topMargin + lp.bottomMargin)
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(need + top, MeasureSpec.EXACTLY))
    }

    /**
     * In a boxed bar the whole row wide, the part at each end gets on its outer side the room its cell has on its inner
     * one, half the gap to its neighbor, so a key at an end (Back, the dots) stands in its cell's middle as the rest do.
     */
    private fun endRooms() {
        // Added to the margins a part already has (its shadow's room pulls them in), and taken off again first.
        (leftRoomed?.layoutParams as? LayoutParams)?.let { it.leftMargin -= leftGiven }
        (rightRoomed?.layoutParams as? LayoutParams)?.let { it.rightMargin -= rightGiven }
        leftRoomed = null
        rightRoomed = null
        if (!boxedNow || besideBox()) return
        var first: View? = null
        var second: View? = null
        var beforeLast: View? = null
        var last: View? = null
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (first == null) first = v else if (second == null) second = v
            beforeLast = last
            last = v
        }
        if (first == null || second == null || beforeLast == null || last == null) return
        // Both before either is given, as a row of two shares its one gap.
        val atStart = shownGap(first, second) / 2
        val atEnd = shownGap(beforeLast, last) / 2
        if (first.tag == START) { leftGiven = atStart; (first.layoutParams as LayoutParams).leftMargin += atStart; leftRoomed = first }
        if (boxable(last)) { rightGiven = atEnd; (last.layoutParams as LayoutParams).rightMargin += atEnd; rightRoomed = last }
    }

    /** The px between two neighbors as they show, their shadows' rooms left out. */
    private fun shownGap(a: View, b: View): Int {
        val between = (a.layoutParams as LayoutParams).rightMargin + (b.layoutParams as LayoutParams).leftMargin
        return (between + ((a as? Part)?.room ?: 0) + ((b as? Part)?.room ?: 0)).coerceAtLeast(0)
    }

    private var leftRoomed: View? = null
    private var rightRoomed: View? = null
    private var leftGiven = 0
    private var rightGiven = 0

    /** The back key at the start; `said` where Back alone does not say where it goes. */
    fun back(said: String = Strings.Common.BACK, action: () -> Unit): Key {
        val k = Key(context, Icon.Back, said).apply { tag = START }
        k.onTap(action)
        addView(k, 0, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return k
    }

    /** The title, and a quieter line under it, between the keys; set again to change them. `big` sets a screen's name (18). */
    fun title(text: String, under: String = "", big: Boolean = false) {
        val t = titleView
        if (t != null) {
            // Set only when it changed: a new text asks the whole window for a layout, at every page turn.
            if (t.text.toString() != text) t.text = text
            underView?.let { u ->
                if (u.text.toString() != under) u.text = under
                u.visibility = if (under.isEmpty()) GONE else VISIBLE
            }
            return
        }
        val block = LinearLayout(context).apply { orientation = VERTICAL }
        val title = Label(context, if (big) Tokens.TITLE else Tokens.BODY, 600).oneLine().apply { this.text = text }
        val small = Label(context, underSize, muted = true).oneLine().apply { this.text = under; visibility = if (under.isEmpty()) GONE else VISIBLE }
        block.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        block.addView(small, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = Tokens.dp(context, 2f) })
        titleView = title
        underView = small
        titleBlock = block
        placeMiddle(block)
        // First in the row (a tab's own row, with no back key before it): in from the row's start as a card's title is.
        if (indexOfChild(block) == 0) block.setPaddingRelative(Tokens.dp(context, Tokens.S5), 0, 0, 0)
    }

    fun search(field: SearchField) = placeMiddle(field)

    private fun placeMiddle(v: View) {
        middle?.let { removeView(it) }
        middle = v
        val at = afterStart()
        addView(v, at, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            // None in a row whose parts stand close ([gapDp] 0), so the key before it and the one after are as wide.
            if (at > 0 && gapDp > 0f) leftMargin = Tokens.dp(context, 12f)
        })
    }

    private fun afterStart(): Int {
        var at = 0
        while (at < childCount && getChildAt(at) is Key && getChildAt(at).tag == START) at++
        return at
    }

    /** A view at the end of the row, after the keys there so far (the player's chapter on). */
    fun item(v: View) {
        if (middle == null) placeMiddle(View(context))
        addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(context, gapDp) })
    }

    fun action(icon: Icon, said: String, action: () -> Unit): Key {
        val k = Key(context, icon, said)
        k.onTap(action)
        item(k)
        return k
    }

    /**
     * The row in boxes, as the foot's pill is: each run of keys side by side, with the title among them, in one box, the
     * keys flat cells where the style says. A search field and a part at the row's end are cells of the same box.
     */
    var boxed: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            inBoxes()
            invalidate()
        }

    private val boxedNow: Boolean get() = boxed || Style.of(context.libri.palette.dark).boxedTop

    private fun boxable(v: View): Boolean = v is Part || v is WideKey || v is SearchField || v === titleBlock || v === boxedMiddle

    /** What [middle] put between the keys to go in their box (the player's chapter). */
    private var boxedMiddle: View? = null

    /** A key at the start, before the middle. */
    fun start(k: Key) {
        k.tag = START
        addView(k, afterStart(), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun middle(v: View) {
        boxedMiddle = v
        placeMiddle(v)
    }

    private fun inBoxes() {
        val on = boxedNow
        for (i in 0 until childCount) getChildAt(i).let { v -> putInBox(v, on && boxable(v)) }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        putInBox(child, boxedNow && boxable(child))
    }

    private fun putInBox(v: View, on: Boolean) {
        (v as? Part)?.inBox = on
        (v as? SearchField)?.inBox = on
    }

    private val box = RectF()

    /** Where a child shows: a part's shape, without the room round it for its shadow. */
    private fun shownLeft(v: View): Float = v.left + ((v as? Part)?.room ?: 0).toFloat()
    private fun shownRight(v: View): Float = v.right - ((v as? Part)?.room ?: 0).toFloat()

    private fun ownBox(v: View): Boolean = v is SearchField || v is Part ||
        (v is ViewGroup && (0 until v.childCount).any { ownBox(v.getChildAt(it)) })

    /** The runs of boxed children side by side, each with a key in it (a title alone is not boxed). */
    private fun groups(): List<List<View>> {
        val out = mutableListOf<List<View>>()
        var run = mutableListOf<View>()
        fun close() { if (run.any { it is Key }) out += run; run = mutableListOf() }
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (v.visibility == VISIBLE && boxable(v)) run += v else close()
        }
        close()
        return out
    }

    /** The box `child` stands in, in this row's coordinates, into [out]; false when there is none. */
    fun boxAround(child: View, out: RectF): Boolean {
        if (!boxedNow) return false
        val run = groups().firstOrNull { child in it } ?: return false
        boxOf(run, out)
        return true
    }

    /**
     * The box round a run of children: a key high where a box of another kind stands beside it, BOX_ROW with a title's
     * under-line or a middle of the row's own, else [BAR].
     */
    private fun boxOf(run: List<View>, out: RectF) {
        val d = resources.displayMetrics.density
        val pad = BOX_PAD * d
        val cy = (paddingTop + height) / 2f
        val beside = besideBox()
        val tall = tallBox()
        val h = (if (boxDp > 0f) boxDp else if (beside) Tokens.KEY else if (tall) Tokens.BOX_ROW else BAR) * d
        out.set(shownLeft(run.first()) - pad, cy - h / 2, shownRight(run.last()) + pad, cy + h / 2)
        // A screen's bar runs the whole row, in line with what is under it, not out past it by its room: the reader's too.
        if (!beside) {
            val shown = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
            if (run.first() === shown.firstOrNull()) out.left = paddingLeft.toFloat()
            if (run.last() === shown.lastOrNull()) out.right = (width - paddingRight).toFloat()
        }
    }

    /** The box's height in dp when the screen asks for one (the Contents drawer's foot, as high as its tabs); 0, by its kind. */
    var boxDp = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    /** The height of the row's box in px, a key's where the row is not boxed: what stands beside the row is made as tall. */
    val boxHeight: Int
        get() = ((if (!boxedNow) Tokens.KEY else if (boxDp > 0f) boxDp else if (besideBox()) Tokens.KEY else if (tallBox()) Tokens.BOX_ROW else BAR) *
            resources.displayMetrics.density).roundToInt()

    /** The foot of the row's box (of its keys where it is not boxed), in px from the row's top: where the bar ends to the eye. */
    val boxBottom: Int get() = ((paddingTop + height) / 2f + boxHeight / 2f).roundToInt()
    /** The air under the row's box, in px: from its line to the row's foot (none before it is laid out). */
    val airUnder: Int get() = if (height == 0 || visibility == View.GONE) 0 else (height - boxBottom).coerceAtLeast(0)
    /** The air over the row's box, in px: from the row's top (under the status bar's room) to its line. */
    val airOver: Int get() = if (height == 0 || visibility == View.GONE) 0 else (boxBottom - boxHeight).coerceAtLeast(0)

    /** Whether a box of another kind stands beside the keys' box (then the box is a key high). */
    private fun besideBox(): Boolean = (0 until childCount).any { i -> getChildAt(i).let { v -> v.visibility == VISIBLE && !boxable(v) && ownBox(v) } }

    private fun tallBox(): Boolean = underView?.visibility == VISIBLE || boxedMiddle != null

    override fun dispatchDraw(canvas: Canvas) {
        val p = context.libri.palette
        val d = resources.displayMetrics.density
        val runs = if (boxedNow) groups() else emptyList()
        for (run in runs) {
            boxOf(run, box)
            Surface.shared.draw(canvas, box.left, box.top, box.width(), box.height(), box.height() / 2, Tokens.LIFT_CARD * d, 1f, p, d)
            val under = paper
            if (under != null && Style.of(p.dark).pageBoxes) {
                canvas.save()
                Surface.shared.clipInside(canvas, box.left, box.top, box.width(), box.height(), box.height() / 2, box.height() / 2, p, d)
                under(canvas, this)
                canvas.restore()
            }
        }
        super.dispatchDraw(canvas)
        if (Style.of(p.dark).separators) for (run in runs) {
            boxOf(run, box)
            for (i in 1 until run.size) Surface.shared.separator(canvas, (shownRight(run[i - 1]) + shownLeft(run[i])) / 2f, box.top, box.bottom, p, d)
        }
    }

    /** Draws a book's paper under this row's area, for its box in the page's paper (Style.pageBoxes); null, the surface. */
    var paper: ((Canvas, View) -> Unit)? = null

    fun paint() {
        inBoxes()
        titleView?.paint()
        underView?.paint()
        invalidate()
        for (i in 0 until childCount) getChildAt(i).invalidate()
    }

    companion object {
        private const val START = "start"
        /** The boxed row's room round its keys, in dp: a row set in line with another box pads its keys by it. */
        const val BOX_PAD = 6f
        /** A screen's boxed bar's height, in dp: the reader's, with its chapter under the title, for every bar. */
        const val BAR = Tokens.BOX_ROW
    }
}

/**
 * The long pill at a screen's foot, over Android's strip, which it paints under itself ([strip]). Content scrolls under
 * it and fades out above it; from the pill's middle down the band is solid. It holds up to four keys ([tools]), spread
 * evenly, and a book's [CountWell] at its squarer right end.
 */
class FootPill(context: Context) : ViewGroup(context) {
    private val density = resources.displayMetrics.density
    private val lift = Tokens.LIFT_CARD * density
    /** The room above the pill for its shadow, in px. */
    private val room = ceil(Surface.margin(lift) * 0.7f).toInt()
    /** The pill's height in px: as tall as a boxed top row's box where top rows are boxed, else the long pill's. */
    private val pillH: Float get() = (if (Style.of(context.libri.palette.dark).boxedTop) Tokens.BOX_ROW else Tokens.PILL) * density
    private var strip = 0
    private val keys = ArrayList<Key>()
    private var well: CountWell? = null
    private val fill = Paint()

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        clipChildren = false
        clipToPadding = false
    }

    /** A line under the pill, its first part strong; with one the pill stands Tokens.PILL_RAISE higher. */
    private var note: String? = null
    private var noteStrong = ""

    fun note(strong: String, rest: String) {
        val next = strong + rest
        if (note == next && noteStrong == strong) return
        val relayout = note == null
        note = next
        noteStrong = strong
        contentDescription = next
        if (relayout) requestLayout()
        invalidate()
    }
    private val veil = Paint()
    private var veilKey = 0L
    /** Solid surface from the pill's middle down (a screen's own ground); off over a book's page, only the fade shows. */
    var groundBelow = true
        set(value) { if (field != value) { field = value; invalidate() } }
    /** A solid frame of the surface from the top of its room down, no fade: a book's foot bar, mirroring its top bar. */
    var frame = false
        set(value) { if (field != value) { field = value; invalidate() } }
    /** The pill alone, floating on the page: no frame, fade or ground. */
    var bare = false
    /** The keys alone on the ground, no pill round them (the player's foot), spread as the cells would be. */
    var plain = false
        set(value) { if (field != value) { field = value; requestLayout(); invalidate() } }

    /** Draws a book's paper under this pill's area, for the pill in the page's paper (Style.pageBoxes); null, the surface. */
    var paper: ((Canvas, View) -> Unit)? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    private val noteWords = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }
    private val raise: Float get() = if (note != null) Tokens.PILL_RAISE * density else 0f

    /** Android's strip under the pill, in px (the screen's bottom inset). */
    fun strip(px: Int) {
        if (strip == px) return
        strip = px
        requestLayout()
    }

    /** The height the pill and its air take, the strip included, in px; its shadow's room above is not counted. */
    val covers: Int get() = (pillH + Tokens.PILL_GAP * density + raise).roundToInt() + strip

    /** What a page scrolling under the pill leaves free at its foot, in px: a frame hides its shadow's room too. */
    val clear: Int get() = covers + if (frame) room else 0

    /** The pill's keys, left to right, and a book's page count at its right end, as cells of the pill (Part.inBox). */
    fun tools(keys: List<Key>, well: CountWell? = null) {
        removeAllViews()
        this.keys.clear()
        this.keys += keys
        this.well = well
        wide = null
        for (k in keys) {
            addView(k)
            k.inBox = true
        }
        well?.let { addView(it); it.inBox = true }
        requestLayout()
    }

    /** A wide cell among the keys, after the first `at` of them, taking the room they leave (the share screen's Books). */
    private var wide: Part? = null
    private var wideAt = 0
    /** Where the cells meet, in px, while there is a wide one: the lines between them stand there. */
    private val edges = ArrayList<Float>()

    /** Keys with a wide cell among them: each key a cell [KEY_CELL] times the pill's height wide, the wide one the rest. */
    fun tools(keys: List<Key>, wide: Part, at: Int) {
        tools(keys)
        this.wide = wide
        wideAt = at.coerceIn(0, keys.size)
        addView(wide)
        wide.inBox = true
        requestLayout()
    }

    private fun keyCell(): Float = pillH * KEY_CELL

    private val pillLeft get() = Tokens.PILL_SIDE * density
    private val pillRight get() = width - Tokens.PILL_SIDE * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        wide?.let { cell ->
            // As wide as the room the keys leave, as tall as the pill, its shadow's room round it.
            val across = MeasureSpec.getSize(widthMeasureSpec) - 2 * Tokens.PILL_SIDE * density - keys.size * keyCell()
            cell.measure(MeasureSpec.makeMeasureSpec(across.roundToInt() + 2 * cell.room, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(pillH.roundToInt() + 2 * cell.room, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), room + covers)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val pad = Tokens.PILL_PAD * density
        val cy = room + pillH / 2
        val cell = wide
        if (cell != null) {
            // Left to right: the keys before the wide cell, it, the keys after; each key in the middle of its cell.
            edges.clear()
            var x = pillLeft
            val order = keys.take(wideAt) + listOf<View>(cell) + keys.drop(wideAt)
            order.forEachIndexed { i, v ->
                if (i > 0) edges += x
                val cw = if (v === cell) cell.measuredWidth - 2f * cell.room else keyCell()
                val left = (x + cw / 2f - v.measuredWidth / 2f).roundToInt()
                val top = (cy - v.measuredHeight / 2f).roundToInt()
                v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
                x += cw
            }
            return
        }
        val w = well
        if (plain || Style.of(context.libri.palette.dark).separators) {
            // Cells all as wide, each part in the middle of its own (plain: the same places, no lines).
            val parts = keys + listOfNotNull(w)
            if (parts.isEmpty()) return
            val share = (pillRight - pillLeft) / parts.size
            parts.forEachIndexed { i, k ->
                val x = (pillLeft + share * (i + 0.5f) - k.measuredWidth / 2f).roundToInt()
                val y = (cy - k.measuredHeight / 2f).roundToInt()
                k.layout(x, y, x + k.measuredWidth, y + k.measuredHeight)
            }
            return
        }
        var end = pillRight - pad
        if (w != null) {
            val shapeW = w.measuredWidth - 2 * w.room
            val x = (end - shapeW).roundToInt() - w.room
            val y = (cy - w.measuredHeight / 2f).roundToInt()
            w.layout(x, y, x + w.measuredWidth, y + w.measuredHeight)
            end -= shapeW
        }
        if (keys.isEmpty()) return
        if (w != null) {
            // From the pill's left, one after another: the keys as far apart as the room before the page count lets them.
            var left = pillLeft + pad
            var shapes = 0f
            for (k in keys) shapes += k.measuredWidth - 2 * k.room
            val gap = maxOf(12 * density, (end - left - shapes) / keys.size)
            for (k in keys) {
                val shapeW = k.measuredWidth - 2 * k.room
                val x = left.roundToInt() - k.room
                val y = (cy - k.measuredHeight / 2f).roundToInt()
                k.layout(x, y, x + k.measuredWidth, y + k.measuredHeight)
                left += shapeW + gap
            }
            return
        }
        val share = (pillRight - pillLeft - 2 * pad) / keys.size
        keys.forEachIndexed { i, k ->
            val x = (pillLeft + pad + share * (i + 0.5f) - k.measuredWidth / 2f).roundToInt()
            val y = (cy - k.measuredHeight / 2f).roundToInt()
            k.layout(x, y, x + k.measuredWidth, y + k.measuredHeight)
        }
    }

    /** The pill takes taps on itself, so they do not fall through to the page. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = event.y >= room

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        // The fade above the pill, then the solid surface from its middle down (a new gradient only when the size or the theme changes).
        val solidFrom = room + pillH / 2
        val key = (height.toLong() shl 32) or (p.surface.toLong() and 0xFFFFFFFFL)
        if (key != veilKey) {
            veilKey = key
            veil.shader = LinearGradient(0f, 0f, 0f, solidFrom, p.surface and 0x00FFFFFF, p.surface, Shader.TileMode.CLAMP)
        }
        fill.color = p.surface
        if (bare) {
            // The pill alone on the page.
        } else if (frame) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        } else {
            canvas.drawRect(0f, 0f, width.toFloat(), solidFrom, veil)
            if (groundBelow) canvas.drawRect(0f, solidFrom, width.toFloat(), height.toFloat(), fill)
        }
        note?.let { n ->
            val rest = n.removePrefix(noteStrong)
            noteWords.typeface = context.libri.type.ui(600)
            val strongW = noteWords.measureText(noteStrong)
            noteWords.typeface = context.libri.type.ui(500)
            val restW = noteWords.measureText(rest)
            val fm = noteWords.fontMetrics
            // 4 under the pill's air, the line 18 high.
            val cy = room + pillH + Tokens.PILL_GAP * density + 13 * density
            val base = cy - (fm.ascent + fm.descent) / 2f
            var x = width / 2f - (strongW + restW) / 2f
            noteWords.typeface = context.libri.type.ui(600)
            noteWords.color = p.ink
            canvas.drawText(noteStrong, x, base, noteWords)
            x += strongW
            noteWords.typeface = context.libri.type.ui(500)
            noteWords.color = p.muted
            canvas.drawText(rest, x, base, noteWords)
        }
        // An end by a rounded-square key, or by the page count, is squarer, the pill's edge running round it evenly.
        fun bySquare(k: Key?): Float? = k?.cornerDp?.takeIf { it >= 0f }?.let { (it + Tokens.PILL_PAD) * density }
        // A wide cell at an end has no key's corner to follow: that end is the pill's own.
        val leftEnd = (if (wide != null && wideAt == 0) null else bySquare(keys.firstOrNull())) ?: pillH / 2
        val rightEnd = if (well != null) Tokens.PILL_END_BY_WELL * density
            else (if (wide != null && wideAt == keys.size) null else bySquare(keys.lastOrNull())) ?: pillH / 2
        if (plain) return
        Surface.shared.draw(canvas, pillLeft, room.toFloat(), pillRight - pillLeft, pillH, leftEnd, rightEnd, lift, 1f, p, density)
        val st = Style.of(p.dark)
        val under = paper
        if (under != null && st.pageBoxes) {
            canvas.save()
            Surface.shared.clipInside(canvas, pillLeft, room.toFloat(), pillRight - pillLeft, pillH, leftEnd, rightEnd, p, density)
            under(canvas, this)
            canvas.restore()
        }
        // Lines between the cells, halfway between their middles as the cells are all as wide.
        if (st.separators && wide != null) {
            for (x in edges) Surface.shared.separator(canvas, x, room.toFloat(), room + pillH, p, density)
        } else if (st.separators) {
            val cells = (keys + listOfNotNull(well)).filter { it.visibility == VISIBLE }.sortedBy { it.left }
            for (i in 1 until cells.size) {
                val a = cells[i - 1]
                val b = cells[i]
                Surface.shared.separator(canvas, (a.left + a.right + b.left + b.right) / 4f, room.toFloat(), room + pillH, p, density)
            }
        }
    }

    /** After a theme change: its height follows the style. */
    fun paint() {
        requestLayout()
        invalidate()
        for (i in 0 until childCount) getChildAt(i).invalidate()
    }

    companion object {
        /** A key's cell beside a wide one, against the pill's height. */
        const val KEY_CELL = 1.4f
    }
}

/** A color part way from `a` to `b`. */
internal fun blend(a: Int, b: Int, t: Float): Int {
    val k = t.coerceIn(0f, 1f)
    fun ch(s: Int) = ((((a shr s) and 0xFF) + (((b shr s) and 0xFF) - ((a shr s) and 0xFF)) * k).roundToInt() and 0xFF) shl s
    return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
}

/**
 * The shelf's tabs at the screen's foot: a raised frame, each tab's word in capitals, the open one pressed in. The box,
 * the bold and the ink follow a [Pager]'s swipe as it happens ([slide]); a tap on a word opens its tab.
 */
class ShelfTabs(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val room = ceil(SHADOW * density).toInt()
    private var names: List<String> = emptyList()
    private var pick: ((Int) -> Unit)? = null
    var selected: Int = 0
        set(value) { val was = field; field = value; position = value.toFloat(); invalidate(); if (was != value) targets?.changed() }
    /** Off while the shelf's search shows its own page: no tab is marked then, and a tap on any opens it. */
    var marked: Boolean = true
        set(value) { if (field != value) { field = value; invalidate(); targets?.changed() } }
    private var position = 0f
    private val words = textPaint(context, Tokens.KEY_TEXT, 500).apply { letterSpacing = 0.14f }
    private var downX = 0f
    private var targets: DrawnTargets? = null

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    /** The screen's side insets (a phone on its side), added to the bar's own side room; at the foot, Android's strip under it. */
    fun inset(left: Int, right: Int, bottom: Int = 0) {
        if (paddingLeft == left && paddingRight == right && paddingBottom == bottom) return
        setPadding(left, 0, right, bottom)
        requestLayout()
        invalidate()
    }

    fun tabs(names: List<String>, onPick: (Int) -> Unit) {
        this.names = names
        pick = onPick
        targets = DrawnTargets(this, object : DrawnTargets.Targets {
            override fun count() = names.size
            override fun label(i: Int) = names[i]
            override fun bounds(i: Int, out: Rect) {
                val (l, r) = span(i)
                out.set(l.toInt(), 0, r.toInt(), height)
            }
            override fun role(i: Int) = "android.widget.TextView"
            override fun checked(i: Int) = marked && i == selected
            override fun pick(i: Int): Boolean { selected = i; pick?.invoke(i); return true }
            override fun hostRole() = "android.widget.TabWidget"
        })
        invalidate()
    }

    /** Follows a swipe in progress: `position` plus a fraction toward the next tab. */
    fun slide(position: Int, fraction: Float) {
        this.position = position + fraction
        invalidate()
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = targets ?: super.getAccessibilityNodeProvider()

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = targets?.hover(event) == true || super.dispatchHoverEvent(event)

    private val frameH: Float get() = FRAME * density

    /** The air over the frame, in px: from the bar's top down to the frame's line, where the pages over it are cut. */
    val airOver: Int get() = (GAP_ABOVE * density).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Its shadow's room and Android's strip (the bottom padding) under it.
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), frameH.roundToInt() + room + airOver + paddingBottom)
    }

    private val frameLeft get() = paddingLeft + Tokens.SIDE * density
    private val frameRight get() = width - paddingRight - Tokens.SIDE * density

    private val placeW get() = (frameRight - frameLeft) / names.size.coerceAtLeast(1)

    private fun span(i: Int): Pair<Float, Float> = frameLeft + i * placeW to frameLeft + (i + 1) * placeW

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = event.x
            MotionEvent.ACTION_UP -> if (abs(event.x - downX) < ViewConfiguration.get(context).scaledTouchSlop && names.isNotEmpty()) {
                val tab = ((event.x - frameLeft) / placeW).toInt()
                if (event.x >= frameLeft && tab in names.indices && (tab != selected || !marked)) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    // The words go with the pages' glide (slide); the tab is the selected one when it ends.
                    pick?.invoke(tab)
                }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (names.isEmpty()) return
        val p = context.libri.palette
        val top = GAP_ABOVE * density
        val h = frameH
        val left = frameLeft
        val right = frameRight
        // The open tab pressed in where the pages stand (between two while they slide); no lines between the places.
        Surface.shared.draw(canvas, left, top, right - left, h, h / 2, Tokens.LIFT_CARD * density, 1f, p, density)
        val inset = Tokens.dpf(context, CHOSEN_INSET)
        val ow = (right - left - 2 * inset) / names.size
        val oh = h - 2 * inset
        // Past the last tab on the way round to the first: the box leaves at the right as it comes in at the left.
        if (marked) {
            canvas.save()
            canvas.clipRect(left + inset, top, right - inset, top + h)
            Chosen.inset(canvas, left + inset + ow * position, top + inset, ow, oh, oh / 2, p, density)
            if (position > names.size - 1) Chosen.inset(canvas, left + inset + ow * (position - names.size), top + inset, ow, oh, oh / 2, p, density)
            canvas.restore()
        }
        val cy = top + h / 2
        // The words no wider than a place and no taller than the frame, all at the size the widest needs.
        words.textSize = Tokens.sp(context, Tokens.KEY_TEXT)
        words.typeface = context.libri.type.ui(700)
        val most = ow - 2 * Tokens.dpf(context, 8f)
        val widest = names.maxOfOrNull { words.measureText(it.uppercase()) - words.letterSpacing * words.textSize } ?: 0f
        val tall = words.fontMetrics.let { it.descent - it.ascent }
        val k = minOf(1f, if (widest > 0f) most / widest else 1f, (h - Tokens.dpf(context, 8f)) / tall)
        if (k < 1f) words.textSize *= k
        val fm = words.fontMetrics
        canvas.save()
        canvas.clipRect(left, top, right, top + h)
        for (i in names.indices) {
            // How near the pages stand to this tab's: 1 open, 0 a page or more away.
            val apart = abs(i - position).let { minOf(it, names.size - it) }
            val near = if (marked) 1f - apart.coerceIn(0f, 1f) else 0f
            val l = left + inset + i * ow
            val r = l + ow
            words.typeface = context.libri.type.ui(if (near > 0.5f) Chosen.WEIGHT else 500)
            val word = names[i].uppercase()
            // The spacing after the last letter is not part of the word: centered without it.
            val w = words.measureText(word) - words.letterSpacing * words.textSize
            words.color = blend(p.muted, p.ink, near)
            canvas.drawText(word, (l + r) / 2 - w / 2, cy - (fm.ascent + fm.descent) / 2f, words)
        }
        canvas.restore()
    }

    fun paint() = invalidate()

    companion object {
        /** The frame's height, the air over it, and the room under it for its shadow, in dp. */
        const val FRAME = Tokens.BOX_ROW
        private const val GAP_ABOVE = 8f
        /** The open tab's box inside the frame, in dp. */
        private const val CHOSEN_INSET = 4f
        private const val SHADOW = 6f
    }
}

/** Tabs inside a sheet or the drawer: a raised track, the open tab pressed in, sliding to the one picked in Tokens.SLIDE ms. */
class SheetTabs(context: Context, private val names: List<String>) : View(context) {
    /** An icon for each tab, drawn in place of its name (still said to TalkBack); null for the names. */
    var icons: List<Icon>? = null
        set(value) { field = value; iconDrawables.clear(); invalidate() }
    private val iconDrawables = HashMap<Int, Drawable>()
    var selected: Int = 0
        set(value) {
            val was = field
            field = value
            if (was != value) { from = shown(); at = SystemClock.uptimeMillis(); targets.changed() }
            invalidate()
        }
    private var pick: ((Int) -> Unit)? = null
    private val density = resources.displayMetrics.density
    private val room = ceil(2 * density).toInt()
    /** The air under the tabs' box, in px: from its line to the view's foot. */
    val airUnder: Int get() = room
    /** The room at the tabs' sides, in px: from the view's edge to the box's line. */
    val airSide: Int get() = room
    private val words = textPaint(context, Tokens.KEY_TEXT, 500)
    private var from = 0f
    private var at = 0L
    private var downX = 0f

    private val targets = DrawnTargets(this, object : DrawnTargets.Targets {
        override fun count() = names.size
        override fun label(i: Int) = names[i]
        override fun bounds(i: Int, out: Rect) {
            val col = (width - 2 * room) / names.size.toFloat()
            out.set((room + i * col).toInt(), 0, (room + (i + 1) * col).toInt(), height)
        }
        override fun role(i: Int) = "android.widget.TextView"
        override fun checked(i: Int) = i == selected
        override fun pick(i: Int): Boolean { selected = i; pick?.invoke(i); return true }
        override fun hostRole() = "android.widget.TabWidget"
    })

    init {
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = targets

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = targets.hover(event) || super.dispatchHoverEvent(event)

    fun onPick(action: (Int) -> Unit) { pick = action }

    /** Where the chosen box is drawn now, in tabs from the first. */
    private fun shown(): Float {
        if (at == 0L) return selected.toFloat()
        // Animations off: the slide counted over, or onDraw would ask for a frame every frame while the sheet is open.
        if (Tokens.calm) { at = 0L; return selected.toFloat() }
        val t = ((SystemClock.uptimeMillis() - at).toFloat() / Tokens.SLIDE).coerceIn(0f, 1f)
        if (t >= 1f) { at = 0L; return selected.toFloat() }
        return from + (selected - from) * EASE.getInterpolation(t)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Tokens.dp(context, Tokens.TOUCH) + 2 * room)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = event.x
            MotionEvent.ACTION_UP -> {
                val i = ((event.x - room) / ((width - 2 * room) / names.size.toFloat())).toInt().coerceIn(0, names.size - 1)
                if (abs(event.x - downX) < ViewConfiguration.get(context).scaledTouchSlop && i != selected) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    selected = i
                    pick?.invoke(i)
                }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        val r = room.toFloat()
        val w = width - 2 * r
        val h = height - 2 * r
        Surface.shared.draw(canvas, r, r, w, h, h / 2, Tokens.LIFT_KEY_WIDE * density, 1f, p, density)
        val pad = 4 * density
        val col = (w - 2 * pad) / names.size
        val pos = shown()
        val th = h - 2 * pad
        Chosen.inset(canvas, r + pad + pos * col, r + pad, col, th, th / 2, p, density)
        // Icons in place of the words when the tabs have them (the Contents drawer); the words are still said.
        val drawn = icons
        if (drawn != null) {
            val s = (22 * density).toInt()
            drawn.forEachIndexed { i, ic ->
                val near = 1f - abs(pos - i).coerceIn(0f, 1f)
                val d = iconDrawables.getOrPut(i) { ic.drawable(context, p.ink, 22f) }
                d.setTint(blend(p.muted, p.ink, near))
                canvas.save()
                canvas.translate(r + pad + i * col + (col - s) / 2f, r + h / 2 - s / 2f)
                d.draw(canvas)
                canvas.restore()
            }
            if (at != 0L) postInvalidateOnAnimation()
            return
        }
        // Long names are set a little smaller, all alike, so each fits its column.
        val base = Tokens.sp(context, Tokens.KEY_TEXT)
        words.textSize = base
        words.typeface = context.libri.type.ui(600)
        val widest = names.maxOf { words.measureText(it) }
        val roomW = col - 12 * density
        if (widest > roomW) words.textSize = base * roomW / widest
        val fm = words.fontMetrics
        names.forEachIndexed { i, name ->
            val near = 1f - abs(pos - i).coerceIn(0f, 1f)
            words.typeface = context.libri.type.ui(if (near > 0.5f) Chosen.WEIGHT else 500)
            words.color = blend(p.muted, p.ink, near)
            val x = r + pad + i * col + (col - words.measureText(name)) / 2f
            canvas.drawText(name, x, r + h / 2 - (fm.ascent + fm.descent) / 2f, words)
        }
        if (at != 0L) postInvalidateOnAnimation()
    }

    private companion object {
        val EASE = DecelerateInterpolator(1.5f)
    }
}
