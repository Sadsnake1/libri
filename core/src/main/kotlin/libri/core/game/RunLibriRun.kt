package libri.core.game

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Run Libri Run: Libri runs along the tops of really big books, and every jump is the same, so it is all timing. A taller
 * book or a hole ahead is jumped; a lower book is dropped onto with no tap. Running into a book's side ends the run.
 * Pure rules: the screen calls `tap` and `step` (seconds since the last frame) and paints the result. Lengths are field
 * units (one drawn pixel); heights are above the shelf's top, up positive. The numbers are the prototype's.
 */

/** The field's height, and the shelf's top from the field's top. */
const val FIELD_H = 160
const val GROUND = 146

/** The shelf the books stand on: an ink bar this thick, under GROUND. */
const val SHELF = 2.5

/**
 * How much of the field shows, up from the shelf's foot: the highest top (row 18), a jump and Libri over it, and some
 * room, so the books are seen from a little way off. The view is fitted to this, the shelf on the cover's foot.
 */
const val SHOWN_H = 160

/** Libri: its picture's left edge on the field, and its body inside the picture (the arms do not count). */
object LIBRI {
    const val x = 20
    const val bodyX = 2
    const val w = 6
    const val h = 9
}

/** How high the feet get over where they left, and how long a jump to the same height lasts (seconds). */
const val JUMP_HEIGHT = 17
const val JUMP_TIME = 0.56

/** The jump's speed up as it leaves, and the pull down, in units a second (a second squared): the arc above. */
const val JUMP_V0 = 4.0 * JUMP_HEIGHT / JUMP_TIME
const val GRAVITY = 8.0 * JUMP_HEIGHT / (JUMP_TIME * JUMP_TIME)

/**
 * Units a second: at the start, at RAMP points, and the most, reached at 4500. To RAMP each point adds SPEED_PER_POINT; after
 * it the speed creeps on, SPEED_PER_POINT_LATE a point.
 */
const val SPEED_START = 72
const val SPEED_RAMP = 132
const val SPEED_MAX = 144
const val RAMP = 1500
private const val SPEED_PER_POINT = 0.04
private const val SPEED_PER_POINT_LATE = 0.004

const val UNITS_PER_POINT = 4

/** A tap this long before landing jumps on landing. */
const val TAP_BUFFER = 0.12

/** After a hit Libri holds still FALL_HOLD s, hops up FALL_RISE units in FALL_UP s, then falls ever faster. */
const val FALL_HOLD = 0.3
private const val FALL_RISE = 10
private const val FALL_UP = 0.24

/** How long the fall plays before the end panel shows (the result comes sooner: one more go). */
const val HIT_FREEZE = 0.7

/**
 * After a hit, taps wait this long, so a tap meant as a jump does not start the next run at once. Shorter than HIT_FREEZE:
 * an eager tap starts the next run before the result shows.
 */
const val OVER_PAUSE = 0.3

/** Libri's body is taken in by this much on each side: a near miss is a miss. */
private const val PAD = 1.0

/** The padded body's left and right from the picture's left edge: what stands on a top and what runs into one. */
const val BODY_LEFT = LIBRI.bodyX + PAD
const val BODY_RIGHT = LIBRI.bodyX + LIBRI.w - PAD

/** The fixed tick (seconds), whatever the frames. */
private const val TICK = 1.0 / 120

/** The most one step moves the game on (seconds): a long gap must not carry Libri through a book. */
private const val MAX_STEP = 0.05

/** A row of the way, in units; tops stand from ROW_LOW to ROW_HIGH rows over the shelf. A run starts on START_ROW. */
const val ROW = 6
const val ROW_LOW = 3
const val ROW_HIGH = 18
const val START_ROW = 8

/** Points between shelf sections, each ended by a pair of bookends and in a family of its own. */
const val SECTION = 250

/** The way is dealt this far past the field's right edge, and what is this far behind Libri is dropped. */
private const val DEAL_AHEAD = 120
private const val KEEP_BEHIND = 60

/** The first platform of a run is this much longer: room to settle, and RUN_IN more of clear shelf ahead of Libri. */
private const val FIRST_ROOM = 60
const val RUN_IN = 120

/** Holes come from this score on, things that stick up from STICK_UP_FROM. */
const val HOLES_FROM = 40
const val STICK_UP_FROM = 60

/** A top this little over the feet is stepped onto; one more than HIT_OVER over them is run into. */
private const val STEP_UP = 2.5
private const val HIT_OVER = 0.5

/** A landing is taken when the feet were no more than this below the top the tick before. */
private const val LAND_BELOW = 1.0

/** A drop of this much or more ends in dust; of BIG_DROP or more in wider dust. */
const val DUST_DROP = 3.0
const val BIG_DROP = 24.0

/** Fallen this far below the shelf's top, the run is over. */
private const val FELL = -30.0

/** Every rest is this share of what the roll gives. */
private const val REST_SHARE = 0.7

/** A top with no height: a hole between books. */
const val HOLE = -1

/** A stretch of the way: from x0 to x1 (field units along the run), its top `height` units over the shelf, or a HOLE. */
data class Top(val x0: Double, val x1: Double, val height: Int)

/**
 * What the dealer puts after a platform; a pattern queues its moves with their own rest (s), a drop its rows. FLAT is
 * nothing: the platform and no more, so the next one carries on at its height.
 */
object Next {
    const val UP1 = "up1"
    const val UP2 = "up2"
    const val DROP = "drop"
    const val GAP = "gap"
    const val GAP_UP = "gapUp"
    const val TALL = "tall"
    const val SECTION_END = "sectionEnd"
    const val FLAT = "flat"
}

data class Deal(val kind: String, val rest: Double = -1.0, val rows: Int = 0)

/** The way: its tops and books, and the dealer's place in it. Kept as dealt; a new one is made only when it changes. */
data class Way(
    val tops: List<Top>,
    val books: List<Book>,
    /** Where the dealing has got to, in units along the run. */
    val dealtTo: Double,
    /** The row the way is on at dealtTo, and how long (s) the last thing dealt can keep Libri in the air past its edge. */
    val row: Int,
    val land: Double,
    val first: Boolean,
    /** An index into FAMILIES, and the score at which the next section begins. */
    val family: Int,
    val nextSection: Int,
    val queue: List<Deal>,
    /** The layout picked for the last standing book dealt (-1: none yet), so the next is another. */
    val lastLayout: Int,
    /** The last two tones dealt, the latest first ("" after a pile of mixed tones). */
    val bind1: String,
    val bind2: String,
    val seed: Int,
    /** The pieces of the last stretch dealt, which the next leaves out while it can. */
    val recent: List<String>,
    /** The last audio section (an index into FAMILIES; -1: none yet), which the next audio section is not. */
    val lastAudio: Int,
)

object GamePhase {
    const val READY = "ready"
    const val RUNNING = "running"
    const val OVER = "over"
}

data class Game(
    /** A GamePhase. */
    val phase: String,
    /** Seconds in this phase. */
    val since: Double,
    /** Seconds the game has been open, for idle motion (a blink). */
    val clock: Double,
    /** How wide the field shows. */
    val fieldW: Int,
    /** Units run: the score's count. */
    val distance: Double,
    /** Libri's picture's left edge along the run. */
    val x: Double,
    /** The feet over the shelf's top. */
    val feet: Double,
    val grounded: Boolean,
    /** Seconds since the feet left a top (rising or dropping), the height they left from, and the speed up they left with. */
    val air: Double,
    val airFrom: Double,
    val airSpeed: Double,
    /** Whether the air is a jump's (a tap's), not a drop off an edge. */
    val jumping: Boolean,
    /** The highest the feet got since they left. */
    val peak: Double,
    /** Seconds since the last landing from DUST_DROP or more, and whether it was from BIG_DROP. */
    val landed: Double,
    val bigDrop: Boolean,
    /** Seconds a kept tap still counts. */
    val buffered: Double,
    val best: Int,
    val newBest: Boolean,
    val way: Way,
)

private const val LONG_AGO = 99.0

/** `seed` is taken as an unsigned 32-bit number; 0 reads as 1. The way is dealt at once, in a book section the seed picks. */
fun newGame(best: Int = 0, fieldW: Int = FIELD_H, seed: Int = 1): Game {
    val rolls = Rolls(if (seed == 0) 1 else seed)
    val family = floor(rolls.next() * AUDIO).toInt()
    val way = Way(
        tops = emptyList(), books = emptyList(), dealtTo = -KEEP_BEHIND.toDouble(), row = START_ROW, land = 0.0, first = true,
        family = family, nextSection = SECTION, queue = listOf(Deal(Next.UP1)), lastLayout = -1, bind1 = "", bind2 = "", seed = rolls.seed,
        recent = emptyList(), lastAudio = -1,
    )
    val game = Game(
        phase = GamePhase.READY, since = 0.0, clock = 0.0, fieldW = fieldW, distance = 0.0, x = 0.0,
        feet = (START_ROW * ROW).toDouble(), grounded = true, air = 0.0, airFrom = 0.0, airSpeed = 0.0, jumping = false,
        peak = 0.0, landed = LONG_AGO, bigDrop = false, buffered = 0.0, best = maxOf(0, best), newBest = false, way = way,
    )
    return game.copy(way = deal(way, fieldW + DEAL_AHEAD.toDouble(), 0))
}

fun scoreOf(game: Game): Int = floor(game.distance / UNITS_PER_POINT).toInt()

fun speedAt(score: Int): Double =
    if (score <= RAMP) minOf(SPEED_RAMP.toDouble(), SPEED_START + SPEED_PER_POINT * score)
    else minOf(SPEED_MAX.toDouble(), SPEED_RAMP + SPEED_PER_POINT_LATE * (score - RAMP))

/** How far Libri has dropped (units, up is negative) `since` seconds after a hit. */
fun fallAt(since: Double): Double {
    val t = since - FALL_HOLD
    if (t <= 0) return 0.0
    val up = (2 * FALL_RISE) / FALL_UP
    val pull = up / FALL_UP
    return -(up * t - (pull * t * t) / 2)
}

/** How far over where they left the feet are, `t` seconds after leaving with speed `v0` up. */
fun arcAt(t: Double, v0: Double): Double = v0 * t - GRAVITY * t * t / 2

/** Seconds in the air past an edge, dropping `rows` rows off it after a jump: what keeps a drop's platform possible. */
fun airOff(rows: Int): Double = JUMP_TIME / 2 + sqrt(2 * (JUMP_HEIGHT + ROW * rows) / GRAVITY)

object LibriFrame {
    const val STAND = "stand"
    const val RUN1 = "run1"
    const val RUN2 = "run2"
    const val JUMP = "jump"
    const val HIT = "hit"
}

/** A LibriFrame: JUMP in the air, rising or dropping. */
fun frameOf(game: Game): String {
    if (game.phase == GamePhase.OVER) return LibriFrame.HIT
    if (game.phase == GamePhase.READY) return LibriFrame.STAND
    if (!game.grounded) return LibriFrame.JUMP
    return if (floor(game.distance / 6).toInt() % 2 == 0) LibriFrame.RUN1 else LibriFrame.RUN2
}

/** Seeded mulberry32, as a chain of rolls: the same seed deals the same run, so tests can replay one. */
class Rolls(var seed: Int) {
    /** A roll from 0 to 1, moving the seed on. */
    fun next(): Double {
        val next = seed + 0x6d2b79f5
        var t = next
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        seed = next
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }

    fun pick(from: IntArray): Int = from[floor(next() * from.size).toInt()]
}

/**
 * How many rows an ordinary drop falls from `row`, in a section whose lowest row is `lo`: 1 to 4, never past `lo`; from
 * row 10 up, four times in ten, a long one of 4 to 6 (7 at most, never past `lo`). A drop needs no tap, and the platform
 * after it is as long as its height keeps Libri in the air ([airOff]).
 */
fun dropRows(row: Int, lo: Int, rolls: Rolls): Int =
    if (row >= 10 && rolls.next() < 0.4) minOf(7, row - lo, 4 + floor(rolls.next() * 3).toInt())
    else 1 + floor(rolls.next() * minOf(4, row - lo)).toInt()

/** The way dealt on to `upto`, at `score`; the same way when it already reaches there. */
fun deal(way: Way, upto: Double, score: Int): Way {
    if (way.dealtTo >= upto) return way
    return Dealer(way).run(upto, score)
}

/** The dealing, on a copy of the way's lists: one platform at a time, then what follows it. */
private class Dealer(way: Way) {
    val tops = ArrayList(way.tops)
    var at = way.dealtTo
    var row = way.row
    var land = way.land
    var first = way.first
    var family = way.family
    var nextSection = way.nextSection
    val queue = ArrayList(way.queue)
    var lastAudio = way.lastAudio
    val rolls = Rolls(way.seed)
    val shelf = Shelf(ArrayList(way.books), rolls, way.bind1, way.bind2, way.lastLayout, way.recent)
    val books = shelf.books

    fun run(upto: Double, score: Int): Way {
        val speed = speedAt(score)
        val ease = minOf(1.0, score / 800.0)
        val late = minOf(1.0, maxOf(0.0, (score - 1200) / 1800.0))
        while (at < upto) {
            val f = FAMILIES[family]
            // The section's lowest and highest rows: an audio section's band, the whole shelf in a book section.
            val lo = f.band?.first ?: ROW_LOW
            val hi = f.band?.last ?: ROW_HIGH
            val next = chooseNext(score)
            val rest = if (next.rest >= 0) next.rest
                else (0.35 - 0.1 * ease + rolls.next() * (0.6 - 0.3 * ease)) * REST_SHARE * f.rest * (1 - 0.35 * late)
            var length = (speed * (land + rest) + (if (first) FIRST_ROOM + RUN_IN else 0)).roundToInt()
            first = false
            // The stretch filled first: an audio section may make it longer, to end on a whole piece.
            if (next.kind == Next.SECTION_END) {
                length = shelf.fill(at, maxOf(length, 24) - 2, row, f) + 2
                books += bookend(at + length - 2, row * ROW, 1)
            } else length = shelf.fill(at, length, row, f)
            flat(at, length.toDouble(), row)
            at += length
            when (next.kind) {
                Next.UP1 -> { row += 1; land = 0.45 }
                Next.UP2 -> { row += 2; land = 0.30 }
                Next.FLAT -> land = 0.0
                Next.DROP -> {
                    val rows = if (next.rows > 0) next.rows else dropRows(row, lo, rolls)
                    row -= rows
                    land = airOff(rows)
                }
                Next.TALL -> {
                    val two = score >= 300 && rolls.next() < (if (score >= 900) 0.5 else 0.3) && row <= ROW_HIGH - 3
                    val height = (row + if (two) 2 else 1) * ROW
                    val tall = shelf.tall(at, height, f)
                    tops += Top(at, at + tall.w, height)
                    books += tall
                    at += tall.w
                    land = 0.5
                }
                Next.SECTION_END -> {
                    tops += Top(at, at + 12, HOLE)
                    at += 12
                    land = 0.45
                    // Books and audio take turns; the audio sections go round with none twice running.
                    if (f.band != null) family = floor(rolls.next() * AUDIO).toInt()
                    else {
                        var audio: Int
                        do audio = AUDIO + floor(rolls.next() * (FAMILIES.size - AUDIO)).toInt() while (audio == lastAudio)
                        lastAudio = audio
                        family = audio
                    }
                    nextSection += SECTION
                    shelf.recent = emptyList()
                    books += bookend(at, row * ROW, -1)
                    flat(at, 2.0, row)
                    at += 2
                }
                else -> {
                    val r = rolls.next()
                    val gap = when {
                        score >= 2400 && r < 0.3 -> (speed * 0.34).roundToInt()
                        score >= 1500 && r < 0.5 -> (speed * 0.28).roundToInt()
                        score >= 900 && r < 0.55 -> 24
                        score >= 300 && r < 0.6 -> 18
                        else -> 12
                    }
                    tops += Top(at, at + gap, HOLE)
                    at += gap
                    land = 0.45
                    if (next.kind == Next.GAP_UP) row += if (score >= 1500 && gap <= 18 && row <= hi - 2 && rolls.next() < 0.35) 2 else 1
                }
            }
        }
        return Way(
            tops, books, at, row, land, first, family, nextSection, queue.toList(), shelf.lastLayout, shelf.bind1, shelf.bind2,
            rolls.seed, shelf.recent, lastAudio,
        )
    }

    /** What follows this platform: the next move of a pattern, a section's end, a pattern's first, or a weighted pick. */
    private fun chooseNext(score: Int): Deal {
        if (queue.isNotEmpty()) return queue.removeAt(0)
        if (score >= nextSection) return Deal(Next.SECTION_END)
        val r = row
        val f = FAMILIES[family]
        val band = f.band
        val lo = band?.first ?: ROW_LOW
        val hi = band?.last ?: ROW_HIGH
        // An audio section starts by coming down to its home row, seven rows at most at a time.
        if (band != null && r > hi) return Deal(Next.DROP, rows = minOf(7, r - f.home))
        // A pattern in place of one move, more often as the run goes on: one of those that fit the row, picked evenly.
        if (score >= 150 && rolls.next() < 0.22 + 0.2 * minOf(1.0, score / 1500.0)) {
            val fit = patterns(score, r, lo, hi, band != null)
            val moves = fit[floor(rolls.next() * fit.size).toInt()]
            queue.clear()
            queue.addAll(moves.drop(1))
            return moves[0]
        }
        val kinds = ArrayList<String>(6)
        val shares = ArrayList<Double>(6)
        fun add(kind: String, weight: Double) {
            var share = weight * (f.weights[kind] ?: 1.0)
            // An audio section is drawn back to its home row, where most of its pieces are.
            val up = kind == Next.UP1 || kind == Next.UP2 || kind == Next.GAP_UP
            if (f.home > 0 && r > f.home) share *= if (up) 0.35 else if (kind == Next.DROP) 2.5 else 1.0
            if (f.home > 0 && r < f.home) share *= if (up) 1.6 else if (kind == Next.DROP) 0.5 else 1.0
            kinds += kind
            shares += share
        }
        // Room over the row to rise into, and under it to drop to: never past the section's rows.
        if (r <= hi - 1) add(Next.UP1, 4.0)
        if (r <= hi - 2 && score >= 300) add(Next.UP2, if (score >= 1200) 2.0 else 1.0)
        if (r >= maxOf(5, lo + 1)) add(Next.DROP, if (r < 15) 3.0 else 6.0)
        if (score >= HOLES_FROM) add(Next.GAP, if (score >= 900) 3.0 else 2.0)
        if (score >= 150 && r <= hi - 1) add(Next.GAP_UP, if (score >= 900) 2.0 else 1.0)
        if (score >= STICK_UP_FROM && r >= (if (band != null) lo else 8) && r <= minOf(16, hi)) add(Next.TALL, 2.0)
        var left = rolls.next() * shares.sum()
        for (i in kinds.indices) {
            left -= shares[i]
            if (left < 0) return Deal(kinds[i])
        }
        return Deal(kinds[0])
    }

    private fun flat(x: Double, length: Double, row: Int) {
        tops += Top(x, x + length, row * ROW)
    }
}

private fun bookend(x: Double, height: Int, dir: Int): Book = Book(x, 2.0, height, BookKind.END, 0, dir)

/** The highest top under the span from `a` to `b`; holes do not count, and none at all is far below. */
fun topUnder(way: Way, a: Double, b: Double): Double {
    var best = NO_TOP
    val tops = way.tops
    for (i in tops.indices) {
        val t = tops[i]
        if (t.height != HOLE && t.x1 > a && t.x0 < b && t.height > best) best = t.height.toDouble()
    }
    return best
}

/** Under no top at all. */
const val NO_TOP = -1e9

/** Whether a top under Libri's padded body stands more than HIT_OVER over his feet: he has run into a book. */
fun hits(game: Game): Boolean = topUnder(game.way, game.x + BODY_LEFT, game.x + BODY_RIGHT) - HIT_OVER > game.feet

/** The run begun. */
private fun started(game: Game): Game = game.copy(phase = GamePhase.RUNNING, since = 0.0)

private fun jumped(game: Game): Game =
    game.copy(grounded = false, air = 0.0, airFrom = game.feet, airSpeed = JUMP_V0, jumping = true, peak = game.feet, buffered = 0.0)

/** A tap: starts the run, jumps (or is kept for the landing), or, after a hit, starts the next run. */
fun tap(game: Game): Game {
    if (game.phase == GamePhase.READY) return started(game)
    if (game.phase == GamePhase.OVER) {
        if (game.since < OVER_PAUSE) return game
        return started(newGame(game.best, game.fieldW, game.way.seed).copy(clock = game.clock))
    }
    return if (game.grounded) jumped(game) else game.copy(buffered = TAP_BUFFER)
}

/** The jump key still held: he jumps again as he lands. It begins no run. */
fun hold(game: Game): Game = if (game.phase == GamePhase.RUNNING) tap(game) else game

/** The running game `dt` seconds later (TICK at most): move on, find the top, fall or fly or land, check, deal. */
private fun tick(game: Game, dt: Double): Game {
    val run = speedAt(scoreOf(game)) * dt
    var g = game.copy(
        since = game.since + dt, clock = game.clock + dt, distance = game.distance + run, x = game.x + run,
        landed = game.landed + dt, buffered = maxOf(0.0, game.buffered - dt),
    )
    val top = topUnder(g.way, g.x + BODY_LEFT, g.x + BODY_RIGHT)
    if (g.grounded) {
        // A pixel or two of step: the feet follow. A lower top: off the edge, from rest.
        if (top > g.feet && top - g.feet <= STEP_UP) g = g.copy(feet = top)
        else if (top < g.feet - 1e-6) g = g.copy(grounded = false, air = 0.0, airFrom = g.feet, airSpeed = 0.0, jumping = false, peak = g.feet)
    }
    if (!g.grounded) {
        val before = g.feet
        val t = g.air + dt
        val feet = g.airFrom + arcAt(t, g.airSpeed)
        val rising = g.airSpeed - GRAVITY * t > 0
        val peak = maxOf(g.peak, feet)
        g = if (!rising && feet <= top && before >= top - LAND_BELOW) {
            // Onto a top, from above.
            val drop = peak - top
            var landedOn = g.copy(feet = top, grounded = true, air = t, peak = peak)
            if (drop >= DUST_DROP) landedOn = landedOn.copy(landed = 0.0, bigDrop = drop >= BIG_DROP)
            if (landedOn.buffered > 0) jumped(landedOn) else landedOn
        } else g.copy(feet = feet, air = t, peak = peak)
    }
    if (hits(g) || g.feet < FELL) {
        val score = scoreOf(g)
        return g.copy(phase = GamePhase.OVER, since = 0.0, newBest = score > g.best, best = maxOf(g.best, score))
    }
    return g.copy(way = moved(g.way, g.x, g.fieldW, scoreOf(g)))
}

/** The way with what is behind Libri dropped and more dealt ahead; the same way when neither is needed. */
private fun moved(way: Way, x: Double, fieldW: Int, score: Int): Way {
    val behind = x - KEEP_BEHIND
    var tops = way.tops
    var books = way.books
    var dropTops = 0
    while (tops.size - dropTops > 2 && tops[dropTops].x1 < behind) dropTops++
    var dropBooks = 0
    while (books.size - dropBooks > 2 && books[dropBooks].x + books[dropBooks].w < behind) dropBooks++
    if (dropTops > 0) tops = tops.subList(dropTops, tops.size).toList()
    if (dropBooks > 0) books = books.subList(dropBooks, books.size).toList()
    val kept = if (dropTops > 0 || dropBooks > 0) way.copy(tops = tops, books = books) else way
    return deal(kept, x + fieldW + DEAL_AHEAD, score)
}

/** The game `seconds` later; a longer gap than MAX_STEP counts as MAX_STEP. */
fun step(game: Game, seconds: Double): Game {
    if (!(seconds > 0)) return game
    val span = minOf(seconds, MAX_STEP)
    if (game.phase != GamePhase.RUNNING) return game.copy(since = game.since + span, clock = game.clock + span)
    var left = span
    var next = game
    while (left > 1e-9 && next.phase == GamePhase.RUNNING) {
        val dt = minOf(TICK, left)
        next = tick(next, dt)
        left -= dt
    }
    return next
}
