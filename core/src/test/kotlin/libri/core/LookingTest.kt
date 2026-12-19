package libri.core

import libri.core.library.Looking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When Libri looks through the folders by itself, and which files it offers. */
class LookingTest {
    private val day = 24L * 60 * 60 * 1000

    @Test fun looksByItselfAtMostOnceADay() {
        assertTrue("never looked", Looking.byItself(lastLooked = 0L, now = 5 * day))
        assertFalse("an hour after", Looking.byItself(lastLooked = 5 * day, now = 5 * day + day / 24))
        assertTrue("a day after", Looking.byItself(lastLooked = 5 * day, now = 6 * day))
        // A clock set back (the last look in the future): looked at once, so a wrong clock never stops it for good.
        assertTrue(Looking.byItself(lastLooked = 9 * day, now = 5 * day))
    }

    @Test fun aFileLeftOutIsForgottenWhenGoneOrChanged() {
        val a = Looking.leftOutKey("a", 100, 7)
        val b = Looking.leftOutKey("b", 200, 8)
        val skipped = setOf(a, b, "old")
        // Still there as it was: kept. Gone (b): forgotten. Changed (a, a new size): forgotten, offered again as new.
        assertEquals(setOf(a), Looking.kept(skipped, listOf(Triple("a", 100L, 7L))))
        assertEquals(emptySet<String>(), Looking.kept(skipped, listOf(Triple("a", 101L, 7L))))
        // An older entry, the id alone, is kept while its file is there, whatever its size.
        assertEquals(setOf("old"), Looking.kept(skipped, listOf(Triple("old", 5L, 5L))))
        assertTrue(Looking.isLeftOut(skipped, "a", 100, 7))
        assertFalse("changed: a new file", Looking.isLeftOut(skipped, "a", 100, 9))
        assertTrue("the id alone", Looking.isLeftOut(skipped, "old", 1, 1))
    }
}
