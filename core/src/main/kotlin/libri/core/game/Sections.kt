package libri.core.game

/*
 * The shelf's sections, a pair of bookends between each two: four of books, and three audio sections that take turns with
 * them (tapes, discs and records, hi-fi). An audio section keeps low, to a band of rows round its home row, where most of
 * its pieces are. The prototype's FAMS.
 */

/**
 * A kind of shelf section: its books' widths, bindings (weighed), spine layouts, the weights it changes, its rest. Then
 * its pieces besides the books (PIECES ids, in the order a stretch weighs them) and, in a book section, the share of
 * stretches that try them. An audio section has a `band` of rows it keeps to and a `home` row in it it is drawn back to,
 * tries its pieces in every stretch, and may have a `pile` of its own (CASES, DISC_PILE) to fill in with where it fits.
 */
class Family(
    val wMin: Int,
    val wMax: Int,
    val shares: List<Pair<String, Double>>,
    val layouts: IntArray,
    val weights: Map<String, Double>,
    val rest: Double,
    val pieces: List<String> = emptyList(),
    val pieceShare: Double = 0.0,
    val band: IntRange? = null,
    val home: Int = 0,
    val pile: String = "",
)

/** The book-like pieces, which stand among the books of all four book sections, in one stretch of two. */
val BOOKISH = listOf("facing", "boxset", "binder", "binders", "catalog", "archive", "bundle")
private const val BOOKISH_SHARE = 0.5

/** The books that fill in an audio section, as the set's (tapes, discs) or the binders' (hi-fi). */
private val SET_SHARES = listOf(Binding.CLOTH to 4.0, Binding.GRAY to 3.5, Binding.LEATHER to 2.5)
private val BINDERS_SHARES = listOf(Binding.CLOTH to 4.0, Binding.GRAY to 3.0, Binding.LEATHER to 3.0)

/** Holes weigh more in an audio section: its tops are wide and easy to run on. */
private val AUDIO_WEIGHTS = mapOf(Next.GAP to 1.4)

/** The first four are the book sections; from AUDIO on, the audio sections. */
const val AUDIO = 4

val FAMILIES: List<Family> = listOf(
    // Old tomes.
    Family(11, 15, listOf(Binding.LEATHER to 4.0, Binding.CLOTH to 3.0, Binding.GRAY to 3.0), intArrayOf(0, 1, 3, 0, 5), mapOf(Next.DROP to 1.5, Next.TALL to 0.5), 1.0, BOOKISH, BOOKISH_SHARE),
    // Paperbacks.
    Family(6, 9, listOf(Binding.CLOTH to 4.5, Binding.GRAY to 3.0, Binding.LEATHER to 2.5), intArrayOf(2, 4, 2, 0), mapOf(Next.UP1 to 1.5, Next.TALL to 1.5), 0.85, BOOKISH, BOOKISH_SHARE),
    // The set.
    Family(8, 10, SET_SHARES, intArrayOf(3, 0, 1, 3), mapOf(Next.GAP to 2.0, Next.GAP_UP to 1.5), 1.0, BOOKISH, BOOKISH_SHARE),
    // Binders.
    Family(11, 14, BINDERS_SHARES, intArrayOf(1, 3, 0, 4, 5), mapOf(Next.TALL to 2.5), 1.0, BOOKISH, BOOKISH_SHARE),
    // Tapes.
    Family(
        8, 10, SET_SHARES, intArrayOf(3, 0, 1, 3), AUDIO_WEIGHTS, 1.0,
        listOf("cassette", "cassetteW", "cassetteB", "video", "tapeplayer", "pocket", "reelbox", "twohigh"), band = 3..8, home = 5, pile = CASES,
    ),
    // Discs and records.
    Family(8, 10, SET_SHARES, intArrayOf(3, 0, 1, 3), AUDIO_WEIGHTS, 1.0, listOf("disccase", "single", "floppy", "crate", "record"), band = 3..8, home = 5, pile = DISC_PILE),
    // Hi-fi.
    Family(
        11, 14, BINDERS_SHARES, intArrayOf(1, 3, 0, 4, 5), AUDIO_WEIGHTS, 1.0,
        listOf("amp", "deck", "tapeplayer", "radio", "smallspk", "speaker", "clothspk", "hifi", "reelrec"), band = 4..10, home = 8,
    ),
)
