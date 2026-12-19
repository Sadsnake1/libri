package libri.core

import libri.core.stats.FinishedItem
import libri.core.stats.pickLine
import libri.core.stats.pickedOf
import libri.core.stats.setPicked
import libri.core.stats.togglePick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/share-pick.test.ts. */
class SharePickTest {
    private val shown = listOf("a", "b", "c", "d").map { key ->
        FinishedItem(key = key, kind = "book", id = key, title = key, author = "", narrator = "", finishedOn = 0, stars = 0.0, line = "", hasCover = false)
    }

    @Test fun startsWithEverythingShownPicked() {
        assertEquals(4, pickedOf(shown, emptySet()).size)
        assertEquals("4 of 4 picked", pickLine(4, 4))
    }

    @Test fun leavesABookOutOnATapAndTakesItBackOnTheNext() {
        val out = togglePick(emptySet(), "b")
        assertEquals(listOf("a", "c", "d"), pickedOf(shown, out).map { it.key })
        assertEquals(4, pickedOf(shown, togglePick(out, "b")).size)
    }

    @Test fun sharesOnlyWhatIsShownABookHiddenByTheFilterComesBackPicked() {
        val out = togglePick(emptySet(), "a")
        val filtered = shown.filter { it.key != "d" }
        assertEquals(listOf("b", "c"), pickedOf(filtered, out).map { it.key })
        assertEquals(listOf("b", "c", "d"), pickedOf(shown, out).map { it.key })
    }

    @Test fun setsAllAndNoneForTheBooksShownLeavingTheOthersAsTheyWere() {
        val out = setPicked(setOf("z"), listOf("a", "b", "c", "d"), false)
        assertEquals(0, pickedOf(shown, out).size)
        assertTrue("z" in out)
        assertEquals(4, pickedOf(shown, setPicked(out, listOf("a", "b", "c", "d"), true)).size)
    }
}
