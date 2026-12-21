package libri.app.screens.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.max
import libri.app.kit.BookRow
import libri.app.kit.Icon
import libri.app.kit.Palette
import libri.app.kit.Part
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.app.screens.library.BookCell
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.drawCornerTick
import libri.core.library.dayWords
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.starsLabel

/**
 * A book of Reviews as a grid tile (the cover as the shelf's or of `ratio`, its stars or a small Rate under it, and
 * under them `under`, what the books are sorted by: the day, the title or the author) or a list row (a small cover, title, day,
 * author and stars, its words [PAD] in from its pressed shape). While picking or selecting a tick sits in the cover's top
 * left corner and a left-out cover fades. Rate is its star and word, no frame round them.
 */
internal class ReviewCell(context: Context, val item: FinishedItem, private val row: Boolean, private val under: String? = null, private val ratio: Float = BookCell.RATIO) :
    Part(context, if (row) Tokens.LIFT_KEY_WIDE else Tokens.LIFT_CARD, raisable = false) {
    private val app = context.libri
    private fun dp(v: Float) = v * density
    private val audio = item.kind == FinishedKind.AUDIO
    private val key = StatsCovers.key(item)
    private var mode = LOOKING
    private var on = true

    private val painter = CoverPainter(this)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(textPaint(context, if (row) BookRow.TITLE else Tokens.SMALL, if (row) BookRow.TITLE_WEIGHT else 600))
    private val small = TextPaint(textPaint(context, Tokens.SMALL))
    private val tiny = TextPaint(textPaint(context, Tokens.SMALL)).apply { fontFeatureSettings = "'tnum'" }
    private val bold = TextPaint(textPaint(context, if (row) Tokens.KEY_TEXT else Tokens.SMALL, 700)).apply { fontFeatureSettings = "'tnum'" }
    /** The number after a tile's stars, sized to match them. */
    private val score = TextPaint(textPaint(context, Tokens.BODY, 700)).apply { fontFeatureSettings = "'tnum'" }
    private val scoreSize = score.textSize
    private val rateWords = TextPaint(textPaint(context, Tokens.SMALL, 600))
    /** The Rate word's own size, which [fitRate] cuts down from. */
    private val rateSize = rateWords.textSize
    private val icons = HashMap<Icon, Drawable>()
    /** [under] cut to the tile's width, when measured. */
    private var underShown: String? = null
    init {
        setLayerType(LAYER_TYPE_NONE, null)
        if (row) jump()
    }

    override val restUp: Float get() = if (row) 0f else 1f
    // A cover presses as the shelf's do: sunk at once.
    override val instant: Boolean get() = true
    override val corner: Float get() = dp(Tokens.ROW_CORNER)
    override val paintsShape: Boolean get() = row && depth < -0.02f

    fun show(mode: Int, on: Boolean) {
        if (this.mode == mode && this.on == on) return
        this.mode = mode
        this.on = on
        invalidate()
    }

    private fun icon(i: Icon, sizeDp: Float, color: Int): Drawable {
        val d = icons.getOrPut(i) { i.drawable(context, color, sizeDp) }
        d.setTint(color)
        return d
    }

    private fun frameH(w: Float) = w * ratio

    /** A tile's score band: as tall as its small Rate where it has no stars yet, else the stars' own height. */
    private fun scoreH() = if (item.stars <= 0) RATE_TILE_H else STARS_H
    private fun coverW() = dp(BookRow.COVER)
    private fun coverH() = if (audio) coverW() else coverW() * BookCell.RATIO
    private fun wordsH() = dp(1f) + lineH(title) + dp(5f) + lineH(small) + dp(9f) + (if (item.stars > 0) dp(14f) else dp(RATE_H))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = max(1, MeasureSpec.getSize(widthMeasureSpec) - 2 * room)
        if (!row) {
            underShown = under?.let { TextUtils.ellipsize(it, small, w.toFloat(), TextUtils.TruncateAt.END).toString() }
            val h = frameH(w.toFloat()) + dp(SCORE_GAP) + dp(scoreH()) + (if (under != null) dp(UNDER_GAP) + lineH(small) else 0f)
            measureShape(w, h.toInt() + 1, widthMeasureSpec, heightMeasureSpec)
            return
        }
        val pad = dp(PAD)
        // Every row as high as a book's, an audiobook's square cover too, as on the shelf.
        measureShape(w, (max(coverW() * BookCell.RATIO, wordsH()) + 2 * pad).toInt() + 1, widthMeasureSpec, heightMeasureSpec)
    }

    private fun lineH(p: Paint): Float = p.fontMetrics.let { it.descent - it.ascent }

    override fun drawContent(canvas: Canvas, p: Palette) {
        if (row) drawRow(canvas, p) else drawTile(canvas, p)
    }

    /** Text faded while picking and left out. */
    private fun ink(color: Int, fade: Float): Int {
        if (mode == LOOKING || on) return color
        return (color and 0x00FFFFFF) or (((color ushr 24) * fade).toInt() shl 24)
    }

    private fun drawTile(canvas: Canvas, p: Palette) {
        val x0 = shape.left
        val w = shape.width()
        val fh = frameH(w)
        val h = if (audio) w else fh
        // An audiobook's square cover stands at the frame's foot, level with the books' covers, close to its stars.
        val top = shape.top + (fh - h)
        painter.open(canvas, key, item.hasCover, item.title, item.author, x0, top, w, h, CoverFrame.cornerOf(w, density), depth.coerceIn(0f, 1f), small = false)
        if (audio) drawHeadphones(canvas)
        if (mode != LOOKING && !on) painter.fade(canvas)
        painter.close(canvas)
        if (mode != LOOKING) drawTick(canvas, p, painter.box)

        // The score, SCORE_GAP under the frame, centered.
        val y = shape.top + fh + dp(SCORE_GAP)
        val mid = y + dp(scoreH()) / 2
        if (item.stars <= 0 && mode != PICKING) {
            // No wider than the cover.
            val h = dp(RATE_TILE_H)
            fitRate(w)
            drawRate(canvas, p, x0 + (w - rateW()) / 2, mid - h / 2, h)
        } else if (item.stars <= 0) {
            small.color = ink(p.muted, 0.45f)
            val words = Strings.Reviews.UNRATED
            canvas.drawText(words, x0 + (w - small.measureText(words)) / 2, mid - (small.fontMetrics.ascent + small.fontMetrics.descent) / 2, small)
        } else {
            val number = starsLabel(item.stars)
            score.color = ink(p.ink, 0.45f)
            score.textSize = scoreSize
            // The five stars and the number at their size, all of it smaller where the tile is narrower (four across);
            // measured with the widest number, a half's, so every tile's stars are one size.
            val k = minOf(1f, w / (5 * dp(Stars.ROW) + 4 * dp(Stars.ROW_GAP) + dp(6f) + score.measureText(starsLabel(WIDEST_STARS))))
            val s = dp(Stars.ROW) * k
            val gap = dp(Stars.ROW_GAP) * k
            score.textSize = scoreSize * k
            val total = 5 * s + 4 * gap + dp(6f) * k + score.measureText(number)
            val color = ink(p.ink, 0.45f)
            val x = Stars.row(canvas, item.stars, x0 + (w - total) / 2, mid, s, gap, color, Stars.pale(color)) + dp(6f) * k
            canvas.drawText(number, x, mid - (score.fontMetrics.ascent + score.fontMetrics.descent) / 2, score)
        }
        // What the books are sorted by, under the stars, centered and muted.
        val words = underShown ?: return
        small.color = ink(p.muted, 0.45f)
        canvas.drawText(words, x0 + (w - small.measureText(words)) / 2, y + dp(scoreH()) + dp(UNDER_GAP) - small.fontMetrics.ascent, small)
    }

    private fun drawRow(canvas: Canvas, p: Palette) {
        val pad = dp(PAD)
        val cx = shape.left + pad
        val cw = coverW()
        val ch = coverH()
        // The cover and the words each in the row's middle, as the shelf's.
        val cy = shape.centerY() - ch / 2
        painter.open(canvas, key, item.hasCover, item.title, item.author, cx, cy, cw, ch, CoverFrame.cornerOf(cw, density), 1f, small = true)
        if (mode != LOOKING && !on) painter.fade(canvas)
        painter.close(canvas)
        if (mode != LOOKING) drawTick(canvas, p, painter.box)

        val x = cx + cw + dp(BookRow.GAP)
        val right = shape.right - pad
        val textW = right - x
        var y = shape.centerY() - wordsH() / 2 + dp(1f)
        val day = dayWords(item.finishedOn)
        tiny.color = ink(p.muted, 0.55f)
        val dayW = tiny.measureText(day)
        title.color = ink(p.ink, 0.55f)
        val name = TextUtils.ellipsize(item.title, title, textW - dayW - dp(8f), TextUtils.TruncateAt.END)
        val base = y - title.fontMetrics.ascent
        canvas.drawText(name, 0, name.length, x, base, title)
        canvas.drawText(day, right - dayW, base, tiny)
        y += lineH(title) + dp(Tokens.S2)
        small.color = ink(p.muted, 0.55f)
        var ax = x
        if (audio) {
            val s = dp(12f)
            val d = icon(Icon.Listen, 12f, small.color)
            val mid = y + lineH(small) / 2
            d.setBounds(ax.toInt(), (mid - s / 2).toInt(), (ax + s).toInt(), (mid + s / 2).toInt())
            d.draw(canvas)
            ax += s + dp(6f)
        }
        val author = TextUtils.ellipsize(item.author, small, right - ax, TextUtils.TruncateAt.END)
        canvas.drawText(author, 0, author.length, ax, y - small.fontMetrics.ascent, small)
        y += lineH(small) + dp(Tokens.S3)
        // With no stars a small Rate, not while picking: a tap picks the row then.
        if (item.stars > 0) {
            val s = dp(Stars.ROW)
            val color = ink(p.ink, 0.55f)
            val end = Stars.row(canvas, item.stars, x, y + s / 2, s, dp(Stars.ROW_GAP), color, Stars.pale(color))
            bold.color = color
            canvas.drawText(starsLabel(item.stars), end + dp(6f), y + s / 2 - (bold.fontMetrics.ascent + bold.fontMetrics.descent) / 2, bold)
        } else if (mode != PICKING) drawRate(canvas, p, x - dp(12f), y, dp(RATE_H))
    }

    /** The Rate's word shrunk, to no less than half, where large font sizes would make the Rate wider than `most`. */
    private fun fitRate(most: Float) {
        rateWords.textSize = rateSize
        val word = rateWords.measureText(Strings.Reviews.RATE)
        val room = most - (rateW() - word)
        if (word > room && word > 0f) rateWords.textSize *= maxOf(0.5f, room / word)
    }

    /** The small raised Rate's width: its outlined star and its word. */
    private fun rateW(): Float = dp(12f) + dp(14f) + dp(6f) + rateWords.measureText(Strings.Reviews.RATE) + dp(14f)

    /** The small raised Rate at x, y, `h` high. */
    /** The star and Rate, with no frame round them, in the place `x` (the left of [rateW]'s width) to `y + h`. */
    private fun drawRate(canvas: Canvas, p: Palette, x: Float, y: Float, h: Float) {
        val s = dp(14f)
        Stars.draw(canvas, Stars.OUTLINE, x + dp(12f), y + (h - s) / 2, s, p.ink)
        rateWords.color = p.ink
        canvas.drawText(Strings.Reviews.RATE, x + dp(12f) + s + dp(6f), y + h / 2 - (rateWords.fontMetrics.ascent + rateWords.fontMetrics.descent) / 2, rateWords)
    }

    /** An audiobook's headphones in the pill at its cover's bottom left, as the shelf's percent pill. */
    private fun drawHeadphones(canvas: Canvas) {
        val k = CoverFrame.pillScale(painter.box.width(), density)
        val s = dp(13f) * k
        val inside = painter.mark(canvas, dp(6f) * k * 2 + s, dp(21f) * k)
        val d = icon(Icon.Listen, 13f, app.palette.ink)
        val l = inside.left + dp(6f) * k
        d.setBounds(l.toInt(), (inside.centerY() - s / 2).toInt(), (l + s).toInt(), (inside.centerY() + s / 2).toInt())
        d.draw(canvas)
    }

    /** The tick in the cover's top left corner: filled with a check while picked, empty while left out. */
    private fun drawTick(canvas: Canvas, p: Palette, cover: RectF) = drawCornerTick(canvas, p, cover, on, fill, density)

    companion object {
        const val LOOKING = 0
        const val PICKING = 1
        const val SELECTING = 2

        /** The widest number a tile shows beside its stars: a half's, "4.5". */
        const val WIDEST_STARS = 4.5

        /** How far a row's words keep in from its pressed shape, in dp. */
        const val PAD = 8f

        /** The height of a row's small Rate, in dp. */
        const val RATE_H = 32f

        /** The space between a tile's cover and its score, and the height of its stars and number, in dp. */
        const val SCORE_GAP = 4f
        const val STARS_H = 20f

        /** The space between a tile's score and the line under it, in dp. */
        const val UNDER_GAP = 2f

        /** The height of a tile's small Rate, in dp. */
        const val RATE_TILE_H = 26f
    }
}
