package libri.core

import libri.core.paging.stillWheelStep
import org.junit.Assert.assertEquals
import org.junit.Test

/** How far a wheel turns at the finger's lift with E-ink on (core/paging/StillWheel): one row a swipe, or the row tapped. */
class StillWheelTest {
    // The picked row stands from 60 to 108 px; the rows above and below peek round it.
    private val top = 60f
    private val bottom = 108f

    @Test fun aSwipeUpTurnsOneOnAndASwipeDownOneBack() {
        assertEquals(1, stillWheelStep(dragged = true, downY = 120f, upY = 90f, pickedTop = top, pickedBottom = bottom))
        assertEquals(-1, stillWheelStep(dragged = true, downY = 90f, upY = 120f, pickedTop = top, pickedBottom = bottom))
    }

    @Test fun aLongSwipeStillTurnsOnlyOne() {
        assertEquals(1, stillWheelStep(dragged = true, downY = 160f, upY = 0f, pickedTop = top, pickedBottom = bottom))
        assertEquals(-1, stillWheelStep(dragged = true, downY = 0f, upY = 160f, pickedTop = top, pickedBottom = bottom))
    }

    @Test fun aSwipeThatComesBackToItsStartTurnsNothing() {
        assertEquals(0, stillWheelStep(dragged = true, downY = 84f, upY = 84f, pickedTop = top, pickedBottom = bottom))
    }

    @Test fun aSwipeIsReadByItsWayNotByWhereItEnds() {
        // A swipe down that ends on the row above is still one back; one up that ends below, one on.
        assertEquals(-1, stillWheelStep(dragged = true, downY = 10f, upY = 40f, pickedTop = top, pickedBottom = bottom))
        assertEquals(1, stillWheelStep(dragged = true, downY = 150f, upY = 120f, pickedTop = top, pickedBottom = bottom))
    }

    @Test fun aTapTurnsToTheRowItLandsOn() {
        assertEquals(-1, stillWheelStep(dragged = false, downY = 30f, upY = 32f, pickedTop = top, pickedBottom = bottom))
        assertEquals(1, stillWheelStep(dragged = false, downY = 140f, upY = 138f, pickedTop = top, pickedBottom = bottom))
    }

    @Test fun aTapOnThePickedRowTurnsNothing() {
        assertEquals(0, stillWheelStep(dragged = false, downY = 84f, upY = 84f, pickedTop = top, pickedBottom = bottom))
        assertEquals(0, stillWheelStep(dragged = false, downY = top, upY = top, pickedTop = top, pickedBottom = bottom))
        assertEquals(0, stillWheelStep(dragged = false, downY = bottom, upY = bottom, pickedTop = top, pickedBottom = bottom))
    }
}
