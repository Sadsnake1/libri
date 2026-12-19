package libri.core.game

/*
 * The patterns: short runs of moves that read as one shape, offered from 150 points on in place of a single move, more
 * often as the run goes on. Each is offered only where it fits the section's rows, so a pattern never takes an audio
 * section out of its band. The prototype's patterns().
 */

/** The rests after a pattern's moves (s): a stair's and a waterfall's, most others', the islands'; a runway's long flat. */
private const val QUICK = 0.08
private const val BRISK = 0.12
private const val ISLAND = 0.1
private const val RUNWAY = 1.7

/**
 * The patterns that fit row `r` at `score`, each its moves in order, in a section whose lowest and highest rows are `lo`
 * and `hi` (an audio section's band; 3 and 18 in a book section). The runway always fits.
 */
fun patterns(score: Int, r: Int, lo: Int, hi: Int, audio: Boolean): List<List<Deal>> {
    val p = ArrayList<List<Deal>>()
    val steps = if (score >= 900) 4 else 3
    // A stair.
    if (r + steps <= hi) p += List(steps) { Deal(Next.UP1, QUICK) }
    // Three posts: three things sticking up, one after another.
    if (!audio && r in 8..16) p += List(3) { Deal(Next.TALL, BRISK) }
    // A dive.
    if (r >= 11) p += listOf(Deal(Next.DROP, rows = minOf(7, r - 4)))
    // A stair, then a dive.
    if (r + 2 <= hi && r + 2 - lo >= 3) p += listOf(Deal(Next.UP1, QUICK), Deal(Next.UP1, QUICK), Deal(Next.DROP, rows = minOf(6, r + 2 - lo)))
    // A dive, then a stair.
    if (r - lo >= 3 && r - 1 <= hi) p += listOf(Deal(Next.DROP, rows = 3), Deal(Next.UP1, QUICK), Deal(Next.UP1, QUICK))
    // A waterfall: three drops of a row, hands off.
    if (r - lo >= 3) p += List(3) { Deal(Next.DROP, QUICK, 1) }
    // A saw.
    if (r >= lo && r + 1 <= hi) p += listOf(Deal(Next.UP1, BRISK), Deal(Next.DROP, BRISK, 1), Deal(Next.UP1, BRISK), Deal(Next.DROP, BRISK, 1))
    // A hole, a step, a hole.
    if (score >= 300 && r + 1 <= hi) p += listOf(Deal(Next.GAP, BRISK), Deal(Next.UP1, BRISK), Deal(Next.GAP, BRISK))
    // Up over a hole, then down.
    if (score >= 300 && r + 2 <= minOf(hi, 17) && r - lo >= 1) p += listOf(Deal(Next.GAP_UP, BRISK), Deal(Next.DROP, BRISK, 2))
    // Islands: two holes with a short top between them, three from 1500.
    if (score >= 600) p += List(if (score >= 1500) 3 else 2) { Deal(Next.GAP, ISLAND) }
    // A runway: a long flat, then a hole.
    p += listOf(Deal(Next.FLAT, RUNWAY), Deal(Next.GAP))
    return p
}
