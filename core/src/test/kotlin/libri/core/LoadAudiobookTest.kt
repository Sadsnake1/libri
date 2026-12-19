package libri.core

import libri.core.audio.FileTrouble
import libri.core.audio.ReadsFiles
import libri.core.audio.fileTrouble
import libri.core.audio.heardToEnd
import libri.core.audio.loadAudiobook
import libri.core.audio.playable
import libri.core.audio.startOf
import libri.core.audio.skipWords
import libri.core.model.AudioSource
import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.platform.OpenRequest
import libri.core.platform.PlayerState
import libri.core.platform.SavedPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/load-audiobook.test.ts and test/skip-words.test.ts. */
class LoadAudiobookTest {
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3ABooks/document/primary%3ABooks%2F"
    private val one = "${tree}One%201.mp3"
    private val two = "${tree}Two.mp3"

    private fun files(readable: List<String>) = object : ReadsFiles {
        override fun canRead(uri: String) = uri in readable
    }

    // describe('an audiobook whose files Android no longer gives')

    @Test fun playsThemAsTheyAreOrNotAtAll() {
        val tracks = listOf(one, two)
        assertTrue(playable(files(listOf(one)), tracks, 0))
        // Told by the file it starts with.
        assertFalse(playable(files(listOf(one)), tracks, 1))
        assertFalse(playable(files(emptyList()), tracks, 0))
        assertTrue(playable(object : ReadsFiles { override fun canRead(uri: String): Boolean = throw IllegalStateException("no") }, tracks, 0))
        assertFalse(playable(files(emptyList()), emptyList(), 0))
    }

    @Test fun isLoadedAllTheSameForItsPlaceToShowAndSaysItCannotBeOpened() {
        val asked = ArrayList<OpenRequest>()
        val audio = FakeAudio(SavedPosition(1, 5000, 1.25f), asked)
        val book = AudiobookRecord(
            id = "b", title = "T", author = "A", narrator = "",
            tracks = listOf(AudioTrack(one, "1", "1", -1), AudioTrack(two, "2", "2", -1)), marks = emptyList(),
            hasCover = false, added = 0, opened = null, progress = 0.0, source = AudioSource("folder", null, null, null),
        )
        assertFalse(loadAudiobook(audio, files(emptyList()), book)!!.readable)
        assertTrue(loadAudiobook(audio, files(listOf(two)), book)!!.readable)
        assertEquals(
            listOf(listOf(1, 5000L, 1.3f, listOf(one, two)), listOf(1, 5000L, 1.3f, listOf(one, two))),
            asked.map { listOf(it.startIndex, it.startMs, it.speed, it.items.map { i -> i.uri }) },
        )
        assertNull(loadAudiobook(audio, files(listOf(two)), book) { true })
    }

    // A file that would not play: gone by itself, or with the rest out of reach.

    @Test fun tellsAFileGoneFromAFolderThatIsStillThereFromAccessTakenBack() {
        val three = "${tree}Three.mp3"
        val tracks = listOf(one, two, three)
        assertEquals(FileTrouble.NONE, fileTrouble(files(tracks), tracks, 1))
        assertEquals(FileTrouble.GONE, fileTrouble(files(listOf(one, three)), tracks, 1))
        assertEquals(FileTrouble.GONE, fileTrouble(files(listOf(one)), tracks, 2))
        assertEquals(FileTrouble.NO_ACCESS, fileTrouble(files(emptyList()), tracks, 1))
        assertEquals(FileTrouble.NO_ACCESS, fileTrouble(files(emptyList()), listOf(one), 0))
        assertEquals(FileTrouble.NO_ACCESS, fileTrouble(files(emptyList()), emptyList(), 0))
    }

    // Where it starts, and at what speed (findings 3 and 8).

    @Test fun startsAtThePlayersPlaceElseTheRecordsAtTheSpeedKeptWithTheRecordWhenThePlayerForgotIt() {
        val book = AudiobookRecord(
            id = "b", title = "T", author = "A", narrator = "",
            tracks = listOf(AudioTrack(one, "1", "1", -1), AudioTrack(two, "2", "2", -1)), marks = emptyList(),
            hasCover = false, added = 0, opened = null, progress = 0.0, source = AudioSource("folder", null, null, null),
            resumeIndex = 1, resumePositionMs = 7000,
        )
        startOf(book, SavedPosition(0, 3000, 1.25f), 2f).let { assertEquals(listOf(0, 3000L, 1.3f), listOf(it.index, it.positionMs, it.speed)) }
        startOf(book, null, 1.5f).let { assertEquals(listOf(1, 7000L, 1.5f), listOf(it.index, it.positionMs, it.speed)) }
        startOf(book, null, 9f).let { assertEquals(1f, it.speed, 0f) }
        val asked = ArrayList<OpenRequest>()
        loadAudiobook(FakeAudio(null, asked), files(listOf(one, two)), book, 1.8f)
        // A place chosen on the screen before it was loaded (another book was playing).
        loadAudiobook(FakeAudio(SavedPosition(0, 1, 1f), asked), files(listOf(one, two)), book, null, SavedPosition(1, 42_000, 1.2f))
        assertEquals(
            listOf(listOf(1, 7000L, 1.8f), listOf(1, 42_000L, 1.2f)),
            asked.map { listOf(it.startIndex, it.startMs, it.speed) },
        )
        // The player must not rewind from a chosen place for the pause before it: it is told the place was chosen,
        // and a place left is not.
        assertEquals(listOf(false, true), asked.map { it.chosen })
    }

    // describe('how far a held 10 goes, said simply: "+13s"')

    @Test fun saysAPlusAheadAndAMinusBehindAndNoWords() {
        assertEquals("+13s", skipWords(13.0, true))
        assertEquals("−13s", skipWords(13.0, false))
        assertEquals("+0s", skipWords(0.0, true))
        assertEquals("+13s", skipWords(13.9, true))
    }

    @Test fun goesOnInMinutesAndHoursAPartAtNothingLeftOut() {
        assertEquals("+59s", skipWords(59.0, true))
        assertEquals("+1m", skipWords(60.0, true))
        assertEquals("+1m 5s", skipWords(65.0, true))
        assertEquals("−2m 5s", skipWords(125.0, false))
        assertEquals("+1h", skipWords(3600.0, true))
        assertEquals("+1h 1m 5s", skipWords(3665.0, true))
    }

    // The end of the book: shown as finished, whether the player still says it ended or has let go of the file since.

    private fun at(index: Int, count: Int, positionMs: Long, durationMs: Long, playing: Boolean = false, ended: Boolean = false) =
        PlayerState("a", playing, index, count, positionMs, durationMs, 1f, -1, false, ended, false)

    @Test fun knowsABookHeardToItsEnd() {
        assertTrue(heardToEnd(at(1, 2, 60_000, 60_000, ended = true)))
        // Let go of after the end: no longer "ended", still at the last file's end.
        assertTrue(heardToEnd(at(1, 2, 60_000, 60_000)))
        assertTrue(heardToEnd(at(1, 2, 59_600, 60_000)))
    }

    @Test fun doesNotCallABookFinishedWhileItPlaysOrIsNotAtItsEnd() {
        assertFalse(heardToEnd(at(1, 2, 60_000, 60_000, playing = true)))
        assertFalse(heardToEnd(at(1, 2, 30_000, 60_000)))
        // The end of a file that is not the last.
        assertFalse(heardToEnd(at(0, 2, 60_000, 60_000)))
        // The last file's length not known yet.
        assertFalse(heardToEnd(at(1, 2, 60_000, -1)))
        assertFalse(heardToEnd(at(0, 0, 0, -1, ended = true)))
    }
}
