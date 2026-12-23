package libri.app

import libri.app.page.Voice
import libri.app.page.VoiceInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ink of a page a voice reads, over time: what is to come at 30%, the rest of the sentence with it, what is read whole. */
class VoiceInkTest {
    private var calm = false
    private val ink = VoiceInk { calm }

    private fun voice(inks: Boolean = true, cameOn: Boolean = true) = Voice(emptyList(), inks, cameOn)

    /** The strength left of the text to come and of a word coming in. */
    private fun stands(now: Long, ahead: Float, word: Float) {
        assertEquals("ahead at $now", ahead, 1 - ink.ahead(now), 0.005f)
        assertEquals("word at $now", word, 1 - ink.fresh(now), 0.005f)
    }

    @Test fun thePageFillsWordByWord() {
        ink.show(voice(cameOn = false), 1000, false)
        stands(1000, 1f, 1f)
        assertTrue(ink.settle(1000))
        stands(1300, 0.30f, 1f)
        assertFalse(ink.settle(1300))
        // The next word: from faint to whole; nothing else moves.
        ink.show(voice(), 2000, false)
        stands(2000, 0.30f, 0.30f)
        stands(2140, 0.30f, 1f)
    }

    @Test fun sentElsewhereItStandsSoAtOnce() {
        ink.show(voice(), 1000, false)
        ink.show(voice(cameOn = false), 2000, false)
        stands(2000, 0.30f, 1f)
    }

    @Test fun pausedAllComesBackAndAGapTakesLonger() {
        ink.show(voice(), 1000, false)
        ink.show(voice(inks = false), 2000, false)
        stands(2000, 0.30f, 0.30f)
        stands(2300, 1f, 1f)
        ink.show(voice(), 3000, false)
        ink.show(null, 4000, true)
        assertTrue(ink.going)
        assertTrue(1 - ink.ahead(4300) < 0.99f)
        assertTrue(ink.settle(4300))
        assertNotNull(ink.voice)
        assertFalse(ink.settle(4450))
        assertNull(ink.voice)
    }

    @Test fun aLeafThatCurlsLeavesThePageWholeAndItComesInAfter() {
        ink.show(voice(), 1000, false)
        ink.hidden(2000)
        stands(2000, 1f, 1f)
        stands(2300, 0.30f, 1f)
    }

    @Test fun withNoMotionTheStrengthsAreTheSame() {
        calm = true
        ink.show(voice(), 1000, false)
        stands(1000, 0.30f, 1f)
        assertFalse(ink.settle(1000))
        ink.show(voice(inks = false), 2000, false)
        stands(2000, 1f, 1f)
        ink.show(null, 3000, false)
        assertNull(ink.voice)
    }
}
