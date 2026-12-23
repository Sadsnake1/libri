package libri.app

import libri.app.audio.Pairs
import libri.app.audio.SyncLog
import libri.core.model.AudioSource
import libri.core.model.AudioTrack
import libri.core.model.AudiobookRecord
import libri.core.model.BookRecord
import libri.core.platform.FileRef
import libri.core.sync.lengthsKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Reading and listening at one place (audio/Pairs): the keys that tell whether a pair's book and audiobook are still the
 * files it was made with, and the Sync log, newest first, whose last twenty outlive Libri and are read back as written.
 */
class PairsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun book(size: Long = 120_000, modified: Long = 1_700_000_000_000, title: String = "The Made-Up Book", progress: Double = 0.0) =
        BookRecord(
            id = "b1", file = FileRef("b1", "content://books/made-up.epub", "made-up.epub", size, "application/epub+zip", modified),
            format = "epub", title = title, author = "Nobody", language = "en", added = 1, opened = null, progress = progress,
            chapter = "", folderId = null, hasCover = false,
        )

    private fun audio(tracks: List<Pair<String, Long>>, id: String = "a1", title: String = "The Made-Up Audiobook") = AudiobookRecord(
        id = id, title = title, author = "Nobody", narrator = "No One",
        tracks = tracks.map { (uri, ms) -> AudioTrack(uri, uri.substringAfterLast('/'), "", ms) }, marks = emptyList(),
        hasCover = false, added = 1, opened = null, progress = 0.0, source = AudioSource("folder", null, null, "Made-Up"),
    )

    private val parts = listOf("content://audio/part1.mp3" to 1_800_000L, "content://audio/part2.mp3" to 1_750_000L)

    @Test fun aBooksKeyHoldsWhileItIsReadAndChangesWhenItsFileIsWrittenOver() {
        val key = Pairs.bookKey(book())
        assertEquals(key, Pairs.bookKey(book(title = "Renamed by Hand", progress = 0.6)))
        assertNotEquals(key, Pairs.bookKey(book(size = 120_001)))
        assertNotEquals(key, Pairs.bookKey(book(modified = 1_700_000_000_001)))
    }

    @Test fun anAudiobooksKeyIsItsFilesAndTheirLengthsNotItsRecord() {
        assertEquals(lengthsKey(audio(parts)), lengthsKey(audio(parts, id = "a2", title = "Another Title")))
    }

    @Test fun anAudiobooksKeyChangesWithAFilesLengthAddressOrPlace() {
        val key = lengthsKey(audio(parts))
        val others = listOf(
            listOf(parts[0], parts[1].first to 1_750_001L),
            listOf(parts[0], "content://audio/part2b.mp3" to 1_750_000L),
            parts + ("content://audio/part3.mp3" to 60_000L),
            listOf(parts[0]),
            parts.reversed(),
        )
        for (tracks in others) assertNotEquals(tracks.toString(), key, lengthsKey(audio(tracks)))
    }

    private fun entry(way: String, note: String = "", lines: List<String> = emptyList(), found: Boolean = true, fit: Double = 1.25) =
        SyncLog.Entry(
            way = way, found = found, fit = fit, wide = "searched 30 s each side", voiceMinutes = 1.5, voiceS = 2.25, decodingS = 3.5,
            layingS = 4.75, allS = 11.0, note = note, lines = lines,
        )

    private fun logFile() = File(temp.root, "sync-log.txt")

    /** A log read back from the file, as at Libri's next start. */
    private fun reread() = SyncLog(logFile()).apply { load() }.all()

    @Test fun theNewestEntryComesFirst() {
        val log = SyncLog()
        log.add(entry("pairing"))
        log.add(entry("jump to the audiobook"))
        assertEquals(listOf("jump to the audiobook", "pairing"), log.all().map { it.way })
    }

    @Test fun anEntryIsReadBackAsItWasWrittenItsLinesWithIt() {
        val log = SyncLog(logFile())
        log.load()
        log.add(entry("pairing", note = "3 of 5 places\nkept at the third", lines = listOf("  look one", "  look two")))
        log.add(entry("jump to the book", found = false, fit = Double.NaN))
        val back = reread()
        assertEquals(2, back.size)
        val jump = back[0]
        assertEquals("jump to the book", jump.way)
        assertFalse(jump.found)
        assertTrue(jump.fit.isNaN())
        val pairing = back[1]
        assertEquals("pairing", pairing.way)
        assertTrue(pairing.found)
        assertEquals(1.25, pairing.fit, 0.0)
        assertEquals("searched 30 s each side", pairing.wide)
        val seconds = listOf(pairing.voiceMinutes, pairing.voiceS, pairing.decodingS, pairing.layingS, pairing.allS)
        assertEquals(listOf(1.5, 2.25, 3.5, 4.75, 11.0), seconds)
        assertEquals("3 of 5 places\nkept at the third", pairing.note)
        assertEquals(listOf("  look one", "  look two"), pairing.lines)
    }

    @Test fun anEntrySaysWhenAndByWhichLibriAndAnOldOneIsStillRead() {
        val before = System.currentTimeMillis()
        val log = SyncLog(logFile(), "104 (2111)")
        log.load()
        log.add(entry("pairing", lines = listOf("  look one")))
        val back = reread().single()
        assertTrue(back.at in before..System.currentTimeMillis())
        assertEquals("104 (2111)", back.version)
        // As Libri wrote them before: ten fields.
        val rows = logFile().readText().split("\n")
        logFile().writeText((listOf(rows[0].split("\t").take(10).joinToString("\t")) + rows.drop(1)).joinToString("\n"))
        val old = reread().single()
        assertEquals("pairing", old.way)
        assertEquals(0L, old.at)
        assertEquals(listOf("  look one"), old.lines)
    }

    @Test fun theLastCrashSaysWhenAndByWhichLibriAndAnOldOneWhenItWasWritten() {
        val folder = temp.newFolder()
        val was = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
            val log = libri.app.shell.CrashLog(folder, "104 (2111)")
            log.install()
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException("made"))
            assertTrue(log.last()!!, Regex("When: \\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\nLibri: 104 \\(2111\\)\n\nThread: ").find(log.last()!!)?.range?.first == 0)
            File(folder, "crash.txt").apply { writeText("Thread: main\n\nLast steps:\n"); setLastModified(1_700_000_000_000) }
            assertTrue(log.last()!!, log.last()!!.startsWith("When: 2023-11-1") && "Libri: not kept\n\nThread: main" in log.last()!!)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(was)
        }
    }

    @Test fun aTabInAFieldComesBackAsASpaceAndTheEntryIsKept() {
        val log = SyncLog(logFile())
        log.load()
        log.add(entry("pairing", note = "voice\tEnglish", lines = listOf("  sound\tfile 1")))
        val back = reread().single()
        assertEquals("voice English", back.note)
        assertEquals(listOf("  sound file 1"), back.lines)
        assertEquals(11.0, back.allS, 0.0)
    }

    @Test fun onlyTheNewestTwentyAreKeptOnThePhone() {
        val log = SyncLog(logFile())
        log.load()
        for (i in 1..25) log.add(entry("entry $i"))
        assertEquals(25, log.all().size)
        assertEquals((25 downTo 6).map { "entry $it" }, reread().map { it.way })
    }

    @Test fun entriesKeptFromBeforeComeAfterThisRunsAndAnEntryAddedBeforeTheyAreReadDoesNotWipeThem() {
        val before = SyncLog(logFile())
        before.load()
        before.add(entry("old 1"))
        before.add(entry("old 2"))
        val next = SyncLog(logFile())
        next.add(entry("new"))
        next.load()
        assertEquals(listOf("new", "old 2", "old 1"), next.all().map { it.way })
        assertEquals(listOf("new", "old 2", "old 1"), reread().map { it.way })
    }

    @Test fun loadingTwiceReadsTheKeptEntriesOnce() {
        val before = SyncLog(logFile())
        before.load()
        before.add(entry("old"))
        val next = SyncLog(logFile())
        next.load()
        next.load()
        assertEquals(listOf("old"), next.all().map { it.way })
    }

    @Test fun aFileThatIsNotALogReadsAsNoEntriesAndADamagedEntryIsPassedOver() {
        logFile().writeText("not a sync log")
        assertTrue(reread().isEmpty())
        val log = SyncLog(logFile())
        log.load()
        log.add(entry("first"))
        log.add(entry("second"))
        logFile().appendText("\n\ncut\tshort")
        assertEquals(listOf("second", "first"), reread().map { it.way })
    }
}
