package libri.core

import libri.core.reader.EINK_MAKERS
import libri.core.reader.isEinkMaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which device makers are offered E-ink on the first shelf (core/reader/EinkMakers). */
class EinkMakersTest {
    @Test fun theListIsTheMakersRead() {
        assertEquals(setOf("onyx", "boox", "bigme", "boyue", "likebook", "meebook", "viwoods", "inkbook", "hanvon"), EINK_MAKERS)
    }

    @Test fun eachMakerMatchesInAnyCase() {
        for (name in EINK_MAKERS) {
            assertTrue(name, isEinkMaker(name))
            assertTrue(name, isEinkMaker(name.uppercase()))
            assertTrue(name, isEinkMaker(name.replaceFirstChar { it.uppercase() }))
        }
        assertTrue(isEinkMaker("inkBOOK"))
    }

    @Test fun aMakerNamedWithMoreWordsMatches() {
        assertTrue(isEinkMaker("ONYX International"))
        assertTrue(isEinkMaker(" Bigme "))
        assertTrue(isEinkMaker("Hanvon-Tech"))
    }

    @Test fun othersDoNot() {
        assertFalse(isEinkMaker("samsung"))
        assertFalse(isEinkMaker("Samsung"))
        assertFalse(isEinkMaker("google"))
        assertFalse(isEinkMaker("Google"))
        assertFalse(isEinkMaker(""))
        assertFalse(isEinkMaker("   "))
        // A maker's name inside another word is not that maker.
        assertFalse(isEinkMaker("onyxware"))
    }
}
