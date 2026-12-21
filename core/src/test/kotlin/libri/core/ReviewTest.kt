package libri.core

import libri.core.model.Review
import libri.core.stats.REVIEW_LINE_MAX
import libri.core.stats.RateSaves
import libri.core.stats.halfStars
import libri.core.stats.parseReview
import libri.core.stats.rateSave
import libri.core.stats.starsLabel
import libri.core.stats.tapStar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/review.test.ts ("reviews"). */
class ReviewTest {
    @Test fun takesATapOnAStarAsThatManyAndATapAgainAsHalfOfItThenTheOneBelow() {
        assertEquals(4.0, tapStar(0.0, 4), 0.0)
        assertEquals(3.5, tapStar(4.0, 4), 0.0)
        assertEquals(3.0, tapStar(3.5, 4), 0.0)
        assertEquals(5.0, tapStar(3.0, 5), 0.0)
        assertEquals(0.5, tapStar(1.0, 1), 0.0)
        assertEquals(0.0, tapStar(0.5, 1), 0.0)
    }

    @Test fun holdsStarsToHalvesFrom0To5AndLabelsThem() {
        assertEquals(4.5, halfStars(4.26), 0.0)
        assertEquals(5.0, halfStars(7.0), 0.0)
        assertEquals(0.0, halfStars(-1.0), 0.0)
        assertEquals(0.0, halfStars(Double.NaN), 0.0)
        assertEquals("4.5", starsLabel(4.5))
        assertEquals("3", starsLabel(3.0))
        assertEquals("", starsLabel(0.0))
    }

    @Test fun readsAStoredReviewTrimsItsLineAndKeepsNothingEmpty() {
        assertEquals(REVIEW_LINE_MAX, parseReview(mapOf("stars" to 3, "finishedOn" to 5, "line" to "x".repeat(300)))!!.line.length)
        val words = parseReview(mapOf("stars" to 0, "line" to "Only words"))!!
        assertEquals(0.0, words.stars, 0.0)
        assertEquals(0L, words.finishedOn)
        assertEquals("Only words", words.line)
        assertNull(parseReview(mapOf("stars" to 0, "line" to "  ")))
        assertNull(parseReview(null))
        assertNull(parseReview("4 stars"))
    }

    /** What a Rate page saves as it closes or as Libri is left, by what was saved before and what it shows. */
    @Test fun aRatePageSavesNewStarsOrANewDayAndNothingElse() {
        val day = 1_765_000_000_000L
        val next = day + 86_400_000L
        fun r(stars: Double, on: Long) = Review(stars, on, "")
        // last saved, shown now, saved?
        val table = listOf(
            Triple(null, r(0.0, day), false),     // no stars, nothing before: nothing
            Triple(null, r(3.0, day), true),      // first stars
            Triple(r(3.0, day), r(3.0, day), false), // as saved: nothing (a close after a save on leaving)
            Triple(r(3.0, day), r(4.5, day), true),  // other stars
            Triple(r(3.0, day), r(3.0, next), true), // another day
            Triple(r(3.0, day), r(0.0, day), false), // stars taken off: not a removal
        )
        for ((last, now, saves) in table) {
            val got = rateSave(last, now, removed = false)
            if (saves) assertEquals("${last?.stars} to ${now.stars}", now, got!!.review) else assertNull("${last?.stars} to ${now.stars}", got)
        }
    }

    /** Remove review takes a saved review away; with none saved, or stars given again, there is nothing to remove. */
    @Test fun removeReviewTakesAwayWhatWasSaved() {
        val day = 1_765_000_000_000L
        val none = Review(0.0, day, "")
        val three = Review(3.0, day, "")
        assertNull(rateSave(three, none, removed = true)!!.review)
        assertNull("nothing was saved", rateSave(null, none, removed = true))
        assertNull("its stars are gone already", rateSave(none, none, removed = true))

        val saves = RateSaves()
        saves.answered(0, saves.toSave(0, three, removed = false)!!, worked = true)
        val gone = saves.toSave(0, none, removed = true)!!
        assertFalse("not rated any more", saves.rated(0))
        saves.answered(0, gone, worked = false)
        assertTrue("not removed after all", saves.rated(0))
        saves.answered(0, saves.toSave(0, none, removed = true)!!, worked = true)
        assertNull("removed once", saves.toSave(0, none, removed = true))
        assertEquals("the same stars again are new", 3.0, saves.toSave(0, three, removed = false)!!.review!!.stars, 0.0)
    }

    /** Rate one by one: a failed save leaves a page as its last save that worked, rated if one did. */
    @Test fun aFailedSaveOnRateOneByOneKeepsTheEarlierSaveThatWorked() {
        val day = 1_765_000_000_000L
        val saves = RateSaves()
        val three = saves.toSave(0, Review(3.0, day, ""), removed = false)!!
        saves.answered(0, three, worked = true)
        val four = saves.toSave(0, Review(4.0, day, ""), removed = false)!!
        saves.answered(0, four, worked = false)
        assertTrue("its three stars are stored", saves.rated(0))
        assertNull("three stars again: as stored, nothing to save", saves.toSave(0, Review(3.0, day, ""), removed = false))
        assertEquals(4.0, saves.toSave(0, Review(4.0, day, ""), removed = false)!!.review!!.stars, 0.0)

        val first = saves.toSave(1, Review(2.0, day, ""), removed = false)!!
        saves.answered(1, first, worked = false)
        assertFalse("nothing of it stored", saves.rated(1))

        // A later save on its way when an earlier one fails keeps its place.
        val a = saves.toSave(2, Review(2.0, day, ""), removed = false)!!
        val b = saves.toSave(2, Review(5.0, day, ""), removed = false)!!
        saves.answered(2, a, worked = false)
        assertNull("five stars are on their way", saves.toSave(2, Review(5.0, day, ""), removed = false))
        saves.answered(2, b, worked = true)
        assertTrue(saves.rated(2))
    }
}
