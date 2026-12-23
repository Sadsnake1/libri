package libri.core.game

import kotlin.math.ceil
import kotlin.math.floor

/*
 * Run Libri Run's pictures as data: Libri's frames, the books, and the score's letters. One drawn pixel is one field unit.
 * A book's rectangles are worked out once, when it is dealt, so the painter allocates nothing and a test can hold each
 * drawing to its size. Every rectangle is the prototype's (its drawSpine, drawStack and bookends).
 */

/** Device pixels to a unit, and how many units then show across. */
data class Field(val unit: Int, val fieldW: Int)

/** The whole number of device pixels a unit gets on a canvas this big: SHOWN_H units show up from the shelf's foot. */
fun fitField(widthPx: Int, heightPx: Int): Field {
    val unit = maxOf(1, floor(minOf(widthPx, heightPx).toDouble() / SHOWN_H).toInt())
    return Field(unit, ceil(widthPx.toDouble() / unit).toInt())
}

/**
 * Libri, 10 × 9 units, by LibriFrame: '#' ink, 'o' paper, '_' a thin paper line across the pixel's middle, '(' and ')'
 * the halves of a small smile, '.' nothing. In the air (JUMP) the painter draws the body all ink and [AIR_FACE] over it.
 */
val LIBRI_FRAMES: Map<String, Array<String>> = mapOf(
    LibriFrame.STAND to arrayOf("..######..", "..######..", "..#o##o#..", "..######..", ".###__###.", "#.######.#", "..######..", "..##..##..", "..#....#.."),
    LibriFrame.RUN1 to arrayOf("..######..", "..######..", "..#o##o#..", "..######..", ".###__###.", "#.######.#", "..######..", "..##..##..", "..#......."),
    LibriFrame.RUN2 to arrayOf("..######..", "..######..", "..#o##o#..", "..######..", "####__####", "..######..", "..######..", "..##..##..", ".......#.."),
    LibriFrame.JUMP to arrayOf("..######..", "..######..", "..#o##o#..", "#.######.#", ".###()###.", "..######..", "..######..", "..##..##..", "..#....#.."),
    LibriFrame.HIT to arrayOf("..######..", "..######..", "..#o##o#..", "..######..", ".###oo###.", "#.##oo##.#", "..######..", "..##..##..", "..#....#.."),
)

/**
 * The face in the air, as the Support page's mascot: two small arched eyes and a small open smile. Paper rectangles over
 * the all-ink JUMP frame, x, y, w, h in units from the top left of the 10 × 9 picture.
 */
val AIR_FACE: Array<DoubleArray> = arrayOf(
    doubleArrayOf(3.15, 2.25, 0.7, 0.3), doubleArrayOf(2.95, 2.4, 0.35, 0.3), doubleArrayOf(3.7, 2.4, 0.35, 0.3),
    doubleArrayOf(2.85, 2.6, 0.3, 0.3), doubleArrayOf(3.85, 2.6, 0.3, 0.3),
    doubleArrayOf(6.15, 2.25, 0.7, 0.3), doubleArrayOf(5.95, 2.4, 0.35, 0.3), doubleArrayOf(6.7, 2.4, 0.35, 0.3),
    doubleArrayOf(5.85, 2.6, 0.3, 0.3), doubleArrayOf(6.85, 2.6, 0.3, 0.3),
    doubleArrayOf(4.4, 3.55, 1.2, 0.3), doubleArrayOf(4.55, 3.85, 0.9, 0.15), doubleArrayOf(4.75, 4.0, 0.5, 0.15),
)

/** A book's binding: paper with an ink outline, solid ink with its details in paper, or a flat gray outlined in ink. */
object Binding {
    const val CLOTH = "cloth"
    const val LEATHER = "leather"
    const val GRAY = "gray"
}

object BookKind {
    const val SPINE = 0
    const val PILE = 1
    const val END = 2
    /** A thing that is not a book: a tape, a disc, a player, a thing from the library (PIECES). */
    const val PIECE = 3
}

/** A rectangle's color: the theme's ink, its paper, the gray (paper 17% toward ink), the faint page lines (29%). */
object Tone {
    const val INK = 0
    const val PAPER = 1
    const val GRAY = 2
    const val LINE = 3
}

/** x, y, width, height in units from the book's top left (down positive), and its Tone. Drawn in order. */
class BookRect(@JvmField val x: Double, @JvmField val y: Double, @JvmField val w: Double, @JvmField val h: Double, @JvmField val tone: Int)

/**
 * A book on the shelf, or a piece standing among the books: x along the run, `w` wide, `height` over the shelf, its
 * BookKind. A SPINE has the layout picked for it (the layout it is drawn with may differ: [drawnLayout]), the height of a
 * jacket band in `turn` (0 to 2) and its binding in `tone`; a PILE its variety in `turn`; a bookend (END) the side its foot
 * points to in `turn` (1 right, -1 left); a PIECE its id in `piece`, its tone, its variant in `layout` (a pile of cases' or
 * of disc cases' own number) and a piece in two its second tone in `tone2`. Its drawing is worked out once, when it is
 * dealt, so the painter allocates nothing and a test can hold each drawing to its size.
 */
class Book(
    @JvmField val x: Double,
    @JvmField val w: Double,
    @JvmField val height: Int,
    @JvmField val kind: Int,
    @JvmField val layout: Int,
    @JvmField val turn: Int,
    /** A book's binding, a piece's tone (a Binding's name); "" for a pile of mixed tones and a bookend. */
    @JvmField val tone: String = "",
    @JvmField val piece: String = "",
    @JvmField val tone2: String = "",
) {
    @JvmField val rects: Array<BookRect> = drawn()

    private fun drawn(): Array<BookRect> = when (kind) {
        BookKind.SPINE -> spineRects(tone, layout, turn, w, height.toDouble())
        BookKind.PILE -> pileRects(w, height, turn)
        BookKind.END -> bookendRects(height.toDouble(), turn)
        else -> pieceArt(piece, w, height / ROW, tone, layout, tone2).rects.toTypedArray()
    }
}

/**
 * The layout a standing book is drawn with, by two swaps in turn: an ink head does not show on solid ink (it takes the
 * title bars); then a book under 8 wide has room only for the vertical title in place of title bars, a panel or a label.
 */
fun drawnLayout(binding: String, layout: Int, w: Double): Int {
    val shown = if (binding == Binding.LEATHER && layout == 4) 0 else layout
    return if (w < 8 && (shown == 0 || shown == 1 || shown == 3)) 2 else shown
}

/** The rectangles of a picture being drawn, in order, each moved by `place` as it is added (a pile turns a spine; null: cut away). */
private class Drawing {
    val rects = ArrayList<BookRect>()
    var place: (Double, Double, Double, Double, Int) -> BookRect? = { x, y, w, h, tone -> BookRect(x, y, w, h, tone) }

    fun r(x: Double, y: Double, w: Double, h: Double, tone: Int) {
        place(x, y, w, h, tone)?.let { rects += it }
    }
}

/** A standing book's spine, `w` wide and `h` tall, its top corners cut by half a unit; `band` (0 to 2) sets a jacket band's height. */
fun spineRects(binding: String, layout: Int, band: Int, w: Double, h: Double): Array<BookRect> {
    val d = Drawing()
    spine(d, binding, layout, band, w, h)
    return d.rects.toTypedArray()
}

/**
 * Its binding, then one feature and at most one thin rule: six layouts (see [drawnLayout] for the two swaps). With `rim`
 * (a book lying in a pile) a leather book's rule and band stop a unit short of its long sides too, so its ink edge stays
 * whole: a band across the top book of a pile would read as a hole in what Libri stands on.
 */
private fun spine(d: Drawing, binding: String, layoutAsked: Int, band: Int, w: Double, h: Double, rim: Boolean = false) {
    val leather = binding == Binding.LEATHER
    val fill = if (leather) Tone.INK else if (binding == Binding.GRAY) Tone.GRAY else Tone.PAPER
    val layout = drawnLayout(binding, layoutAsked, w)
    // The details: paper on solid ink, ink on the others, kept inside the outline there.
    val ink = if (leather) Tone.PAPER else Tone.INK
    val e = if (leather && !rim) 0.0 else 1.0
    fun corners() {
        d.r(0.0, 0.0, 0.5, 0.5, Tone.PAPER)
        d.r(w - 0.5, 0.0, 0.5, 0.5, Tone.PAPER)
    }
    fun rule(y: Double) = d.r(e, y, w - 2 * e, 1.0, ink)
    d.r(0.0, 0.0, w, h, Tone.INK)
    if (!leather) d.r(1.0, 1.0, w - 2, h - 1, fill)
    corners()
    when (layout) {
        // Two title bars.
        0 -> { d.r(2.0, 7.0, w - 4, 1.0, ink); d.r(3.0, 9.5, w - 6, 1.0, ink); rule(h - 6) }
        // A title panel.
        1 -> { d.r(2.0, 6.0, w - 4, 11.0, ink); rule(h - 6) }
        // A vertical title.
        2 -> { d.r(w / 2 - 1, 8.0, 2.0, Math.round(h * .42).toDouble(), ink); rule(h - 6) }
        // A label at the foot, under a head rule.
        3 -> {
            rule(5.0)
            if (leather) d.r(2.0, h - 12, w - 4, 7.0, Tone.PAPER)
            else {
                d.r(2.0, h - 12, w - 4, 7.0, Tone.INK)
                d.r(3.0, h - 11, w - 6, 5.0, Tone.PAPER)
            }
        }
        // An ink head.
        4 -> { d.r(0.0, 0.0, w, 10.0, Tone.INK); corners(); rule(h - 6) }
        // A jacket band, at one of three heights.
        5 -> d.r(e, 14.0 + 6 * band, w - 2 * e, 9.0, ink)
    }
}

/**
 * A pile's books, bottom first, by the pile's height: three ways for each, all 5 to 8 thick, so a book lying flat is a
 * standing book turned on its side, long and slim. A pile takes way `k % 3`.
 */
val PILE_BOOKS: Map<Int, Array<IntArray>> = mapOf(
    18 to arrayOf(intArrayOf(6, 6, 6), intArrayOf(7, 5, 6), intArrayOf(6, 7, 5)),
    24 to arrayOf(intArrayOf(8, 8, 8), intArrayOf(6, 6, 6, 6), intArrayOf(7, 5, 6, 6)),
    30 to arrayOf(intArrayOf(8, 8, 6, 8), intArrayOf(6, 6, 6, 6, 6), intArrayOf(8, 6, 5, 5, 6)),
    36 to arrayOf(intArrayOf(8, 6, 8, 6, 8), intArrayOf(6, 6, 6, 6, 6, 6), intArrayOf(8, 8, 6, 6, 8)),
    42 to arrayOf(intArrayOf(8, 6, 8, 6, 8, 6), intArrayOf(6, 6, 6, 6, 6, 6, 6), intArrayOf(8, 8, 6, 8, 6, 6)),
)

private val PILE_VIEWS = booleanArrayOf(true, false, true, true, false, true) // true: a spine turned on its side; false: the pages
private val PILE_BINDINGS = arrayOf(Binding.LEATHER, Binding.CLOTH, Binding.GRAY, Binding.CLOTH, Binding.LEATHER, Binding.GRAY)

/** How much shorter a book between the bottom and the top one is: more in a long pile (PILE_LONG or longer). */
private val PILE_SET_IN = intArrayOf(2, 0, 3, 1)
private val PILE_SET_IN_LONG = intArrayOf(4, 0, 6, 2)
private const val PILE_LONG = 40.0

/** Shorter than this, a pile is small books seen from the foot: pages, no spine marks. */
private const val PILE_SPINES = 34.0

/** A lying book's spine layout by its thickness: 8 thick, 6 thick, or 5 and 7. */
private val PILE_LAYOUTS_8 = intArrayOf(0, 1, 3, 5)
private val PILE_LAYOUTS_6 = intArrayOf(2, 4, 5, 2)
private val PILE_LAYOUTS_ODD = intArrayOf(4, 5, 5, 4)

/**
 * A pile of flat books `w` wide (a unit of air at its right) and `h` tall, bottom first by [PILE_BOOKS]. Each is a standing
 * spine turned on its side or a book seen from its pages. The bottom and the top book are as long as the pile; one between
 * them is shorter by up to 6 (3 in a pile under 40), pulled in from the left or the right by turns.
 */
fun pileRects(w: Double, h: Int, variety: Int): Array<BookRect> {
    val d = Drawing()
    val k = variety
    val thick = PILE_BOOKS.getValue(h)[k % 3]
    val setIns = if (w >= PILE_LONG) PILE_SET_IN_LONG else PILE_SET_IN
    // All a pile's spines face one way: up their left, or down their right.
    val side = k % 2 == 0
    var y = h.toDouble()
    for (j in thick.indices) {
        val t = thick[j].toDouble()
        y -= t
        val setIn = if (j == 0 || j == thick.size - 1) 0 else setIns[(j + k) % 4]
        val x = if ((j + k) % 2 != 0) setIn.toDouble() else 0.0
        val bw = w - 1 - setIn
        val top = y
        if (PILE_VIEWS[(k * 5 + j * 11) % 6] && w >= PILE_SPINES) {
            val binding = PILE_BINDINGS[(k * 7 + j * 13 + k * j) % 6]
            val layouts = if (t >= 8) PILE_LAYOUTS_8 else if (thick[j] % 2 == 1) PILE_LAYOUTS_ODD else PILE_LAYOUTS_6
            val layout = layouts[(k * 3 + j * 5) % 4]
            // The spine is drawn t wide and bw tall, cut to that box (a band low on a long spine would pass a short one's
            // end), then turned: a quarter left from (x, top + t), or right from (x + bw, top).
            d.place = { rx0, ry0, rw0, rh0, tone ->
                val rx = maxOf(0.0, rx0)
                val ry = maxOf(0.0, ry0)
                val rw = maxOf(0.0, minOf(t, rx0 + rw0) - rx)
                val rh = maxOf(0.0, minOf(bw, ry0 + rh0) - ry)
                if (rw <= 0 || rh <= 0) null
                else if (side) BookRect(x + ry, top + t - (rx + rw), rh, rw, tone) else BookRect(x + bw - (ry + rh), top + rx, rh, rw, tone)
            }
            spine(d, binding, layout, (k + j) % 3, t, bw, rim = true)
            d.place = { rx, ry, rw, rh, tone -> BookRect(rx, ry, rw, rh, tone) }
        } else {
            val spineX = if (side) x else x + bw - 2
            val pages = if (side) x + 2 else x + 1
            d.r(x, top, bw, 1.0, Tone.INK)
            d.r(x, top + t - 1, bw, 1.0, Tone.INK)
            d.r(spineX, top, 2.0, t, Tone.INK)
            d.r(pages, top + 1, bw - 3, t - 2, Tone.PAPER)
            // The pages' faint lines: every 4 in a book 8 thick, one through the middle of a thinner one.
            if (t >= 8) {
                var line = 4.0
                while (line < t - 2) {
                    d.r(pages, top + line, bw - 3, .5, Tone.LINE)
                    line += 4.0
                }
            } else d.r(pages, top + floor(t / 2) - (if (thick[j] % 2 == 1) 0.0 else .25), bw - 3, .5, Tone.LINE)
        }
    }
    return d.rects.toTypedArray()
}

/**
 * A bookend: an ink plate 2 units wide as tall as its row, a small foot on the shelf pointing into the hole beside it (to
 * the right with `dir` 1, the left with -1).
 */
fun bookendRects(h: Double, dir: Int): Array<BookRect> = if (dir > 0) arrayOf(
    BookRect(0.0, 0.0, 2.0, h, Tone.INK), BookRect(2.0, h - 2, 5.0, 2.0, Tone.INK),
    BookRect(2.0, h - 6, 1.0, 4.0, Tone.INK), BookRect(3.0, h - 4, 1.0, 2.0, Tone.INK),
) else arrayOf(
    BookRect(0.0, 0.0, 2.0, h, Tone.INK), BookRect(-5.0, h - 2, 5.0, 2.0, Tone.INK),
    BookRect(-1.0, h - 6, 1.0, 4.0, Tone.INK), BookRect(-2.0, h - 4, 1.0, 2.0, Tone.INK),
)

/** The letters the game writes, five by five, row by row. */
val GLYPHS: Map<Char, String> = mapOf(
    ' ' to ".........................",
    // The up arrow of the jump keys.
    '^' to "..#...###.#.#.#..#....#..",
    '0' to ".###.#...##...##...#.###.",
    '1' to "..#...##....#....#...###.",
    '2' to "####.....#.###.#....#####",
    '3' to "####.....#.###.....#####.",
    '4' to "#..#.#..#.#####...#....#.",
    '5' to "######....####.....#####.",
    '6' to ".###.#....####.#...#.###.",
    '7' to "#####....#...#...#....#..",
    '8' to ".###.#...#.###.#...#.###.",
    '9' to ".###.#...#.####....#.###.",
    'A' to ".###.#...#######...##...#",
    'B' to "####.#...#####.#...#####.",
    'C' to ".#####....#....#.....####",
    'E' to "######....####.#....#####",
    'G' to ".#####....#..###...#.####",
    'I' to ".###...#....#....#...###.",
    'J' to "..###...#....#.#..#..##..",
    'L' to "#....#....#....#....#####",
    'M' to "#...###.###.#.##...##...#",
    'N' to "#...###..##.#.##..###...#",
    'O' to ".###.#...##...##...#.###.",
    'P' to "####.#...#####.#....#....",
    'R' to "####.#...#####.#..#.#...#",
    'S' to ".#####.....###.....#####.",
    'T' to "#####..#....#....#....#..",
    'U' to "#...##...##...##...#.###.",
    'W' to "#...##...##.#.###.###...#",
)
