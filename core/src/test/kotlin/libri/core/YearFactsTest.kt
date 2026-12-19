package libri.core

import libri.core.stats.FinishedItem
import libri.core.stats.YearFactKind
import libri.core.stats.yearFacts
import org.junit.Assert.assertEquals
import org.junit.Test

private fun item(kind: String, stars: Double, author: String) =
    FinishedItem(key = "$kind:x", kind = kind, id = "x", title = "x", author = author, narrator = "", finishedOn = 0, stars = stars, line = "", hasCover = false)

/** test/year-facts.test.ts, but for the months' chart: this app's Year board shows covers by month instead. */
class YearFactsTest {
    @Test fun listsReadListenedAndTheAuthorsWithNoAverage() {
        val facts = yearFacts(listOf(item("book", 5.0, "A"), item("book", 4.0, "B"), item("audio", 3.0, "A"), item("book", 0.0, "C")))
        assertEquals(listOf("3 read", "1 listened", "3 authors"), facts.map { "${it.value} ${it.label}" })
        assertEquals(listOf(YearFactKind.READ, YearFactKind.LISTENED, YearFactKind.AUTHORS), facts.map { it.kind })
    }

    @Test fun leavesListenedOutWithNoAudiobooks() {
        val facts = yearFacts(listOf(item("book", 5.0, "A")) + List(56) { i -> item("book", 0.0, "Author ${i % 14}") })
        assertEquals(listOf(YearFactKind.READ, YearFactKind.AUTHORS), facts.map { it.kind })
        assertEquals("57", facts[0].value)
    }
}
