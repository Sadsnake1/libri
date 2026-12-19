package libri.core

import libri.core.game.Deal
import libri.core.game.HOLE
import libri.core.game.Next
import libri.core.game.ROW_HIGH
import libri.core.game.ROW_LOW
import libri.core.game.patterns
import libri.core.game.speedAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run Libri Run's patterns (run-libri-run-pieces, PIECES.md "Patterns"). */
class RunLibriRunPatternsTest {
    /** A pattern by its shape: its moves' kinds, a drop with its rows. */
    private fun shape(moves: List<Deal>) = moves.joinToString(" ") { if (it.kind == Next.DROP) "${it.kind}${it.rows}" else it.kind }

    /** The sections' rows: a book section's, and the three audio sections' bands. */
    private val sections = listOf(Triple(ROW_LOW, ROW_HIGH, false), Triple(3, 8, true), Triple(3, 8, true), Triple(4, 10, true))
    private val scores = listOf(150, 299, 300, 599, 600, 899, 900, 1499, 1500, 3000, 6000)

    @Test fun eachPatternIsOfferedExactlyWhereItFitsAndFromItsScore() {
        for ((lo, hi, audio) in sections) for (score in scores) for (r in 3..hi) {
            val offered = patterns(score, r, lo, hi, audio).map { shape(it) }
            val steps = if (score >= 900) 4 else 3
            val want = ArrayList<String>()
            if (r + steps <= hi) want += List(steps) { Next.UP1 }.joinToString(" ")
            if (!audio && r in 8..16) want += "tall tall tall"
            if (r >= 11) want += "drop${minOf(7, r - 4)}"
            if (r + 2 <= hi && r + 2 - lo >= 3) want += "up1 up1 drop${minOf(6, r + 2 - lo)}"
            if (r - lo >= 3 && r - 1 <= hi) want += "drop3 up1 up1"
            if (r - lo >= 3) want += "drop1 drop1 drop1"
            if (r >= lo && r + 1 <= hi) want += "up1 drop1 up1 drop1"
            if (score >= 300 && r + 1 <= hi) want += "gap up1 gap"
            if (score >= 300 && r + 2 <= minOf(hi, 17) && r - lo >= 1) want += "gapUp drop2"
            if (score >= 600) want += if (score >= 1500) "gap gap gap" else "gap gap"
            want += "flat gap"
            assertEquals("row $r of $lo to $hi at $score", want, offered)
        }
    }

    @Test fun noPatternTakesTheShelfOutOfItsSectionsRows() {
        for ((lo, hi, audio) in sections) for (score in scores) for (r in lo..hi) for (moves in patterns(score, r, lo, hi, audio)) {
            // The rows the shelf may be on after each move; a step over a hole rises two rows only from 1500 and where it fits.
            var rows = setOf(r)
            for (m in moves) {
                rows = rows.flatMap { now ->
                    when (m.kind) {
                        Next.UP1 -> listOf(now + 1)
                        Next.GAP_UP -> if (score >= 1500 && now <= hi - 2) listOf(now + 1, now + 2) else listOf(now + 1)
                        Next.DROP -> listOf(now - m.rows)
                        else -> listOf(now)
                    }
                }.toSet()
                for (now in rows) assertTrue("${shape(moves)} from $r in $lo to $hi: $now", now in lo..hi)
            }
        }
    }

    @Test fun theRestsAreThePrototypes() {
        val all = patterns(3000, 9, ROW_LOW, ROW_HIGH, false)
        fun rests(s: String) = all.first { shape(it) == s }.map { it.rest }
        assertEquals(List(4) { 0.08 }, rests("up1 up1 up1 up1"))
        assertEquals(List(3) { 0.12 }, rests("tall tall tall"))
        assertEquals(List(3) { 0.08 }, rests("drop1 drop1 drop1"))
        assertEquals(List(4) { 0.12 }, rests("up1 drop1 up1 drop1"))
        assertEquals(List(3) { 0.12 }, rests("gap up1 gap"))
        assertEquals(List(2) { 0.12 }, rests("gapUp drop2"))
        assertEquals(List(3) { 0.1 }, rests("gap gap gap"))
        // -1: the usual rest, rolled when the move is dealt.
        assertEquals(listOf(-1.0, 0.08, 0.08), rests("drop3 up1 up1"))
        assertEquals(listOf(0.08, 0.08, -1.0), rests("up1 up1 drop6"))
        assertEquals(listOf(1.7, -1.0), rests("flat gap"))
    }

    @Test fun inTheDealtShelvesNoPatternBefore150AndARunwayIsALongFlatThenAHole() {
        var patterns = 0
        var runways = 0
        for (shelf in RunLibriRunSectionsTest.shelves) for (i in 0 until shelf.size - 1) {
            val d = shelf[i]
            if (d.score < 150) assertEquals("a pattern under way at ${d.score}", 0, d.queued)
            if (d.queued > 0) patterns++
            // A flat: the stretch and no move after it, the next stretch on the same row; a runway's is long and a hole follows.
            val next = shelf[i + 1]
            if (d.tops.size == 1 && next.row == d.row && next.family == d.family) {
                runways++
                val stretch = d.tops[0]
                assertTrue("${stretch.x1 - stretch.x0} at ${d.score}", stretch.x1 - stretch.x0 >= speedAt(d.score) * 1.7 - 1)
                assertEquals(1, d.queued)
                assertEquals(HOLE, next.tops[1].height)
            }
        }
        assertTrue("$patterns, $runways", patterns > 500 && runways > 50)
    }
}
