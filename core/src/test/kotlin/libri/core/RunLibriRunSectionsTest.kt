package libri.core

import libri.core.game.AUDIO
import libri.core.game.BOOKISH
import libri.core.game.Book
import libri.core.game.BookKind
import libri.core.game.CASES
import libri.core.game.DISC_PILE
import libri.core.game.FAMILIES
import libri.core.game.FIELD_H
import libri.core.game.HOLE
import libri.core.game.PIECES
import libri.core.game.ROW
import libri.core.game.Top
import libri.core.game.UNITS_PER_POINT
import libri.core.game.Way
import libri.core.game.deal
import libri.core.game.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run Libri Run's sections: the books and the three audio sections taking turns (run-libri-run-pieces, PIECES.md "Sections"). */
class RunLibriRunSectionsTest {
    /**
     * One stretch as dealt: the score, section and row it was dealt at, the tops and books dealt with it and after it, and
     * how many moves of a pattern were left to come after it.
     */
    class Dealt(val score: Int, val family: Int, val row: Int, val tops: List<Top>, val books: List<Book>, val queued: Int)

    companion object {
        /**
         * A shelf `units` long dealt a stretch at a time, the score following as in the game, where the way is dealt 280
         * units ahead of Libri; what was dealt behind is let go as the game lets it go.
         */
        fun ahead(seed: Int, units: Double): List<Dealt> {
            var way: Way = newGame(0, FIELD_H, seed).way
            val out = ArrayList<Dealt>()
            while (way.dealtTo < units) {
                val score = maxOf(0, ((way.dealtTo - FIELD_H - 120) / UNITS_PER_POINT).toInt())
                val before = way
                val next = deal(way, way.dealtTo + 1, score)
                out += Dealt(score, before.family, before.row, next.tops.drop(before.tops.size), next.books.drop(before.books.size), next.queue.size)
                way = next.copy(tops = next.tops.takeLast(4), books = next.books.takeLast(4))
            }
            return out
        }

        val shelves: List<List<Dealt>> by lazy { (1..16).map { ahead(it, 40000.0) } }
    }

    private fun audio(family: Int) = family >= AUDIO

    @Test fun booksAndAudioTakeTurnsAndNoAudioSectionComesTwiceRunning() {
        val seen = HashSet<Int>()
        for (shelf in shelves) {
            val sections = ArrayList<Int>()
            for (d in shelf) if (sections.isEmpty() || sections.last() != d.family) sections += d.family
            assertTrue(sections.size >= 30)
            // A run starts in a book section; the first audio section comes after the first bookends.
            assertTrue(!audio(sections[0]))
            assertTrue(audio(sections[1]))
            for (i in 1 until sections.size) assertNotEquals("turn $i", audio(sections[i - 1]), audio(sections[i]))
            val audios = sections.filter { audio(it) }
            for (i in 1 until audios.size) assertNotEquals("audio section $i", audios[i - 1], audios[i])
            seen += sections
        }
        assertEquals(FAMILIES.indices.toSet(), seen)
    }

    @Test fun anAudioSectionComesDownToItsHomeRowAndOnceInItsBandStaysThere() {
        var startedAbove = 0
        for (shelf in shelves) {
            var i = 0
            while (i < shelf.size) {
                val f = shelf[i].family
                var end = i
                while (end < shelf.size && shelf[end].family == f) end++
                val band = FAMILIES[f].band
                if (band != null && end < shelf.size) {
                    val rows = shelf.subList(i, end).map { it.row }
                    val first = rows.indexOfFirst { it in band }
                    // A section that starts over its band comes down into it; a hi-fi section may start under its band, on
                    // row 3 (it cannot drop there), and climbs in when its moves take it up, or ends first.
                    if (rows[0] > band.last) assertTrue("section at $i never came down into its band: $rows", first >= 0)
                    if (first >= 0) for (r in rows.drop(first)) assertTrue("row $r out of $band", r in band)
                    else for (r in rows) assertTrue("row $r under $band", r < band.first)
                    if (rows[0] > band.last) {
                        startedAbove++
                        // Down toward its home row, seven rows at most at a time, until it is in its band.
                        val home = FAMILIES[f].home
                        for (k in 1..first) assertEquals(rows[k - 1] - minOf(7, rows[k - 1] - home), rows[k])
                    }
                }
                i = end
            }
        }
        assertTrue(startedAbove > 20)
    }

    @Test fun whatSticksUpInAnAudioSectionIsItsOwnWhereItCan() {
        val seen = HashMap<Int, MutableSet<String>>()
        for (shelf in shelves) for (d in shelf) {
            if (!audio(d.family) || d.tops.size < 2) continue
            val up = d.tops[1]
            // Stuck up: a top of its own, a row or two over the stretch.
            if (up.height == HOLE || up.height - d.tops[0].height !in listOf(ROW, 2 * ROW)) continue
            val b = d.books.first { it.x == up.x0 }
            assertEquals(up.x1 - up.x0, b.w, 0.0)
            val f = FAMILIES[d.family]
            val what = when {
                b.kind == BookKind.PIECE && b.piece in f.pieces -> {
                    val p = PIECES.getValue(b.piece)
                    assertTrue(b.piece, p.w in 1..44 && !p.two && up.height / ROW in p.rows)
                    "own"
                }
                b.piece == CASES -> { assertEquals(36.0, b.w, 0.0); "cases" }
                b.piece == DISC_PILE -> { assertEquals(32.0, b.w, 0.0); "discs" }
                b.piece == "binder" -> { assertTrue("binder at ${up.height}", up.height >= 48); "binder" }
                b.kind == BookKind.SPINE -> { assertTrue("book at ${up.height}", up.height >= 48); "book" }
                b.kind == BookKind.PILE -> { assertEquals(34.0, b.w, 0.0); assertTrue(up.height < 48); "pile" }
                else -> "else"
            }
            seen.getOrPut(d.family) { HashSet() } += what
        }
        // The tapes always have a cassette of their own that fits (rows 4 to 8, any tone): their pile of cases never sticks up.
        assertTrue("$seen", "own" in seen.getValue(AUDIO) && (seen.getValue(AUDIO) - setOf("own", "binder", "book")).isEmpty())
        assertTrue("$seen", seen.getValue(AUDIO + 1).containsAll(listOf("own", "discs")))
        assertTrue("$seen", seen.getValue(AUDIO + 2).contains("own"))
        assertTrue("$seen", seen.values.none { "else" in it })
    }

    @Test fun aSectionHasOnlyItsOwnPieces() {
        for (shelf in shelves) for (d in shelf) {
            val f = FAMILIES[d.family]
            for (b in d.books.filter { it.kind == BookKind.PIECE }) {
                if (audio(d.family)) assertTrue(b.piece, b.piece in f.pieces || b.piece == f.pile || b.piece == "binder")
                else assertTrue(b.piece, b.piece in BOOKISH)
            }
        }
    }

    @Test fun anAudioSectionIsMostlyItsOwnPiecesAndPiles() {
        var own = 0.0
        var all = 0.0
        for (shelf in shelves) for (d in shelf) {
            if (!audio(d.family)) continue
            val f = FAMILIES[d.family]
            val band = f.band!!
            if (d.row !in band) continue
            val stretch = d.tops[0]
            for (b in d.books) {
                if (b.x >= stretch.x1 || b.kind == BookKind.END) continue
                all += b.w
                if (b.kind == BookKind.PIECE && (b.piece in f.pieces || b.piece == f.pile)) own += b.w
            }
        }
        // 71% in the prototype's 300 shelves.
        assertTrue("${own / all}", own / all in 0.6..0.8)
    }

    @Test fun oneSeedDealsTheSameShelfEveryTime() {
        fun text(shelf: List<Dealt>) = shelf.joinToString("\n") { d ->
            "${d.family} ${d.row} " + d.tops.joinToString(" ") { "${it.x0}-${it.x1}:${it.height}" } + " | " +
                d.books.joinToString(" ") { "${it.kind}:${it.piece}:${it.tone}:${it.layout}:${it.turn}@${it.x}+${it.w}" }
        }
        assertEquals(text(ahead(9, 20000.0)), text(ahead(9, 20000.0)))
        assertNotEquals(text(ahead(9, 20000.0)), text(ahead(10, 20000.0)))
    }
}
