package libri.app.screens.player

import android.content.Context
import android.text.TextUtils
import android.graphics.Canvas
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import libri.app.kit.Panel
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.core.audio.DeckSizes
import libri.core.audio.deckSizes
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The player's parts, with no box round them all: the cover ([hold]'s `art`), the chapter line ([line]: a key back, the
 * chapter, a key on, in one box), the slider with the chapter's times, and the transport. Wider than tall with room, the
 * cover stands left of the rows. The sizes are core's (deckSizes), never taller than the room given.
 */
internal class DeckPanel(context: Context) : Panel(context, Tokens.LIFT_CARD, 0f) {
    val line = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private var art: View? = null
    private var seek: View? = null
    private var transport: View? = null

    /** The cover's square in the deck, in px, as last measured: the game is laid over it there. */
    var coverLeft = 0
        private set
    var coverTop = 0
        private set
    var coverSide = 0
        private set
    /** Upright, the cover standing on the chapter line's box: the two are one frame, its shadow round both. */
    private var coverOnLine = false

    /** Where the rows stand and how wide they are, in px, as last measured. */
    var rowsLeft = 0
        private set
    private var rowsTop = 0
    var rowsWide = 0
        private set

    init {
        addView(line)
    }

    fun hold(art: View, seek: View, transport: View) {
        this.art = art
        this.seek = seek
        this.transport = transport
        addView(art, 0)
        addView(seek)
        addView(transport)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val art = art
        val seek = seek
        val transport = transport
        if (art == null || seek == null || transport == null) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
        val r = room
        val across = max(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * r)
        val given = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE / 4
            else MeasureSpec.getSize(heightMeasureSpec) - 2 * r
        // Upright, the cover as wide as the chapter line's box and standing on its top line.
        val d = resources.displayMetrics.density
        val sizes = deckSizes(across, given, d, coverEdge = lineEdge, lineInset = (((DeckSizes.LINE_H - Tokens.TOUCH) / 2f) * d).toInt())
        coverSide = sizes.coverSide
        coverOnLine = !sizes.wide && sizes.coverSide > 0
        // Beside the rows, the cover in line with the boxes' sides too.
        coverLeft = r + if (sizes.wide) lineEdge else sizes.coverLeft
        coverTop = r + sizes.coverTop
        rowsLeft = r + sizes.rowsLeft
        rowsTop = r + sizes.rowsTop
        rowsWide = sizes.rowsWide
        val exactly = MeasureSpec.EXACTLY
        art.measure(MeasureSpec.makeMeasureSpec(coverSide, exactly), MeasureSpec.makeMeasureSpec(coverSide, exactly))
        // A cover the height keeps narrower than the box: the box as narrow, so the two stay one frame with no gap.
        val lineWide = if (coverOnLine) min(rowsWide, coverSide + 2 * lineEdge) else rowsWide
        line.measure(MeasureSpec.makeMeasureSpec(lineWide, exactly), MeasureSpec.makeMeasureSpec(sizes.lineTall, exactly))
        seek.measure(MeasureSpec.makeMeasureSpec(rowsWide, exactly), MeasureSpec.makeMeasureSpec(sizes.seekTall, exactly))
        transport.measure(MeasureSpec.makeMeasureSpec(rowsWide, exactly), MeasureSpec.makeMeasureSpec(sizes.transportTall, exactly))
        setMeasuredDimension(across + 2 * r, sizes.tall + 2 * r)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val art = art ?: return
        val seek = seek ?: return
        val transport = transport ?: return
        art.layout(coverLeft, coverTop, coverLeft + coverSide, coverTop + coverSide)
        val seekTop = rowsTop + line.measuredHeight
        val transportTop = seekTop + seek.measuredHeight
        val lineLeft = rowsLeft + (rowsWide - line.measuredWidth) / 2
        line.layout(lineLeft, rowsTop, lineLeft + line.measuredWidth, seekTop)
        seek.layout(rowsLeft, seekTop, rowsLeft + rowsWide, transportTop)
        transport.layout(rowsLeft, transportTop, rowsLeft + rowsWide, transportTop + transport.measuredHeight)
    }

    private val lineBox = RectF()

    /** How far in from the line's sides its box stands, in px: where the transport's keys have their sides. */
    val lineEdge: Int get() = ceil(Surface.margin(Tokens.LIFT_KEY_WIDE * resources.displayMetrics.density)).toInt()

    private fun lineBox(): RectF? {
        if (line.width == 0 || line.childCount < 3) return null
        val d = resources.displayMetrics.density
        val h = minOf(line.height.toFloat(), Tokens.TOUCH * d)
        val edge = lineEdge.toFloat()
        val top = line.top + (line.height - h) / 2f
        lineBox.set(line.left + edge, top, line.right - edge, top + h)
        return lineBox
    }

    /** Only the chapter line has a box, the cover over it in the same frame where it stands on it. */
    override fun onDraw(canvas: Canvas) {
        val b = lineBox() ?: return
        val p = context.libri.palette
        val d = resources.displayMetrics.density
        val top = if (coverOnLine) minOf(b.top, coverTop.toFloat()) else b.top
        Surface.shared.draw(canvas, b.left, top, b.width(), b.bottom - top, b.height() / 2, Tokens.LIFT_CARD * d, 1f, p, d)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val b = lineBox() ?: return
        if (!Style.of(context.libri.palette.dark).separators) return
        val d = resources.displayMetrics.density
        for (i in 1 until line.childCount) {
            val x = line.left + (line.getChildAt(i - 1).right + line.getChildAt(i).left) / 2f
            Surface.shared.separator(canvas, x, b.top, b.bottom, context.libri.palette, d)
        }
    }
}

/**
 * The chapter's time so far and left over the slider's two ends, how far through the book between them ([middle]: faint,
 * no frame); a held skip's count ([hint]) in the slider's place.
 */
internal class TimesView(context: Context) : View(context) {
    private var left = ""
    /** "59% · 29 min left", or "Finished": between the times, faint. */
    var middle = ""
        set(value) { if (field != value) { field = value; contentDescription = value; invalidate() } }
    private val faint = textPaint(context, Tokens.SMALL, 500).apply { fontFeatureSettings = "'tnum'" }
    var right = ""
        private set
    var hint: String? = null
        set(value) { field = value; hiding?.invoke(); hiding = null; onHint?.invoke(value != null); invalidate() }
    /** Told when the hint shows or goes: the slider makes way for it. */
    var onHint: ((Boolean) -> Unit)? = null
    /** The height of the slider under the times, in px. */
    var slider = 0
        set(value) { field = value; invalidate() }
    private var hiding: (() -> Unit)? = null
    /** A finger holds the slider or a skip key: the times are drawn in ink. */
    var holding = false
        set(value) { field = value; invalidate() }
    private val times = textPaint(context, Tokens.BODY, 500).apply { fontFeatureSettings = "'lnum', 'tnum'" }
    private val small = textPaint(context, Tokens.SMALL, 700).apply { fontFeatureSettings = "'tnum'" }

    fun set(left: String, right: String) {
        if (left == this.left && right == this.right) return
        this.left = left
        this.right = right
        invalidate()
    }

    fun hideHint(afterMs: Long) {
        hiding?.invoke()
        val task = Runnable { hint = null }
        postDelayed(task, afterMs)
        hiding = { removeCallbacks(task) }
    }

    override fun onDraw(canvas: Canvas) {
        val p = context.libri.palette
        times.color = if (holding) p.ink else p.muted
        val fm = times.fontMetrics
        val base = height - slider - Tokens.dpf(context, 4f) - fm.descent
        canvas.drawText(left, 0f, base, times)
        canvas.drawText(right, width - times.measureText(right), base, times)
        if (middle.isNotEmpty()) {
            // On the times' middle line, in the quiet color, shrunk to the room the times leave where it must.
            faint.color = p.muted
            val room = width - times.measureText(left) - times.measureText(right) - 2 * Tokens.dpf(context, 12f)
            val shown = TextUtils.ellipsize(middle, faint, room, TextUtils.TruncateAt.END).toString()
            val mid = base + (fm.ascent + fm.descent) / 2
            val ffm = faint.fontMetrics
            canvas.drawText(shown, (width - faint.measureText(shown)) / 2, mid - (ffm.ascent + ffm.descent) / 2, faint)
        }
        val h = hint ?: return
        small.color = p.ink
        val sfm = small.fontMetrics
        canvas.drawText(h, (width - small.measureText(h)) / 2, height - slider / 2f - (sfm.ascent + sfm.descent) / 2, small)
    }
}
