package libri.core.game

/*
 * Which piece may stand where, as the prototype's CAT has it: the rows each piece can make (its top, in rows over the
 * shelf), its width there, its variants, the tones it comes in, and how it is drawn.
 */

/** The audio sections' own piles, drawn as long as their place: cassette cases one a row, disc cases two a row. */
const val CASES = "cases"
const val DISC_PILE = "discpile"

/**
 * A kind of piece. `rows`: the rows it can make. `tones`: what it comes in, in the order a pick goes through them.
 * `variants`: how many it has (a look, a size, the pile a cassette stands on), picked evenly. `two`: two things in two
 * tones (two binders, two cassettes one on the other). `w`: its width, the same at every row and variant, or 0 when it
 * varies, and then `wide` gives it. `draw`: its drawing, `row` rows tall.
 */
class Piece(
    val id: String,
    val rows: IntArray,
    val tones: List<String>,
    val w: Int,
    val variants: Int = 1,
    val two: Boolean = false,
    private val wide: ((row: Int, variant: Int) -> Int)? = null,
    val draw: (row: Int, tone: String, variant: Int, tone2: String) -> Art,
) {
    /** Its width at `row` in `variant`. */
    fun width(row: Int, variant: Int): Int = wide?.invoke(row, variant) ?: w
}

private val T3 = listOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER)
private val CLOTH_ONLY = listOf(Binding.CLOTH)
private val LEATHER_ONLY = listOf(Binding.LEATHER)

/** The rows a book-like piece makes, and a cassette's: four rows, or five to eight on a pile of its cases. */
private val TALL = intArrayOf(8, 9, 10, 11, 12)
private val LOW = intArrayOf(4, 5, 6, 7, 8)

/** A boxed set's spines and their width, by its variant. */
private val BOX_SETS = arrayOf(intArrayOf(3, 12), intArrayOf(3, 14), intArrayOf(4, 11), intArrayOf(4, 12))
private val FACING_LOOKS = intArrayOf(0, 4, 2)

private fun tall(row: Int): Double = (row * ROW).toDouble()

val PIECES: Map<String, Piece> = listOf(
    Piece("facing", TALL, T3, 0, variants = 3, wide = { r, _ -> 4 * r }) { r, t, v, _ -> facing(4.0 * r, tall(r), t, FACING_LOOKS[v]) },
    Piece("boxset", TALL, T3, 0, variants = 4, wide = { _, v -> BOX_SETS[v][0] * BOX_SETS[v][1] + 2 }) { r, t, v, _ ->
        boxSet(BOX_SETS[v][0], BOX_SETS[v][1].toDouble(), tall(r), t)
    },
    Piece("binder", TALL, T3, 14) { r, t, _, _ -> binder(14.0, tall(r), t) },
    Piece("binders", TALL, T3, 28, two = true) { r, t, _, t2 -> twoBinders(tall(r), t, t2) },
    Piece("catalog", intArrayOf(8), CLOTH_ONLY, 48) { _, _, _, _ -> cardCatalog() },
    Piece("archive", intArrayOf(6), T3, 32) { _, t, _, _ -> archiveBox(t) },
    Piece("bundle", intArrayOf(3), CLOTH_ONLY, 0, variants = 3, wide = { _, v -> 36 + 4 * v }) { _, _, v, _ -> paperBundle(36.0 + 4 * v) },
    Piece("cassette", LOW, T3, 38, variants = 6) { r, t, v, _ -> onCases(cassette(t, 0), r, v) },
    Piece("cassetteW", LOW, T3, 38, variants = 6) { r, t, v, _ -> onCases(cassette(t, 1), r, v) },
    Piece("cassetteB", LOW, T3, 38, variants = 6) { r, t, v, _ -> onCases(cassette(t, 2), r, v) },
    Piece("video", intArrayOf(4), listOf(Binding.LEATHER, Binding.GRAY), 44) { _, t, _, _ -> videoTape(t) },
    Piece("tapeplayer", intArrayOf(5), CLOTH_ONLY, 66) { _, _, _, _ -> tapePlayer() },
    Piece("pocket", intArrayOf(7), listOf(Binding.CLOTH, Binding.GRAY), 30) { _, t, _, _ -> pocketPlayer(t) },
    Piece("reelbox", intArrayOf(7), T3, 42) { _, t, _, _ -> reelBox(t) },
    Piece("twohigh", intArrayOf(8), T3, 38, two = true) { _, t, _, t2 -> twoHigh(t, t2) },
    Piece("disccase", intArrayOf(5), T3, 34) { _, t, _, _ -> discCase(t) },
    Piece("single", intArrayOf(5), T3, 30) { _, t, _, _ -> single(t) },
    Piece("floppy", intArrayOf(5), T3, 30) { _, t, _, _ -> floppy(t) },
    Piece("crate", intArrayOf(6), CLOTH_ONLY, 54) { _, _, _, _ -> recordCrate() },
    Piece("record", intArrayOf(7, 8), T3, 0, wide = { r, _ -> r * ROW }) { r, t, _, _ -> record(tall(r), t) },
    Piece("amp", intArrayOf(4), listOf(Binding.LEATHER, Binding.CLOTH), 66) { _, t, _, _ -> amplifier(t) },
    Piece("deck", intArrayOf(4), CLOTH_ONLY, 66) { _, _, _, _ -> tapeDeck() },
    Piece("radio", intArrayOf(6), CLOTH_ONLY, 54) { _, _, _, _ -> radio() },
    Piece("smallspk", intArrayOf(6), T3, 24) { _, t, _, _ -> smallSpeaker(t) },
    Piece("speaker", intArrayOf(7, 8, 9, 10), T3, 24) { r, t, _, _ -> speaker(tall(r), t) },
    Piece("clothspk", intArrayOf(7, 8, 9, 10), LEATHER_ONLY, 30) { r, _, _, _ -> clothSpeaker(tall(r)) },
    Piece("hifi", intArrayOf(8), LEATHER_ONLY, 66) { _, _, _, _ -> hifiStack() },
    Piece("reelrec", intArrayOf(10), CLOTH_ONLY, 48) { _, _, _, _ -> reelRecorder() },
).associateBy { it.id }

/** A piece's drawing, `w` wide and `row` rows tall: the audio sections' own piles at their length, the others by PIECES. */
fun pieceArt(id: String, w: Double, row: Int, tone: String, variant: Int, tone2: String): Art = when (id) {
    CASES -> casePile(w, row, variant)
    DISC_PILE -> discPile(w, row * 2, variant)
    else -> PIECES.getValue(id).draw(row, tone, variant, tone2)
}
