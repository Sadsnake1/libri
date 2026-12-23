package libri.core

import libri.core.platform.PlayerState
import libri.core.sync.VoiceStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What listening in the book asks of the player (core's VoiceStep). */
class VoiceStepTest {
    private fun player(id: String?, playing: Boolean = false, count: Int = if (id == null) 0 else 3) =
        PlayerState(id, playing, 0, count, 0L, -1L, 1f, -1L, sleepEndOfChapter = false, ended = false, buffering = false)

    @Test fun thePlayerIsMovedOnlyWhenItHoldsTheAudiobook() {
        assertEquals(VoiceStep.Way.SEEK, VoiceStep.way(player("a1"), "a1"))
        assertEquals("empty", VoiceStep.Way.LOAD, VoiceStep.way(player(null), "a1"))
        assertEquals("another's place is not touched", VoiceStep.Way.LOAD, VoiceStep.way(player("a2", playing = true), "a1"))
        assertEquals("named, its files not there yet", VoiceStep.Way.LOAD, VoiceStep.way(player("a1", count = 0), "a1"))
    }

    /** The review's finding 9: a page turned before the sound begins left the book silent. */
    @Test fun aPageTurnedBeforeTheSoundBeginsStillPlays() {
        assertTrue(VoiceStep.wants(player(null), "a1", moving = true, wanted = true))
        assertTrue(VoiceStep.wants(player("a2"), "a1", moving = false, wanted = true))
        assertTrue(VoiceStep.wants(player("a1"), "a1", moving = true, wanted = true))
        assertFalse(VoiceStep.wants(player("a1"), "a1", moving = true, wanted = false))
    }

    @Test fun aPauseFromTheHeadphonesIsAPause() {
        assertFalse(VoiceStep.wants(player("a1"), "a1", moving = false, wanted = true))
        assertTrue(VoiceStep.wants(player("a1", playing = true), "a1", moving = false, wanted = false))
    }
}
