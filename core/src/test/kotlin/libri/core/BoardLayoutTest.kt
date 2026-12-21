package libri.core

import libri.core.stats.BoardKind
import libri.core.stats.FinishedPeriod
import libri.core.stats.TileBox
import libri.core.stats.WallLayout
import libri.core.stats.boardsOffered
import libri.core.stats.favoriteSpan
import libri.core.stats.starsOn
import libri.core.stats.titleSize
import libri.core.stats.wallLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** test/board-layout.test.ts. */
class BoardLayoutTest {
    @Test fun shrinksALongTitle() {
        assertEquals(38.0, titleSize("2026"), 0.0)
        assertTrue(titleSize("My 2026 in books") < 31)
        assertEquals(22.0, titleSize("x".repeat(80)), 0.0)
    }

    @Test fun makesFavoritesBiggerOnlyWhenThereAreEnoughBooksForItToReadAsAChoice() {
        assertEquals(1, favoriteSpan(5.0, 4))
        assertEquals(3, favoriteSpan(5.0, 19))
        assertEquals(2, favoriteSpan(4.5, 19))
        assertEquals(1, favoriteSpan(3.5, 19))
        assertEquals(2, favoriteSpan(5.0, 57))
        assertEquals(1, favoriteSpan(4.0, 57))
        assertEquals(1, favoriteSpan(0.0, 19))
    }

    @Test fun putsTheStarsOnCoversBigEnoughToReadThemNoneOnTinyOnes() {
        assertEquals(listOf(true, true, true, false), listOf(90.0, 40.0, 24.0, 20.0).map { starsOn(it) })
    }

    // describe('the boards on offer')

    @Test fun offersYearOnlyForAPeriodTiersByStarsOnlyWithARatingTheWallAndOneBookAlways() {
        val rated = listOf(4.0, 0.0)
        val none = listOf(0.0, 0.0)
        val (wall, tiers, year, one) = listOf(BoardKind.WALL, BoardKind.TIERS, BoardKind.YEAR, BoardKind.ONE)
        assertEquals(listOf(wall, tiers, year, one), boardsOffered(rated, FinishedPeriod.YEAR))
        assertEquals(listOf(wall, year, one), boardsOffered(none, FinishedPeriod.MONTH))
        assertEquals(listOf(wall, tiers, one), boardsOffered(rated, FinishedPeriod.ALL))
    }
}

/**
 * The Wall's covers at their own shapes (a book 2:3, an audiobook square) in rows filling a box, here 320 by 340 units (a
 * picture's room under its title).
 */
class WallLayoutTest {
    private val book = 1.5
    private val audio = 1.0
    private val width = 320.0
    private val height = 340.0

    private fun ones(n: Int) = List(n) { 1 }

    /** Every box inside the box given, none over another. */
    private fun sound(g: WallLayout, width: Double = this.width, height: Double = this.height) {
        val boxes = g.tiles.map { TileBox(it.x, it.y, it.w, it.h) } + listOfNotNull(g.moreTile)
        for (b in boxes) {
            assertTrue(b.x >= -0.01)
            assertTrue(b.y >= -0.01)
            assertTrue(b.x + b.w <= width + 0.01)
            assertTrue(b.y + b.h <= height + 0.01)
        }
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val a = boxes[i]
            val b = boxes[j]
            assertTrue(a.x + a.w <= b.x + 0.01 || b.x + b.w <= a.x + 0.01 || a.y + a.h <= b.y + 0.01 || b.y + b.h <= a.y + 0.01)
        }
    }

    @Test fun keepsEachCoversOwnShapeBooksAndAudiobooksTogether() {
        val tall = List(23) { if (it % 4 == 1) audio else book }
        val g = wallLayout(tall, ones(23), width, height)
        assertEquals(23, g.tiles.size)
        for (t in g.tiles) assertEquals("cover ${t.index}", tall[t.index], t.h / t.w, 1e-6)
        // Covers side by side in a row stand one height: no audiobook short of the books beside it.
        for (row in g.tiles.groupBy { Math.round(it.y) }.values) assertEquals(1, row.map { Math.round(it.h * 100) }.toSet().size)
        sound(g)
    }

    @Test fun fullRowsFillTheWidthAndTheRowsFillTheHeight() {
        val tall = List(30) { if (it % 3 == 0) audio else book }
        val g = wallLayout(tall, ones(30), width, height)
        val rows = g.tiles.groupBy { Math.round(it.y) }.toSortedMap().values.toList()
        for (row in rows.dropLast(1)) assertEquals(width, row.maxOf { it.x + it.w } - row.minOf { it.x }, 0.01)
        val top = g.tiles.minOf { it.y }
        val bottom = g.tiles.maxOf { it.y + it.h }
        assertTrue("the rows fill most of the height: ${bottom - top}", bottom - top > height * 0.9)
        sound(g)
    }

    @Test fun aShortLastRowStandsInTheMiddle() {
        val g = wallLayout(List(7) { book }, ones(7), width, height)
        val rows = g.tiles.groupBy { Math.round(it.y) }.toSortedMap().values.toList()
        val last = rows.last()
        val left = last.minOf { it.x }
        val right = width - last.maxOf { it.x + it.w }
        assertEquals(left, right, 0.05)
        sound(g)
    }

    @Test fun aFewBooksAreBigAndInTheMiddle() {
        val one = wallLayout(listOf(book), listOf(1), width, height)
        val only = one.tiles.single()
        assertEquals(width / 2, only.x + only.w / 2, 0.05)
        assertTrue("as tall as the box, or as wide: ${only.w} × ${only.h}", only.h > height - 1 || only.w > width - 1)
        sound(one)
        val three = wallLayout(listOf(book, audio, book), ones(3), width, height)
        assertTrue(three.tiles.all { it.w > 80 })
        sound(three)
        assertEquals(0, wallLayout(emptyList(), emptyList(), width, height).tiles.size)
    }

    @Test fun favoritesStandInTallerRowsWhenThereAreEnoughBooks() {
        val stars = listOf(5.0, 5.0, 4.5, 4.5, 4.0) + List(14) { 3.0 }
        val spans = stars.map { favoriteSpan(it, stars.size) }
        val g = wallLayout(List(stars.size) { book }, spans, width, height)
        val favorite = g.tiles.first { it.index == 0 }
        val plain = g.tiles.first { it.index == 10 }
        assertTrue("${favorite.h} against ${plain.h}", favorite.h > plain.h * 1.6)
        assertEquals(stars.size, g.tiles.size)
        sound(g)
    }

    @Test fun favoritesGiveWayBeforeAnyCoverIsLeftOut() { // a year of twelve, five at 5 stars: all twelve, not "+7"
        val stars = List(5) { 5.0 } + List(2) { 4.0 } + List(5) { 3.0 }
        val spans = stars.map { favoriteSpan(it, stars.size) }
        val tall = List(stars.size) { if (it % 4 == 3) audio else book }
        val g = wallLayout(tall, spans, width, 300.0)
        assertEquals(0, g.more)
        assertNull(g.moreTile)
        assertEquals(stars.size, g.tiles.size)
        val favorite = g.tiles.first { it.index == 0 }
        val plain = g.tiles.first { it.index == 11 }
        assertTrue("${favorite.h} against ${plain.h}", favorite.h >= plain.h)
        sound(g, height = 300.0)
    }

    @Test fun leavesNoCoverAloneOnARowAndFillsTheBox() { // a year of twelve as shared: no lone favorite in the middle
        val stars = listOf(5.0, 5.0, 5.0, 5.0, 5.0, 4.5, 4.0, 4.0, 3.5, 2.5, 1.5, 0.5)
        val tall = listOf(book, book, book, book, book, audio, audio, book, book, book, book, audio)
        val spans = stars.map { favoriteSpan(it, stars.size) }
        val g = wallLayout(tall, spans, width, 320.0)
        assertEquals(0, g.more)
        assertEquals(stars.size, g.tiles.size)
        val rows = g.tiles.groupBy { Math.round(it.y * 10) }.toSortedMap().values.toList()
        // A favorite never stands alone on a row while other favorites of its size are on the wall.
        for (row in rows) if (row.size == 1) assertTrue("a cover alone on its row: ${row.single().index}", spans.count { it == spans[row.single().index] } == 1)
        // Every row in the middle; the covers fill the box's height or its width.
        for (row in rows) assertEquals("a row in the middle", row.minOf { it.x }, width - row.maxOf { it.x + it.w }, 0.5)
        val tallest = g.tiles.maxOf { it.y + it.h } - g.tiles.minOf { it.y }
        val widest = rows.maxOf { row -> row.maxOf { it.x + it.w } - row.minOf { it.x } }
        assertTrue("the box filled: $tallest high, $widest wide", tallest > 320.0 * 0.98 || widest > width * 0.98)
        // The favorites stand in rows of their own, bigger than the rest.
        assertTrue(g.tiles.first { it.index == 0 }.h > g.tiles.first { it.index == 11 }.h * 1.6)
        sound(g, height = 320.0)
    }

    @Test fun countsTheRestOnALastTileWhenTheCoversWouldGetTooSmallToRead() {
        val tall = List(200) { if (it % 5 == 0) audio else book }
        val g = wallLayout(tall, ones(200), width, 200.0)
        assertTrue(g.more > 0)
        assertNotNull(g.moreTile)
        assertEquals(200, g.tiles.size + g.more)
        assertTrue(g.tiles.all { it.w >= 26 - 0.01 })
        sound(g, height = 200.0)
    }

    @Test fun aRowOfAudiobooksAloneIsSquares() {
        val g = wallLayout(List(6) { audio }, ones(6), width, height)
        for (t in g.tiles) assertEquals(t.w, t.h, 1e-6)
        assertTrue(g.tiles.map { it.y }.distinct().size <= 3)
        assertTrue(abs(g.tiles.minOf { it.x } - (width - g.tiles.maxOf { it.x + it.w })) < 0.05)
        sound(g)
    }
}
