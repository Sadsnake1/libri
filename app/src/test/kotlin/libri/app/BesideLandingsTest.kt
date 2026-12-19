package libri.app

import libri.app.audio.BesideLandings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Covered stretches remembered with the pair (the review of 19 December, item 21): a jump that landed beside is kept, so
 * the next jump from the same place goes there with no search; a jump from elsewhere, the other way or of another pair
 * searches as before.
 */
class BesideLandingsTest {
    private fun landing(toBook: Boolean, from: Double, awayS: Double = -40.0) =
        BesideLandings.Landing(toBook, from, 0, 1000L, if (toBook) "/6/4!/4/2" else null, awayS)

    @Test fun aSecondTapOnTheSamePlaceIsAnsweredFromTheFirst() {
        val b = BesideLandings()
        b.keep("pair", landing(toBook = false, from = 10_000.0))
        val again = b.near("pair", false, 10_100.0, 435.0)
        assertNotNull(again)
        assertEquals(-40.0, again!!.awayS, 0.0)
        assertNull("farther than the reach", b.near("pair", false, 11_000.0, 435.0))
        assertNull("the other way", b.near("pair", true, 10_000.0, 435.0))
        assertNull("another pair", b.near("other", false, 10_000.0, 435.0))
    }

    @Test fun theLatestLandingFromAPlaceIsKeptAndTheOldestLetGo() {
        val b = BesideLandings()
        b.keep("pair", landing(toBook = true, from = 600.0, awayS = -30.0))
        b.keep("pair", landing(toBook = true, from = 600.0, awayS = 60.0))
        assertEquals(60.0, b.near("pair", true, 600.0, 30.0)!!.awayS, 0.0)
        for (i in 1..BesideLandings.MOST) b.keep("pair", landing(toBook = true, from = 10_000.0 + 100.0 * i))
        assertNull("the oldest let go", b.near("pair", true, 600.0, 30.0))
        assertNotNull(b.near("pair", true, 10_000.0 + 100.0 * BesideLandings.MOST, 30.0))
    }
}
