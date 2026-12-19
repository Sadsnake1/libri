package libri.app

import libri.app.platform.Hyphens
import libri.engine.text.RomanianSyllables
import libri.engine.util.IntList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A book's hyphenation points kept with its made files (item 14 of the review of 19 December): what a reading asked for
 * comes back at its next opening, so no word is broken again. Romanian is used here, as its points come from Libri's
 * own rules and need nothing of the phone's.
 */
class HyphensTest {
    private fun ask(h: Hyphens, text: String, start: Int, end: Int): IntArray {
        val into = IntList()
        h.points(text.toCharArray(), start, end, "ro", into)
        return IntArray(into.size) { into[it] }
    }

    @Test fun aReadingsPointsComeBackAtItsNextOpeningWithNothingBrokenAgain() {
        val first = Hyphens()
        val line = "o frumoasă dimineață de primăvară"
        val words = listOf(2 to 10, 11 to 20, 24 to 33)
        val points = words.map { (a, b) -> ask(first, line, a, b) }
        assertEquals(3L, first.fresh.get())
        val kept = first.end()!!

        val next = Hyphens()
        next.begin(kept) { it() }
        // The same words, found at other places of other text: from what was kept.
        val other = "  dimineață, frumoasă, primăvară"
        val again = listOf(2 to 11, 13 to 21, 23 to 32).map { (a, b) -> ask(next, other, a, b) }
        assertEquals(0L, next.fresh.get())
        assertArrayEquals(points[1], again[0])
        assertArrayEquals(points[0], again[1])
        assertArrayEquals(points[2], again[2])
        assertArrayEquals(RomanianSyllables.points("primăvară"), again[2])
    }

    @Test fun whatIsKeptIsInTheOrderFirstAskedAndANewCountBeginsAfter() {
        val h = Hyphens()
        ask(h, "primăvară", 0, 9)
        ask(h, "frumoasă", 0, 8)
        ask(h, "primăvară", 0, 9)
        val text = String(h.end()!!, Charsets.UTF_8).lines().drop(1).filter { it.isNotEmpty() }
        assertEquals(listOf("primăvară", "frumoasă"), text.map { it.split('\t')[1] })
        assertNull(h.end())
    }

    @Test fun pointsKeptOnAnotherBuildOfTheSystemAreNotRead() {
        val h = Hyphens()
        ask(h, "primăvară", 0, 9)
        val kept = String(h.end()!!, Charsets.UTF_8)
        val other = kept.replaceFirst(Regex("^[^\n]*"), "libri hyphens 1 another-build").toByteArray(Charsets.UTF_8)
        val next = Hyphens()
        next.begin(other) { it() }
        ask(next, "primăvară", 0, 9)
        assertEquals(1L, next.fresh.get())
    }

    @Test fun aBrokenLineIsPassedOverAndTheRestRead() {
        val h = Hyphens()
        ask(h, "primăvară", 0, 9)
        ask(h, "frumoasă", 0, 8)
        val lines = String(h.end()!!, Charsets.UTF_8).split('\n').toMutableList()
        lines[1] = "ro\tprimăvară\t2,x"
        val next = Hyphens()
        next.begin(lines.joinToString("\n").toByteArray(Charsets.UTF_8)) { it() }
        ask(next, "frumoasă", 0, 8)
        assertEquals(0L, next.fresh.get())
        ask(next, "primăvară", 0, 9)
        assertEquals(1L, next.fresh.get())
    }
}
