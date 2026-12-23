package libri.core

import libri.core.reader.VoiceScroll
import libri.engine.place.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scrolled text under a voice (VoiceScroll). */
class VoiceScrollTest {
    private val high = 2000f
    private val row = 70f

    /** A page of 60 rows read from its top, 3 s and eight words a row, at 60 frames a second: how far the text went in each frame. */
    private fun read(): List<Int> {
        val drift = VoiceScroll.Drift()
        var up = 0
        return (0 until 60 * 180).map { f ->
            val word = (f / 60f / 3 * 8).toInt()
            val top = word / 8 * row - up
            val px = drift.step(VoiceScroll.ahead(top, top + row, (word % 8 + 1) / 8f, high), row, 1 / 60f)
            up += px
            px
        }
    }

    @Test fun theTextDriftsUpAtTheVoicesPaceAndNeverByARow() {
        val moved = read()
        val at = moved.indexOfFirst { it > 0 }
        assertEquals("still till the voice comes low enough", high * VoiceScroll.ROW / row * 180, at.toFloat(), 60f)
        // Half a second at a time it goes as far as the voice does, 11.7 px, give or take a few.
        val pace = moved.drop(at + 240).chunked(30).dropLast(1).map { it.sum() }
        assertTrue("$pace", pace.all { it in 8..15 })
        assertTrue(moved.all { it in 0..2 })
        val stands = 60 * row - moved.sum()
        assertTrue("$stands", stands - high * VoiceScroll.ROW in -5f..60f)
    }

    @Test fun farBehindItComesThereSoonAndDoesNotSwingPast() {
        val drift = VoiceScroll.Drift()
        var left = 900f
        var most = 0
        repeat(90) { val px = drift.step(left, row, 1 / 60f); left -= px; most = maxOf(most, px) }
        assertEquals(0f, left, 90f)
        assertTrue("$most", most < 60)
        repeat(300) { left -= drift.step(left, row, 1 / 60f); assertTrue("$left", left > -2f) }
        assertEquals(0f, left, 2f)
        assertFalse(drift.moves)
    }

    @Test fun scrolledByHandTheTextStaysTillFollowingMovesNothingUnderTheEyes() {
        fun rejoins(top: Float) = VoiceScroll.rejoins(top, top + row, high)
        assertTrue("the voice comes down from the top", rejoins(0f))
        assertEquals("and the text stands still for it", 0f, VoiceScroll.ahead(0f, row, 1f, high), 0f)
        assertFalse("lower than its height, still in view", rejoins(high * 0.6f))
        assertTrue("about to go out of view", rejoins(high * 0.9f))
        // Cut by an edge, or past it, it is not in view: the way back is offered.
        for (top in listOf(-300f, -20f, high - 20f, high + 300f)) {
            assertFalse(VoiceScroll.seen(top, top + row, high))
            assertFalse(rejoins(top))
        }
    }

    @Test fun withNothingMovingTheTextMovesSeldomAndTheRowIsNeverLost() {
        var up = 0f
        var moves = 0
        val stood = (0 until 60).map { k ->
            val by = VoiceScroll.by(k * row - up, (k + 1) * row - up, high)
            if (by != 0f) { up += by; moves++ }
            k * row - up
        }
        assertTrue("$moves moves", moves in 1..3)
        assertTrue(stood.all { it >= 0f && it + row <= high })
    }

    @Test fun aRowAboveTheScreenIsBroughtBackDown() {
        assertEquals(-300f - high * VoiceScroll.ROW, VoiceScroll.ahead(-300f, -230f, 0f, high), 0.01f)
        assertEquals(-300f - high * VoiceScroll.STILL_ROW, VoiceScroll.by(-300f, -230f, high), 0.01f)
        assertEquals(0f, VoiceScroll.by(-300f, -230f, 0f), 0f)
        assertEquals(0f, VoiceScroll.ahead(-300f, -230f, 0f, 0f), 0f)
    }

    @Test fun onlyThePageUnderTheShownOneIsComeToByScrolling() {
        val next = Place(2, 40, 0)
        val end = Place(2, 60, 0)
        assertTrue(VoiceScroll.comesTo(next, end, false, Place(2, 59, 9)))
        assertFalse(VoiceScroll.comesTo(next, end, false, Place(2, 60, 0)))
        assertFalse(VoiceScroll.comesTo(next, end, false, Place(2, 200, 0)))
        // The chapter's last page is come to as far as the chapter goes; past a chapter's end the text does not run on.
        assertTrue(VoiceScroll.comesTo(next, null, false, Place(2, 200, 0)))
        assertFalse(VoiceScroll.comesTo(next, null, false, Place(3, 0, 0)))
        assertFalse(VoiceScroll.comesTo(next, end, true, Place(2, 41, 0)))
        assertFalse(VoiceScroll.comesTo(null, null, false, Place(2, 41, 0)))
    }
}
