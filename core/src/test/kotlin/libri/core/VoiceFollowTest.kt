package libri.core

import libri.core.reader.VoiceFollow
import libri.core.reader.VoiceFollow.Sight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose the page is while a voice reads the book (VoiceFollow): each thing a reader does, and what the page then does. */
class VoiceFollowTest {
    private var told = 0
    private val f = VoiceFollow { told++ }
    private var now = 100_000L

    private fun turn() = f.turned(turn = true, voices = false, now)
    private fun handed() = f.turned(turn = false, voices = false, now)
    private fun sees(s: Sight, quiet: Boolean = true) = f.sees(s, quiet, now)

    @Test fun aPageTurnedIsTheReadersAndTheVoiceIsOfferedTheWayBack() {
        turn()
        assertTrue(f.held)
        sees(Sight.GONE)
        assertTrue(f.lost)
        // Turned back to it, or the voice come to it.
        turn()
        sees(Sight.HERE)
        assertFalse(f.held || f.lost)
        assertEquals("told as it comes and goes", 2, told)
    }

    @Test fun turnedALittleEarlyNothingIsOffered() {
        turn()
        sees(Sight.NEAR)
        assertTrue(f.held)
        assertFalse(f.lost)
    }

    @Test fun theVoicesOwnTurnAndDriftAreNotTheReaders() {
        f.turns(now)
        now += 400
        turn()
        assertFalse(f.held)
        // One turn is its own, not the next, however soon.
        turn()
        assertTrue(f.held)
        f.follows()
        f.turned(turn = true, voices = true, now)
        assertFalse(f.held)
    }

    /** The letters made larger, and a page turned at once: the turn was taken for the new layout's and undone. */
    @Test fun aPageLaidOutAnewIsNobodysAndATurnRightAfterItIsTheReaders() {
        handed()
        assertFalse(f.held)
        now += 300
        turn()
        assertTrue(f.held)
    }

    /** A page gone to comes twice, quickly and then as its chapter has it: the page was pulled back to its top. */
    @Test fun aPageThatComesTwiceIsNoTurn() {
        repeat(2) { handed(); now += 500 }
        assertFalse(f.held)
    }

    @Test fun aJumpsPageIsTheReadersHoweverLateItComes() {
        f.jumped(now)
        // The page left is still shown, with the voice on it.
        sees(Sight.HERE)
        assertTrue(f.held)
        now += 4000
        // Still not come: the voice goes on where it is, and the page is the reader's once it comes.
        sees(Sight.HERE)
        assertFalse(f.held)
        handed()
        assertTrue(f.held)
        sees(Sight.GONE)
        assertTrue(f.lost)
        handed()
        assertTrue(f.held)
    }

    @Test fun aJumpToThePageShownFollowsAgain() {
        f.jumped(now)
        now += 3000
        sees(Sight.HERE)
        assertFalse(f.held)
    }

    @Test fun scrolledByHandItWaitsForTheFingerAndTheGlide() {
        f.looked()
        sees(Sight.HERE)
        assertTrue(f.held)
        f.lifted()
        sees(Sight.HERE, quiet = false)
        assertTrue(f.held)
        sees(Sight.HERE)
        assertFalse(f.held)
        f.glides()
        assertTrue(f.held)
    }

    @Test fun putAwayItStaysAwayTillThePageFollowsAgain() {
        turn()
        sees(Sight.GONE)
        f.hush()
        assertFalse(f.lost)
        turn()
        sees(Sight.GONE)
        assertFalse(f.lost)
        sees(Sight.HERE)
        turn()
        sees(Sight.GONE)
        assertTrue(f.lost)
    }

    @Test fun theWayBackFollowsAtOnce() {
        turn()
        sees(Sight.GONE)
        f.follows()
        assertFalse(f.held || f.lost)
        handed()
        assertFalse(f.held)
    }
}
