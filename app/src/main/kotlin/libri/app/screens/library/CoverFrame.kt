package libri.app.screens.library

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import libri.app.kit.Icon
import libri.app.kit.Palette
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.core.library.FINISHED
import libri.core.library.KindTag
import libri.core.library.KindTint
import libri.core.library.Sortable
import libri.core.library.doneProgress

/**
 * A cover on the grid: round corners, an outline and a soft shadow; a pill of how far along at its bottom left, and at its
 * top right a seal for a file that is not an EPUB or an audiobook paired with its book.
 */
class CoverFrame(private val context: Context) {
    private val density = context.resources.displayMetrics.density

    /** A cover `w` px wide's corners in px, times the look's corners (square in a square style). */
    fun corner(w: Float, p: Palette): Float = cornerOf(w, density) * Style.of(p.dark).corners
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The cover's box in a cell `w` wide whose cover is `ratio` (height over width): left, top, width, height. */
    fun coverBox(w: Float, ratio: Float): FloatArray {
        val side = SIDE * density
        val cw = w - side * 2
        return floatArrayOf(side, TOP * density, cw, cw * ratio)
    }

    /** The cell's height: the cover and room under it for its shadow. */
    fun height(w: Float, ratio: Float): Float {
        val c = coverBox(w, ratio)
        return c[1] + c[3] + SHADOW_ROOM * density
    }

    /** None while pressed down, and none by day with E-ink on: nothing casts a shadow there. */
    fun drawShadow(canvas: Canvas, box: RectF, pressed: Boolean, p: Palette) {
        if (pressed || (Tokens.still && !p.dark)) return
        shadow.color = p.surface
        shadow.setShadowLayer(SHADOW_BLUR * density, 0f, SHADOW_DROP * density, if (p.dark) 0xB0000000.toInt() else 0x59000000)
        val r = corner(box.width(), p)
        canvas.drawRoundRect(box, r, r, shadow)
    }

    /** The outline's width in px: 0 none. */
    private fun outlineWidth(p: Palette): Float = Style.of(p.dark).coverOutline * density

    fun drawOutline(canvas: Canvas, box: RectF, p: Palette, scale: Float = 1f) = outline(canvas, box, corner(box.width(), p), p, density, outline, scale)

    private val clip = Path()

    /** How far along, as the pill: drawn after the cover, before the outline. Nothing for a book not begun. */
    fun drawProgress(canvas: Canvas, box: RectF, item: Sortable, p: Palette) {
        drawPill(canvas, box, doneProgress(item), item.opened != null, p)
    }

    /**
     * The seal at the cover's top right, drawn after the outline: a [kind]'s name at a slant on its color, or the link of
     * an audiobook paired with its book, white on black by night and ink on the paper by day.
     */
    fun drawSeal(canvas: Canvas, box: RectF, kind: KindTag? = null, linked: Boolean = false) {
        if (kind == null && !linked) return
        val k = pillScale(box.width(), density)
        val s = SEAL * density * k
        val left = box.right - SEAL_IN * density - s
        val top = box.top + SEAL_IN * density
        val cx = left + s / 2
        val cy = top + s / 2
        // Lucide's badge in 24: eight rounds of 4 on a ring of 6 and the middle, its line of 2 filled in with it.
        val u = s / 24f
        val pal = context.libri.palette
        val paired = linked || kind == null
        val day = paired && !pal.dark
        sealPaint.color = if (day) pal.surface else if (paired) SEAL_PAIRED else sealColor(kind!!.tint)
        canvas.drawCircle(cx, cy, 7f * u, sealPaint)
        for (i in 0 until 8) {
            val a = i * PI / 4
            canvas.drawCircle(cx + (6f * u * cos(a)).toFloat(), cy + (6f * u * sin(a)).toFloat(), 5f * u, sealPaint)
        }
        if (paired) {
            val linkInk = if (day) pal.ink else SEAL_INK
            val d = linkIcon ?: Icon.Link.drawable(context, linkInk).also { linkIcon = it }
            d.setTint(linkInk)
            val half = s * SEAL_LINK / 2
            d.setBounds(Math.round(cx - half), Math.round(cy - half), Math.round(cx + half), Math.round(cy + half))
            d.draw(canvas)
            return
        }
        sealText.typeface = context.libri.type.ui(700)
        sealText.letterSpacing = 0.03f
        sealText.textSize = SEAL_TEXT * density * k
        // A longer name ("AZW3") a little smaller, to stay inside the seal.
        val most = s * 0.78f
        val wide = sealText.measureText(kind.text)
        if (wide > most) sealText.textSize *= most / wide
        sealText.color = SEAL_INK
        canvas.save()
        canvas.rotate(SEAL_SLANT, cx, cy)
        val fm = sealText.fontMetrics
        canvas.drawText(kind.text, cx - sealText.measureText(kind.text) / 2, cy - (fm.ascent + fm.descent) / 2, sealText)
        canvas.restore()
    }
    private val sealPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sealText = TextPaint(Paint.ANTI_ALIAS_FLAG)

    /** The percent, or a check and "Done". A book opened shows 1% at least, never 0%, as TalkBack says it. */
    private fun drawPill(canvas: Canvas, box: RectF, progress: Double, opened: Boolean, p: Palette) {
        val finished = progress >= FINISHED
        if (!(finished || progress > 0 || opened)) return
        val words = if (finished) Strings.Library.PILL_DONE else "${max(1, floor(progress * 100).toInt())}%"
        pill(canvas, box, words, finished, p)
    }

    /** The pill at the cover's bottom left, its outline joined to the cover's; a drawn check first when [finished]. */
    private fun pill(canvas: Canvas, box: RectF, words: String, finished: Boolean, p: Palette) {
        val k = pillScale(box.width(), density)
        val s = outlineWidth(p)
        pillText.typeface = context.libri.type.ui(700)
        pillText.textSize = PILL_TEXT * density * k
        val icon = if (finished) PILL_CHECK * density * k else 0f
        val gap = if (finished) PILL_GAP * density * k else 0f
        val w = PILL_SIDE * density * k * 2 + icon + gap + pillText.measureText(words)
        val h = PILL_H * density * k
        val wide = minOf(box.width(), w + 2 * s)
        val outer = RectF(box.left, box.bottom - h - 2 * s, box.left + wide, box.bottom)
        val r = corner(box.width(), p)
        val ri = (r - s).coerceAtLeast(0f)
        // Rounded where it meets the cover's corner and at its own free corner, square along the cover's sides.
        fun corners(c: Float) = floatArrayOf(0f, 0f, c, c, 0f, 0f, c, c)
        bar.color = outlineColor(p)
        clip.reset()
        clip.addRoundRect(outer, corners(r), Path.Direction.CW)
        canvas.drawPath(clip, bar)
        bar.color = p.surface
        clip.reset()
        clip.addRoundRect(RectF(outer.left + s, outer.top + s, outer.right - s, outer.bottom - s), corners(ri), Path.Direction.CW)
        canvas.drawPath(clip, bar)
        pillText.color = p.ink
        val fm = pillText.fontMetrics
        val cy = (outer.top + outer.bottom) / 2f
        val x = outer.left + s + PILL_SIDE * density * k
        if (finished) {
            // Its line as thick as a key's icon's, a little thinner on a small cover.
            checkPaint.color = p.ink
            checkPaint.strokeWidth = ICON_LINE * density * minOf(1f, k / PILL_SCALE)
            checkPath.reset()
            checkPath.moveTo(x + icon * 0.08f, cy + icon * 0.02f)
            checkPath.lineTo(x + icon * 0.36f, cy + icon * 0.3f)
            checkPath.lineTo(x + icon * 0.92f, cy - icon * 0.26f)
            canvas.drawPath(checkPath, checkPaint)
        }
        canvas.drawText(words, x + icon + gap, cy - (fm.ascent + fm.descent) / 2f, pillText)
    }
    private val pillText = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var linkIcon: Drawable? = null
    private val checkPath = Path()
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    companion object {
        /** How large a cover's pills and ticks are on a cover `w` px wide: 1 on a cover [PILL_FOR] dp wide, times [PILL_SCALE]. */
        fun pillScale(w: Float, density: Float): Float = (w / (PILL_FOR * density)).coerceIn(0.6f, 1.15f) * PILL_SCALE

        /**
         * A square pill [w] by [h] joined to [box]'s bottom left corner (top left when [top]): the outline's color round
         * it, the surface inside ([solid]: the outline's color all through). Returns the inside.
         */
        fun cornerPill(canvas: Canvas, box: RectF, w: Float, h: Float, p: Palette, density: Float, paint: Paint, top: Boolean = false, solid: Boolean = false): RectF {
            val s = Style.of(p.dark).coverOutline * density
            val right = minOf(box.right, box.left + w + 2 * s)
            val outer = if (top) RectF(box.left, box.top, right, box.top + h + 2 * s) else RectF(box.left, box.bottom - h - 2 * s, right, box.bottom)
            paint.style = Paint.Style.FILL
            paint.color = outlineColor(p, solid = true)
            canvas.drawRect(outer, paint)
            val inner = RectF(outer.left + s, outer.top + s, outer.right - s, outer.bottom - s)
            if (!solid) {
                paint.color = p.surface
                canvas.drawRect(inner, paint)
            }
            return inner
        }

        /** Every cover's outline, inside its edge; nothing when the look's width is 0. [scale] thins it for a small cover. */
        fun outline(canvas: Canvas, box: RectF, radius: Float, p: Palette, density: Float, paint: Paint, scale: Float = 1f) {
            val s = Style.of(p.dark).coverOutline * density * scale
            if (s <= 0f) return
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s
            paint.color = outlineColor(p)
            val r = (radius - s / 2).coerceAtLeast(0f)
            canvas.drawRoundRect(box.left + s / 2, box.top + s / 2, box.right - s / 2, box.bottom - s / 2, r, r, paint)
        }

        /** By day the ink at the look's outline strength ([solid]: full); by night the cards' line gray. */
        fun outlineColor(p: Palette, solid: Boolean = false): Int {
            if (p.dark) return Surface.shared.lineGray(p)
            val st = Style.of(p.dark)
            val c = p.ink
            val k = if (solid) 1f else st.coverOutlineStrength.coerceIn(0f, 1f)
            return (Math.round(((c ushr 24) and 0xFF) * k) shl 24) or (c and 0xFFFFFF)
        }

        /** Room left round the cover for its shadow: at the sides and at the top, in dp. */
        const val SIDE = 3f
        const val TOP = 2f
        /** Every cover's corners: this share of its width, kept between [CORNER_LEAST] and [CORNER_MOST] dp. */
        const val CORNER_SHARE = 0.07f
        const val CORNER_LEAST = 4f
        const val CORNER_MOST = 22f

        /** A cover `w` px wide's corners in px, before the look's corners. */
        fun cornerOf(w: Float, density: Float): Float = (w * CORNER_SHARE).coerceIn(CORNER_LEAST * density, CORNER_MOST * density)

        /** A cover left out of a pick: a faint veil of the page's color over it. */
        fun veil(canvas: Canvas, box: RectF, p: Palette, paint: Paint) {
            paint.color = (p.surface and 0x00FFFFFF) or (0x8C shl 24)
            canvas.drawRect(box, paint)
        }

        /** While picking: a cover left out veiled, and the tick in its top left corner, ticked or empty. */
        fun picked(canvas: Canvas, box: RectF, on: Boolean, p: Palette, density: Float, paint: Paint) {
            if (!on) veil(canvas, box, p, paint)
            drawCornerTick(canvas, p, box, on, paint, density)
        }

        /**
         * A faint light line inside the top and left, a faint dark one inside the bottom and right; the sides stop short of
         * the corners, as a corner drawn twice in a see-through line shows as a dot.
         */
        fun easedEdge(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, density: Float, paint: Paint) {
            val e = density
            paint.strokeWidth = e
            paint.color = 0x47FFFFFF
            canvas.drawLine(l, t + e / 2, r, t + e / 2, paint)
            canvas.drawLine(l + e / 2, t + e, l + e / 2, b - e, paint)
            paint.color = 0x47000000
            canvas.drawLine(l, b - e / 2, r, b - e / 2, paint)
            canvas.drawLine(r - e / 2, t + e, r - e / 2, b - e, paint)
        }
        /** The shadow's blur and how far it falls, in dp. */
        const val SHADOW_BLUR = 4f
        const val SHADOW_DROP = 2.5f
        /** The pill: its height, its words' size and the room at their sides, in dp, on a cover [PILL_FOR] dp wide. */
        const val PILL_H = 21f
        const val PILL_TEXT = 13f
        const val PILL_SIDE = 6f
        const val PILL_FOR = 100f
        const val PILL_SCALE = 0.9f
        /** A finished book's check box, and the gap after it, in dp. */
        const val PILL_CHECK = 13f
        const val PILL_GAP = 4f
        /**
         * The seal: its size and inset from the cover's corner (dp, on a cover [PILL_FOR] dp wide), its name's size (dp),
         * its slant (degrees), and the link's box as a share of the seal.
         */
        const val SEAL = 34f
        const val SEAL_PAIRED = 0xFF000000.toInt()
        const val SEAL_IN = 4f
        const val SEAL_TEXT = 9f
        const val SEAL_SLANT = -18f
        const val SEAL_LINK = 0.5f
        const val SEAL_INK = 0xFFFFFFFF.toInt()

        fun sealColor(tint: String): Int = when (tint) {
            KindTint.BOOK -> 0xFF55865F.toInt()
            KindTint.PDF -> 0xFFB34D3A.toInt()
            KindTint.MOBI -> 0xFF49769C.toInt()
            KindTint.COMIC -> 0xFF755A92.toInt()
            KindTint.AUDIO -> 0xFF468285.toInt()
            else -> 0xFF77706A.toInt()
        }
        /** A key icon's line, 2 in 24 drawn at 22 dp. */
        const val ICON_LINE = 22f * 2f / 24f
        /** Room under the cover for its shadow, in dp. */
        const val SHADOW_ROOM = 6f

        /** The words for a screen reader: "37% read", "Not started", "Finished" ("heard" for an audiobook). */
        fun said(progress: Double, opened: Boolean, audio: Boolean): String = when {
            progress >= FINISHED -> Strings.Library.CHIP_FINISHED
            progress > 0 || opened -> max(1, floor(progress * 100).toInt()).let { if (audio) Strings.Player.heardPercent(it) else Strings.Reader.readPercent(it) }
            else -> Strings.Library.CHIP_NOT_STARTED
        }
    }
}

/** A pick's tick in a cover's top left corner: filled with the outline's color and a check when picked, else empty. */
fun drawCornerTick(canvas: Canvas, p: Palette, cover: RectF, on: Boolean, paint: Paint, density: Float) {
    val k = CoverFrame.pillScale(cover.width(), density)
    val s = 22f * density * k
    val inside = CoverFrame.cornerPill(canvas, cover, s, s, p, density, paint, top = true, solid = on)
    if (!on) return
    val c = inside.width()
    tickPath.reset()
    tickPath.moveTo(inside.left + c * 0.24f, inside.top + c * 0.52f)
    tickPath.lineTo(inside.left + c * 0.43f, inside.top + c * 0.71f)
    tickPath.lineTo(inside.left + c * 0.78f, inside.top + c * 0.32f)
    tickPaint.strokeWidth = 22f * 2f / 24f * density * minOf(1f, k)
    tickPaint.color = p.surface
    canvas.drawPath(tickPath, tickPaint)
}
private val tickPath = Path()
private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
}
