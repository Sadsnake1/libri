package libri.core.game

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * What stands on a stretch of the shelf: a section's pieces where they fit, its own piles, and books to fill in, by the
 * prototype's fill, chooseSet, filler and books. Nothing is stretched or squeezed: every piece keeps its drawn width.
 */

/** An audio section may lengthen a stretch this much, to end it on a whole piece. */
const val GROW = 24

/** Picks a standing book's layout may take to differ from its neighbor's. */
private const val LAYOUT_TRIES = 6

/** Two binders: the right one's tone is the latest the tone rule has seen. */
private const val BINDERS = "binders"

/** A piece's tones, each as likely: its shares for the tone rule. */
private fun even(tones: List<String>): List<Pair<String, Double>> = tones.map { it to 1.0 }

/** A binder sticks up as well as a book: 14 wide, in any of the three tones, picked evenly. */
private const val BINDER = "binder"
private const val BINDER_W = 14.0
private val EVEN_TONES = even(listOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER))

/** What sticks up in an audio section: one of its pieces no wider than this; a pile of its cases, of its disc cases. */
private const val UP_WIDEST = 44
private const val UP_CASES_W = 36.0
private const val UP_DISCS_W = 32.0

/** A pile of books lying flat that sticks up, below row 8. */
private const val UP_PILE_W = 34.0

/** A stretch of books lying flat is this long a pile, near enough: so a pile is 40 to 80 long where the stretch allows. */
private const val PILE_EACH = 54

/** A piece weighed for a stretch: its id, the variant rolled for it, and its width there. */
private class Choice(val id: String, val variant: Int, val w: Int)

/**
 * The shelf as it is dealt, stretch by stretch, onto `books`. The rolls are the dealer's, taken in the prototype's order,
 * so one seed deals one shelf. `bind1` and `bind2`: the last two tones dealt, the latest first ("" after a pile of mixed
 * tones). `lastLayout`: the layout picked for the last standing book (-1: none yet), so the next is another. `recent`:
 * the pieces of the stretch before, left out of the next while anything else is left.
 */
class Shelf(
    val books: ArrayList<Book>,
    private val rolls: Rolls,
    var bind1: String,
    var bind2: String,
    var lastLayout: Int,
    var recent: List<String>,
) {
    /**
     * A stretch `length` long on `row`, from `x0`, filled in section `f`'s way; its length after, which only an audio
     * section may have made longer, by GROW at most, to end on a whole piece. A book section tries its pieces in its
     * share of stretches; whatever is not a piece is the section's pile or books.
     */
    fun fill(x0: Double, length: Int, row: Int, f: Family): Int {
        var set: List<Choice>? = null
        if (f.band != null || rolls.next() < f.pieceShare) {
            set = chooseSet(f, row, length, true)
            if (set == null && f.band != null) set = chooseSet(f, row, length, false)
        }
        if (set == null) {
            filler(x0, length.toDouble(), row, f)
            recent = emptyList()
            return length
        }
        val total = set.sumOf { it.w }
        // The pieces in a shuffled order, the slack (null) as one block at a random place among them.
        val parts = ArrayList<Choice?>(set)
        for (i in parts.size - 1 downTo 1) {
            val j = floor(rolls.next() * (i + 1)).toInt()
            val swap = parts[i]
            parts[i] = parts[j]
            parts[j] = swap
        }
        if (total < length) parts.add(floor(rolls.next() * (parts.size + 1)).toInt(), null)
        var x = x0
        val used = ArrayList<String>()
        for (p in parts) {
            if (p == null) {
                filler(x, (length - total).toDouble(), row, f)
                x += length - total
                continue
            }
            val piece = PIECES.getValue(p.id)
            var tone = pickTone(even(piece.tones))
            if (tone.isEmpty()) {
                // Its only tone would break the tone rule: books stand in for it where they can.
                if (p.w >= (if (row >= 8) 8 else 24)) {
                    plainBooks(x, p.w.toDouble(), row, f)
                    x += p.w
                    continue
                }
                tone = piece.tones[0]
                took(tone)
            }
            var tone2 = ""
            if (piece.two) {
                val others = piece.tones.filter { it != tone }
                tone2 = others[floor(rolls.next() * others.size).toInt()]
                if (p.id == BINDERS) took(tone2)
            }
            books += Book(x, p.w.toDouble(), row * ROW, BookKind.PIECE, p.variant, 0, tone, p.id, tone2)
            used += p.id
            x += p.w
        }
        recent = used
        return maxOf(length, total)
    }

    /**
     * Up to three different pieces of section `f` that make `row`, with a variant each (the stretch before's left out
     * when `soft`). An audio section first takes a set that ends the stretch on a whole piece, the stretch growing by GROW
     * at most; otherwise a set must leave nothing, or enough for the slack to be filled (8 on rows 8 and up, 24 below),
     * and an audio section takes one of those with the most pieces. A book section takes one piece, or two on a stretch
     * of 96 or more four times in ten. Null: none fits.
     */
    private fun chooseSet(f: Family, row: Int, length: Int, soft: Boolean): List<Choice>? {
        val pool = ArrayList<Choice>()
        for (id in f.pieces) {
            val piece = PIECES.getValue(id)
            if (row !in piece.rows || (soft && id in recent)) continue
            val variant = floor(rolls.next() * piece.variants).toInt()
            pool += Choice(id, variant, piece.width(row, variant))
        }
        val audio = f.band != null
        val least = if (row >= 8) 8 else 24
        val most = if (audio) 3 else if (length >= 96 && rolls.next() < .4) 2 else 1
        val whole = ArrayList<List<Choice>>()
        val slack = ArrayList<List<Choice>>()
        fun weigh(set: List<Choice>) {
            val total = set.sumOf { it.w }
            if (audio && total >= length && total <= length + GROW) whole += set
            else if (total == length || total <= length - least) slack += set
        }
        for (i in pool.indices) {
            weigh(listOf(pool[i]))
            if (most < 2) continue
            for (j in i + 1 until pool.size) {
                weigh(listOf(pool[i], pool[j]))
                if (most < 3) continue
                for (k in j + 1 until pool.size) weigh(listOf(pool[i], pool[j], pool[k]))
            }
        }
        if (whole.isNotEmpty()) return whole[floor(rolls.next() * whole.size).toInt()]
        if (slack.isEmpty()) return null
        val sets = if (audio) slack.maxOf { it.size }.let { big -> slack.filter { it.size == big } } else slack
        return sets[floor(rolls.next() * sets.size).toInt()]
    }

    /** What takes up the slack: the section's own pile where it fits (several side by side on a wide slack), else books. */
    private fun filler(x0: Double, length: Double, row: Int, f: Family) {
        val cases = f.pile == CASES && row in 3..8
        val discs = f.pile == DISC_PILE && row in 3..5
        val n = ceil(length / (if (cases) 50 else 40)).toInt()
        val w = length / n
        if ((cases && w >= 34) || (discs && w >= 28)) {
            for (i in 0 until n) {
                val a = Math.round(x0 + i * w).toDouble()
                val b = Math.round(x0 + (i + 1) * w).toDouble()
                books += Book(a, b - a, row * ROW, BookKind.PIECE, floor(rolls.next() * 8).toInt(), 0, "", if (cases) CASES else DISC_PILE)
            }
            mixed()
            return
        }
        plainBooks(x0, length, row, f)
    }

    /** Books for a width: piles of books lying flat on rows 3 to 7, standing books of section `f` from row 8 up. */
    private fun plainBooks(x0: Double, length: Double, row: Int, f: Family) {
        val height = row * ROW
        if (row < 8) {
            val piles = maxOf(1, (length / PILE_EACH).roundToInt())
            val each = length / piles
            val variety = floor(rolls.next() * 12).toInt()
            for (i in 0 until piles) {
                val a = Math.round(x0 + i * each).toDouble()
                val b = Math.round(x0 + (i + 1) * each).toDouble()
                books += Book(a, b - a, height, BookKind.PILE, 0, variety + i * 5)
            }
            mixed()
            return
        }
        var x = x0
        val end = x0 + length
        while (x < end) {
            var w = (f.wMin + floor(rolls.next() * (f.wMax - f.wMin + 1))).toDouble()
            val left = end - x
            if (left < w + 6) w = if (left > 16) floor(left / 2) else left
            books += spine(x, w, height, f)
            x += w
        }
    }

    /**
     * What sticks up `height` over the shelf at `x`, one or two rows over a stretch. In an audio section one of its own
     * pieces where one fits ([ownTall]). Else, from row 8 up, a binder three times in ten and a standing book otherwise;
     * below, a pile of books lying flat.
     */
    fun tall(x: Double, height: Int, f: Family): Book {
        if (f.band != null) ownTall(x, height / ROW, f)?.let { return it }
        if (height >= 48 && rolls.next() < 0.3) {
            val tone = pickTone(EVEN_TONES)
            if (tone.isNotEmpty()) return Book(x, BINDER_W, height, BookKind.PIECE, 0, 0, tone, BINDER)
        }
        if (height >= 48) return spine(x, (f.wMin + floor(rolls.next() * 3)), height, f)
        val variety = floor(rolls.next() * 12).toInt()
        mixed()
        return Book(x, UP_PILE_W, height, BookKind.PILE, 0, variety)
    }

    /**
     * What sticks up on `row` in an audio section: one of its pieces that makes the row, is one width and UP_WIDEST at most
     * and is not two things, in a tone the rule allows; else a pile of its cases, or of its disc cases, where they reach;
     * null when it has none of these.
     */
    private fun ownTall(x: Double, row: Int, f: Family): Book? {
        val fits = f.pieces.filter { id -> PIECES.getValue(id).let { row in it.rows && it.w in 1..UP_WIDEST && !it.two } }
        if (fits.isNotEmpty()) {
            val piece = PIECES.getValue(fits[floor(rolls.next() * fits.size).toInt()])
            val tone = pickTone(even(piece.tones))
            if (tone.isNotEmpty()) return Book(x, piece.w.toDouble(), row * ROW, BookKind.PIECE, 0, 0, tone, piece.id)
        }
        if (f.pile == CASES && row <= 8) {
            mixed()
            return Book(x, UP_CASES_W, row * ROW, BookKind.PIECE, floor(rolls.next() * 6).toInt(), 0, "", CASES)
        }
        if (f.pile == DISC_PILE && row <= 5) {
            mixed()
            return Book(x, UP_DISCS_W, row * ROW, BookKind.PIECE, floor(rolls.next() * 8).toInt(), 0, "", DISC_PILE)
        }
        return null
    }

    /**
     * A standing book: its layout (never the last one's, so title panels do not join into one dark belt), its binding by
     * the tone rule, then the height of a jacket band. The rolls in that order, so a seed deals the same run.
     */
    private fun spine(x: Double, w: Double, height: Int, f: Family): Book {
        var layout = rolls.pick(f.layouts)
        var tries = 0
        while (layout == lastLayout && tries++ < LAYOUT_TRIES) layout = rolls.pick(f.layouts)
        // Still the last one after its tries: the family's first other layout, with no roll more.
        if (layout == lastLayout) layout = f.layouts.first { it != lastLayout }
        lastLayout = layout
        val binding = pickTone(f.shares)
        val band = floor(rolls.next() * 3).toInt()
        return Book(x, w, height, BookKind.SPINE, layout, band, binding)
    }

    /**
     * The next tone, by `shares` (a section's for a book, even for a piece), but never two leather things side by side
     * and never three of one tone in a row, so no stretch goes all dark, all gray or all white. Across platforms, what
     * sticks up included; a pile of mixed tones clears the memory ([mixed]). "" when the rule leaves none: no roll, the
     * memory as it was.
     */
    private fun pickTone(shares: List<Pair<String, Double>>): String {
        val a = bind1
        val b = bind2
        fun barred(kind: String) = kind == a && (kind == Binding.LEATHER || a == b)
        if (shares.all { barred(it.first) }) return ""
        var total = 0.0
        for ((kind, share) in shares) if (!barred(kind)) total += share
        var left = rolls.next() * total
        var chosen = ""
        for ((kind, share) in shares) {
            if (barred(kind)) continue
            if (chosen.isEmpty()) chosen = kind
            left -= share
            if (left < 0) { chosen = kind; break }
        }
        took(chosen)
        return chosen
    }

    /** `tone` was dealt, outside the rule's pick or by it. */
    private fun took(tone: String) {
        bind2 = bind1
        bind1 = tone
    }

    /** A pile of mixed tones was dealt: what comes next may take any tone. */
    private fun mixed() = took("")
}
