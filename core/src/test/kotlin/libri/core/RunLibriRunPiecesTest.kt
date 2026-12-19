package libri.core

import libri.core.game.Art
import libri.core.game.Binding
import libri.core.game.Book
import libri.core.game.BookKind
import libri.core.game.BookRect
import libri.core.game.CASES
import libri.core.game.DISC_PILE
import libri.core.game.PIECES
import libri.core.game.ROW
import libri.core.game.boxSet
import libri.core.game.cardCatalog
import libri.core.game.casePile
import libri.core.game.cassette
import libri.core.game.clothSpeaker
import libri.core.game.discCase
import libri.core.game.discPile
import libri.core.game.facing
import libri.core.game.hifiStack
import libri.core.game.onCases
import libri.core.game.record
import libri.core.game.recordCrate
import libri.core.game.reelRecorder
import libri.core.game.tapePlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run Libri Run's pieces beside the books (run-libri-run-pieces, PIECES.md): their drawings, the prototype's. */
class RunLibriRunPiecesTest {
    /**
     * A line of PIECES.md's table of pieces: the rows a piece makes (its height), its width at a row in a variant, how
     * many variants it has (the prototype's `vars`), its tones, and whether it is two things in two tones.
     */
    class Entry(val id: String, val rows: List<Int>, val variants: Int, val tones: List<String>, val two: Boolean, val width: (Int, Int) -> Int)

    companion object {
        private val T3 = listOf(Binding.CLOTH, Binding.GRAY, Binding.LEATHER)
        private val CLOTH = listOf(Binding.CLOTH)
        private val TALL = (8..12).toList()
        private val LOW = (4..8).toList()

        val TABLE = listOf(
            Entry("facing", TALL, 3, T3, false) { r, _ -> 4 * r },
            Entry("boxset", TALL, 4, T3, false) { _, v -> intArrayOf(38, 44, 46, 50)[v] },
            Entry("binder", TALL, 1, T3, false) { _, _ -> 14 },
            Entry("binders", TALL, 1, T3, true) { _, _ -> 28 },
            Entry("catalog", listOf(8), 1, CLOTH, false) { _, _ -> 48 },
            Entry("archive", listOf(6), 1, T3, false) { _, _ -> 32 },
            Entry("bundle", listOf(3), 3, CLOTH, false) { _, v -> 36 + 4 * v },
            Entry("cassette", LOW, 6, T3, false) { _, _ -> 38 },
            Entry("cassetteW", LOW, 6, T3, false) { _, _ -> 38 },
            Entry("cassetteB", LOW, 6, T3, false) { _, _ -> 38 },
            Entry("video", listOf(4), 1, listOf(Binding.LEATHER, Binding.GRAY), false) { _, _ -> 44 },
            Entry("tapeplayer", listOf(5), 1, CLOTH, false) { _, _ -> 66 },
            Entry("pocket", listOf(7), 1, listOf(Binding.CLOTH, Binding.GRAY), false) { _, _ -> 30 },
            Entry("reelbox", listOf(7), 1, T3, false) { _, _ -> 42 },
            Entry("twohigh", listOf(8), 1, T3, true) { _, _ -> 38 },
            Entry("disccase", listOf(5), 1, T3, false) { _, _ -> 34 },
            Entry("single", listOf(5), 1, T3, false) { _, _ -> 30 },
            Entry("floppy", listOf(5), 1, T3, false) { _, _ -> 30 },
            Entry("crate", listOf(6), 1, CLOTH, false) { _, _ -> 54 },
            Entry("record", listOf(7, 8), 1, T3, false) { r, _ -> 6 * r },
            Entry("amp", listOf(4), 1, listOf(Binding.LEATHER, Binding.CLOTH), false) { _, _ -> 66 },
            Entry("deck", listOf(4), 1, CLOTH, false) { _, _ -> 66 },
            Entry("radio", listOf(6), 1, CLOTH, false) { _, _ -> 54 },
            Entry("smallspk", listOf(6), 1, T3, false) { _, _ -> 24 },
            Entry("speaker", (7..10).toList(), 1, T3, false) { _, _ -> 24 },
            Entry("clothspk", (7..10).toList(), 1, listOf(Binding.LEATHER), false) { _, _ -> 30 },
            Entry("hifi", listOf(8), 1, listOf(Binding.LEATHER), false) { _, _ -> 66 },
            Entry("reelrec", listOf(10), 1, CLOTH, false) { _, _ -> 48 },
        )

        /** Every drawing the table can ask for: its name, the width the table gives it, its rows, and the drawing. */
        val drawings: List<Triple<String, Pair<Int, Int>, Art>> by lazy {
            TABLE.flatMap { e ->
                e.rows.flatMap { r ->
                    e.tones.flatMap { t ->
                        (0 until e.variants).flatMap { v ->
                            val seconds = if (e.two) e.tones.filter { it != t } else listOf("")
                            seconds.map { t2 -> Triple("${e.id} row $r $t $v $t2", e.width(r, v) to r, PIECES.getValue(e.id).draw(r, t, v, t2)) }
                        }
                    }
                }
            }
        }
    }

    /** Every rectangle inside the box, and the box `w` by `rows` rows. */
    private fun holds(what: String, a: Art, w: Int, rows: Int) {
        assertEquals("$what: width", w.toDouble(), a.w, 0.0)
        assertEquals("$what: height", (rows * ROW).toDouble(), a.h, 0.0)
        for (r in a.rects) {
            assertTrue("$what: ${r.x},${r.y} ${r.w}x${r.h} in ${a.w} x ${a.h}", r.w > 0 && r.h > 0 && r.x >= 0 && r.y >= 0 && r.x + r.w <= a.w + 1e-9 && r.y + r.h <= a.h + 1e-9)
        }
    }

    @Test fun everyPieceInEveryToneAndSizeIsTheTablesWidthWholeRowsHighAndDrawnInsideItsBox() {
        assertEquals(TABLE.map { it.id }.toSet(), PIECES.keys)
        for ((what, size, art) in drawings) holds(what, art, size.first, size.second)
        assertTrue(drawings.size > 240)
        // The audio sections' own piles: cassette cases a row each, two disc cases a row, at every length they are given.
        for (w in 34..50) for (n in 1..8) for (k in 0..7) holds("cases $w $n $k", casePile(w.toDouble(), n, k), w, n)
        for (w in 28..40) for (rows in 3..5) for (k in 0..7) holds("disc cases $w $rows $k", discPile(w.toDouble(), rows * 2, k), w, rows)
    }

    @Test fun theCatalogIsTheTable() {
        assertEquals(TABLE.map { it.id }, PIECES.keys.toList())
        for (e in TABLE) {
            val p = PIECES.getValue(e.id)
            assertEquals(e.id, e.rows, p.rows.toList())
            assertEquals(e.id, e.variants, p.variants)
            assertEquals(e.id, e.tones, p.tones)
            assertEquals(e.id, e.two, p.two)
            for (r in e.rows) for (v in 0 until e.variants) assertEquals("${e.id} on row $r, variant $v", e.width(r, v), p.width(r, v))
            // Nothing small: three rows at least.
            assertTrue(e.id, p.rows.min() >= 3)
        }
        // One width whatever the row and variant for all but these, which then have none of their own.
        assertEquals(setOf("facing", "boxset", "bundle", "record"), PIECES.values.filter { it.w == 0 }.map { it.id }.toSet())
        for (p in PIECES.values) if (p.w > 0) for (r in p.rows) for (v in 0 until p.variants) assertEquals(p.id, p.w, p.width(r, v))
    }

    /** The sum of x + 3y + 7w + 11h + 13 tone over the rectangles: one number that changes when any of them does. */
    private fun sum(a: Art): Double = a.rects.sumOf { it.x + 3 * it.y + 7 * it.w + 11 * it.h + 13 * it.tone }

    @Test fun drawingsAreThePrototypesRectangleForRectangle() {
        // Read from the prototype: the box, how many rectangles, and their sum.
        fun same(what: String, a: Art, w: Int, h: Int, count: Int, total: Double) {
            assertEquals(what, w.toDouble(), a.w, 0.0)
            assertEquals(what, h.toDouble(), a.h, 0.0)
            assertEquals(what, count, a.rects.size)
            assertEquals(what, total, sum(a), 1e-6)
        }
        same("cassette cloth 0", cassette(Binding.CLOTH, 0), 38, 24, 16, 3379.5)
        same("cassette leather 2", cassette(Binding.LEATHER, 2), 38, 24, 14, 2709.25)
        same("tape player", tapePlayer(), 66, 30, 84, 15568.5)
        same("reel recorder", reelRecorder(), 48, 60, 114, 20994.0)
        same("record 48 leather", record(48.0, Binding.LEATHER), 48, 48, 78, 21330.0)
        same("card catalog", cardCatalog(), 48, 48, 37, 8059.5)
        same("case pile", casePile(38.0, 4, 3), 38, 24, 15, 3609.0)
        same("disc pile", discPile(32.0, 10, 5), 32, 30, 20, 5595.5)
        same("facing gray frame", facing(40.0, 60.0, Binding.GRAY, 4), 40, 60, 10, 4626.5)
        same("boxed set leather", boxSet(4, 12.0, 66.0, Binding.LEATHER), 50, 66, 18, 6518.5)
        same("hi-fi stack", hifiStack(), 66, 48, 51, 11391.0)
        same("crate", recordCrate(), 54, 36, 19, 4975.0)
        same("disc case gray", discCase(Binding.GRAY), 34, 30, 40, 7401.0)
        same("cloth speaker 54", clothSpeaker(54.0), 30, 54, 18, 5005.5)
        same("big window on cases", onCases(cassette(Binding.GRAY, 1), 7, 5), 38, 42, 28, 6749.25)
        // The first cassette, whole: its body, the label, the title, the window, its two reels, the plate and its holes.
        val first = cassette(Binding.CLOTH, 0).rects.joinToString(" ") { "${it.x},${it.y},${it.w},${it.h},${it.tone}" }
        assertEquals(
            "0.0,0.0,38.0,24.0,0 1.0,1.0,36.0,22.0,1 0.0,0.0,0.5,0.5,1 37.5,0.0,0.5,0.5,1 3.0,3.0,32.0,13.0,0 4.0,4.0,30.0,11.0,1 " +
                "6.0,5.5,20.0,1.5,0 9.0,9.0,20.0,5.0,0 11.0,10.0,3.0,3.0,1 24.0,10.0,3.0,3.0,1 15.5,11.0,7.0,1.0,3 8.0,18.0,22.0,1.0,0 " +
                "8.0,18.0,1.0,6.0,0 29.0,18.0,1.0,6.0,0 12.5,20.5,1.5,1.5,0 24.0,20.5,1.5,1.5,0",
            first,
        )
    }

    private fun rectsOf(rects: List<BookRect>) = rects.joinToString(" ") { "${it.x},${it.y},${it.w},${it.h},${it.tone}" }

    @Test fun aPieceOnTheShelfIsDrawnAsItsKind() {
        val book = Book(100.0, 38.0, 7 * ROW, BookKind.PIECE, 3, 0, Binding.GRAY, "cassetteB")
        assertEquals(rectsOf(onCases(cassette(Binding.GRAY, 2), 7, 3).rects), rectsOf(book.rects.toList()))
        val pair = Book(0.0, 28.0, 9 * ROW, BookKind.PIECE, 0, 0, Binding.LEATHER, "binders", Binding.CLOTH)
        assertEquals(rectsOf(PIECES.getValue("binders").draw(9, Binding.LEATHER, 0, Binding.CLOTH).rects), rectsOf(pair.rects.toList()))
        val cases = Book(0.0, 41.0, 6 * ROW, BookKind.PIECE, 5, 0, "", CASES)
        assertEquals(rectsOf(casePile(41.0, 6, 5).rects), rectsOf(cases.rects.toList()))
        val discs = Book(0.0, 33.0, 4 * ROW, BookKind.PIECE, 2, 0, "", DISC_PILE)
        assertEquals(rectsOf(discPile(33.0, 8, 2).rects), rectsOf(discs.rects.toList()))
    }
}
