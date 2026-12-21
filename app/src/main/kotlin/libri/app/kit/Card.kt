package libri.app.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/** A card's title row: its title, a quieter note after it or at the row's end, and what stands at its end (a [HeadLink]). */
class HeadLine(context: Context, title: String, note: String = "", noteAtEnd: Boolean = false) : LinearLayout(context) {
    val name: Label = Label(context, Tokens.BODY, TITLE_WEIGHT).apply { text = title }.oneLine()
    val note: Label = Label(context, Tokens.SMALL, muted = true).apply {
        text = note
        if (noteAtEnd) gravity = Gravity.END
    }.fitOneLine()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        val side = Tokens.dp(context, Tokens.S5)
        setPadding(side, Tokens.dp(context, PAD_Y), side - Tokens.dp(context, END_TUCK), Tokens.dp(context, PAD_Y))
        addView(name, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // A note at the row's end stands 16 in from the card's side, as a link's chevron does.
        addView(this.note, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = Tokens.dp(context, NOTE_GAP)
            rightMargin = Tokens.dp(context, if (noteAtEnd) END_TUCK else NOTE_GAP)
        })
    }

    /**
     * An end label wider than the room the title leaves (largest font sizes) is measured again in that room, so one that
     * fits itself (Label.fitOneLine) shrinks into the card. A link keeps its width, its chevron tucked into the end padding.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || childCount < 3) return
        val noteRoom = (note.layoutParams as LayoutParams).let { it.leftMargin + it.rightMargin }
        var room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - name.measuredWidth - noteRoom
        for (i in 2 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (v is Label && v.measuredWidth > room && room > 0) {
                v.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(v.measuredHeight, MeasureSpec.EXACTLY))
            }
            room -= v.measuredWidth
        }
    }

    /** Standing out of the row above and below, 44 dp to touch. */
    private fun standingOut() = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        val out = Tokens.dp(context, PAD_Y)
        topMargin = -out
        bottomMargin = -out
    }

    /** Something at the row's end (a See link, a size). */
    fun end(v: View) = addView(v, standingOut())

    companion object {
        /** A title's weight in every card head. */
        const val TITLE_WEIGHT = 700
        /** The row's air over and under its words, the gap before the note, and how far the end's link tucks in, in dp. */
        const val PAD_Y = 12f
        const val NOTE_GAP = 8f
        const val END_TUCK = 4f
    }
}

/** Quiet words and a chevron at a head's end ("See all"), with no shape of their own; 44 dp to touch. */
class HeadLink(context: Context, private val words: String) : Part(context, Tokens.LIFT_WELL, raisable = false) {
    private val text = textPaint(context, Tokens.SMALL, 500)
    private var chevron: Drawable? = null

    init { contentDescription = words }

    override val paintsShape: Boolean get() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = text.measureText(words) + Tokens.dpf(context, GAP + CHEVRON)
        measureShape(w.toInt() + 1, Tokens.dp(context, Tokens.TOUCH), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        text.color = p.muted
        val fm = text.fontMetrics
        canvas.drawText(words, shape.left, shape.centerY() - (fm.ascent + fm.descent) / 2, text)
        val s = Tokens.dp(context, CHEVRON)
        val d = chevron ?: Icon.ChevronRight.drawable(context, p.muted, CHEVRON).also { chevron = it }
        d.setTint(p.muted)
        val left = (shape.right - s).toInt()
        val top = (shape.centerY() - s / 2f).toInt()
        d.setBounds(left, top, left + s, top + s)
        d.draw(canvas)
    }

    companion object {
        /** The chevron after the words, and the gap before it, in dp: every link's and every row's chevron. */
        const val CHEVRON = Tokens.CHEVRON_SMALL
        const val GAP = 2f
    }
}

/** A card: a raised box with its [head], then its parts ([section]); [rules] are the lines across it. */
open class Card(context: Context, title: String, note: String = "", noteAtEnd: Boolean = false, private val rules: Rules = Rules.HEAD) :
    Panel(context) {
    /** The lines across a card: none, one under its head, or one over each of its parts. */
    enum class Rules { NONE, HEAD, ALL }

    val head = HeadLine(context, title, note, noteAtEnd)
    val name: Label get() = head.name
    val note: Label get() = head.note

    init {
        setPadding(0, 0, 0, 0)
        addView(head, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun end(v: View) = head.end(v)

    /** A part of the card, set in from the card's sides (or [bare], as it is: a row of cells). */
    fun section(v: View, bare: Boolean = false) {
        val side = Tokens.dp(context, Tokens.S5)
        val holder = if (bare) v else FrameLayout(context).apply {
            setPadding(side, Tokens.dp(context, 10f), side, Tokens.dp(context, 10f))
            clipChildren = false
            clipToPadding = false
            addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(holder, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (rules == Rules.NONE) return
        val p = context.libri.palette
        val r = room.toFloat()
        for (i in 1 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            Surface.shared.separator(canvas, r, c.top.toFloat(), 0f, p, resources.displayMetrics.density, across = true, toX = width - r)
            if (rules == Rules.HEAD) break
        }
    }
}

/** A row of cells in a card, with [lines] a line between each two. */
open class CellRow(context: Context, private val lines: Boolean = false) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(!lines)
    }

    /** Adds a cell: an equal share of the row, or as wide as it is when [weight] is 0. */
    fun cell(v: View, weight: Float = 1f) =
        addView(v, LayoutParams(if (weight > 0f) 0 else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT, weight))

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!lines) return
        val p = context.libri.palette
        val d = resources.displayMetrics.density
        for (i in 1 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            Surface.shared.separator(canvas, c.left.toFloat(), 0f, height.toFloat(), p, d)
        }
    }
}

/**
 * A card over the book's page: raised higher than a page's cards, no light shadow ([Panel.overPage]). A tap on it is not
 * a tap outside it.
 */
class PageCard(context: Context) : Panel(context, Tokens.LIFT_CARD_OVER, CORNER) {
    init {
        overPage = true
        isClickable = true
        setPadding(Tokens.dp(context, SIDE), Tokens.dp(context, TOP), Tokens.dp(context, SIDE), Tokens.dp(context, SIDE))
    }

    companion object {
        /** Its corners, its sides' and foot's room and its top's, in dp; the selection's bar and card are drawn to them too. */
        const val CORNER = 28f
        const val SIDE = 18f
        const val TOP = 14f
    }
}

/** The head of a sheet's page or a card over the page: a key back, the title, and something of the page's own at its end. */
class SheetHead(context: Context, title: String, back: View? = null, end: View? = null) : LinearLayout(context) {
    val title: Label = Label(context, Tokens.TITLE, 600).apply { text = title }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        if (back != null) addView(back, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = Tokens.dp(context, BACK_GAP)
        })
        addView(this.title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // The end view keeps its own size where it has one: given new sizes it took the whole row and the title none.
        if (end != null) addView(end, (end.layoutParams as? LayoutParams) ?: LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private companion object {
        /** Between the key back and the title, in dp. */
        const val BACK_GAP = 10f
    }
}

/** A short message on a small raised card (a toast, Undo): its words, three lines at most, and a key after them if any. */
fun noteCard(context: Context, words: String, key: View? = null): Panel = Panel(context, Tokens.LIFT_CARD, Tokens.NOTE).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    val tight = key != null
    val y = Tokens.dp(context, if (tight) Tokens.S2 else Tokens.S4)
    setPadding(Tokens.dp(context, Tokens.S5), y, Tokens.dp(context, if (tight) Tokens.S2 else Tokens.S5), y)
    addView(Label(context, Tokens.KEY_TEXT, 500).apply { text = words; maxLines = 3 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (key != null) addView(key, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        leftMargin = Tokens.dp(context, Tokens.S4)
    })
}

/** The line that leads a sheet's body ("Pick a book", "Finding the place…"). */
fun sheetLead(context: Context, words: String): Label = Label(context, Tokens.BODY, 600).apply { text = words }
