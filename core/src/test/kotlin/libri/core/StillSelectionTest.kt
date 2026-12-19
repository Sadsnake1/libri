package libri.core

import libri.core.reader.STILL_SELECTION_MS
import libri.core.reader.drawSelectionNow
import libri.core.reader.wordsIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** With E-ink on, when a dragged selection is drawn again (core/reader/StillSelection). */
class StillSelectionTest {
    @Test fun theSameWordIsNeverDrawnAgain() {
        assertFalse(drawSelectionNow(lastDrawn = 1_000, now = 1_000 + STILL_SELECTION_MS, wordChanged = false))
        assertFalse(drawSelectionNow(lastDrawn = 1_000, now = 1_000_000, wordChanged = false))
    }

    @Test fun anotherWordWaitsForItsTime() {
        assertFalse(drawSelectionNow(lastDrawn = 1_000, now = 1_000, wordChanged = true))
        assertFalse(drawSelectionNow(lastDrawn = 1_000, now = 1_000 + STILL_SELECTION_MS - 1, wordChanged = true))
        assertTrue(drawSelectionNow(lastDrawn = 1_000, now = 1_000 + STILL_SELECTION_MS, wordChanged = true))
        assertTrue(drawSelectionNow(lastDrawn = 1_000, now = 60_000, wordChanged = true))
    }

    @Test fun neverDrawnIsDrawnAtOnce() {
        assertTrue(drawSelectionNow(lastDrawn = Long.MIN_VALUE / 2, now = 5, wordChanged = true))
    }

    /** Ten words in two seconds, the engine answering every 16 ms: three drawings a second at most, and one at the lift. */
    @Test fun aQuickDragIsDrawnSevenTimesAtMost() {
        for (heldBefore in listOf(0L, -10_000L)) {
            var lastDrawn = heldBefore
            var drawnWord = 0
            var drawings = 0
            var t = 0L
            while (t < 2_000) {
                val word = (t / 200).toInt()
                if (drawSelectionNow(lastDrawn, t, word != drawnWord)) {
                    drawings++
                    lastDrawn = t
                    drawnWord = word
                }
                t += 16
            }
            drawings++ // the lift
            assertTrue("held $heldBefore: $drawings drawings", drawings <= 7)
            assertTrue("held $heldBefore: $drawings drawings", drawings >= 5)
        }
    }

    @Test fun wordsAreCountedWithAPartOfOneWhole() {
        assertEquals(0, wordsIn(""))
        assertEquals(0, wordsIn(" , — "))
        assertEquals(1, wordsIn("harbor"))
        assertEquals(4, wordsIn("Nobody on the qu"))
        assertEquals(4, wordsIn("from their work, and"))
        assertEquals(3, wordsIn("1867 and 1868"))
        assertEquals(3, wordsIn("the quay\nlooked"))
    }

    /** The end of a selection moved a letter at a time: the count changes at each word's first letter and nowhere else. */
    @Test fun theCountChangesOnlyAtAnotherWord() {
        val line = "Nobody on the quay looked up."
        val starts = Regex("\\p{L}+").findAll(line).map { it.range.first }.toSet()
        var before = 0
        for (end in 1..line.length) {
            val now = wordsIn(line.substring(0, end))
            assertEquals("at $end", if (end - 1 in starts) before + 1 else before, now)
            before = now
        }
    }
}
