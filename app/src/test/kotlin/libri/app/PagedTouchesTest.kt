package libri.app

import libri.app.screens.reader.PagedTouches
import libri.app.screens.reader.PagedTouches.Companion.partStep
import libri.app.screens.reader.PagedTouches.Companion.stillStep
import libri.core.reader.PageMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A finger on a PDF's or a comic's pages (screens/reader/PagedTouches): how far a page pushed on past the edge it was
 * at turns it and which way, where a drag of scrolled pages with E-ink on moves them, and which part a swipe on a zoomed
 * page goes to, right to left included.
 */
class PagedTouchesTest {
    /** A pan begun with the page at its left and right edges as given, then its sideways steps the page could not take. */
    private fun pushed(atLeft: Boolean, atRight: Boolean, vararg left: Float) =
        PagedTouches.EdgePush().apply {
            start(atLeft, atRight)
            left.forEach { push(it) }
        }

    @Test fun pushingLeftPastTheRightEdgeHeadsForThePageOnTheRight() {
        val e = pushed(false, true, -30f, -40f)
        assertEquals(1, e.way)
        assertEquals(70f, e.past, 0f)
    }

    @Test fun pushingRightPastTheLeftEdgeHeadsForThePageOnTheLeft() {
        val e = pushed(true, false, 25f, 25f)
        assertEquals(-1, e.way)
        assertEquals(50f, e.past, 0f)
    }

    @Test fun anEdgeReachedDuringThePanDoesNotCount() {
        // At neither edge as the finger came down: the page reaches its right edge on the way and is pushed on.
        val e = pushed(false, false, -500f)
        assertEquals(0f, e.past, 0f)
        assertFalse(e.turns(1f))
    }

    @Test fun onlyTheEdgeThePageWasAtCounts() {
        // At its left edge, a push to the left goes past the right edge, which the page was not at.
        assertEquals(0f, pushed(true, false, -500f).past, 0f)
        assertEquals(0f, pushed(false, true, 500f).past, 0f)
    }

    @Test fun aPageNoWiderThanTheScreenTurnsEitherWay() {
        assertEquals(1, pushed(true, true, -100f).way)
        assertEquals(-1, pushed(true, true, 100f).way)
    }

    @Test fun aPushBackTheOtherWayStartsTheCountOver() {
        val e = pushed(true, true, -100f, 30f)
        assertEquals(-1, e.way)
        assertEquals(30f, e.past, 0f)
    }

    @Test fun aStepThePageTakesAllOfStartsTheCountOver() {
        val e = pushed(false, true, -100f, -0.2f, -20f)
        assertEquals(1, e.way)
        assertEquals(20f, e.past, 0f)
    }

    @Test fun aPushTurnsOnlyPastSeventyDp() {
        assertFalse(pushed(false, true, -70f).turns(1f))
        assertTrue(pushed(false, true, -71f).turns(1f))
        // At three pixels to the dp the same push is three times as long.
        assertFalse(pushed(false, true, -100f, -110f).turns(3f))
        assertTrue(pushed(false, true, -100f, -111f).turns(3f))
    }

    @Test fun aNewPanForgetsTheLastOnesPush() {
        val e = pushed(false, true, -300f)
        e.start(false, false)
        e.push(-300f)
        assertEquals(0, e.way)
        assertFalse(e.turns(1f))
    }

    @Test fun aClearedPushNoLongerTurns() {
        val e = pushed(false, true, -300f)
        e.clear()
        assertFalse(e.turns(1f))
    }

    @Test fun aShortEInkDragMovesNothing() {
        // 24 dp at two pixels to the dp: 48 px is not enough, 49 is.
        assertNull(stillStep(PageMove.DOWN, false, 0f, -48f, 2f))
        assertNull(stillStep(PageMove.ACROSS, false, 48f, 0f, 2f))
        assertEquals(true, stillStep(PageMove.DOWN, false, 0f, -49f, 2f))
    }

    @Test fun aDragUpMovesPagesScrolledDownForward() {
        assertEquals(true, stillStep(PageMove.DOWN, false, 0f, -100f, 1f))
        assertEquals(false, stillStep(PageMove.DOWN, false, 0f, 100f, 1f))
    }

    @Test fun pagesScrolledDownGoTheSameWayInARightToLeftBook() {
        assertEquals(true, stillStep(PageMove.DOWN, true, 0f, -100f, 1f))
        assertEquals(false, stillStep(PageMove.DOWN, true, 0f, 100f, 1f))
    }

    @Test fun aDragLeftMovesPagesScrolledAcrossForward() {
        assertEquals(true, stillStep(PageMove.ACROSS, false, -100f, 0f, 1f))
        assertEquals(false, stillStep(PageMove.ACROSS, false, 100f, 0f, 1f))
    }

    @Test fun aDragRightMovesPagesScrolledAcrossForwardInARightToLeftBook() {
        assertEquals(true, stillStep(PageMove.ACROSS, true, 100f, 0f, 1f))
        assertEquals(false, stillStep(PageMove.ACROSS, true, -100f, 0f, 1f))
    }

    @Test fun onlyTheDragAlongTheScrollCounts() {
        assertNull(stillStep(PageMove.DOWN, false, -500f, 10f, 1f))
        assertNull(stillStep(PageMove.ACROSS, false, 10f, -500f, 1f))
    }

    @Test fun aSwipeOnAZoomedEInkPageGoesAPartOnOrBack() {
        // Left or up goes on, right or down back; the longer way counts.
        assertEquals(true, partStep(-100f, 30f, false, 1f))
        assertEquals(false, partStep(100f, -30f, false, 1f))
        assertEquals(true, partStep(20f, -100f, false, 1f))
        assertEquals(false, partStep(-20f, 100f, false, 1f))
    }

    @Test fun aSwipeRightGoesOnInARightToLeftBookAndUpStillDoes() {
        assertEquals(true, partStep(100f, 0f, true, 1f))
        assertEquals(false, partStep(-100f, 0f, true, 1f))
        assertEquals(true, partStep(0f, -100f, true, 1f))
    }

    @Test fun aShortSwipeOnAZoomedPageMovesNothing() {
        // 24 dp at two pixels to the dp, as the scrolled pages' drag.
        assertNull(partStep(-48f, 0f, false, 2f))
        assertEquals(true, partStep(-49f, 0f, false, 2f))
    }
}
