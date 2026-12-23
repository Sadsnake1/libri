package libri.app

import libri.app.screens.reader.firstOfTwo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading direction beside Turn animation in Aa's Navigation: how the row is shared, in dp here. */
class FirstOfTwoTest {
    @Test fun twoOptionsTakeFivePartsOfThirteenBesideThree() {
        assertEquals(200, firstOfTwo(520, 128, 165))
    }

    @Test fun eachKeepsTheRoomItsWordsNeed() {
        assertEquals("the heading, wider than its part", 128, firstOfTwo(310, 128, 165))
        assertEquals("three long words, wider than theirs", 100, firstOfTwo(310, 80, 210))
        assertEquals("just enough for both", 128, firstOfTwo(293, 128, 165))
    }

    @Test fun oneAboveTheOtherWhereTheWordsDoNotFit() {
        assertNull(firstOfTwo(292, 128, 165))
    }
}
