package libri.core

import libri.core.game.AUDIO
import libri.core.game.BOOKISH
import libri.core.game.Binding
import libri.core.game.Book
import libri.core.game.BookKind
import libri.core.game.CASES
import libri.core.game.DISC_PILE
import libri.core.game.FAMILIES
import libri.core.game.Family
import libri.core.game.GROW
import libri.core.game.PIECES
import libri.core.game.ROW
import libri.core.game.Rolls
import libri.core.game.Shelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run Libri Run's stretches filled (run-libri-run-pieces, PIECES.md "Filling one stretch"). */
class RunLibriRunShelfTest {
    companion object {
        /** A book section, the game's first, and the three audio sections. */
        fun sections(): List<Family> = listOf(FAMILIES[0], FAMILIES[AUDIO], FAMILIES[AUDIO + 1], FAMILIES[AUDIO + 2])
    }

    /** A shelf from `seed`, nothing dealt yet. */
    private fun shelf(seed: Int) = Shelf(ArrayList(), Rolls(seed), "", "", -1, emptyList())

    @Test fun aStretchIsCoveredExactlyNeverShorterAndOnlyAnAudioSectionMakesItLongerBy24AtMost() {
        var stretches = 0
        var pieces = 0
        var longer = 0
        for (f in sections()) {
            val audio = f.band != null
            val rows = f.band ?: 3..18
            for (seed in 1..12) {
                val s = shelf(seed)
                var x = -60.0
                for (length in 8..260 step 3) for (row in rows) {
                    val from = s.books.size
                    val made = s.fill(x, length, row, f)
                    stretches++
                    assertTrue("$length on row $row made $made", made >= length)
                    if (made > length) {
                        longer++
                        assertTrue("only an audio section makes a stretch longer", audio)
                        assertTrue("$length made $made", made <= length + GROW)
                    }
                    // Left to right, from the stretch's start to its end, no gap and no overlap, each as tall as its row.
                    val dealt = s.books.subList(from, s.books.size)
                    var at = x
                    for (b in dealt) {
                        assertEquals("$length on row $row", at, b.x, 1e-9)
                        assertTrue(b.w > 0)
                        assertEquals(row * ROW, b.height)
                        at += b.w
                    }
                    assertEquals("$length on row $row", x + made, at, 1e-9)
                    // No piece twice in one stretch (the piles apart), and each at its width on this row.
                    val ids = dealt.filter { it.kind == BookKind.PIECE && it.piece != CASES && it.piece != DISC_PILE }.map { it.piece }
                    assertEquals(ids.distinct(), ids)
                    for (b in dealt.filter { it.kind == BookKind.PIECE && it.piece in PIECES }) {
                        pieces++
                        val p = PIECES.getValue(b.piece)
                        assertTrue("${b.piece} on row $row", row in p.rows && b.piece in f.pieces)
                        assertEquals(p.width(row, b.layout).toDouble(), b.w, 0.0)
                    }
                    x += made
                }
            }
        }
        assertTrue(stretches > 10000 && pieces > 5000 && longer > 500)
    }

    @Test fun everythingDealtIsDrawnInsideItsBox() {
        for (f in sections()) {
            val s = shelf(7)
            var x = 0.0
            for (length in 20..200 step 7) for (row in f.band ?: 3..18) x += s.fill(x, length, row, f)
            for (b in s.books) for (r in b.rects) {
                // A pile of books lying flat keeps a unit of air at its right.
                val w = if (b.kind == BookKind.PILE) b.w - 1 else b.w
                assertTrue("${b.piece} ${b.kind}: ${r.x},${r.y} ${r.w}x${r.h} in ${b.w} x ${b.height}", r.x >= 0 && r.y >= 0 && r.x + r.w <= w + 1e-9 && r.y + r.h <= b.height + 1e-9)
            }
        }
    }

    @Test fun theSectionsOwnPilesFillInWhereTheyFitAndBooksElsewhere() {
        val (book, tapes, discs, hifi) = sections()
        fun dealt(f: Family, row: Int): List<Book> {
            val s = shelf(3)
            var x = 0.0
            for (length in 20..200 step 5) x += s.fill(x, length, row, f)
            return s.books
        }
        assertTrue(dealt(tapes, 6).any { it.piece == CASES })
        assertTrue(dealt(discs, 4).any { it.piece == DISC_PILE })
        assertTrue("no disc pile over row 5", dealt(discs, 7).none { it.piece == DISC_PILE })
        assertTrue(dealt(hifi, 8).none { it.piece == CASES || it.piece == DISC_PILE })
        assertTrue(dealt(book, 10).none { it.piece == CASES || it.piece == DISC_PILE })
        // Where nothing of its own fits, an audio section is filled in with books: standing from row 8, lying below.
        assertTrue(dealt(hifi, 8).any { it.kind == BookKind.SPINE })
        assertTrue(dealt(hifi, 4).any { it.kind == BookKind.PILE })
        // A cases pile is 34 to 50 long, a disc case pile 28 to 40.
        for (b in dealt(tapes, 6).filter { it.piece == CASES }) assertTrue("${b.w}", b.w in 34.0..50.0)
        for (b in dealt(discs, 4).filter { it.piece == DISC_PILE }) assertTrue("${b.w}", b.w in 28.0..40.0)
    }

    @Test fun aStretchOfBooksLyingFlatIsPilesOf40To80CoveringItExactly() {
        // A book section with no pieces of its own: every stretch on rows 3 to 7 is books lying flat.
        val f = FAMILIES[0].let { Family(it.wMin, it.wMax, it.shares, it.layouts, it.weights, it.rest) }
        val s = shelf(13)
        var x = 0.0
        for (length in 8..400) for (row in 3..7) {
            val from = s.books.size
            assertEquals(length, s.fill(x, length, row, f))
            val piles = s.books.subList(from, s.books.size)
            assertTrue(piles.all { it.kind == BookKind.PILE && it.height == row * ROW })
            assertEquals("$length", maxOf(1, Math.round(length / 54.0).toInt()), piles.size)
            var at = x
            for (p in piles) {
                assertEquals(at, p.x, 1e-9)
                assertTrue("a pile ${p.w} long in $length", p.w <= 80 && (p.w >= 40 || length < 40))
                at += p.w
            }
            assertEquals(x + length, at, 1e-9)
            x += length
        }
    }

    @Test fun inABookSectionABinderSticksUpThreeTimesInTenElseABook() {
        for (f in FAMILIES.take(AUDIO)) {
            assertEquals(BOOKISH, f.pieces)
            val s = shelf(5)
            var binders = 0
            val tones = HashSet<String>()
            for (k in 0 until 3000) {
                val height = (9 + k % 9) * ROW
                val b = s.tall(k * 20.0, height, f)
                assertEquals(height, b.height)
                if (b.kind == BookKind.PIECE) {
                    assertEquals("binder", b.piece)
                    assertEquals(14.0, b.w, 0.0)
                    binders++
                    tones += b.tone
                } else {
                    assertEquals(BookKind.SPINE, b.kind)
                    assertTrue("${b.w}", b.w >= f.wMin && b.w <= f.wMin + 2)
                }
            }
            assertTrue("$binders of 3000", binders in 800..1000)
            assertEquals(setOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER), tones)
        }
    }

    @Test fun aBookSectionTakesAPieceInAboutHalfItsStretchesOneOrOnALongStretchTwo() {
        val book = sections()[0]
        val s = shelf(11)
        var x = 0.0
        var withPieces = 0
        var tries = 0
        for (k in 0 until 2000) {
            val from = s.books.size
            val length = 40 + (k * 37) % 160
            x += s.fill(x, length, 8 + k % 5, book)
            val n = s.books.subList(from, s.books.size).count { it.kind == BookKind.PIECE }
            assertTrue(n <= 2)
            if (n == 2) assertTrue(length >= 96)
            if (n > 0) withPieces++
            tries++
        }
        // A half of the stretches try, and nearly every one of these finds a piece that fits.
        assertTrue("$withPieces of $tries", withPieces in 850..1100)
    }
}
