package libri.app.screens.stats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.LongSparseArray
import android.view.View
import libri.app.kit.CoverDim
import libri.app.kit.Icon
import libri.app.kit.Palette
import libri.app.kit.Part
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.libri
import libri.app.kit.textPaint
import libri.app.shared.CoverCache
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.MadeCoverPainter
import libri.app.shell.App
import libri.core.audio.audioCoverName
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.starsLabel
import kotlin.math.max
import kotlin.math.roundToInt

/** The Stats screens' covers at their drawn width, and pictures of small shapes so the shader need not run each time. */
object StatsCovers {
    private var cache: CoverCache? = null
    // Made on the application's context: no screen is held.
    @SuppressLint("StaticFieldLeak")
    private var made: MadeCoverPainter? = null
    private val pictures = LongSparseArray<Bitmap>()
    private const val RAISED = 1
    private const val PRESSED = 2
    private const val MOST = 48

    fun cache(app: App): CoverCache = cache ?: CoverCache({ id, width, done -> app.pictures.cover(id, width, done) }) { id -> app.pictures.coverTint(id) }.also { cache = it }
    fun made(context: Context): MadeCoverPainter = made ?: MadeCoverPainter(context.applicationContext).also { made = it }

    /** The cover file's name for an item. */
    fun key(item: FinishedItem): String = key(item.kind == FinishedKind.AUDIO, item.id)
    fun key(audio: Boolean, id: String): String = if (audio) audioCoverName(id) else id

    /** Lets go of the decoded covers and shape pictures when memory is short; made again as drawn. Main thread. */
    fun trim() {
        cache?.clear()
        pictures.clear()
    }

    /** How far a picture made here reaches past its shape on each side, in px: it is drawn at the shape's x and y less this. */
    fun reach(lift: Float): Int = Surface.margin(lift).toInt() + 1

    /** A whole shape w × h (px), raised or pressed in (`sunk`), its face and its shadows or lip. */
    fun shape(context: Context, w: Int, h: Int, radius: Float, lift: Float, sunk: Boolean): Bitmap {
        val kind = if (sunk) PRESSED else RAISED
        val p = context.libri.palette
        val id = (w.toLong() and 0xFFFF) or ((h.toLong() and 0xFFFF) shl 16) or ((radius.roundToInt().toLong() and 0xFFF) shl 32) or
            (((lift * 4).roundToInt().toLong() and 0x3FF) shl 44) or (kind.toLong() shl 54) or ((if (p.dark) 1L else 0L) shl 56)
        pictures.get(id)?.let { return it }
        // A few sizes are in use at once; past this many, all are let go and made again when asked for.
        if (pictures.size() >= MOST) pictures.clear()
        val density = context.resources.displayMetrics.density
        // Recorded, then made a hardware bitmap, as Surface.picture does.
        val m = reach(lift)
        val recording = Picture()
        val c = recording.beginRecording(w + 2 * m, h + 2 * m)
        Surface.shared.draw(c, m.toFloat(), m.toFloat(), w.toFloat(), h.toFloat(), radius, lift, if (sunk) -1f else 1f, p, density)
        recording.endRecording()
        val made = Bitmap.createBitmap(recording)
        pictures.put(id, made)
        return made
    }
}

/** One large raised picture's shadow, kept by its view: remade when the size or theme changes. Main thread. */
internal class LoneShadow(private val context: Context, private val lift: Float) {
    private var bitmap: Bitmap? = null
    private var w = 0
    private var h = 0
    private var theme = ""

    /** Draws the shadow under a picture at `box` (px), square-cornered. */
    fun draw(canvas: Canvas, box: RectF) {
        val p = context.libri.palette
        val bw = box.width().toInt()
        val bh = box.height().toInt()
        if (bw < 1 || bh < 1) return
        val b = bitmap?.takeIf { bw == w && bh == h && p.id == theme }
            ?: Surface.shared.picture(bw, bh, 0f, lift, p, context.resources.displayMetrics.density).also { bitmap = it; w = bw; h = bh; theme = p.id }
        val m = StatsCovers.reach(lift).toFloat()
        canvas.drawBitmap(b, box.left - m, box.top - m, null)
    }

    fun forget() {
        bitmap = null
    }
}

/** Paints a raised cover as the shelf's: [open], the view's own marks, then [close]. One for each view; main thread. */
internal class CoverPainter(private val view: View) {
    private val context = view.context
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The open cover's corner radius in px, the look's corners applied. */
    private var radius = 0f
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dropShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shadowFor: Boolean? = null
    private val clip = Path()
    private val src = Rect()
    private var key: String? = null
    private val ready: (String) -> Unit = { k -> if (k == key) view.invalidate() }

    /** The cover's box when last opened. */
    val box = RectF()

    /** Draws the shadow (as strong as `rest`, 0 when sunk) and the picture; the canvas stays clipped to it until [close]. */
    fun open(canvas: Canvas, key: String, hasCover: Boolean, title: String, author: String, x: Float, y: Float, w: Float, h: Float,
        corner: Float, rest: Float, small: Boolean) {
        val app = context.libri
        val p = app.palette
        val radius = corner * Style.of(p.dark).corners
        this.radius = radius
        // The shelf's soft short shadow (CoverFrame.drawShadow), fading as the cover sinks; none by day with E-ink on.
        if (rest > 0.01f && w >= 1f && h >= 1f && !(Tokens.still && !p.dark)) {
            val dark = p.dark
            if (shadowFor != dark) {
                shadowFor = dark
                val k = CoverFrame
                dropShadow.setShadowLayer(k.SHADOW_BLUR * density, 0f, k.SHADOW_DROP * density, if (dark) 0xB0000000.toInt() else 0x59000000)
            }
            dropShadow.color = p.surface
            dropShadow.alpha = (255 * rest.coerceAtMost(1f)).toInt()
            canvas.drawRoundRect(x, y, x + w, y + h, radius, radius, dropShadow)
        }
        box.set(x, y, x + w, y + h)
        clip.reset()
        clip.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        fill.color = p.surface
        canvas.drawRect(box, fill)
        this.key = key
        val covers = StatsCovers.cache(app)
        val bitmap: Bitmap? = if (hasCover) covers.get(key, w.toInt(), ready) else null
        // Dimmed by night, as on the shelf (CoverDim).
        picture.colorFilter = CoverDim.filter(p.dark)
        if (bitmap != null) FinishedCover.drawPicture(canvas, bitmap, box, picture, src)
        else if (!hasCover || covers.hasNone(key)) {
            StatsCovers.made(context).draw(canvas, box, title, author, small = small, ratio = (h / w).toDouble())
            CoverDim.over(canvas, box, p.dark)
        }
    }

    /** The pill at the open cover's bottom left, w × h (px), as the shelf's percent pill; returns its inside. */
    fun mark(canvas: Canvas, w: Float, h: Float): RectF =
        CoverFrame.cornerPill(canvas, box, w, h, context.libri.palette, density, fill)

    /** A faint veil over the open cover: one left out of a pick. */
    fun fade(canvas: Canvas) {
        CoverFrame.veil(canvas, box, context.libri.palette, fill)
    }

    /** Closes the cover: its eased edge, its outline, and the canvas as it was. A press shades nothing. */
    fun close(canvas: Canvas) {
        val b = box
        CoverFrame.easedEdge(canvas, b.left, b.top, b.right, b.bottom, density, edge)
        CoverFrame.outline(canvas, b, radius, context.libri.palette, density, outline)
        canvas.restore()
    }
}

/** What a cover shows of a book: enough to draw it, finished or not (Insights' day sheet shows books not finished too). */
class CoverSubject(val key: String, val title: String, val author: String, val audio: Boolean, val hasCover: Boolean, val stars: Double = 0.0) {
    companion object {
        fun of(item: FinishedItem) = CoverSubject(StatsCovers.key(item), item.title, item.author, item.kind == FinishedKind.AUDIO, item.hasCover, item.stars)
    }
}

/**
 * A finished item's raised cover, an audiobook's square at the foot of a 2:3 box when `framed`. Its shadow is drawn past
 * its bounds and it keeps no layer (a sheet of a hundred covers holds no hundred layers): parents must not clip it.
 */
class FinishedCover(context: Context, liftDp: Float = Tokens.LIFT_KEY_WIDE) : Part(context, liftDp, raisable = false) {
    // Sunk at once on a press, as the shelf's covers.
    override val instant: Boolean get() = true
    var subject: CoverSubject? = null
        set(value) { field = value; contentDescription = value?.title; requestLayout(); invalidate() }
    var small = false
    var unmarked = false
    var framed = true
    /** A press from a cell around it: the cover's shadow gone. */
    var shaded = false
        set(value) { field = value; invalidate() }
    /** How far it stands back (0 to 1): the page's color laid over the cover that much, its shadow left as it is (CoverFlow). */
    var veiled = 0f
        set(value) { if (field != value) { field = value; invalidate() } }
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val painter = CoverPainter(this)
    private val tag = textPaint(context, Tokens.SMALL, 700).apply { fontFeatureSettings = "'tnum'" }
    private var headphones: Drawable? = null

    private fun dp(v: Float) = v * density

    init {
        setLayerType(LAYER_TYPE_NONE, null)
    }

    override val paintsShape: Boolean get() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = max(0, MeasureSpec.getSize(widthMeasureSpec) - 2 * room)
        val square = subject?.audio == true && !framed
        measureShape(w, if (square) w else (w * 1.5f).toInt(), widthMeasureSpec, heightMeasureSpec)
    }

    override fun drawContent(canvas: Canvas, p: Palette) {
        val s = subject ?: return
        val w = shape.width()
        val h = if (s.audio) w else w * 1.5f
        val top = shape.bottom - h
        val r = CoverFrame.cornerOf(w, density)
        val rest = if (shaded) 0f else depth.coerceIn(0f, 1f)
        painter.open(canvas, s.key, s.hasCover, s.title, s.author, shape.left, top, w, h, r, rest, small || w < dp(40f))
        drawTag(canvas, s)
        painter.close(canvas)
        if (veiled > 0f) {
            veilPaint.color = (p.surface and 0x00FFFFFF) or ((veiled.coerceIn(0f, 1f) * 255).toInt() shl 24)
            canvas.drawRoundRect(painter.box, r, r, veilPaint)
        }
    }

    /** The pill: an audiobook's headphones, then the stars ("4.5 ★"), sized as the shelf's pill (CoverFrame's PILL_*). */
    private fun drawTag(canvas: Canvas, s: CoverSubject) {
        val rated = s.stars > 0
        if (!rated && (!s.audio || unmarked)) return
        val k = CoverFrame.pillScale(painter.box.width(), density)
        val ink = context.libri.palette.ink
        val words = if (rated) starsLabel(s.stars) else ""
        tag.textSize = CoverFrame.PILL_TEXT * density * k
        val iconS = dp(CoverFrame.PILL_CHECK) * k
        val padX = dp(CoverFrame.PILL_SIDE) * k
        val gap = dp(CoverFrame.PILL_GAP) * k
        var w = padX * 2
        if (s.audio) w += iconS + if (words.isEmpty()) 0f else gap
        if (rated) w += tag.measureText(words) + gap + iconS
        val inside = painter.mark(canvas, w, dp(CoverFrame.PILL_H) * k)
        var tx = inside.left + padX
        val cy = inside.centerY()
        if (s.audio) {
            val d = headphones ?: Icon.Listen.drawable(context, ink, CoverFrame.PILL_CHECK).also { headphones = it }
            d.setTint(ink)
            d.setBounds(tx.toInt(), (cy - iconS / 2).toInt(), (tx + iconS).toInt(), (cy + iconS / 2).toInt())
            d.draw(canvas)
            tx += iconS + gap
        }
        if (rated) {
            tag.color = ink
            val fm = tag.fontMetrics
            canvas.drawText(words, tx, cy - (fm.ascent + fm.descent) / 2, tag)
            tx += tag.measureText(words)
            // The star a little lower than the line's middle: the digits sit low, the star's arms ride high.
            Stars.draw(canvas, Stars.FULL, tx + gap, cy - iconS / 2 + dp(1.2f) * k, iconS, ink)
        }
    }

    companion object {
        /** A picture drawn into a box as object-fit: cover, centered. */
        fun drawPicture(canvas: Canvas, bitmap: Bitmap, box: RectF, paint: Paint, src: Rect) {
            val scale = max(box.width() / bitmap.width, box.height() / bitmap.height)
            val sw = (box.width() / scale).toInt()
            val sh = (box.height() / scale).toInt()
            val sx = (bitmap.width - sw) / 2
            val sy = (bitmap.height - sh) / 2
            src.set(sx, sy, sx + sw, sy + sh)
            canvas.drawBitmap(bitmap, src, box, paint)
        }
    }
}
