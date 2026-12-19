package libri.app.screens.stats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import libri.app.kit.Icon
import libri.app.kit.Style
import libri.app.kit.libri
import libri.app.screens.library.CoverFrame
import libri.app.screens.library.MadeCoverPainter
import libri.app.shell.App
import libri.core.reader.BuiltInFont
import libri.core.reader.customFamily
import libri.core.stats.FinishedItem
import libri.core.stats.starsLabel
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The pieces the shared pictures are drawn with ([ShareBoards] draws the boards): their two looks, faces, covers, stars,
 * and the quote picture ([drawQuote]). All of it runs on a background thread into software bitmaps; no view is touched.
 */
object SharePictures {
    /** A picture's width in px, and its drawing unit (360 across). */
    const val W = 1080
    const val U = W / 360f

    const val IVORY = "ivory"
    const val EBONY = "ebony"

    /** A picture's look: fixed colors, whatever the app's theme. */
    class Look(val bg: Int, val fg: Int, val muted: Int, val hair: Int, val shadow: Int)

    /** Day on plain white, whatever the day theme; night on Ebony's paper. */
    val LOOKS: Map<String, Look> = mapOf(
        IVORY to Look(0xFFFFFFFF.toInt(), 0xFF2B2620.toInt(), 0xFF5E5952.toInt(), 0xFFDCDCDC.toInt(), rgba(30, 25, 15, 0.35)),
        EBONY to Look(0xFF1C1B1A.toInt(), 0xFFE9E7E4.toInt(), 0xFFA5A19D.toInt(), rgba(233, 231, 228, 0.2), rgba(0, 0, 0, 0.69)),
    )

    fun rgba(r: Int, g: Int, b: Int, a: Double): Int = Color.argb((a * 255).roundToInt(), r, g, b)

    /** `a` moved toward `b` by `amount` (0 to 1). */
    fun mix(a: Int, b: Int, amount: Double): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * amount).roundToInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    fun serif(context: Context, weight: Int, italic: Boolean = false): Typeface = context.libri.type.serif(weight, italic)

    fun words(face: Typeface, px: Float, color: Int = Color.BLACK): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face
        textSize = px
        this.color = color
    }

    /** Words cut into lines no wider than `width`, at most `max` lines (the last one ends in "…"). */
    fun wrap(paint: Paint, text: String, width: Float, max: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = ArrayList<String>()
        var line = ""
        for (word in words) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(next) <= width || line.isEmpty()) line = next
            else {
                lines += line
                line = word
            }
        }
        if (line.isNotEmpty()) lines += line
        if (lines.size <= max) return lines
        val kept = ArrayList(lines.subList(0, max))
        var last = kept[max - 1]
        while (last.isNotEmpty() && paint.measureText("$last…") > width) last = last.dropLast(1)
        kept[max - 1] = "${last.trimEnd()}…"
        return kept
    }

    // ---------- Covers ----------

    /** An item and its decoded cover; null draws its made cover. */
    class Loaded(val item: FinishedItem, val bitmap: Bitmap?)

    /** Covers are decoded once per width step, so a wall of a hundred small ones never holds a hundred big ones. */
    private val WIDTH_STEPS = intArrayOf(120, 240, 400)
    private const val WIDEST = 640
    private val NONE = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    private val decoded = object : LruCache<String, Bitmap>(40 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.allocationByteCount)
    }

    /** The items' covers for drawing `drawnWidth` px wide, in software bitmaps. Blocks: a background thread. */
    fun loadCovers(app: App, items: List<FinishedItem>, drawnWidth: Float): List<Loaded> {
        val step = WIDTH_STEPS.firstOrNull { it >= drawnWidth } ?: WIDEST
        return items.map { item ->
            if (!item.hasCover) return@map Loaded(item, null)
            val key = "${item.key}@$step"
            val known = decoded.get(key)
            val bitmap = known ?: (app.pictures.coverNow(StatsCovers.key(item), step) ?: NONE).also { decoded.put(key, it) }
            Loaded(item, bitmap.takeIf { it !== NONE })
        }
    }

    fun forgetCovers() = decoded.evictAll()

    fun canvasOf(height: Int, background: Int): Pair<Bitmap, Canvas> {
        val bitmap = Bitmap.createBitmap(W, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (background != Color.TRANSPARENT) canvas.drawColor(background)
        return bitmap to canvas
    }

    private val src = ThreadLocal.withInitial { Rect() }
    private val fills = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }

    /** A cover at x, y, w × h, cropped to fill (or the made cover), with the shelf's shadow in the picture's units. */
    private fun drawCover(canvas: Canvas, look: Look, c: Loaded, x: Float, y: Float, w: Float, h: Float, made: MadeCoverPainter) {
        val paint = fills.get()!!
        paint.style = Paint.Style.FILL
        paint.color = look.bg
        val k = CoverFrame
        paint.setShadowLayer(k.SHADOW_BLUR * U, 0f, k.SHADOW_DROP * U, look.shadow)
        canvas.drawRect(x, y, x + w, y + h, paint)
        paint.clearShadowLayer()
        canvas.save()
        canvas.clipRect(x, y, x + w, y + h)
        val box = RectF(x, y, x + w, y + h)
        val bitmap = c.bitmap
        if (bitmap != null) {
            paint.color = Color.BLACK
            FinishedCover.drawPicture(canvas, bitmap, box, paint, src.get()!!)
        } else {
            // Drawn to this cell's own shape; under 40 units wide, no author.
            made.draw(canvas, box, c.item.title, c.item.author, small = w < 40 * U, ratio = (h / w).toDouble())
        }
        canvas.restore()
    }

    /** The covers' outline width in px: the shelf's, in the picture's units. */
    fun outlineWidth(w: Float): Float = max(1.5f, minOf(Style.EINK_DAY.coverOutline * U, w * 0.03f))

    /** A pill on a cover's bottom left corner as the shelf's, [iw] × [ih] px inside, `s` px round it. Returns the inside. */
    fun cornerPill(canvas: Canvas, look: Look, x: Float, y: Float, w: Float, h: Float, iw: Float, ih: Float, s: Float = outlineWidth(w)): RectF {
        val paint = fills.get()!!
        paint.style = Paint.Style.FILL
        paint.color = look.fg
        val right = min(x + w, x + iw + 2 * s)
        canvas.drawRect(x, y + h - ih - 2 * s, right, y + h, paint)
        val inner = RectF(x + s, y + h - ih - s, right - s, y + h - s)
        paint.color = look.bg
        canvas.drawRect(inner, paint)
        return inner
    }

    /** An audiobook's headphones in a corner pill `tagH` px high inside; nothing when it does not fit the width. */
    fun headphonesPill(context: Context, canvas: Canvas, look: Look, x: Float, y: Float, w: Float, h: Float, tagH: Float, s: Float) {
        if (tagH * HEADPHONES_WIDE + 2 * s > w) return
        val inside = cornerPill(canvas, look, x, y, w, h, tagH * HEADPHONES_WIDE, tagH, s)
        headphones(context, canvas, look, inside.centerX(), inside.centerY(), tagH * HEADPHONES_SIZE)
    }

    /** The headphones `size` px square, centered on cx, cy: in their own pill, or after the stars in theirs. */
    fun headphones(context: Context, canvas: Canvas, look: Look, cx: Float, cy: Float, size: Float) {
        val d = Icon.Listen.drawable(context, look.fg)
        val left = (cx - size / 2).toInt()
        val top = (cy - size / 2).toInt()
        d.setBounds(left, top, left + size.toInt(), top + size.toInt())
        d.draw(canvas)
    }

    /** The headphones' size against a tag's height. */
    const val HEADPHONES_SIZE = 0.64f

    fun pictureCover(canvas: Canvas, look: Look, c: Loaded, x: Float, y: Float, w: Float, h: Float, made: MadeCoverPainter) {
        drawCover(canvas, look, c, x, y, w, h, made)
        coverOutline(canvas, look, x, y, w, h)
    }

    /** The headphones pill's inside, width over height. */
    private const val HEADPHONES_WIDE = 1.1f

    fun coverOutline(canvas: Canvas, look: Look, x: Float, y: Float, w: Float, h: Float) {
        val s = outlineWidth(w)
        val paint = fills.get()!!
        paint.style = Paint.Style.STROKE
        paint.color = look.fg
        paint.strokeWidth = s
        canvas.drawRect(x + s / 2, y + s / 2, x + w - s / 2, y + h - s / 2, paint)
        paint.style = Paint.Style.FILL
    }

    /** One star of `size` with its box's top left at x, y: full, half or pale. */
    fun pictureStar(canvas: Canvas, look: Look, fill: String, x: Float, y: Float, size: Float) {
        val paint = fills.get()!!
        paint.style = Paint.Style.FILL
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(size / 24f, size / 24f)
        paint.color = if (fill == Stars.FULL) look.fg else look.hair
        canvas.drawPath(Stars.picture, paint)
        if (fill == Stars.HALF) {
            canvas.clipRect(0f, 0f, 12f, 24f)
            paint.color = look.fg
            canvas.drawPath(Stars.picture, paint)
        }
        canvas.restore()
    }

    private fun starNumber(context: Context, size: Float): Paint = words(serif(context, 600), size * 1.02f)

    /** The width [pictureStars] draws. */
    fun starLineWidth(context: Context, stars: Double, size: Float): Float = size * 5 + size * 0.1f * 4 + size * 0.35f + starNumber(context, size).measureText(starsLabel(stars))

    /** Five stars with their top left at x, y, then the number ("4.5"). */
    fun pictureStars(context: Context, canvas: Canvas, look: Look, stars: Double, x: Float, y: Float, size: Float) {
        for (i in 0 until 5) pictureStar(canvas, look, if (stars >= i + 1) Stars.FULL else if (stars >= i + 0.5) Stars.HALF else Stars.EMPTY, x + i * size * 1.1f, y, size)
        val paint = starNumber(context, size)
        paint.color = look.fg
        val fm = paint.fontMetrics
        canvas.drawText(starsLabel(stars), x + size * 5.4f + size * 0.35f, y + size * 0.55f - (fm.ascent + fm.descent) / 2, paint)
    }

    // ---------- The quote picture ----------

    /** The quote, in the reading theme's colors; the faces are the reading font for the words, the author and the title. */
    class QuoteInput(
        val text: String,
        val title: String,
        val author: String,
        val bg: Int,
        val fg: Int,
        val upright: Typeface,
        val bold: Typeface,
        val italic: Typeface,
    )

    /** Longer selections are cut at a word near this many characters. */
    private const val QUOTE_MAX = 700
    /** The quote's measures are for a 390 px square, drawn at [W]. */
    private const val Q = W / 390f
    private const val QUOTE_PAD = 44f
    private const val QUOTE_FREE = 40f
    private const val QUOTE_GAP = 22f
    private const val QUOTE_ATTR_SIZE = 15.5f
    private const val QUOTE_ATTR_LINE = 22f
    /** The smallest words; past it, the picture grows taller instead. */
    private const val QUOTE_MIN = 12f

    /** The words' starting size and line height by their length, in 390 px units. */
    fun quoteSize(chars: Int): Pair<Float, Float> = when {
        chars <= 60 -> 28f to 41f
        chars <= 160 -> 22f to 34f
        else -> 20f to 31f
    }

    fun quoteParagraphs(text: String): List<String> =
        text.split(Regex("\n+")).map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotEmpty() }

    fun clampLines(lines: List<String>, most: Int, fits: (String) -> Boolean): List<String> {
        if (lines.size <= most) return lines.toList()
        val kept = ArrayList(lines.subList(0, most))
        var last = "${kept[most - 1].trimEnd()}…"
        while (last.length > 1 && !fits(last)) last = "${last.dropLast(2).trimEnd()}…"
        kept[most - 1] = last
        return kept
    }

    fun startsRightToLeft(text: String): Boolean {
        val i = text.indexOfFirst { Character.isLetter(it) }
        if (i < 0) return false
        val script = Character.UnicodeScript.of(text.codePointAt(i))
        return script == Character.UnicodeScript.HEBREW || script == Character.UnicodeScript.ARABIC || script == Character.UnicodeScript.SYRIAC ||
            script == Character.UnicodeScript.THAANA || script == Character.UnicodeScript.NKO
    }

    /** Lines that fit `width`: by words, and by characters for a run longer than a line (Chinese, Japanese). */
    private fun wrapQuote(paint: Paint, text: String, width: Float): List<String> {
        val lines = ArrayList<String>()
        var line = ""
        fun push(piece: String) {
            val next = line + piece
            if (line.isNotEmpty() && paint.measureText(next.trimEnd()) > width) {
                lines += line.trimEnd()
                line = piece.trimStart()
            } else line = next
        }
        for (token in Regex("\\s+|\\S+").findAll(text).map { it.value }) {
            if (paint.measureText(token) > width) {
                var k = 0
                while (k < token.length) {
                    val n = Character.charCount(token.codePointAt(k))
                    push(token.substring(k, k + n))
                    k += n
                }
            } else push(token)
        }
        if (line.isNotBlank()) lines += line.trimEnd()
        return lines
    }

    private class QuoteRow(val text: String, val opens: Boolean)
    private class QuoteBlock(val rows: List<QuoteRow>, val size: Float, val line: Float, val height: Float)

    /** The words at a size by their length, stepped down (lines 1.55 times) until they and `under` fit `room`. */
    private fun fitQuote(paint: Paint, paragraphs: List<String>, width: Float, under: Float, room: Float): QuoteBlock {
        fun layOut(size: Float, line: Float): QuoteBlock {
            paint.textSize = size * Q
            val rows = paragraphs.flatMapIndexed { i, p -> wrapQuote(paint, p, width).mapIndexed { j, t -> QuoteRow(t, i > 0 && j == 0) } }
            val breaks = rows.count { it.opens }
            return QuoteBlock(rows, size, line, (rows.size * line + breaks * line * 0.5f) * Q + under)
        }
        val (firstSize, firstLine) = quoteSize(paragraphs.joinToString(" ").length)
        var block = layOut(firstSize, firstLine)
        while (block.height > room && block.size > QUOTE_MIN) {
            val size = max(QUOTE_MIN, block.size - 1)
            block = layOut(size, (size * 1.55f * 10).roundToInt() / 10f)
        }
        return block
    }

    private fun baselineIn(paint: Paint, top: Float, height: Float): Float {
        val fm = paint.fontMetrics
        val ascent = -fm.ascent
        val descent = fm.descent
        return top + (height - ascent - descent) / 2 + ascent
    }

    /**
     * A quote as a square picture (taller only when the smallest words do not fit): the words, then "— Author" and the
     * title on the other side, two lines each at most, no quotation marks added. With `lettersOnly`, the letters alone on
     * nothing, for ink and paper to go over and under. Blocks: a background thread.
     */
    fun drawQuote(input: QuoteInput, lettersOnly: Boolean = false): Bitmap {
        val pad = QUOTE_PAD * Q
        val width = W - pad * 2
        val cut = if (input.text.length > QUOTE_MAX) "${input.text.take(QUOTE_MAX).replace(Regex("\\s+\\S*$"), "")}…" else input.text
        val paragraphs = quoteParagraphs(cut)
        val rtl = startsRightToLeft(paragraphs.joinToString(" "))
        val probe = words(input.upright, 10f)
        val fits = { line: String -> probe.measureText(line) <= width }

        // "— Author", and the title under it; with no author, "— Title" alone.
        val author = input.author.trim()
        val title = input.title.trim()
        val attrSize = QUOTE_ATTR_SIZE * Q
        val attrLine = QUOTE_ATTR_LINE * Q
        val authorPaint = words(input.bold, attrSize, mix(input.fg, input.bg, 0.32))
        val titlePaint = words(input.italic, attrSize, mix(input.fg, input.bg, 0.45))
        val lead = author.ifEmpty { title }
        probe.typeface = input.bold
        probe.textSize = attrSize
        val authorLines = if (lead.isNotEmpty()) clampLines(wrapQuote(probe, "— $lead", width), 2, fits) else emptyList()
        probe.typeface = input.italic
        val titleLines = if (author.isNotEmpty() && title.isNotEmpty()) clampLines(wrapQuote(probe, title, width), 2, fits) else emptyList()
        val attrHeight = (authorLines.size + titleLines.size) * attrLine
        val gap = if (attrHeight > 0) QUOTE_GAP * Q else 0f

        val body = words(input.upright, 10f, input.fg)
        val block = fitQuote(body, paragraphs, width, gap + attrHeight, W - 2 * QUOTE_FREE * Q)
        val height = max(W, ceil(block.height + 2 * QUOTE_FREE * Q).toInt())
        val (bitmap, canvas) = canvasOf(height, if (lettersOnly) Color.TRANSPARENT else input.bg)
        var y = (height - block.height) / 2
        body.textSize = block.size * Q
        body.textAlign = if (rtl) Paint.Align.RIGHT else Paint.Align.LEFT
        for (row in block.rows) {
            if (row.opens) y += block.line * 0.5f * Q
            canvas.drawText(row.text, if (rtl) W - pad else pad, baselineIn(body, y, block.line * Q), body)
            y += block.line * Q
        }
        y += gap
        for ((lines, paint) in listOf(authorLines to authorPaint, titleLines to titlePaint)) {
            paint.textAlign = if (rtl) Paint.Align.LEFT else Paint.Align.RIGHT
            for (text in lines) {
                canvas.drawText(text, if (rtl) pad else W - pad, baselineIn(paint, y, attrLine), paint)
                y += attrLine
            }
        }
        return bitmap
    }

    /** The typeface for a reading font as the settings name it; Literata for one not found. */
    fun readingFace(context: Context, font: String, weight: Int, italic: Boolean): Typeface {
        val assets = context.assets
        fun variable(path: String): Typeface? = try {
            Typeface.Builder(assets, path).setFontVariationSettings("'wght' $weight").setWeight(weight).setItalic(italic).build()
        } catch (e: Exception) { null }
        fun plain(family: String): Typeface? {
            val style = when {
                weight >= 600 && italic -> "BoldItalic"
                weight >= 600 -> "Bold"
                italic -> "Italic"
                else -> "Regular"
            }
            return try { Typeface.createFromAsset(assets, "fonts/$family-$style.ttf") } catch (e: Exception) { null }
        }
        val face = when (font) {
            BuiltInFont.SANS -> variable(if (italic) "fonts/AtkinsonHyperlegibleNext-Italic.ttf" else "fonts/AtkinsonHyperlegibleNext.ttf")
            BuiltInFont.BASKERVILLE -> variable(if (italic) "fonts/LibreBaskerville-Italic-latin.ttf" else "fonts/LibreBaskerville-latin.ttf")
            BuiltInFont.MERRIWEATHER -> variable(if (italic) "fonts/Merriweather-Italic-latin.ttf" else "fonts/Merriweather-latin.ttf")
            BuiltInFont.LEXEND -> variable("fonts/Lexend.ttf")
            BuiltInFont.READERLY -> plain("Readerly")
            BuiltInFont.PHONE -> Typeface.create(Typeface.DEFAULT, weight, italic)
            // A fonts-folder family: its face for names, at the weight and slant asked.
            else -> customFamily(font)?.let { family ->
                runCatching { context.libri.fonts.labelFace(family) }.getOrNull()?.let { Typeface.create(it, weight, italic) }
            }
        }
        return face ?: serif(context, weight, italic)
    }
}
