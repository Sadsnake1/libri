package libri.core.stats

/*
 * Where the covers go on the shared boards: pure sums, no drawing. Lengths are in the picture's units, 360 across.
 *
 * The Wall (and a period on the Year board): rows of covers at their own shapes (a book 2:3, an audiobook square), each
 * row as tall as fills the width, the favorites' rows two or three times as tall. The rows take the biggest size that
 * fits the box. When they do not fit, the favorites come down a size at a time first; past the smallest size that reads
 * the rest are counted on a last tile ("+14").
 */

data class TileBox(val x: Double, val y: Double, val w: Double, val h: Double)

/** A cover on the Wall: its item's place in the list given, and its box (from the box's top left). */
data class WallTile(val index: Int, val x: Double, val y: Double, val w: Double, val h: Double)

data class WallLayout(
    val tiles: List<WallTile>,
    /** How many items are not shown; when above 0, `moreTile` is where "+N" goes. */
    val more: Int,
    val moreTile: TileBox?,
)

/** How much taller than its target a row short of covers may stand to fill the width, rather than taking one more. */
private const val MOST_STRETCH = 1.25

internal const val MIN_COVER = 26.0

/** Up to this many, every cover is one size: few books make no favorites. */
private const val SMALL_SET = 8

/** Its covers (by place in the list; -1 the "+N" tile), its height, and whether it fills the width. */
private class WallRow(val items: List<Int>, val h: Double, val full: Boolean)

/** The cost of a row short of the width, against a row's squared share off its target height. */
private const val SHORT_ROW = 0.1

private const val ROW_MOST = 40

/**
 * The rows for `order` at a span-1 row height of `t`. Covers of one size form a group, and each group is cut into rows
 * at once: the cut whose rows stand nearest the target height. Only a group's last row may be short of the width, at a
 * cost, and never with one cover while others of its size are on the wall (five favorites: 5 or 3+2, never 4+1). No
 * row is shorter than `least` for its size.
 */
private fun wallRows(order: List<Int>, tall: (Int) -> Double, span: (Int) -> Int, t: Double, least: Double, width: Double, gap: Double): List<WallRow> {
    val rows = ArrayList<WallRow>()
    var from = 0
    while (from < order.size) {
        val s = span(order[from])
        var to = from
        while (to < order.size && span(order[to]) == s) to++
        groupRows(order.subList(from, to), tall, t * s + gap * (s - 1), least * s, width, gap, rows)
        from = to
    }
    return rows
}

private fun groupRows(items: List<Int>, tall: (Int) -> Double, target: Double, least: Double, width: Double, gap: Double, out: MutableList<WallRow>) {
    val n = items.size
    // Each cover's width for a unit of height, summed from the group's start.
    val per = DoubleArray(n + 1)
    for (k in 0 until n) per[k + 1] = per[k] + 1.0 / tall(items[k])
    fun justified(a: Int, b: Int) = (width - gap * (b - a - 1)) / (per[b] - per[a])
    // Best cost of the first j covers, and where its last row begins.
    val cost = DoubleArray(n + 1) { Double.MAX_VALUE }
    val start = IntArray(n + 1)
    cost[0] = 0.0
    for (j in 1..n) {
        for (i in maxOf(0, j - ROW_MOST) until j) {
            if (cost[i] == Double.MAX_VALUE) continue
            val h = justified(i, j)
            val c = when {
                h < least -> continue
                h <= target * MOST_STRETCH -> ((h - target) / target).let { it * it }
                j == n && (j - i > 1 || n == 1) -> SHORT_ROW
                else -> continue
            }
            if (cost[i] + c < cost[j]) { cost[j] = cost[i] + c; start[j] = i }
        }
    }
    if (cost[n] == Double.MAX_VALUE) {
        // No cut keeps every row readable (a very narrow box): the covers in one row at the least size.
        out += WallRow(items.toList(), least, false)
        return
    }
    val cuts = ArrayList<Int>()
    var j = n
    while (j > 0) { cuts += j; j = start[j] }
    var a = 0
    var above = target
    for (b in cuts.asReversed()) {
        val h = justified(a, b)
        // A short last row stands as tall as the row before it, so the group's rows match.
        val row = if (h <= target * MOST_STRETCH) WallRow(items.subList(a, b).toList(), h, true) else WallRow(items.subList(a, b).toList(), minOf(above, h), false)
        out += row
        above = row.h
        a = b
    }
}

private fun heightOf(rows: List<WallRow>, gap: Double) = rows.sumOf { it.h } + gap * (rows.size - 1).coerceAtLeast(0)

/**
 * Places covers of shapes `tall` (height per unit of width: 1.5 a book, 1 an audiobook), `spans[i]` each one's row size
 * (1, or 2 and 3 for favorites, all in order of size), in a box `width` by `height`.
 */
fun wallLayout(tall: List<Double>, spans: List<Int>, width: Double, height: Double, gap: Double = 4.0): WallLayout {
    val count = tall.size
    if (count == 0 || width <= 0 || height <= 0) return WallLayout(emptyList(), 0, null)
    // How many sizes the favorites have come down by.
    var smaller = 0
    val spanOf = { i: Int -> if (i < 0 || count <= SMALL_SET) 1 else maxOf(1, spans.getOrElse(i) { 1 } - smaller) }
    val tallOf = { i: Int -> if (i < 0) 1.5 else tall[i] }
    val least = MIN_COVER * (tall.maxOrNull() ?: 1.5)
    fun fits(order: List<Int>, t: Double) = heightOf(wallRows(order, tallOf, spanOf, t, least, width, gap), gap) <= height
    var order = (0 until count).toList()
    // The favorites give way before any cover is left out.
    val biggest = if (count <= SMALL_SET) 1 else spans.maxOrNull() ?: 1
    while (smaller < biggest - 1 && !fits(order, least)) smaller++
    var more = 0
    if (!fits(order, least)) {
        var shown = count - 1
        while (shown > 0 && !fits((0 until shown).toList() + -1, least)) shown--
        order = (0 until shown).toList() + -1
        more = count - shown
    }
    // The size whose covers take the most of the box; one a little too tall is scaled to fit (its rows then centered,
    // short of the width). One that fits as it is wins unless a scaled one holds clearly more.
    var best: List<WallRow> = wallRows(order, tallOf, spanOf, least, least, width, gap)
    var bestScale = 1.0
    var bestArea = -1.0
    var bestFits = false
    val lo = minOf(least, height)
    for (k in 0..TRIES) {
        val t = lo * Math.pow(height / lo, k.toDouble() / TRIES)
        val rows = wallRows(order, tallOf, spanOf, t, least, width, gap)
        val scale = minOf(1.0, (height - gap * (rows.size - 1)) / rows.sumOf { it.h })
        if (rows.any { it.h * scale < least * spanOf(it.items.first()) - 1e-9 }) continue
        val area = scale * scale * rows.sumOf { r -> r.items.sumOf { r.h * r.h / tallOf(it) } }
        val fitsAsItIs = scale >= 1.0
        val better = when {
            bestArea < 0 -> true
            fitsAsItIs == bestFits -> area > bestArea
            fitsAsItIs -> area * CLEARLY_MORE >= bestArea
            else -> area > bestArea * CLEARLY_MORE
        }
        if (better) { best = rows; bestScale = scale; bestArea = area; bestFits = fitsAsItIs }
    }
    val tiles = ArrayList<WallTile>()
    var moreTile: TileBox? = null
    var y = (height - (best.sumOf { it.h * bestScale } + gap * (best.size - 1))) / 2
    for (row in best) {
        val h = row.h * bestScale
        val rowW = row.items.sumOf { h / tallOf(it) } + gap * (row.items.size - 1)
        var x = if (row.full && bestScale >= 1.0) 0.0 else (width - rowW) / 2
        for (i in row.items) {
            val w = h / tallOf(i)
            if (i < 0) moreTile = TileBox(x, y, w, h) else tiles += WallTile(i, x, y, w, h)
            x += w + gap
        }
        y += h + gap
    }
    return WallLayout(tiles, more, moreTile)
}

private const val TRIES = 120

private const val CLEARLY_MORE = 1.15

/** A cover's row size by its stars: smaller the more books there are, 1 for a handful. */
fun favoriteSpan(stars: Double, count: Int): Int {
    if (count <= SMALL_SET) return 1
    if (stars >= 5) return if (count <= 24) 3 else 2
    if (stars >= 4) return if (count <= 40) 2 else 1
    return 1
}

/** Whether a rated cover this wide can carry its stars ("4.5 ★") readably. */
fun starsOn(width: Double): Boolean = width >= 24

/** The title's size: 38 for a short one, smaller as it grows, so it stays clear of the name at the right. */
fun titleSize(title: String): Double = if (title.length <= 9) 38.0 else maxOf(22.0, (38 * 12.5) / title.length)

object BoardKind {
    const val WALL = "wall"
    const val TIERS = "tiers"
    const val YEAR = "year"
    const val ONE = "one"
}

val BOARDS: List<Pair<String, String>> = listOf(BoardKind.WALL to "Wall", BoardKind.TIERS to "Tiers", BoardKind.YEAR to "Year", BoardKind.ONE to "One book")

/** The Wall and One book always; Tiers with a book rated; Year for a month or a year. */
fun boardsOffered(stars: List<Double>, period: String): List<String> {
    val kinds = arrayListOf(BoardKind.WALL)
    if (stars.any { it > 0 }) kinds += BoardKind.TIERS
    if (period == FinishedPeriod.YEAR || period == FinishedPeriod.MONTH) kinds += BoardKind.YEAR
    kinds += BoardKind.ONE
    return kinds
}
