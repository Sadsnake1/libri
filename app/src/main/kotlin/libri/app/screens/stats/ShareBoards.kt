package libri.app.screens.stats

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import libri.app.kit.LibriFace
import libri.app.kit.Strings
import libri.app.screens.library.MadeCoverPainter
import libri.app.shell.App
import libri.core.stats.BoardKind
import libri.core.stats.FinishedItem
import libri.core.stats.FinishedKind
import libri.core.stats.FinishedPeriod
import libri.core.stats.PeriodRange
import libri.core.stats.WallLayout
import libri.core.stats.favoriteSpan
import libri.core.stats.starsOn
import libri.core.stats.titleSize
import libri.core.stats.wallLayout
import libri.core.stats.wallMosaic
import libri.core.stats.yearFacts
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The shared pictures' four boards (Wall, Tiers, Year, One book), 1080 × 1350 px, drawn in units of 360 across ([U]) in
 * the pictures' two looks, with Libri hanging from the top right. Many-book boards have the title and the books' facts
 * centered at the top and fill the rest with covers at the biggest size that holds them; past the smallest that reads,
 * the last tile counts the rest. Drawn on a background thread into a software bitmap.
 */
object ShareBoards {
    const val PICTURE_H = 1350

    /** A cover's place on the picture, in px. */
    class CoverHit(val key: String, val x: Float, val y: Float, val w: Float, val h: Float)

    /**
     * `kind` a BoardKind, `look` SharePictures.IVORY or EBONY, `one` One book's book (null: the latest of `items`).
     * Drawing fills `hits` and `titleLines` (left, letters' top, right, baseline; px).
     */
    class Input(
        val kind: String,
        val look: String,
        val range: PeriodRange,
        val items: List<FinishedItem>,
        val one: FinishedItem? = null,
        /** "" for none. */
        val title: String,
        val hits: MutableList<CoverHit> = ArrayList(),
        val titleLines: MutableList<RectF> = ArrayList(),
    )

    private const val U = SharePictures.U
    private const val W = SharePictures.W

    /** The picture's width, in units. */
    const val PAGE_W = W / U
    private const val MARGIN = 20f
    private const val CONTENT_W = PAGE_W - MARGIN * 2
    private const val CENTER = PAGE_W / 2
    /** Libri's width, and his distance from the right edge. */
    private const val LIBRI_W = 40f
    private const val LIBRI_RIGHT = 16f
    /** The title's width, centered, as clear of the left edge as of Libri; and its left. */
    const val TITLE_W = PAGE_W - 2 * (LIBRI_RIGHT + LIBRI_W + 8)
    const val TITLE_X = (PAGE_W - TITLE_W) / 2
    /** The top of the title's line box, where the preview puts its field. */
    const val TITLE_TOP = 22f
    private const val GRID_GAP = 4.0
    /** The Year board's month rows: name column and size, covers' largest and smallest heights, gaps (units). */
    private const val MONTH_NAME_W = 34f
    private const val MONTH_NAME_SIZE = 9.5f
    private const val MONTH_COVER_MAX = 72f
    private const val MONTH_COVER_MIN = 16f
    private const val MONTH_COVER_GAP = 4f
    private const val MONTH_ROW_GAP = 8f
    private const val TIER_COVER_GAP = 3f
    /** The digits' height is .727 of the type's: half of it under a line's middle centers them on it. */
    private const val DIGITS_HALF = 0.364f

    /** A drawing's state; its own made-cover painter, as one runs per thread. */
    private class Pen(val app: App, val look: SharePictures.Look, val canvas: Canvas, val input: Input) {
        val made = MadeCoverPainter(app)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        fun small(weight: Int, size: Float): Paint =
            paint.apply { typeface = SharePictures.serif(app, weight); textSize = size * U; textAlign = Paint.Align.LEFT; letterSpacing = 0f }
        fun title(size: Float): Paint = small(600, size)
        /** In units. */
        fun width(text: String): Float = paint.measureText(text) / U
    }

    private val latestFirst = Comparator<FinishedItem> { a, b -> b.finishedOn.compareTo(a.finishedOn) }
    /** The rated first, by stars, then the latest first. */
    private val byStars = Comparator<FinishedItem> { a, b -> b.stars.compareTo(a.stars).let { if (it != 0) it else latestFirst.compare(a, b) } }

    private fun boardItems(input: Input): List<FinishedItem> =
        if (input.kind != BoardKind.TIERS) input.items else input.items.filter { it.stars > 0 }

    private fun drawLibri(pen: Pen) {
        val w = LIBRI_W * U
        LibriFace.draw(pen.canvas, LibriFace.HAPPY, W - LIBRI_RIGHT * U - w, 0f, w, pen.look.fg, pen.look.bg)
    }

    /** The title, on two lines when one will not hold it, and the facts; returns where the covers start (units). */
    private fun drawHead(pen: Pen, title: String, facts: List<FinishedItem>): Float {
        var top = 26f
        if (title.isNotEmpty()) {
            var size = titleSize(title).toFloat()
            pen.title(size)
            while (size > TITLE_LEAST && pen.width(title) > TITLE_W) {
                size -= 1
                pen.title(size)
            }
            var lines = listOf(title)
            if (pen.width(title) > TITLE_W) {
                while (size > TITLE_LEAST_TWO && SharePictures.wrap(pen.paint, title, TITLE_W * U, 99).size > 2) {
                    size -= 1
                    pen.title(size)
                }
                lines = SharePictures.wrap(pen.paint, title, TITLE_W * U, 2)
            }
            pen.paint.color = pen.look.fg
            lines.forEachIndexed { k, line ->
                val base = (top + size * 0.8f + k * size * TITLE_LEADING) * U
                val w = pen.paint.measureText(line)
                val left = CENTER * U - w / 2
                pen.canvas.drawText(line, left, base, pen.paint)
                pen.input.titleLines.add(RectF(left, base - size * 0.75f * U, left + w, base))
            }
            top += size * 0.98f + (lines.size - 1) * size * TITLE_LEADING
        }
        drawFacts(pen, facts, top + 2f)
        return max(top + 18 + 16, 58f)
    }

    /** The title's least size on one line, and on two; line spacing, in sizes. */
    private const val TITLE_LEAST = 22f
    private const val TITLE_LEAST_TWO = 18f
    private const val TITLE_LEADING = 1.05f
    /** The facts' numbers' size (shrunk only to fit), their words' size against it, and the words' letter spacing. */
    private const val FACTS_SIZE = 12.5f
    private const val FACT_WORD = 0.66f
    private const val FACT_SPACING = 0.12f

    private fun tallOf(item: FinishedItem, w: Float): Float = if (item.kind == FinishedKind.AUDIO) w else w * 1.5f

    private class ShortStars(val label: String, val starX: Float, val star: Float, val width: Float)

    /** "4.5 ★" in `size`, measured in units; leaves its font on the pen. */
    private fun measureShortStars(pen: Pen, stars: Double, size: Float): ShortStars {
        val rounded = (stars * 10).roundToInt() / 10.0
        val label = if (rounded == floor(rounded)) rounded.toLong().toString() else rounded.toString()
        pen.small(700, size)
        val starX = pen.width(label) + size * 0.22f
        val star = size * 0.92f
        return ShortStars(label, starX, star, starX + star)
    }

    /** "4.5 ★" from x with its middle at y. */
    private fun drawShortStars(pen: Pen, stars: Double, x: Float, y: Float, size: Float) {
        val m = measureShortStars(pen, stars, size)
        pen.paint.color = pen.look.fg
        pen.canvas.drawText(m.label, x * U, (y + size * DIGITS_HALF) * U, pen.paint)
        SharePictures.pictureStar(pen.canvas, pen.look, Stars.FULL, (x + m.starX) * U, (y - m.star * 0.53f) * U, m.star * U)
    }

    /**
     * "4.5 ★" in a pill `tabH` units high inside at a cover's bottom left; an audiobook's headphones after them in the
     * same pill, no line between, as on the shelf, where they fit. Returns whether the headphones are in.
     */
    private fun drawStarTab(pen: Pen, stars: Double, x: Float, y: Float, w: Float, h: Float, tabH: Float, audio: Boolean): Boolean {
        val size = tabH * 0.66f
        val pad = tabH * 0.3f
        val starsW = measureShortStars(pen, stars, size).width
        val phones = tabH * SharePictures.HEADPHONES_SIZE
        val outline = SharePictures.outlineWidth(w * U) / U
        val withPhones = audio && pad + starsW + pad + phones + pad + 2 * outline <= w
        val tabW = min(w, pad + starsW + pad + (if (withPhones) phones + pad else 0f))
        val inside = SharePictures.cornerPill(pen.canvas, pen.look, x * U, y * U, w * U, h * U, tabW * U, tabH * U)
        drawShortStars(pen, stars, inside.left / U + pad, inside.centerY() / U, size)
        if (withPhones) SharePictures.headphones(pen.app, pen.canvas, pen.look, inside.right - (pad + phones / 2) * U, inside.centerY(), phones * U)
        return withPhones
    }

    /** A cover in a box (units) with its tags. An audiobook stands square at the box's foot, so its tags line up. */
    private fun drawTile(pen: Pen, c: SharePictures.Loaded, x: Float, y: Float, w: Float, h0: Float, stars: Boolean) {
        val audio = c.item.kind == FinishedKind.AUDIO
        val h = if (audio) min(tallOf(c.item, w), h0) else h0
        val y0 = y + h0 - h
        SharePictures.pictureCover(pen.canvas, pen.look, c, x * U, y0 * U, w * U, h * U, pen.made)
        pen.input.hits.add(CoverHit(c.item.key, x * U, y0 * U, w * U, h * U))
        val tagH = min(19f, max(9f, w * 0.16f))
        // The stars' pill holds the headphones too where they fit; with no stars shown, the headphones have a pill of their own.
        if (stars && c.item.stars > 0 && starsOn(w.toDouble())) drawStarTab(pen, c.item.stars, x, y0, w, h, tagH, audio)
        else if (audio) SharePictures.headphonesPill(pen.app, pen.canvas, pen.look, x * U, y0 * U, w * U, h * U, tagH * U, SharePictures.outlineWidth(w * U))
    }

    private fun coversByKey(pen: Pen, items: List<FinishedItem>, w: Float): Map<String, SharePictures.Loaded> =
        SharePictures.loadCovers(pen.app, items, w * U).associateBy { it.item.key }

    /** The covers in rows filling a box (units), each `spans` squares a side; the last tile counts those that do not fit. */
    private fun coverWall(pen: Pen, items: List<FinishedItem>, spans: List<Int>, top: Float, height: Float) =
        drawWall(pen, items, wallLayout(items.map { tallOf(it, 1f).toDouble() }, spans, CONTENT_W.toDouble(), height.toDouble(), GRID_GAP), top)

    private fun drawWall(pen: Pen, items: List<FinishedItem>, layout: WallLayout, top: Float) {
        if (layout.tiles.isEmpty() && layout.moreTile == null) return
        val widest = max(1.0, layout.tiles.maxOfOrNull { it.w } ?: 1.0).toFloat()
        val loaded = coversByKey(pen, layout.tiles.mapNotNull { items.getOrNull(it.index) }, widest)
        for (t in layout.tiles) {
            val item = items.getOrNull(t.index) ?: continue
            val c = loaded[item.key] ?: continue
            drawTile(pen, c, MARGIN + t.x.toFloat(), top + t.y.toFloat(), t.w.toFloat(), t.h.toFloat(), true)
        }
        val more = layout.moreTile
        if (more != null && layout.more > 0) {
            val w = more.w.toFloat()
            drawMore(pen, layout.more, MARGIN + more.x.toFloat(), top + more.y.toFloat(), w, more.h.toFloat(), min(16f, w * 0.32f))
        }
    }

    /** "+14": an outlined box at x, y, w × h with the number, `size` units, in its middle. */
    private fun drawMore(pen: Pen, more: Int, x: Float, y: Float, w: Float, h: Float, size: Float) {
        pen.fill.style = Paint.Style.STROKE
        pen.fill.color = pen.look.hair
        pen.fill.strokeWidth = max(1.5f, 0.9f * U)
        pen.canvas.drawRect(x * U, y * U, (x + w) * U, (y + h) * U, pen.fill)
        pen.fill.style = Paint.Style.FILL
        pen.small(600, size).color = pen.look.fg
        pen.paint.textAlign = Paint.Align.CENTER
        val fm = pen.paint.fontMetrics
        pen.canvas.drawText(Strings.Share.more(more), (x + w / 2) * U, (y + h / 2) * U - (fm.ascent + fm.descent) / 2, pen.paint)
        pen.paint.textAlign = Paint.Align.LEFT
    }

    // ---------- Wall ----------

    /** A mosaic of every cover, the better rated bigger; when too many to read so, rows with the best bigger. */
    private fun wallBoard(pen: Pen, items: List<FinishedItem>, top: Float, bottom: Float) {
        val sorted = items.sortedWith(byStars)
        val mosaic = wallMosaic(sorted.map { tallOf(it, 1f).toDouble() }, sorted.map { it.stars }, CONTENT_W.toDouble(), (bottom - top).toDouble(), GRID_GAP)
        if (mosaic != null) drawWall(pen, sorted, mosaic, top)
        else coverWall(pen, sorted, sorted.map { favoriteSpan(it.stars, sorted.size) }, top, bottom - top)
    }

    // ---------- Year ----------

    /** The facts on one centered line ("14 READ   5 LISTENED   6 AUTHORS"), shrunk together to fit when they must; no rules between. */
    private fun drawFacts(pen: Pen, items: List<FinishedItem>, y: Float) {
        val facts = yearFacts(items)
        fun number(size: Float) = pen.small(600, size)
        fun word(size: Float) = pen.small(500, size * FACT_WORD).apply { letterSpacing = FACT_SPACING }
        fun between(size: Float) = size * 1.6f
        fun factWidth(value: String, label: String, size: Float): Float {
            number(size)
            val n = pen.width(value)
            word(size)
            return n + size * 0.3f + pen.width(label.uppercase())
        }
        fun widthAt(size: Float) = facts.sumOf { factWidth(it.value, it.label, size).toDouble() }.toFloat() + between(size) * (facts.size - 1)
        var size = FACTS_SIZE
        while (size > 7 && widthAt(size) > CONTENT_W) size -= 0.5f
        val base = y + size * 0.86f
        var x = CENTER - widthAt(size) / 2
        facts.forEachIndexed { k, fact ->
            if (k > 0) x += between(size)
            number(size).color = pen.look.fg
            pen.canvas.drawText(fact.value, x * U, base * U, pen.paint)
            x += pen.width(fact.value) + size * 0.3f
            val label = fact.label.uppercase()
            word(size).color = pen.look.muted
            pen.canvas.drawText(label, x * U, base * U, pen.paint)
            x += pen.width(label)
        }
        pen.paint.letterSpacing = 0f
    }

    /** A year's books by month; for another span every cover, one square each, rated first. */
    private fun yearBoard(pen: Pen, items: List<FinishedItem>, top: Float, bottom: Float) {
        if (pen.input.range.period == FinishedPeriod.YEAR) {
            monthsBoard(pen, items, top, bottom)
            return
        }
        val sorted = items.sortedWith(byStars)
        coverWall(pen, sorted, sorted.map { 1 }, top, bottom - top)
    }

    /**
     * A row per month: its name, then its covers as large as lets every month fit, wrapping where a month has many. When
     * even the smallest will not fit, each month keeps one line ending in "+n".
     */
    private fun monthsBoard(pen: Pen, items: List<FinishedItem>, top: Float, bottom: Float) {
        val c = Calendar.getInstance()
        val months = items.groupBy { c.timeInMillis = it.finishedOn; c.get(Calendar.MONTH) }
            .toSortedMap().map { (m, list) -> m to list.sortedBy { it.finishedOn } }
        if (months.isEmpty()) return
        val rowW = CONTENT_W - MONTH_NAME_W
        val height = bottom - top
        fun widthOf(item: FinishedItem, h: Float) = if (item.kind == FinishedKind.AUDIO) h else h / 1.5f
        fun linesOf(list: List<FinishedItem>, h: Float): Int {
            var lines = 1
            var x = 0f
            for (item in list) {
                val w = widthOf(item, h)
                if (x > 0f && x + w > rowW) { lines++; x = 0f }
                x += w + MONTH_COVER_GAP
            }
            return lines
        }
        fun total(h: Float, wrap: Boolean) = months.fold(0f) { sum, (_, list) ->
            val lines = if (wrap) linesOf(list, h) else 1
            sum + lines * h + (lines - 1) * MONTH_COVER_GAP
        } + MONTH_ROW_GAP * (months.size - 1)
        var h = MONTH_COVER_MAX
        while (h > MONTH_COVER_MIN && total(h, true) > height) h -= 1f
        val wrap = total(h, true) <= height
        if (!wrap) { h = MONTH_COVER_MAX; while (h > MONTH_COVER_MIN && total(h, false) > height) h -= 1f }
        val loaded = coversByKey(pen, items, h)
        var y = top
        for ((month, list) in months) {
            pen.small(600, MONTH_NAME_SIZE).color = pen.look.muted
            pen.canvas.drawText(Strings.Dates.MONTHS_SHORT[month], MARGIN * U, (y + h / 2 + MONTH_NAME_SIZE * 0.35f) * U, pen.paint)
            var x = 0f
            var lineTop = y
            for ((k, item) in list.withIndex()) {
                val w = widthOf(item, h)
                if (x > 0f && x + w > rowW) {
                    if (!wrap) break
                    x = 0f
                    lineTop += h + MONTH_COVER_GAP
                }
                // On one line, the last place that fits takes the count of those left out.
                val left = list.size - k
                if (!wrap && left > 1 && x + w + MONTH_COVER_GAP + h / 1.5f > rowW) {
                    drawMore(pen, left, MARGIN + MONTH_NAME_W + x, lineTop, h / 1.5f, h, min(14f, h / 1.5f * 0.34f))
                    break
                }
                val cover = loaded[item.key]
                if (cover != null) drawTile(pen, cover, MARGIN + MONTH_NAME_W + x, lineTop, w, h, true)
                x += w + MONTH_COVER_GAP
            }
            y = lineTop + h + MONTH_ROW_GAP
        }
    }

    // ---------- Tiers ----------

    private const val ROW_STARS_SIZE = 25f
    private const val ROW_LINE = 1f
    private const val ROW_GAP = 12f
    private const val TIER_COVER_MAX = 64f
    private const val TIER_COVER_MIN = 8f

    /** A Tiers row: the books given a whole number of stars, or half a star less (2.5 in the row of 3). */
    private class Tier(val stars: Int, val items: List<FinishedItem>)
    private class TierLine(val items: List<FinishedItem>, val height: Float)
    private class TierPlan(val row: Tier, val lines: List<TierLine>, val height: Float)

    /** The rows that have a book, five stars first; in a row whole stars before half, the latest first among equals. */
    private fun tierRows(items: List<FinishedItem>): List<Tier> =
        (5 downTo 1).map { stars -> Tier(stars, items.filter { it.stars > 0 && ceil(it.stars).toInt() == stars }.sortedWith(byStars)) }
            .filter { it.items.isNotEmpty() }

    private fun planTier(row: Tier, coverW: Float, rowW: Float): TierPlan {
        val perLine = max(1, floor((rowW + TIER_COVER_GAP) / (coverW + TIER_COVER_GAP)).toInt())
        val lines = row.items.chunked(perLine).map { chunk -> TierLine(chunk, chunk.maxOf { tallOf(it, coverW) }) }
        return TierPlan(row, lines, lines.fold(-TIER_COVER_GAP) { sum, line -> sum + line.height + TIER_COVER_GAP })
    }

    /**
     * A row per star count, "5 ★" big at its left; every cover shows its own score too, so a whole star is not read as
     * missing beside the half ones. Rows wrap rather than shrink their covers to slivers.
     */
    private fun tiersBoard(pen: Pen, items: List<FinishedItem>, top: Float, bottom: Float) {
        val rows = tierRows(items)
        if (rows.isEmpty()) return
        val lead = rows.maxOf { measureShortStars(pen, it.stars.toDouble(), ROW_STARS_SIZE).width } + 14
        val rowW = CONTENT_W - lead
        fun planAt(coverW: Float) = rows.map { row -> planTier(row, coverW, rowW) }
        fun heightOf(plan: List<TierPlan>) = plan.fold(0f) { sum, tier -> sum + tier.height + TIER_COVER_GAP + ROW_LINE + ROW_GAP }
        var coverW = min(TIER_COVER_MAX, rowW)
        while (coverW > TIER_COVER_MIN && heightOf(planAt(coverW)) > bottom - top) coverW -= 1
        val loaded = coversByKey(pen, rows.flatMap { it.items }, coverW)
        var y = top + 4
        for (plan in planAt(coverW)) {
            drawShortStars(pen, plan.row.stars.toDouble(), MARGIN, y + plan.height / 2, min(ROW_STARS_SIZE, plan.height * 0.75f))
            for (line in plan.lines) {
                val base = y + line.height
                var x = MARGIN + lead
                for (item in line.items) {
                    val c = loaded[item.key]
                    if (c != null) drawTile(pen, c, x, base - tallOf(item, coverW), coverW, tallOf(item, coverW), stars = true)
                    x += coverW + TIER_COVER_GAP
                }
                y = base + TIER_COVER_GAP
            }
            pen.fill.color = SharePictures.mix(pen.look.fg, pen.look.bg, 0.15)
            pen.canvas.drawRect((MARGIN + lead) * U, (y - 1.5f) * U, (MARGIN + lead + rowW) * U, (y - 1.5f + 0.9f) * U, pen.fill)
            y += ROW_LINE + ROW_GAP
        }
    }

    // ---------- One book ----------

    private const val ONE_COVER_MAX = 180f
    /** The title's largest and least size, the top clear of Libri, the author's size, the gap above the title (units). */
    private const val ONE_TITLE_MOST = 24f
    private const val ONE_TITLE_LEAST = 16f
    private const val ONE_TOP = 60f
    private const val ONE_AUTHOR_SIZE = 12f
    private const val ONE_WORDS_GAP = 22f

    private fun oneItem(input: Input, items: List<FinishedItem>): FinishedItem? = input.one ?: items.sortedWith(latestFirst).firstOrNull()

    /** The title's lines and size, and how tall title and author stand (units). */
    private class OneWords(val lines: List<String>, val size: Float, val height: Float)

    private fun oneWords(pen: Pen, item: FinishedItem): OneWords {
        var size = ONE_TITLE_MOST
        pen.title(size)
        while (size > ONE_TITLE_LEAST && SharePictures.wrap(pen.paint, item.title, CONTENT_W * U, 99).size > 2) {
            size -= 1
            pen.title(size)
        }
        val lines = SharePictures.wrap(pen.paint, item.title, CONTENT_W * U, 2)
        val titleH = size * 0.98f + (lines.size - 1) * size * TITLE_LEADING
        return OneWords(lines, size, titleH + if (item.author.isNotBlank()) 6 + ONE_AUTHOR_SIZE * 1.2f else 0f)
    }

    private fun drawOneWords(pen: Pen, item: FinishedItem, words: OneWords, top: Float) {
        val size = words.size
        pen.title(size)
        pen.paint.color = pen.look.fg
        pen.paint.textAlign = Paint.Align.CENTER
        words.lines.forEachIndexed { k, line -> pen.canvas.drawText(line, CENTER * U, (top + size * 0.8f + k * size * TITLE_LEADING) * U, pen.paint) }
        val y = top + size * 0.98f + (words.lines.size - 1) * size * TITLE_LEADING
        if (item.author.isNotBlank()) {
            pen.small(400, ONE_AUTHOR_SIZE).color = pen.look.muted
            pen.paint.textAlign = Paint.Align.CENTER
            val shown = TextUtils.ellipsize(item.author, TextPaint(pen.paint), CONTENT_W * U, TextUtils.TruncateAt.END).toString()
            pen.canvas.drawText(shown, CENTER * U, (y + 6 + ONE_AUTHOR_SIZE * 0.9f) * U, pen.paint)
        }
        pen.paint.textAlign = Paint.Align.LEFT
    }

    /** The cover as big as the room allows, its stars under it, then title and author, centered from [ONE_TOP] to `bottom`. */
    private fun oneBoard(pen: Pen, item: FinishedItem, bottom: Float) {
        val top = ONE_TOP
        val room = bottom - top
        val rated = item.stars > 0
        val words = oneWords(pen, item)
        // The stars line as wide as the cover: its height per unit of width, measured at 100.
        val starsPerWidth = if (rated) 100 * U / SharePictures.starLineWidth(pen.app, item.stars, 100 * U) else 0f
        val under = (if (rated) 12f else 0f) + ONE_WORDS_GAP + words.height
        val coverW = min(ONE_COVER_MAX, (room - under - 10) / (tallOf(item, 1f) + starsPerWidth))
        val coverH = tallOf(item, coverW)
        val starsH = coverW * starsPerWidth
        val coverX = CENTER - coverW / 2
        var y = top + max(0f, (room - coverH - starsH - under) / 2)
        val c = SharePictures.loadCovers(pen.app, listOf(item), coverW * U).firstOrNull()
        if (c != null) drawTile(pen, c, coverX, y, coverW, coverH, false)
        y += coverH
        if (rated) {
            y += 12
            SharePictures.pictureStars(pen.app, pen.canvas, pen.look, item.stars, coverX * U, y * U, starsH * U)
            y += starsH
        }
        drawOneWords(pen, item, words, y + ONE_WORDS_GAP)
    }

    /** Draws a board. Blocks: a background thread. */
    fun draw(app: App, input: Input): Bitmap {
        val look = SharePictures.LOOKS.getValue(input.look)
        val (bitmap, canvas) = SharePictures.canvasOf(PICTURE_H, look.bg)
        val pen = Pen(app, look, canvas, input)
        val items = boardItems(input)
        val bottom = PICTURE_H / U - 18
        drawLibri(pen)
        if (input.kind == BoardKind.ONE) {
            val one = oneItem(input, items) ?: return bitmap
            oneBoard(pen, one, bottom)
            return bitmap
        }
        val top = drawHead(pen, input.title, items)
        when (input.kind) {
            BoardKind.WALL -> wallBoard(pen, items, top, bottom)
            BoardKind.YEAR -> yearBoard(pen, items, top, bottom)
            BoardKind.TIERS -> tiersBoard(pen, items, top, bottom)
        }
        return bitmap
    }
}
