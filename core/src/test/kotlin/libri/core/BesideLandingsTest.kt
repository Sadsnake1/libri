package libri.core

import libri.core.sync.BesideLandings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Landings beside remembered (the review of 19 December, item 21; its review of 20 December, 1.2): the same jump asked
 * again is answered from the first, a nearby one is not (it is searched for), and the distance said is from the place
 * asked now.
 */
class BesideLandingsTest {
    private fun toAudio(from: Double, at: Double) = BesideLandings.Landing(false, from, at, 0, 1000L, null)
    private fun toBook(from: Double, at: Double) = BesideLandings.Landing(true, from, at, 0, 0L, "/6/4!/4/2")

    @Test fun theSameJumpAgainIsAnsweredAndANearbyOneIsNot() {
        val b = BesideLandings()
        b.keep("pair", toAudio(from = 10_000.0, at = 9_620.0))
        assertNotNull("the same sentence", b.near("pair", false, 10_000.0))
        assertNull("a sentence 100 characters on is searched for", b.near("pair", false, 10_100.0))
        assertNull("the other way", b.near("pair", true, 10_000.0))
        assertNull("another pair, or this one made again", b.near("pair made again", false, 10_000.0))
        b.keep("pair", toBook(from = 600.0, at = 630.0))
        assertNotNull("to the book, the same second, a little played on", b.near("pair", true, 603.0))
        assertNull("30 s played on: searched for", b.near("pair", true, 630.0))
    }

    @Test fun theDistanceSaidIsFromThePlaceAskedNow() {
        val audio = toAudio(from = 10_000.0, at = 9_620.0)
        // 380 characters before, at 0.069 s a character: 26 s earlier, whatever the pair's guess was.
        assertEquals(-26.22, BesideLandings.awayS(audio, 10_000.0, 0.069), 0.001)
        val book = toBook(from = 600.0, at = 630.0)
        assertEquals(30.0, BesideLandings.awayS(book, 600.0, 0.069), 0.0)
        assertEquals("asked again 3 s on: 27 s later", 27.0, BesideLandings.awayS(book, 603.0, 0.069), 0.0)
    }

    @Test fun theLatestLandingFromAPlaceIsKeptAndTheOldestLetGo() {
        val b = BesideLandings()
        b.keep("pair", toBook(from = 600.0, at = 570.0))
        b.keep("pair", toBook(from = 600.0, at = 660.0))
        assertEquals(660.0, b.near("pair", true, 600.0)!!.at, 0.0)
        for (i in 1..BesideLandings.MOST) b.keep("pair", toBook(from = 10_000.0 + 100.0 * i, at = 0.0))
        assertNull("the oldest let go", b.near("pair", true, 600.0))
        assertNotNull(b.near("pair", true, 10_000.0 + 100.0 * BesideLandings.MOST))
    }
}
