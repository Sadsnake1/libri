package libri.core

import libri.core.game.BODY_RIGHT
import libri.core.game.BOOKISH
import libri.core.game.Binding
import libri.core.game.Book
import libri.core.game.BookRect
import libri.core.game.BookKind
import libri.core.game.CASES
import libri.core.game.DISC_PILE
import libri.core.game.FALL_HOLD
import libri.core.game.FAMILIES
import libri.core.game.FIELD_H
import libri.core.game.Field
import libri.core.game.GLYPHS
import libri.core.game.Game
import libri.core.game.GamePhase
import libri.core.game.HIT_FREEZE
import libri.core.game.HOLE
import libri.core.game.HOLES_FROM
import libri.core.game.JUMP_HEIGHT
import libri.core.game.JUMP_TIME
import libri.core.game.LIBRI
import libri.core.game.LibriFrame
import libri.core.game.OVER_PAUSE
import libri.core.game.PIECES
import libri.core.game.PILE_BOOKS
import libri.core.game.RAMP
import libri.core.game.ROW
import libri.core.game.ROW_HIGH
import libri.core.game.ROW_LOW
import libri.core.game.Rolls
import libri.core.game.SECTION
import libri.core.game.SHELF
import libri.core.game.SHOWN_H
import libri.core.game.SPEED_MAX
import libri.core.game.SPEED_RAMP
import libri.core.game.SPEED_START
import libri.core.game.START_ROW
import libri.core.game.STICK_UP_FROM
import libri.core.game.TAP_BUFFER
import libri.core.game.Tone
import libri.core.game.Top
import libri.core.game.UNITS_PER_POINT
import libri.core.game.bookendRects
import libri.core.game.deal
import libri.core.game.dropRows
import libri.core.game.fallAt
import libri.core.game.fitField
import libri.core.game.frameOf
import libri.core.game.hits
import libri.core.game.hold
import libri.core.game.newGame
import libri.core.game.pileRects
import libri.core.game.scoreOf
import libri.core.game.speedAt
import libri.core.game.spineRects
import libri.core.game.step
import libri.core.game.tap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** Run Libri Run on big books: the rules, the dealing, and the sizes of the books' drawings (the prototype's). */
class RunLibriRunTest {
    private val frame = 1.0 / 60
    private val level = START_ROW * ROW

    /** toBeCloseTo: within half of the last of `digits` decimals. */
    private fun close(expected: Double, actual: Double, digits: Int = 2, message: String? = null) {
        val within = Math.pow(10.0, -digits.toDouble()) / 2
        assertTrue("$message: expected $expected, got $actual", Math.abs(expected - actual) < within)
    }

    private val never: (Game) -> Boolean = { false }

    private fun play(game: Game, seconds: Double, tapper: (Game) -> Boolean = player, watch: ((Game) -> Unit)? = null): Game {
        var g = game
        var t = 0.0
        while (t < seconds && g.phase == GamePhase.RUNNING) {
            if (tapper(g)) g = tap(g)
            g = step(g, frame)
            watch?.invoke(g)
            t += frame
        }
        return g
    }

    /** Steps a game frame by frame for this long. */
    private fun run(game: Game, seconds: Double): Game {
        var g = game
        var t = 0.0
        while (t < seconds) {
            g = step(g, frame)
            t += frame
        }
        return g
    }

    /** A run on these tops and nothing more dealt, at `score`, Libri on row 8 at the way's start. */
    private fun on(tops: List<Top>, score: Int = 0): Game {
        val g = tap(newGame())
        return g.copy(
            distance = (score * UNITS_PER_POINT).toDouble(), x = 0.0, feet = level.toDouble(),
            way = g.way.copy(tops = tops, books = emptyList(), dealtTo = 1e12, queue = emptyList()),
        )
    }

    /** Level from far behind to `edge`, then `next` (a height, or HOLE `gap` wide before row 8 again). */
    private fun ahead(next: Int, edge: Double = 120.0, gap: Double = 0.0, after: Int = level): List<Top> =
        if (next == HOLE) listOf(Top(-1000.0, edge, level), Top(edge, edge + gap, HOLE), Top(edge + gap, 1e9, after))
        else listOf(Top(-1000.0, edge, level), Top(edge, 1e9, next))

    companion object {
        /**
         * The spec's player: on a top, it looks at the first top ahead of his padded body's right edge that is a hole or
         * stands more than 2.5 over his feet. For a step or a tall book it taps when that edge is 0.27 s away; for a hole G
         * wide when it is 0.28 − (4 + (G − 4)/2) / speed s away. It never taps otherwise.
         */
        val player: (Game) -> Boolean = fun(g: Game): Boolean {
            if (g.phase != GamePhase.RUNNING || !g.grounded) return false
            val edge = g.x + BODY_RIGHT
            val speed = speedAt(scoreOf(g))
            val next = g.way.tops.firstOrNull { it.x0 >= edge - 1e-9 && (it.height == HOLE || it.height > g.feet + 2.5) } ?: return false
            val away = (next.x0 - edge) / speed
            if (next.height != HOLE) return away <= 0.27
            return away <= 0.28 - (4 + (next.x1 - next.x0 - 4) / 2) / speed
        }

        /** A run the player played: how it ended, every top and book dealt, and the score at each change of family. */
        class Played(val end: Game, val tops: List<Top>, val books: List<Book>, val sections: List<Triple<Int, Int, Int>>)

        fun record(seed: Int, seconds: Double, fieldW: Int = FIELD_H): Played {
            val tops = LinkedHashMap<Double, Top>()
            val books = LinkedHashMap<String, Book>()
            val sections = ArrayList<Triple<Int, Int, Int>>()
            var g = tap(newGame(0, fieldW, seed))
            var family = g.way.family
            var t = 0.0
            fun keep(game: Game) {
                for (top in game.way.tops) tops[top.x0] = top
                for (b in game.way.books) books["${b.kind}@${b.x}"] = b
                if (game.way.family != family) {
                    sections += Triple(scoreOf(game), family, game.way.family)
                    family = game.way.family
                }
            }
            keep(g)
            while (t < seconds && g.phase == GamePhase.RUNNING) {
                if (player(g)) g = tap(g)
                g = step(g, 1.0 / 60)
                keep(g)
                t += 1.0 / 60
            }
            return Played(g, tops.values.sortedBy { it.x0 }, books.values.sortedBy { it.x }, sections)
        }

        val seeds = listOf(1, 2, 3, 7, 42)
        val played: List<Played> by lazy { seeds.map { record(it, 240.0) } }
    }

    @Test fun aTapStartsTheRunAndTheFirstTapDoesNotJump() {
        val ready = newGame(12)
        assertEquals(GamePhase.READY, ready.phase)
        assertEquals(LibriFrame.STAND, frameOf(ready))
        assertEquals(0.0, step(ready, 1.0).distance, 0.0)
        val running = tap(ready)
        assertEquals(GamePhase.RUNNING, running.phase)
        assertTrue(running.grounded)
        assertTrue(step(running, frame).distance > 0)
        assertEquals("a run starts on row 8", (START_ROW * ROW).toDouble(), running.feet, 0.0)
    }

    @Test fun theJumpIsTheSameEveryTimeAtItsTopAtHalfTimeAndBackOnLevelTopsAtJumpTime() {
        var g = on(listOf(Top(-1000.0, 1e9, level)))
        repeat(2) {
            g = tap(g)
            assertFalse(g.grounded)
            assertEquals(LibriFrame.JUMP, frameOf(g))
            var air = 0.0
            var top = 0.0
            while (!g.grounded && air < 2) {
                g = step(g, 1.0 / 240)
                air += 1.0 / 240
                top = maxOf(top, g.feet - level)
                if (Math.abs(air - JUMP_TIME / 2) < 1e-9) close(JUMP_HEIGHT.toDouble(), g.feet - level, 1, "at half time")
            }
            close(JUMP_HEIGHT.toDouble(), top, 1, "its top")
            close(JUMP_TIME, air, 1, "its time")
            assertEquals(level.toDouble(), g.feet, 0.0)
            // Just landed: the painter squashes Libri and puffs dust off this.
            assertTrue(g.landed < 0.1)
            g = run(g, 0.2)
        }
    }

    @Test fun aTapInTheAirCountsOnlyInTheLastTapBufferSeconds() {
        var g = tap(on(listOf(Top(-1000.0, 1e9, level))))
        g = run(g, 0.2)
        g = tap(g)
        g = run(g, 0.4)
        assertTrue("an early tap is lost", g.grounded)
        g = tap(g)
        g = run(g, JUMP_TIME - TAP_BUFFER / 2)
        g = tap(g)
        g = run(g, 0.1)
        assertFalse("a late tap jumps on landing", g.grounded)
    }

    @Test fun speedStartsAt72RisesTo132At1500ThenCreepsTo144At4500AndStops() {
        assertEquals(72.0, speedAt(0), 0.0)
        assertEquals(SPEED_START.toDouble(), speedAt(0), 0.0)
        assertTrue(speedAt(500) > speedAt(100))
        assertEquals(132.0, speedAt(1500), 1e-9)
        assertEquals(SPEED_RAMP.toDouble(), speedAt(RAMP), 1e-9)
        assertEquals(144.0, speedAt(4500), 1e-9)
        assertEquals(SPEED_MAX.toDouble(), speedAt(100000), 0.0)
        // Slower after 1500: a tenth of what each point added before.
        assertEquals(0.004 * 1000, speedAt(2500) - speedAt(1500), 1e-9)
        var last = 0.0
        for (score in 0..20000) {
            val v = speedAt(score)
            assertTrue("$score", v >= last && v <= 144.0)
            last = v
        }
    }

    @Test fun aRunStartsOnClearShelfThenOneStepUpWithNoHoleBefore40AndNothingStickingUpBefore60() {
        for (seed in 1..300) {
            var g = tap(newGame(0, FIELD_H, seed))
            assertEquals("seed $seed: the first move is one step up", g.way.tops[0].height + ROW, g.way.tops[1].height)
            // Never tapped, a run lasts 1.7 s at least, and ends at that step.
            var t = 0.0
            while (g.phase == GamePhase.RUNNING) {
                g = step(g, frame)
                t += frame
            }
            assertTrue("seed $seed: $t s", t >= 1.7)
            assertEquals((START_ROW * ROW).toDouble(), g.feet, 0.0)
        }
        var early = 0
        for (shelf in RunLibriRunSectionsTest.shelves) for (d in shelf) {
            if (d.score < HOLES_FROM) assertTrue("a hole at ${d.score}", d.tops.none { it.height == HOLE })
            // Something sticking up is the solid top dealt after a stretch, in the same deal.
            if (d.score < STICK_UP_FROM) assertTrue("something sticking up at ${d.score}", d.tops.size < 2 || d.tops[1].height == HOLE)
            if (d.score < STICK_UP_FROM) early++
        }
        assertTrue(early > 50)
    }

    @Test fun aStepOfOneOrTwoRowsIsClearedByAWellTimedJumpSlowAndFastAndOneOfThreeIsNot() {
        for (rows in 1..2) {
            for (score in listOf(0, 1500, 4500)) {
                val g = play(on(ahead(level + rows * ROW), score), 3.0)
                assertEquals("$rows rows at $score", GamePhase.RUNNING, g.phase)
                assertEquals("$rows rows at $score", (level + rows * ROW).toDouble(), g.feet, 0.0)
            }
        }
        // Three rows: no tap, early or late, gets him up.
        for (score in listOf(0, 1500, 4500)) {
            for (k in 0..60) {
                val lead = k / 100.0
                var tapped = false
                val once: (Game) -> Boolean = { g ->
                    !tapped && g.grounded && (120 - (g.x + BODY_RIGHT)) / speedAt(scoreOf(g)) <= lead && run { tapped = true; true }
                }
                assertEquals("tapped $lead s ahead", GamePhase.OVER, play(on(ahead(level + 3 * ROW), score), 3.0, once).phase)
            }
        }
    }

    @Test fun everyHoleTheDealerCanGiveIsClearedAtThatScoresSpeed() {
        for (score in listOf(0, 300, 900, 1500, 2400, 4500)) {
            val v = speedAt(score)
            val gaps = ArrayList(listOf(12.0))
            if (score >= 300) gaps += 18.0
            if (score >= 900) gaps += 24.0
            if (score >= 1500) gaps += (v * 0.28).roundToInt().toDouble()
            if (score >= 2400) gaps += (v * 0.34).roundToInt().toDouble()
            for (gap in gaps) {
                val across = play(on(ahead(HOLE, gap = gap), score), 3.0)
                assertEquals("$gap at $score", GamePhase.RUNNING, across.phase)
                // The far side a row up, or two for a hole of 18 or less from 1500.
                val rises = if (score >= 1500 && gap <= 18) listOf(1, 2) else if (score >= 150) listOf(1) else emptyList()
                for (rows in rises) {
                    val up = play(on(ahead(HOLE, gap = gap, after = level + rows * ROW), score), 3.0)
                    assertEquals("$gap at $score, $rows up", GamePhase.RUNNING, up.phase)
                    assertEquals((level + rows * ROW).toDouble(), up.feet, 0.0)
                }
            }
        }
    }

    @Test fun aLongDropComesOnlyFromRow10UpIsNeverMoreThan7RowsAndNeverPastTheSectionsLowest() {
        val rolls = Rolls(5)
        // An ordinary drop is offered from row 5 up, and above a section's lowest row (3 for the books, 4 for hi-fi).
        for (lo in listOf(3, 4)) for (row in maxOf(5, lo + 1)..ROW_HIGH) {
            val counts = IntArray(8)
            repeat(4000) {
                val n = dropRows(row, lo, rolls)
                assertTrue("$n from $row", n in 1..7 && row - n >= lo)
                counts[n]++
            }
            // Under row 10, 1 to 4 rows as before; from row 10, four in ten are long, 4 to 6 rows, so 5 or 6 a fourth of
            // the time where the section's lowest row allows.
            if (row < 10) assertEquals("from $row", 0, counts[5] + counts[6] + counts[7])
            else if (row - lo >= 6) assertTrue("from $row: ${counts.toList()}", counts[5] + counts[6] in 900..1250)
            assertEquals(0, counts[7])
        }
        // On the dealt shelves the long drops come, and none goes under its section's lowest row.
        var long = 0
        for (shelf in RunLibriRunSectionsTest.shelves) for (i in 0 until shelf.size - 1) {
            val d = shelf[i]
            val next = shelf[i + 1]
            if (next.family != d.family || next.row >= d.row) continue
            assertTrue(next.row >= (FAMILIES[d.family].band?.first ?: ROW_LOW))
            if (d.row - next.row in 5..6) long++
        }
        assertTrue("$long", long > 40)
    }

    @Test fun aDropNeedsNoTapAndEndsOnTheLowerTopAndAKeptTapJumpsOnLanding() {
        val drop = listOf(Top(-1000.0, 120.0, level + 2 * ROW), Top(120.0, 1e9, level))
        var g = on(drop).copy(feet = (level + 2 * ROW).toDouble())
        var dropping = false
        g = play(g, 3.0, never) { if (!it.grounded) { dropping = true; assertEquals(LibriFrame.JUMP, frameOf(it)) } }
        assertTrue(dropping)
        assertEquals(GamePhase.RUNNING, g.phase)
        assertTrue(g.grounded)
        assertEquals(level.toDouble(), g.feet, 0.0)
        assertTrue("dust after a drop of two rows", g.landed < 3)
        assertFalse("not the big dust", g.bigDrop)
        // A tap just before landing jumps off the lower top at once.
        var h = on(drop).copy(feet = (level + 2 * ROW).toDouble())
        while (h.grounded || h.feet > level + 2) h = step(h, 1.0 / 240)
        h = tap(h)
        var highest = 0.0
        h = play(h, 0.3, never) { highest = maxOf(highest, it.feet) }
        assertTrue("up again: $highest", highest > level + 10)
        // Five rows down: the wide dust.
        var far = on(listOf(Top(-1000.0, 120.0, level + 5 * ROW), Top(120.0, 1e9, level))).copy(feet = (level + 5 * ROW).toDouble())
        far = play(far, 2.0, never)
        assertTrue(far.bigDrop)
    }

    @Test fun notJumpingAStepATallBookOrAHoleEndsTheRun() {
        assertEquals("a step", GamePhase.OVER, play(on(ahead(level + ROW)), 3.0, never).phase)
        val tall = listOf(Top(-1000.0, 120.0, level), Top(120.0, 131.0, level + ROW), Top(131.0, 1e9, level))
        assertEquals("a tall book", GamePhase.OVER, play(on(tall), 3.0, never).phase)
        assertEquals("a hole", GamePhase.OVER, play(on(ahead(HOLE, gap = 12.0)), 3.0, never).phase)
        // And the player gets over the tall book.
        assertEquals(GamePhase.RUNNING, play(on(tall), 3.0).phase)
    }

    @Test fun neverARunThatPerfectTimingCannotSurvive() {
        for ((i, run) in played.withIndex()) {
            assertEquals("seed ${seeds[i]} ended at ${scoreOf(run.end)}", GamePhase.RUNNING, run.end.phase)
            assertTrue(scoreOf(run.end) > 3000)
        }
        // A wider screen (a tablet, the phone on its side) deals the same fair run.
        assertEquals(GamePhase.RUNNING, record(5, 120.0, 190).end.phase)
    }

    @Test fun rowsStayFrom3To18TopsNeverOverlapAndNoStepUpIsMoreThanTwoRows() {
        for (run in played) {
            var last: Top? = null
            var lastSolid: Top? = null
            for (top in run.tops) {
                if (top.height != HOLE) {
                    assertEquals("whole rows", 0, top.height % ROW)
                    assertTrue("row ${top.height / ROW}", top.height / ROW in ROW_LOW..ROW_HIGH)
                    val before = lastSolid
                    if (before != null) assertTrue("a step of ${(top.height - before.height) / ROW} rows", top.height - before.height <= 2 * ROW)
                    lastSolid = top
                }
                val prev = last
                if (prev != null) assertTrue("${prev.x1} over ${top.x0}", prev.x1 <= top.x0 + 1e-9)
                last = top
            }
        }
    }

    /** A spine's binding, as drawn: solid ink has no fill inside its outline; gray and cloth are filled gray and paper. */
    private fun bindingOf(b: Book): String {
        val inside = b.rects[1]
        return if (inside.x != 1.0 || inside.y != 1.0) Binding.LEATHER else if (inside.tone == Tone.GRAY) Binding.GRAY else Binding.CLOTH
    }

    @Test fun noStandingBookIsThinOrSquatAndTheBindingsMix() {
        for (run in played) {
            val spines = run.books.filter { it.kind == BookKind.SPINE }
            assertTrue(spines.size > 100)
            for (b in spines) {
                assertTrue("${b.w} wide", b.w >= 6)
                assertTrue("${b.height} tall", b.height >= 48)
                assertEquals("drawn in the binding dealt", b.tone, bindingOf(b))
            }
            assertEquals(setOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER), spines.map { bindingOf(it) }.toSet())
            assertTrue("piles too", run.books.any { it.kind == BookKind.PILE })
            assertTrue("bookends too", run.books.any { it.kind == BookKind.END })
        }
    }

    /**
     * The tones as the tone rule met them, left to right: a book's binding or a piece's tone (two binders' second after
     * their first, as it is the latest), "" for a pile of mixed tones, which clears what came before. Bookends do not count.
     */
    private fun tonesOf(books: List<Book>): List<String> {
        val out = ArrayList<String>()
        for (b in books) {
            if (b.kind == BookKind.END) continue
            out += b.tone
            if (b.piece == "binders") out += b.tone2
        }
        return out
    }

    @Test fun neverTwoLeatherSideBySideNorThreeOfOneToneInARow() {
        val shelves = played.map { it.books } +
            (1..40).flatMap { seed -> listOf(0, 400, 1200).map { score -> deal(newGame(0, FIELD_H, seed).way, 20000.0, score).books } }
        var checked = 0
        for (books in shelves) {
            val tones = tonesOf(books.sortedBy { it.x })
            for (i in 1 until tones.size) {
                val now = tones[i]
                assertFalse("two leather side by side at $i", now == Binding.LEATHER && tones[i - 1] == Binding.LEATHER)
                if (i >= 2) assertFalse("three $now in a row at $i", now.isNotEmpty() && now == tones[i - 1] && now == tones[i - 2])
            }
            assertTrue("piles clear the memory", tones.contains(""))
            checked += tones.size
        }
        assertTrue(checked > 50000)
    }

    /** Every rectangle inside `w` by `h`, and together exactly that big. */
    private fun holds(what: String, rects: Array<BookRect>, w: Double, h: Double) {
        for (r in rects) {
            assertTrue("$what: ${r.x},${r.y} ${r.w}x${r.h} in $w x $h", r.x >= -1e-9 && r.y >= -1e-9 && r.x + maxOf(0.0, r.w) <= w + 1e-9 && r.y + maxOf(0.0, r.h) <= h + 1e-9)
        }
        assertEquals(what, 0.0, rects.minOf { it.x }, 1e-9)
        assertEquals(what, 0.0, rects.minOf { it.y }, 1e-9)
        assertEquals(what, w, rects.maxOf { it.x + it.w }, 1e-9)
        assertEquals(what, h, rects.maxOf { it.y + it.h }, 1e-9)
    }

    @Test fun eachBooksDrawingIsExactlyAsWideAndAsTallAsItsTop() {
        // The six layouts on each binding, at each family's narrowest and widest, as short and as tall as a book stands.
        val widths = FAMILIES.flatMap { listOf(it.wMin, it.wMax) }.toSortedSet()
        for (layout in 0..5) for (binding in listOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER)) for (w in widths) for (h in listOf(48, 108)) {
            for (band in 0..2) holds("layout $layout $binding $w x $h", spineRects(binding, layout, band, w.toDouble(), h.toDouble()), w.toDouble(), h.toDouble())
        }
        // A pile: a unit of air at its right, the rest its books, bottom to top.
        for ((h, ways) in PILE_BOOKS) {
            for (books in ways) assertEquals(h, books.sum())
            for (w in 6..90 step 3) for (variety in 0..40) holds("pile $h $w $variety", pileRects(w.toDouble(), h, variety), w - 1.0, h.toDouble())
        }
        // A bookend: its plate as tall as its row, its foot on the shelf in the hole beside it.
        for (dir in listOf(1, -1)) {
            val end = bookendRects(60.0, dir)
            assertEquals(2.0, end[0].w, 0.0)
            assertEquals(60.0, end[0].h, 0.0)
            for (r in end) assertTrue(r.y + r.h <= 60.0 && (if (dir > 0) r.x + r.w <= 12 else r.x >= -10))
        }
        // And every book and piece of the runs played, as dealt.
        for (run in played) for (b in run.books) when (b.kind) {
            BookKind.SPINE -> holds("dealt", b.rects, b.w, b.height.toDouble())
            BookKind.PILE -> holds("dealt pile", b.rects, b.w - 1, b.height.toDouble())
            BookKind.PIECE -> holds("dealt ${b.piece}", b.rects, b.w, b.height.toDouble())
        }
    }

    /** The tone of the last rectangle drawn over the point (x, y), or -1 when none is. */
    private fun toneAt(rects: Array<BookRect>, x: Double, y: Double): Int =
        rects.lastOrNull { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }?.tone ?: -1

    @Test fun aPileIsSlimLongBooksPagesOnlyWhenShortAndAWholeInkEdgeOnTop() {
        // Three ways for each height, every book 5 to 8 thick.
        assertEquals(setOf(18, 24, 30, 36, 42), PILE_BOOKS.keys)
        for ((h, ways) in PILE_BOOKS) {
            assertEquals(3, ways.size)
            for (books in ways) {
                assertEquals(h, books.sum())
                for (t in books) assertTrue("$t thick", t in 5..8)
            }
        }
        for ((h, ways) in PILE_BOOKS) for (k in 0 until 24) for (w in 20..80) {
            val rects = pileRects(w.toDouble(), h, k)
            val books = ways[k % 3]
            // Under 34 long, small books seen from the foot: each its edges, its spine edge, its pages and one line.
            if (w < 34) assertEquals("pile $h $k $w", 5 * books.size, rects.size)
            // What Libri runs on is ink from end to end: no band or rule of a book lying on top reaches its edge.
            var x = 0.75
            while (x < w - 1 - 0.75) {
                assertEquals("pile $h $k $w at $x", Tone.INK, toneAt(rects, x, 0.5))
                x += 0.5
            }
        }
        // A long pile shows spines too.
        assertTrue((0 until 24).any { k -> pileRects(60.0, 30, k).size > 5 * PILE_BOOKS.getValue(30)[k % 3].size })
    }

    @Test fun bookLikePiecesStandAmongTheBooksAndABinderSticksUpNowAndThen() {
        var binders = 0
        for (run in played) {
            val pieces = run.books.filter { it.kind == BookKind.PIECE }
            assertTrue(pieces.size > 20)
            for (p in pieces) assertTrue(p.piece, p.piece in PIECES || p.piece == CASES || p.piece == DISC_PILE)
            // Which section may have which piece: RunLibriRunSectionsTest.
            assertTrue(pieces.map { it.piece }.filter { it in BOOKISH }.toSet().size >= 5)
            // A binder that sticks up has a top of its own, a row or two over the stretch before it. Things stick up only
            // now and then (a few times in a run, as in the prototype), so not every run has a binder doing it.
            val up = pieces.filter { b -> b.piece == "binder" && run.tops.any { it.x0 == b.x && it.x1 == b.x + 14 && it.height == b.height } }
            for (b in up) {
                val before = run.tops.last { it.x1 <= b.x + 1e-9 && it.height != HOLE }
                assertTrue("a binder ${b.height} over ${before.height}", b.height - before.height in listOf(ROW, 2 * ROW))
            }
            binders += up.size
        }
        assertTrue("$binders binders sticking up", binders > 0)
    }

    /**
     * What GamePaint is given each frame: every book and piece keeps the one drawing it was dealt with (nothing is built
     * again while it is on the shelf), and a frame's rectangles in view, as the painter culls them, stay a few hundred
     * (measured on the desk with the pieces: 98 a frame on average, 265 at most; 89 and 151 with books only).
     */
    @Test fun aDrawingIsBuiltOnceAndAFrameDrawsAFewHundredRectanglesAtMost() {
        for (seed in listOf(1, 2, 3)) {
            var g = tap(newGame(0, FIELD_H, seed))
            val drawn = HashMap<String, Array<BookRect>>()
            var most = 0
            var t = 0.0
            while (t < 240.0 && g.phase == GamePhase.RUNNING) {
                if (player(g)) g = tap(g)
                g = step(g, frame)
                val camera = g.x - LIBRI.x
                var n = 0
                for (b in g.way.books) {
                    assertSame(drawn.getOrPut("${b.kind}@${b.x}") { b.rects }, b.rects)
                    val sx = b.x - camera
                    if (sx > FIELD_H + 6 || sx + b.w < -6) continue
                    for (r in b.rects) if (sx + r.x + r.w > 0 && sx + r.x < FIELD_H) n++
                }
                most = maxOf(most, n)
                t += frame
            }
            assertTrue("$most rectangles in a frame", most in 100..400)
        }
    }

    @Test fun noTwoStandingBooksSideBySideShareALayout() {
        for (run in played) {
            val spines = run.books.filter { it.kind == BookKind.SPINE }
            var neighbors = 0
            for (i in 1 until spines.size) {
                val a = spines[i - 1]
                val b = spines[i]
                if (Math.abs(a.x + a.w - b.x) > 1e-9) continue
                neighbors++
                assertNotEquals("side by side at ${b.x}", a.layout, b.layout)
            }
            assertTrue(neighbors > 100)
        }
    }

    @Test fun anInkHeadIsNeverDrawnOnLeatherNorTitleBarsAPanelOrALabelOnABookUnder8Wide() {
        var leather = 0
        var narrow = 0
        for (run in played) for (b in run.books.filter { it.kind == BookKind.SPINE }) {
            if (bindingOf(b) == Binding.LEATHER) {
                leather++
                assertFalse("an ink head on leather", b.rects.any { it.y == 0.0 && it.h == 10.0 })
            }
            if (b.w < 8) {
                narrow++
                assertFalse("title bars", b.rects.any { it.x == 2.0 && it.y == 7.0 })
                assertFalse("a panel", b.rects.any { it.y == 6.0 && it.h == 11.0 })
                assertFalse("a label's head rule", b.rects.any { it.y == 5.0 && it.h == 1.0 })
            }
        }
        assertTrue(leather > 100 && narrow > 100)
    }

    @Test fun theSameSeedDealsTheSameRunAndAnotherSeedAnother() {
        val dealt = { seed: Int ->
            val way = deal(newGame(0, FIELD_H, seed).way, 4000.0, 0)
            way.tops.joinToString(" ") { "${it.x0}-${it.x1}:${it.height}" } + " | " + way.books.joinToString(" ") { "${it.kind}:${it.layout}@${it.x}+${it.w}:${it.rects.size}" }
        }
        assertEquals(dealt(5), dealt(5))
        assertNotEquals(dealt(5), dealt(6))
    }

    @Test fun aSectionChangeComesEvery250PointsWithAnotherFamily() {
        for (run in played) {
            assertTrue(run.sections.size >= 10)
            for ((i, change) in run.sections.withIndex()) {
                val (score, from, to) = change
                // Dealt when the dealer next deals a platform from that score on, once a pattern under way is done: a few
                // seconds later at most.
                assertTrue("change $i at $score", score >= SECTION * (i + 1) && score < SECTION * (i + 1) + 200)
                assertNotEquals(from, to)
                assertTrue(to in FAMILIES.indices)
            }
            // The bookends stand in pairs round a hole of 12.
            val ends = run.books.filter { it.kind == BookKind.END }
            assertTrue(ends.isNotEmpty())
            for (end in ends.filter { it.turn > 0 }) assertNotNull(ends.firstOrNull { it.turn < 0 && Math.abs(it.x - (end.x + 2 + 12)) < 1e-9 })
        }
    }

    @Test fun countsAPointEveryFourUnitsKeepsTheBestAndSaysWhenItIsBeaten() {
        val ended = play(on(ahead(level + ROW)), 3.0, never)
        assertEquals(GamePhase.OVER, ended.phase)
        assertEquals(LibriFrame.HIT, frameOf(ended))
        assertTrue(hits(ended))
        assertEquals(Math.floor(ended.distance / UNITS_PER_POINT).toInt(), scoreOf(ended))
        assertEquals(scoreOf(ended), ended.best)
        assertTrue(ended.newBest)
        val again = play(on(ahead(level + ROW)).copy(best = 9999), 3.0, never)
        assertEquals(9999, again.best)
        assertFalse(again.newBest)
    }

    @Test fun theNextRunStartsOnATapButNotWithinOverPauseOfTheHit() {
        // The result shows 0.7 s after the hit; a tap starts the next run from 0.3 s, so an eager one skips the result.
        assertEquals(0.3, OVER_PAUSE, 0.0)
        assertEquals(0.7, HIT_FREEZE, 0.0)
        var g = play(on(ahead(level + ROW)), 3.0, never)
        assertSame(g, tap(g))
        g = run(g, OVER_PAUSE - 0.1)
        assertSame(g, tap(g))
        g = run(g, 0.2)
        assertTrue("before the result shows", g.since < HIT_FREEZE)
        val next = tap(g)
        assertEquals(GamePhase.RUNNING, next.phase)
        assertEquals(0.0, next.distance, 0.0)
        assertTrue(next.way.books.isNotEmpty())
        assertEquals(g.best, next.best)
        // What moves by itself carries on from where it was: no jump in the blink.
        assertEquals(g.clock, next.clock, 0.0)
    }

    @Test fun theFallRocksHoldsHopsAndFalls() {
        assertEquals(0.0, fallAt(0.0), 0.0)
        assertEquals(0.0, fallAt(FALL_HOLD), 0.0)
        // Up first (less than 0), then down, faster and faster.
        assertTrue(fallAt(FALL_HOLD + 0.15) < -5)
        assertTrue(fallAt(FALL_HOLD + 0.6) > 0)
        assertTrue(fallAt(FALL_HOLD + 0.8) - fallAt(FALL_HOLD + 0.7) > fallAt(FALL_HOLD + 0.7) - fallAt(FALL_HOLD + 0.6))
    }

    @Test fun keepsItsClockGoingAtTheStartAndTheEndSoLibriCanBlinkThere() {
        val ready = newGame()
        close(frame, step(ready, frame).clock)
        val ended = play(on(ahead(level + ROW)), 3.0, never)
        assertTrue(step(ended, frame).clock > ended.clock)
    }

    @Test fun aLongFrameDoesNotCarryLibriThroughABook() {
        var g = on(ahead(level + 3 * ROW))
        var i = 0
        while (i < 400 && g.phase == GamePhase.RUNNING) {
            g = step(g, 0.5)
            i++
        }
        // Half-second frames count as a twentieth each: the run ends by a hit at the book's side, never past it.
        assertEquals(GamePhase.OVER, g.phase)
        assertTrue(hits(g))
        assertTrue("${g.x + BODY_RIGHT}", g.x + BODY_RIGHT < 120 + SPEED_START * 0.05)
    }

    @Test fun heldHeJumpsAgainAsHeLandsAndBeginsNoRun() {
        assertEquals(GamePhase.READY, hold(newGame()).phase)
        var g = hold(on(listOf(Top(-1000.0, 1e9, level))))
        var jumps = 1
        // Three jumps' time: never a frame on the shelf, he leaves it as he comes to it.
        while (jumps < 4) {
            val before = g.air
            g = step(hold(g), frame)
            assertFalse(g.grounded)
            if (g.air < before) jumps++
        }
        // Let go, he comes down and stays down.
        g = run(g, JUMP_TIME + TAP_BUFFER)
        assertTrue(g.grounded)
        val over = g.copy(phase = GamePhase.OVER, since = 9.0)
        assertEquals(GamePhase.OVER, hold(over).phase)
    }

    @Test fun theFieldFitsTheCanvasInWholeDevicePixelsAndThereIsALetterForEveryWord() {
        assertEquals(Field(unit = 4, fieldW = 197), fitField(788, 788))
        // Enough shows over the shelf for Libri jumping from the highest top.
        assertTrue(SHOWN_H >= ROW_HIGH * ROW + JUMP_HEIGHT + LIBRI.h + SHELF)
        assertEquals(6, fitField(960, 960).unit)
        assertEquals(1, fitField(50, 50).unit)
        for (ch in "RUN LIBRI RUN PRESS ^ TO START SCORE BEST NEW PRESS ^ TO RUN 0123456789") assertNotNull(ch.toString(), GLYPHS[ch])
    }
}
